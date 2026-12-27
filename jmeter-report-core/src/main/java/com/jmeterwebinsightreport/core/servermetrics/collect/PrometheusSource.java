package com.jmeterwebinsightreport.core.servermetrics.collect;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jmeterwebinsightreport.core.servermetrics.Durations;
import com.jmeterwebinsightreport.core.servermetrics.KpiUsability;
import com.jmeterwebinsightreport.core.servermetrics.RateWindow;

import com.jmeterwebinsightreport.core.servermetrics.ServerSource;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * A {@code prometheus} source: {@code GET <url>/query_range?query&start&end&step}, with the
 * settle loop the canvas specified (§3) instead of a fixed sleep.
 *
 * <p>A fixed sleep is the wrong primitive: it breaks the day a scrape lags. So the source
 * waits until the data is <em>demonstrably complete</em>, with a hard cap:
 * <ol>
 *   <li>a floor of {@code max(2 × step, 30 s)} after the window's end — below one scrape
 *       interval there is nothing to fetch;</li>
 *   <li>poll, and require the last point to reach the window's end (within a step);</li>
 *   <li>require two consecutive polls to return the same tail — late-arriving and back-filled
 *       points are common. An <em>empty</em> answer has no tail to reach the end, so two
 *       identical empty polls after the floor settle it as EMPTY: a selector that matches
 *       nothing is an answer, and waiting {@code maxWait} for it would cost ten minutes per
 *       typo, serially;</li>
 *   <li>cap at {@code maxWait}, then return what arrived. The cap is the source's, not each
 *       series': it runs from the first series this reader collects from a source, so a target
 *       that went away before the run's end (every series of it short of the end, none settling)
 *       costs {@code maxWait} once, not once per asserted series - ten minutes each, serially, as
 *       Stage 3.4 saw. Whether that is PARTIAL or
 *       INSUFFICIENT is the collector's call against the coverage floor. A poll that fails
 *       <em>after</em> an earlier one answered returns that earlier answer for the same reason
 *       — what arrived is not discarded because the network blinked once.</li>
 * </ol>
 *
 * <p>The window is requested in the source's own clock: the declared {@code clockOffsetMs} is
 * what must be added to a source timestamp to get JTL time, so the request subtracts it and
 * {@link PrometheusResponse#parse} adds it back. Requesting the JTL window unshifted lost exactly
 * {@code offset} ms of coverage at one edge — 10% of a five-minute run under the 30 s skew the
 * field's own javadoc uses as its example.
 *
 * <p>HTTP, the clock and sleeping are injectable so the loop is testable without a network or
 * wall-clock time; the default wiring is {@link HttpClient} over JDK 11 — no dependency, nothing
 * for {@code verify_shaded_jar} to allow.
 *
 * <p>Authentication is by reference only: the source's {@code auth.*Env} names are resolved
 * against the secrets the collector was given (the process environment), and the values go
 * into headers — never into the URL, never into the payload. Which references exist is
 * {@link ServerSource#AUTH_KEYS}, and {@link ServerSource#authProblem} is asked here before each
 * series is fetched: the annotations file declares no source to check at load time (C8).
 */
public final class PrometheusSource implements SeriesSource {

    /** One HTTP round trip, injectable. */
    public interface Http {
        Response get(URI uri, Map<String, String> headers) throws IOException;
    }

    public static final class Response {
        private final int status;
        private final String body;

        public Response(int status, String body) {
            this.status = status;
            this.body = body;
        }

        public int status() { return status; }
        public String body() { return body; }
    }

    /** Wall-clock and sleep, injectable so the settle loop runs in a test in no time at all. */
    public interface Timing {
        long nowMillis();
        void sleep(long millis) throws InterruptedException;
    }

    /** The knobs of the settle loop. */
    public static final class Settle {
        public static final long DEFAULT_MAX_WAIT_MILLIS = 10 * 60_000L;
        public static final long DEFAULT_POLL_MILLIS = 15_000L;
        public static final long MIN_FLOOR_MILLIS = 30_000L;
        public static final int DEFAULT_STABLE_FOR = 2;

        private final long maxWaitMillis;
        private final long pollMillis;
        private final int stableFor;

        public Settle(long maxWaitMillis, long pollMillis, int stableFor) {
            this.maxWaitMillis = maxWaitMillis;
            this.pollMillis = pollMillis;
            this.stableFor = Math.max(1, stableFor);
        }

        public static Settle defaults() {
            return new Settle(DEFAULT_MAX_WAIT_MILLIS, DEFAULT_POLL_MILLIS, DEFAULT_STABLE_FOR);
        }

        /** No waiting at all — for replaying a window that ended long ago, and for tests. */
        public static Settle none() {
            return new Settle(0, 0, 1);
        }
    }

    private final Http http;
    private final Timing timing;
    private final Map<String, String> secrets;
    private final Settle settle;
    /** Each source's deadline, set by the first series collected from it: --max-wait is the source's. */
    private final Map<String, Long> deadlines = new java.util.concurrent.ConcurrentHashMap<>();

    public PrometheusSource(Http http, Timing timing, Map<String, String> secrets, Settle settle) {
        this.http = http;
        this.timing = timing;
        this.secrets = secrets == null ? new LinkedHashMap<String, String>() : secrets;
        this.settle = settle == null ? Settle.defaults() : settle;
    }

    /** The production wiring: JDK HttpClient, the system clock, Thread.sleep. */
    public static PrometheusSource live(Map<String, String> secrets, Settle settle) {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        Http http = (uri, headers) -> {
            HttpRequest.Builder b = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(60)).GET();
            for (Map.Entry<String, String> h : headers.entrySet()) {
                b.header(h.getKey(), h.getValue());
            }
            try {
                HttpResponse<String> r = client.send(b.build(), HttpResponse.BodyHandlers.ofString());
                return new Response(r.statusCode(), r.body());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted while waiting for " + uri.getHost(), e);
            }
        };
        Timing timing = new Timing() {
            @Override public long nowMillis() { return System.currentTimeMillis(); }
            @Override public void sleep(long millis) throws InterruptedException { Thread.sleep(millis); }
        };
        return new PrometheusSource(http, timing, secrets, settle);
    }

    @Override
    public Answer collect(ServerSource source, String resolvedQuery, ServerMetricsPayload.Window window) {
        return collect(source, resolvedQuery, window, settle);
    }

    /**
     * A one-shot request (the catalogue metrics no assert names, collected for the page's picker:
     * D1) is fetched once, without the settle loop: its numbers inform, they judge nothing, and
     * settling each of a type's metrics would cost a poll interval apiece.
     *
     * <p>A neutral request — a catalogue metric with no prometheus query, its "query" the
     * identity {@code <type>:<metric>} — is answered {@link Answer#noQuery} and never sent: it is
     * not PromQL, and asking for it would read as a selector that matched nothing.
     */
    @Override
    public Answer collect(ServerSource source, Request request, ServerMetricsPayload.Window window) {
        if (request.neutral()) {
            return Answer.noQuery(request);
        }
        return collect(source, request.resolvedQuery(), window, request.oneShot() ? Settle.none() : settle);
    }

    private Answer collect(ServerSource source, String resolvedQuery, ServerMetricsPayload.Window window,
                           Settle settle) {
        Map<String, String> headers;
        try {
            headers = headersFor(source);
        } catch (IllegalArgumentException e) {
            return Answer.failed(e.getMessage());
        }
        // Prometheus answers a range query whose (end - start) / step, in whole steps, exceeds 11,000
        // with a 400. Said before asking, by the same rule, with the whole-second step that fits: a
        // long soak at --step 1s used to fail every series with the server's raw message after a URL
        // three hundred characters long.
        long step = Math.max(1, source.stepMillis());
        long span = window.getEnd() - window.getStart();
        long steps = stepsOver(span, step);
        if (steps > MAX_STEPS_PER_QUERY) {
            long fits = smallestStepFor(span);
            return Answer.failed("the run is " + steps + " steps long at --step " + Durations.format(step)
                    + ", and Prometheus answers at most " + MAX_STEPS_PER_QUERY + " steps per range query - collect"
                    + " with --step " + Durations.format(fits) + " or coarser");
        }
        // A window that ends in this machine's future: the JMeter host's clock is ahead of this one,
        // and every query would wait out --max-wait and come back empty.
        long ahead = window.getEnd() - source.clockOffsetMs() - timing.nowMillis();
        if (ahead > 60_000L) {
            return Answer.failed("the run's window ends " + Durations.format(ahead / 1000 * 1000) + " after this"
                    + " machine's clock - the JMeter host's clock is ahead; pass --clock-offset "
                    + Durations.format(ahead / 1000 * 1000) + " or collect after the window has passed");
        }
        // In the source's clock: JTL time = source time + offset, so the request subtracts it.
        long offset = source.clockOffsetMs();
        ServerMetricsPayload.Window requested = new ServerMetricsPayload.Window(
                window.getStart() - offset, window.getEnd() - offset, null);
        URI uri;
        try {
            uri = queryRangeUri(source.url(), resolvedQuery, requested, source.stepMillis());
        } catch (IllegalArgumentException e) {
            return Answer.failed(notAUrl(source, e));
        }
        String unusable = whyUnusable(uri);
        if (unusable != null) {
            return Answer.failed(shownAddress(source) + " cannot be asked: " + unusable);
        }
        String shown = Redaction.url(queryRangeText(masked(source, source.url()), resolvedQuery, requested,
                source.stepMillis()));

        long floor = Math.max(2 * source.stepMillis(), Settle.MIN_FLOOR_MILLIS);
        long started = timing.nowMillis();
        long deadline = deadlines.computeIfAbsent(source.id() + ' ' + source.url(),
                k -> started + settle.maxWaitMillis);
        List<ServerMetricsPayload.InstanceRecord> last = null;   // the latest answer, kept across a failed poll
        try {
            // 1. The floor: below one scrape interval after the window there is nothing to fetch.
            long sinceEnd = started - window.getEnd();
            if (settle.maxWaitMillis > 0 && sinceEnd < floor) {
                timing.sleep(Math.min(floor - sinceEnd, settle.maxWaitMillis));
            }

            String lastTail = null;
            int stable = 0;
            while (true) {
                Response r = ask(uri, headers);
                if (r.status() != 200) {
                    if (last != null) {
                        return Answer.of(last);   // what arrived; the floor decides what it is worth
                    }
                    return Answer.failed(httpFailure(masked(source, r), shown));
                }
                PrometheusResponse.Parsed parsed = PrometheusResponse.parse(r.body(), source.clockOffsetMs());
                if (parsed.failed()) {
                    String said = quoting(source, r, body -> PrometheusResponse.parse(body, 0).error());
                    return Answer.failed(said != null ? said : "response is not JSON");
                }
                last = parsed.instances();

                // 2 + 3. Reached the end of the window, and the tail has stopped moving. An empty
                // answer has no tail: two identical empty polls are the evidence instead.
                boolean reachesEnd = lastTimestamp(last) >= window.getEnd() - source.stepMillis();
                String tail = tailSignature(last, window, source.stepMillis());
                stable = tail.equals(lastTail) ? stable + 1 : 1;
                lastTail = tail;
                boolean settled = last.isEmpty()
                        ? stable >= settle.stableFor
                        : reachesEnd && stable >= settle.stableFor;
                if (settled) {
                    return Answer.of(last);
                }
                // 4. The cap.
                long now = timing.nowMillis();
                if (settle.maxWaitMillis <= 0 || now + settle.pollMillis > deadline) {
                    return Answer.of(last);
                }
                timing.sleep(settle.pollMillis);
            }
        } catch (IOException e) {
            if (last != null) {
                return Answer.of(last);
            }
            return Answer.failed("GET " + shown + " failed: " + describe(source, e));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Answer.failed("interrupted while waiting for " + shown);
        }
    }

    /** A request Java's HTTP client refused to make. Its message is this class's own words, written as they are. */
    private static final class RequestRefused extends IOException {
        private static final long serialVersionUID = 1L;

        RequestRefused(String message) {
            super(message);
        }
    }

    /**
     * One request, its every failure an {@link IOException}. Java's client refuses some requests with an unchecked
     * exception: a header value it cannot carry, an address it finds no host in, a redirect to such an address. The
     * exception's text quotes the value or the address it was given, secrets and all, so it is neither thrown on nor
     * quoted; only its type is named.
     */
    private Response ask(URI uri, Map<String, String> headers) throws IOException {
        try {
            return http.get(uri, headers);
        } catch (RuntimeException e) {
            throw new RequestRefused("Java's HTTP client refused the request (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** {@code text} with the source's secrets masked by value. */
    private static String masked(ServerSource source, String text) {
        return Redaction.values(text, source.secretValues());
    }

    /** An answer whose body is about to be quoted: masked first, because a quote is cut short and re-spaced. */
    private static Response masked(ServerSource source, Response r) {
        return new Response(r.status(), Redaction.answer(r.body(), source.url(), source.secretValues()));
    }

    /**
     * What {@code reason} says of an answer that is of no use. It quotes the answer, the start of what it could not read
     * included, so it is given the masked one. A short number in a secret address ({@code ?orgId=1}) is masked in the
     * answer's bare numbers too, and that copy is no JSON any more: then the reason is the real answer's, masked itself.
     */
    private static String quoting(ServerSource source, Response r, UnaryOperator<String> reason) {
        String masked = masked(source, r).body();
        return isJson(masked) || !isJson(r.body()) ? reason.apply(masked)
                : Redaction.answer(reason.apply(r.body()), source.url(), source.secretValues());
    }

    private static boolean isJson(String body) {
        try {
            JSON.readTree(body == null ? "" : body);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * The source's address as it is written: its secrets masked by value while they still stand whole in it, then by
     * shape. A request's own text is built on this one, never masked after: the request puts its path into the middle
     * of the address, and a secret that holds the whole address was no longer found.
     */
    private static String shownAddress(ServerSource source) {
        return Redaction.url(masked(source, source.url()));
    }

    /** An address that does not parse. The parser's reason only: its message quotes the whole address. */
    private static String notAUrl(ServerSource source, IllegalArgumentException e) {
        String reason = e.getCause() instanceof URISyntaxException ? ((URISyntaxException) e.getCause()).getReason() : null;
        return "not a URL: " + shownAddress(source) + (reason == null ? "" : " - " + reason);
    }

    /**
     * Why Java's HTTP client will not ask {@code uri}, or {@code null} when it will: the client's own three conditions
     * ({@code HttpRequest.newBuilder}: the scheme, then a host) and the port's range, which it checks when it connects.
     * The port's number is not said: in {@code http://bob:99887/x@host} it is the beginning of a password.
     */
    static String whyUnusable(URI uri) {
        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            return "it must begin with http:// or https://";
        }
        if (uri.getHost() == null) {
            return hostHasUnderscore(uri) ? "its host name has an underscore, which Java does not accept - give the"
                    + " service a name or a network alias with a hyphen instead"
                    : "Java finds no host name in it - a host name holds letters, digits, hyphens and dots, and a port"
                    + " digits only";
        }
        return uri.getPort() > 65535 ? "the port is above 65535" : null;
    }

    /** Not where an {@code @} follows the authority: what stands there is then a login's name, not a host's. */
    private static boolean hostHasUnderscore(URI uri) {
        String authority = uri.getRawAuthority();
        if (authority == null || Redaction.loginCutShort(uri.toString()) || uri.getRawPath().indexOf('@') >= 0) {
            return false;
        }
        return authority.substring(authority.lastIndexOf('@') + 1).split(":", 2)[0].indexOf('_') >= 0;
    }

    /**
     * What Prometheus says it scrapes at (spec 010): {@code GET <url>/targets?state=active}, the {@code scrapeInterval}
     * of each active target. Asked once, with the range queries' headers (its token), and failing as they fail: a
     * non-200 leads with Prometheus's own error ({@link #httpFailure}), an I/O failure is {@link #describe}d, and the
     * URL is written redacted. Never an exception: a scrape interval that cannot be read is a default kept, not a
     * collection refused.
     */
    @Override
    public ScrapeIntervals scrapeIntervals(ServerSource source) {
        Map<String, String> headers;
        try {
            headers = headersFor(source);
        } catch (IllegalArgumentException e) {
            return ScrapeIntervals.unknown(e.getMessage());
        }
        URI uri;
        try {
            uri = URI.create(targetsText(source.url()));
        } catch (IllegalArgumentException e) {
            return ScrapeIntervals.unknown(notAUrl(source, e));
        }
        String unusable = whyUnusable(uri);
        if (unusable != null) {
            return ScrapeIntervals.unknown(shownAddress(source) + " cannot be asked: " + unusable);
        }
        String shown = Redaction.url(targetsText(masked(source, source.url())));
        try {
            Response r = ask(uri, headers);
            if (r.status() != 200) {
                return ScrapeIntervals.unknown(httpFailure(masked(source, r), shown));
            }
            ScrapeIntervals read = targetsAnswer(r.body());
            return read.known() ? read : ScrapeIntervals.unknown(quoting(source, r, body -> targetsAnswer(body).problem()));
        } catch (IOException e) {
            return ScrapeIntervals.unknown("GET " + shown + " failed: " + describe(source, e));
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    /** The intervals of a {@code /targets} answer's active targets; a target with none, or none readable, is skipped. */
    static ScrapeIntervals targetsAnswer(String body) {
        JsonNode root;
        try {
            root = JSON.readTree(body == null ? "" : body);
        } catch (IOException e) {
            return ScrapeIntervals.unknown("the targets answer is not JSON");
        }
        if (root == null || !root.isObject()) {
            return ScrapeIntervals.unknown("the targets answer is not JSON");
        }
        if (!"success".equals(root.path("status").asText())) {
            String error = root.path("error").asText("");
            return ScrapeIntervals.unknown("Prometheus answered " + (error.isEmpty() ? "with no success" : error));
        }
        JsonNode active = root.path("data").path("activeTargets");
        if (!active.isArray() || active.size() == 0) {
            return ScrapeIntervals.unknown("it has no active target");
        }
        List<Long> intervals = new ArrayList<>();
        for (JsonNode target : active) {
            Long millis = RateWindow.parseMillis(target.path("scrapeInterval").asText(null));
            if (millis != null) {
                intervals.add(millis);
            }
        }
        if (intervals.isEmpty()) {
            return ScrapeIntervals.unknown("no active target reports a scrapeInterval; an older Prometheus does not");
        }
        return ScrapeIntervals.of(intervals);
    }

    /** {@code <base>/targets?state=active}, a base URL's own query string kept, as {@link #queryRangeText} keeps it. */
    private static String targetsText(String baseUrl) {
        String base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        int q = base.indexOf('?');
        String path = q < 0 ? base : base.substring(0, q);
        String carried = q < 0 ? "" : base.substring(q + 1) + "&";
        return path + "/targets?" + carried + "state=active";
    }

    /**
     * An I/O failure as a reader can use it: the exception's type, then the first message
     * anywhere in the cause chain — or, when nothing in the chain carries one, the type and what
     * it means.
     *
     * <p>The JDK client reports the commonest source failure there is, a refused connection, as a
     * {@code ConnectException} whose message is null, caused by another null-message
     * {@code ConnectException}, caused by a {@code ClosedChannelException} with none either. So
     * {@code "failed: " + e.getMessage()} wrote "failed: null" into the payload, the Server tab's
     * collection panel, the SOURCE_FAILED reason row and the CI/CD JSON — explaining nothing at the
     * one moment a reader needed it.
     *
     * <p>The type always leads, message or not. Which of those chains the JDK produces depends on
     * the platform — on Linux the first connect usually fails with "Connection refused", which the
     * client copies onto the {@code ConnectException} it throws — and a reader (or a test) should
     * not get "ConnectException" on one machine and a bare "Connection refused" on another.
     */
    static String describe(IOException e) {
        return describe(null, e);
    }

    /** {@link #describe(IOException)} for a request to {@code source}: Java's message with the source's secrets masked. */
    private static String describe(ServerSource source, IOException e) {
        if (e instanceof RequestRefused) {
            return e.getMessage();
        }
        java.util.Set<Throwable> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (Throwable t = e; t != null && seen.add(t); t = t.getCause()) {
            String message = t.getMessage();
            if (message != null && !message.trim().isEmpty()) {
                return e.getClass().getSimpleName() + ": " + (source == null ? message
                        : Redaction.answer(message, source.url(), source.secretValues()));
            }
        }
        if (e instanceof java.net.ConnectException) {
            return "could not connect (ConnectException) - nothing is listening at that address, or it "
                    + "is unreachable from here";
        }
        if (e instanceof java.net.http.HttpTimeoutException) {
            return "timed out (" + e.getClass().getSimpleName() + ")";
        }
        return e.getClass().getSimpleName() + " (the HTTP client gave no detail)";
    }

    /**
     * {@code <url>/query_range?query=…&start=…&end=…&step=…}, times in seconds as Prometheus wants
     * them — {@code 1700000000.123}, never {@code 1.700000000123E9}, which Prometheus happens to
     * parse but nothing compatible is obliged to, and which no one can read in an error line.
     * The step is whole seconds when it can be ({@code 15s}) and milliseconds otherwise
     * ({@code 1500ms}): Prometheus's duration grammar has no fractions. A base URL that already
     * carries a query string keeps it.
     */
    static URI queryRangeUri(String baseUrl, String query, ServerMetricsPayload.Window window, long stepMillis) {
        return URI.create(queryRangeText(baseUrl, query, window, stepMillis));
    }

    /** {@link #queryRangeUri} as text, for the request and for the sentence that names it. */
    private static String queryRangeText(String baseUrl, String query, ServerMetricsPayload.Window window,
                                         long stepMillis) {
        String base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        int q = base.indexOf('?');
        String path = q < 0 ? base : base.substring(0, q);
        String carried = q < 0 ? "" : base.substring(q + 1) + "&";
        String qs = "query=" + encode(query)
                + "&start=" + formatSeconds(window.getStart())
                + "&end=" + formatSeconds(window.getEnd())
                + "&step=" + formatStep(stepMillis);
        return path + "/query_range?" + carried + qs;
    }

    static String formatSeconds(long millis) {
        return millis % 1000 == 0
                ? String.valueOf(millis / 1000)
                : String.format(Locale.ROOT, "%d.%03d", millis / 1000, millis % 1000);
    }

    static String formatStep(long stepMillis) {
        return stepMillis % 1000 == 0 ? (stepMillis / 1000) + "s" : stepMillis + "ms";
    }

    private static String encode(String s) {
        try {
            return URLEncoder.encode(s, StandardCharsets.UTF_8.name());
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException("UTF-8 is required of every Java platform", e);
        }
    }

    /**
     * The auth headers for a source, from its {@code auth.*Env} references.
     *
     * <p>{@code bearerTokenEnv} → {@code Authorization: Bearer}, {@code usernameEnv} +
     * {@code passwordEnv} → {@code Authorization: Basic}. {@code wir-collect} only ever sets
     * {@code bearerTokenEnv}; anything else is refused here through
     * {@link ServerSource#authProblem}, so a source built some other way cannot silently ignore a
     * reference and fail with a 401 that sends the reader to their credentials.
     */
    Map<String, String> headersFor(ServerSource source) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        Map<String, String> auth = source.authEnv();
        if (auth.isEmpty()) {
            return headers;
        }
        String problem = ServerSource.authProblem(auth);
        if (problem != null) {
            throw new IllegalArgumentException(problem);
        }
        if (auth.containsKey("bearerTokenEnv")) {
            String token = secret(auth, "bearerTokenEnv");
            if (!canBeAHeaderValue(token)) {
                throw new IllegalArgumentException("the bearer token in the environment variable "
                        + auth.get("bearerTokenEnv") + " cannot be sent: it holds a line break or another character an"
                        + " HTTP header cannot carry");
            }
            headers.put("Authorization", "Bearer " + token);
        } else {
            String pair = secret(auth, "usernameEnv") + ":" + secret(auth, "passwordEnv");
            headers.put("Authorization", "Basic "
                    + Base64.getEncoder().encodeToString(pair.getBytes(StandardCharsets.UTF_8)));
        }
        return headers;
    }

    private String secret(Map<String, String> auth, String reference) {
        String value = credential(secrets, reference, auth.get(reference));
        if (value == null || value.isEmpty()) {
            // Never the name that was given: the token itself, typed where its variable's name belongs, went into the
            // build log, the payload and the report (F-831), and nothing tells one from a mistyped name.
            throw new IllegalArgumentException("the environment variable that "
                    + ("bearerTokenEnv".equals(reference) ? "--prometheus-token-env" : reference) + " names is not set");
        }
        return value;
    }

    /**
     * What an auth reference's variable holds, as it is sent and as it is masked - the one place it is read, so the two
     * are the same text. A bearer token is taken without the blanks, line breaks and invisible characters at its ends:
     * a token read from a file ends in a line break, no token holds one (RFC 6750), and Prometheus trims a token it reads
     * from a file. A header loses its blanks on the way (RFC 9110, 5.5), so a server that repeats what it got repeats the
     * token without them, and masked with them it was not recognised. A username and a password are taken as they are.
     */
    static String credential(Map<String, String> environment, String reference, String envVar) {
        String value = environment.get(envVar);
        return "bearerTokenEnv".equals(reference) ? KpiUsability.withoutInvisibleEnds(value) : value;
    }

    /** Printable ASCII, blanks and tabs. Java refuses a control character, and sends any other as a question mark. */
    private static boolean canBeAHeaderValue(String value) {
        return value.chars().allMatch(c -> c == '\t' || (c >= ' ' && c <= '~'));
    }

    private static long lastTimestamp(List<ServerMetricsPayload.InstanceRecord> instances) {
        long last = Long.MIN_VALUE;
        for (ServerMetricsPayload.InstanceRecord inst : instances) {
            List<ServerMetricsPayload.Point> points = inst.getPoints();
            if (!points.isEmpty()) {
                last = Math.max(last, points.get(points.size() - 1).getTs());
            }
        }
        return last;
    }

    /** The last few slots of every instance, as text, so two polls can be compared cheaply. */
    private static String tailSignature(List<ServerMetricsPayload.InstanceRecord> instances,
                                        ServerMetricsPayload.Window window, long stepMillis) {
        long from = window.getEnd() - 4 * stepMillis;
        StringBuilder sb = new StringBuilder();
        for (ServerMetricsPayload.InstanceRecord inst : instances) {
            sb.append(inst.getLabels()).append(':');
            for (ServerMetricsPayload.Point p : inst.getPoints()) {
                if (p.getTs() >= from) {
                    sb.append(p.getTs()).append('=').append(p.getValue()).append(',');
                }
            }
            sb.append(';');
        }
        return sb.toString();
    }

    /**
     * Prometheus's answer-size limit: a range query is refused when {@code (end - start) / step},
     * in whole steps, is more than this — so it answers up to 11,001 points per series.
     */
    public static final long MAX_STEPS_PER_QUERY = 11_000;

    /** How many whole steps a window of {@code spanMillis} is at {@code stepMillis}, as Prometheus counts them. */
    public static long stepsOver(long spanMillis, long stepMillis) {
        return spanMillis / Math.max(1, stepMillis);
    }

    /**
     * The smallest whole-second step at which Prometheus answers a window of {@code spanMillis}: the step the refusal
     * names, and the one wir-collect takes when the scrape interval would ask for more than 11,000 steps.
     */
    public static long smallestStepFor(long spanMillis) {
        return Math.max(1, (spanMillis + MAX_STEPS_PER_QUERY * 1000 - 1) / (MAX_STEPS_PER_QUERY * 1000)) * 1000;
    }

    /**
     * A non-200 answer as a sentence: Prometheus's own error first when the body carries one (a 400
     * bad_data names the parse error), and for 401/403 what to check - then the status and URL. {@code r}'s body and
     * {@code shown} are already masked: both are quoted here, the body cut short.
     */
    static String httpFailure(Response r, String shown) {
        String reason = null;
        try {
            PrometheusResponse.Parsed parsed = PrometheusResponse.parse(r.body(), 0);
            if (parsed.failed() && !parsed.error().startsWith("response is not JSON")) {
                reason = parsed.error();
            }
        } catch (RuntimeException notJson) {
            // a proxy's HTML page, say: the snippet below is all there is
        }
        StringBuilder sb = new StringBuilder("HTTP ").append(r.status());
        if (reason != null) {
            sb.append(": ").append(reason);
        }
        if (r.status() == 401 || r.status() == 403) {
            sb.append(" - check the bearer token --prometheus-token-env names");
        }
        sb.append(" (").append(shown).append(')');
        if (reason == null) {
            sb.append(snippet(r.body()));
        }
        return sb.toString();
    }

    private static String snippet(String body) {
        if (body == null || body.isEmpty()) {
            return "";
        }
        String one = body.replaceAll("\\s+", " ").trim();
        return ": " + (one.length() > 200 ? one.substring(0, 200) + "..." : one);
    }
}
