package com.jmeterwebinsightreport.core.servermetrics.collect;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jmeterwebinsightreport.core.assertion.Predicate;
import com.jmeterwebinsightreport.core.servermetrics.Reducer;
import com.jmeterwebinsightreport.core.servermetrics.ServerKpi;
import com.jmeterwebinsightreport.core.servermetrics.ServerMetricsConfig;
import com.jmeterwebinsightreport.core.servermetrics.ServerSource;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A secret the collector was given is in nothing it writes, whatever the token, the address or the server's answer
 * looks like, and neither ends the collection: a request that cannot be made is a failed source, said in a sentence.
 * Every secret here is made up.
 */
class CollectorSecretsTest {

    /** Made up. Long enough that a piece of it is recognisable. */
    private static final String MARKER = "marker-not-a-secret-orange-lamp";

    private static final ServerMetricsPayload.Window WINDOW =
            new ServerMetricsPayload.Window(1_700_000_000_000L, 1_700_000_060_000L, null);

    private static final String MATRIX = "{\"status\":\"success\",\"data\":{\"resultType\":\"matrix\",\"result\":[{\"metric\":"
            + "{\"pod\":\"a\"},\"values\":[[1700000000,\"1\"],[1700000015,\"1\"],[1700000030,\"1\"],[1700000045,\"1\"],"
            + "[1700000060,\"1\"]]}]}}";

    /** What one collection wrote: the payload as JSON, the first series' error and the scrape interval's reason. */
    private static final class Written {
        String payload;
        String error;
        String scrape;
        String status;
        String all() { return payload + "\n" + scrape; }
    }

    /** The collector over the live wiring, as wir-collect uses it: the scrape interval first, then one series. */
    private static Written collect(String url, Map<String, String> environment, String tokenVariable) throws Exception {
        return collect(PrometheusSource.live(environment, PrometheusSource.Settle.none()), url, environment, tokenVariable);
    }

    private static Written collect(PrometheusSource reader, String url, Map<String, String> environment,
                                   String tokenVariable) throws Exception {
        Map<String, String> auth = new LinkedHashMap<>();
        if (tokenVariable != null) {
            auth.put("bearerTokenEnv", tokenVariable);
        }
        ServerSource source = ServerSource.prometheus("prom", url, 15_000, 0, auth);
        ServerMetricsConfig config = ServerMetricsConfig.builder().source(source)
                .kpi(ServerKpi.builder("prom", "up").id("up").reducer(Reducer.parse("max")).gate("server")
                        .fail(Predicate.of(Predicate.Op.GT, 800)).build())
                .build();
        Map<ServerSource.Type, SeriesSource> readers = new EnumMap<>(ServerSource.Type.class);
        readers.put(ServerSource.Type.PROMETHEUS, reader);
        Collector collector = new Collector(readers, environment);
        Collector.Run run = new Collector.Run("abcdef0123456789", "Checkout", WINDOW);
        Written w = new Written();
        w.scrape = String.valueOf(collector.scrapeIntervals(config, null, run, source).problem());
        ServerMetricsPayload p = collector.collect(config, null, run, "2026-12-26T10:00:00Z");
        w.payload = new ObjectMapper().writeValueAsString(p);
        w.error = p.getSources().get(0).getError();
        w.status = p.getSources().get(0).getStatus();
        return w;
    }

    private static Map<String, String> environment(String name, String value) {
        Map<String, String> env = new LinkedHashMap<>();
        env.put(name, value);
        return env;
    }

    /** No piece of {@code secret} of eight characters or more is in {@code text}. */
    private static void assertNoPieceOf(String secret, String text, String what) {
        for (int i = 0; i + 8 <= secret.length(); i++) {
            String piece = secret.substring(i, i + 8);
            assertFalse(text.contains(piece), what + " shows \"" + piece + "\" of the secret: " + text);
        }
    }

    /** One local server: every request is answered by {@code status} and {@code body}, its Authorization kept. */
    private interface WithServer {
        void run(String base, List<String> authorizations) throws Exception;
    }

    private static void withServer(int status, String body, WithServer test) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        List<String> seen = Collections.synchronizedList(new ArrayList<String>());
        server.createContext("/", exchange -> {
            seen.add(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            test.run("http://127.0.0.1:" + server.getAddress().getPort(), seen);
        } finally {
            server.stop(0);
        }
    }

    // ---- the token (F-692, F-697) ----------------------------------------------

    /**
     * F-692: a token read from a file ends in a line break, Java refuses it as a header value and its exception quotes
     * the value whole. Prometheus trims a token it reads from a file, and so is this one, where it is read.
     */
    @Test
    void aTokenPaddedAtEitherEndIsSentAsTheTokenItself() throws Exception {
        String[][] padded = {{"", "\n"}, {"", "\r\n"}, {"", "\r"}, {"", "\n\n"}, {"\n", ""}, {"", " "}, {"", "\t"},
                {" ", " "}, {"\uFEFF", ""}, {"", "\u200B"}, {"", "\u00A0"}, {"\uFEFF", "\r\n"}};
        for (String[] pad : padded) {
            withServer(200, MATRIX, (base, seen) -> {
                Written w = collect(base + "/api/v1", environment("T", pad[0] + MARKER + pad[1]), "T");
                assertEquals("OK", w.status, w.payload);
                assertEquals("Bearer " + MARKER, seen.get(seen.size() - 1));
                assertNoPieceOf(MARKER, w.all(), "the collection");
            });
        }
    }

    /** What no header can hold is a failed source that names the variable, never the value. */
    @Test
    void aTokenWithALineBreakInsideIsAFailedSourceNamingTheVariable() throws Exception {
        for (String inside : new String[] {"\n", "\r\n", "\u0000", "\u200B", "\u00A0", "\u00E9"}) {
            withServer(200, MATRIX, (base, seen) -> {
                Written w = collect(base + "/api/v1", environment("PROM_TOKEN", MARKER + inside + "second-half"), "PROM_TOKEN");
                assertEquals("FAILED", w.status, w.payload);
                assertEquals("the bearer token in the environment variable PROM_TOKEN cannot be sent: it holds a line break"
                        + " or another character an HTTP header cannot carry", w.error);
                assertNoPieceOf(MARKER, w.all(), "the collection");
                assertNoPieceOf("second-half", w.all(), "the collection");
                assertTrue(seen.isEmpty(), "nothing is sent");
            });
        }
    }

    @Test
    void aTokenOfBlanksOnlyIsNoToken() throws Exception {
        Written w = collect("http://127.0.0.1:9/api/v1", environment("T", " \n"), "T");
        assertEquals("the environment variable that --prometheus-token-env names is not set", w.error);
    }

    /**
     * F-831: the token itself given where its variable's name belongs was repeated, "environment variable <token> is
     * not set", on the console, in the payload and in the report made from it. Nothing tells a token from a mistyped
     * name, so neither is repeated: not for the option, not for ${secret.NAME}.
     */
    @Test
    void aTokenGivenAsAVariablesNameIsNeverRepeated() throws Exception {
        for (String token : new String[] {MARKER, "marker.not-a.secret_orange", "marker0not0a0secret", "marker/not+a=secret"}) {
            Written option = collect("http://127.0.0.1:9/api/v1", new LinkedHashMap<>(), token);
            assertEquals("the environment variable that --prometheus-token-env names is not set", option.error);
            assertEquals("the environment variable that --prometheus-token-env names is not set", option.scrape);
            Written url = collect("http://127.0.0.1:9/${secret." + token + "}/api/v1", new LinkedHashMap<>(), null);
            assertEquals("FAILED", url.status);
            // The source's address is written as it was given; every sentence about it leaves the name out.
            assertNoPieceOf(token, url.error + "\n" + url.scrape, "a sentence");
            Interpolation.Result query = Interpolation.resolve("up{t=\"${secret." + token + "}\"}", nothingDeclared(),
                    Interpolation.Site.QUERY);
            assertNoPieceOf(token, query.problem(), "the refused query's sentence");
        }
        assertEquals("url: the environment variable that a ${secret.NAME} placeholder names is not set",
                collect("http://127.0.0.1:9/${secret.T}/api/v1", new LinkedHashMap<>(), null).error);
    }

    /** The review of F-831: ${Secret.<token>} was no placeholder, and the sentence that said so repeated it. */
    @Test
    void aTokenInAPlaceholderThatIsAlmostRightIsNotRepeatedEither() throws Exception {
        for (String almost : new String[] {"Secret.", "SECRET.", "secrets.", "secret:", "secret ", " secret.", "secret", "secret.a b", ""}) {
            String placeholder = "${" + almost + MARKER + "}";
            Written url = collect("http://127.0.0.1:9/" + placeholder + "/api/v1", new LinkedHashMap<>(), null);
            assertEquals("FAILED", url.status, placeholder);
            assertNoPieceOf(MARKER, url.error + "\n" + url.scrape, placeholder + ", a sentence");
            assertTrue(url.error.contains("is not a placeholder this collector resolves"), url.error);
            if (!almost.isEmpty()) {
                Interpolation.Result query = Interpolation.resolve("up{t=\"" + placeholder + "\"}", nothingDeclared(),
                        Interpolation.Site.QUERY);
                assertNoPieceOf(MARKER, query.problem(), placeholder + ", the refused query's sentence");
            }
        }
        // The closing brace forgotten: the address is no URL then, and the sentence that said so held it whole (F-831)
        for (String address : new String[] {"http://127.0.0.1:9/${secret.%s/api/v1", "http://127.0.0.1:9/api/v1/${secret.%s",
                "http://127.0.0.1:9/${Secret.%s/api/v1", "http://127.0.0.1:9/${%s/api/v1", "http://${secret.%s:9/api/v1",
                "${secret.%s/api/v1", "http://127.0.0.1:9/${secret.%s/${run.runId}/api/v1"}) {
            Written url = collect(String.format(address, MARKER), new LinkedHashMap<>(), null);
            assertEquals("FAILED", url.status, address);
            assertNoPieceOf(MARKER, url.all(), address);
            assertTrue(url.error.contains("has no closing brace"), url.error);
        }
        assertNoPieceOf(MARKER, String.valueOf(Interpolation.resolve("up{t=\"${secret." + MARKER + "\"}", nothingDeclared(),
                Interpolation.Site.QUERY).problem()), "the refused query's sentence");
        // A query's own mistake is still named: it stands in the rules file, and no token belongs there
        assertTrue(Interpolation.resolve("up{c=\"${evn.cluster}\"}", nothingDeclared(), Interpolation.Site.QUERY).problem()
                .startsWith("${evn.cluster} is not a placeholder"));
    }

    private static Interpolation.Scope nothingDeclared() {
        return new Interpolation.Scope(new LinkedHashMap<>(), new LinkedHashMap<>(), new LinkedHashMap<>());
    }

    /** F-697: the server gets the token without its blank, and a refusal that repeats it repeats the token itself. */
    @Test
    void aRefusalThatRepeatsTheTokenIsMaskedWhateverStoodAroundTheToken() throws Exception {
        String[] refusals = {
                "cannot authorize request with auth tokens [\"http_auth:Bearer %s\"]",
                "<html><body>Bearer %s was refused</body></html>",
                "{\"status\":\"error\",\"error\":\"token %s is not known\"}",
                "%s"};
        for (String refusal : refusals) {
            for (String pad : new String[] {"", " ", "\t", "  ", "\n", "\u00A0"}) {
                withServer(401, String.format(refusal, MARKER), (base, seen) -> {
                    Written w = collect(base + "/api/v1", environment("T", MARKER + pad), "T");
                    assertEquals("FAILED", w.status);
                    assertTrue(w.error.contains("HTTP 401"), w.error);
                    assertTrue(w.error.contains("***"), w.error);
                    assertNoPieceOf(MARKER, w.all(), "the collection");
                });
            }
        }
    }

    /** The answer is quoted to 200 characters, and a cut through a long token left its first part unrecognised. */
    @Test
    void aLongTokenIsMaskedBeforeTheAnswerIsCutShort() throws Exception {
        StringBuilder token = new StringBuilder();
        for (int i = 0; i < 90; i++) {
            token.append("part").append(1000 + i).append('.');
        }
        withServer(403, "refused: Bearer " + token + " is not known here", (base, seen) -> {
            Written w = collect(base + "/api/v1", environment("T", token.toString()), "T");
            assertTrue(w.error.contains("refused: Bearer ***"), w.error);
            assertNoPieceOf(token.toString(), w.all(), "the collection");
        });
    }

    // ---- the address (F-696) ------------------------------------------------------

    /**
     * F-696: Java finds no host in these, and its exception quotes the address, secret and all. The address is
     * a failed source, written with {@code ***}, and the reason is said in words.
     */
    @Test
    void anAddressJavaCannotUseIsAFailedSourceWithItsSecretMasked() throws Exception {
        String[] addresses = {
                "http://some_host:48999/api/v1?token=${secret.S}",
                "http://some_host:48999/${secret.S}/api/v1",
                "http://some_host:48999/api/v1?t=${secret.S}",
                "https://some_host/api/v1?t=${secret.S}",
                "http://sub_domain.example.org:48999/${secret.S}/api/v1/",
                "http://prom:90a90/api/v1?t=${secret.S}",
                "http:///api/v1?t=${secret.S}",
                "http:/prom:9090/api/v1?t=${secret.S}",
                "http:prom:9090/api/v1?t=${secret.S}",
                "http://10.0.0.256/api/v1?t=${secret.S}",
                "http://prom-/api/v1?t=${secret.S}",
                "http://$PROM_HOST/api/v1?t=${secret.S}",
                "prometheus-server:9090/api/v1?t=${secret.S}",
                "htp://prom:9090/api/v1?t=${secret.S}",
                "ftp://prom/api/v1?t=${secret.S}",
                "//prom:9090/api/v1?t=${secret.S}",
                "http://prom:99999/api/v1?t=${secret.S}",
                "http://prom server:9090/api/v1?t=${secret.S}"};
        for (String address : addresses) {
            Written w = collect(address, environment("S", MARKER), null);
            assertEquals("FAILED", w.status, address);
            assertNoPieceOf(MARKER, w.all(), address);
            assertTrue(w.error.contains("***"), "the address is named, masked: " + w.error);
            assertFalse(w.error.contains("Exception"), "in words, not a Java type: " + w.error);
        }
    }

    @Test
    void theReasonSaysWhatIsWrongWithTheAddress() throws Exception {
        Map<String, String> none = Collections.<String, String>emptyMap();
        for (String host : new String[] {"some_host", "some_host:9090", "sub_domain.example.org"}) {
            assertEquals("http://" + host + "/api/v1 cannot be asked: its host name has an underscore, which Java does not"
                    + " accept - give the service a name or a network alias with a hyphen instead",
                    collect("http://" + host + "/api/v1", none, null).error);
        }
        for (String address : new String[] {"http://prom:90a90/api/v1", "http://prom-/api/v1", "http://10.0.0.256/api/v1"}) {
            assertEquals(address + " cannot be asked: Java finds no host name in it - a host name holds letters, digits,"
                    + " hyphens and dots, and a port digits only", collect(address, none, null).error);
        }
        // The underscore is the user's here, not a host's: the password's "/" ended the address early.
        assertTrue(collect("http://probe_user:pa/ss@prom:9090/api/v1", none, null).error.contains("Java finds no host name"));
        assertEquals("prometheus:9090/api/v1 cannot be asked: it must begin with http:// or https://",
                collect("prometheus:9090/api/v1", none, null).error);
        assertEquals("http://prom:99999/api/v1 cannot be asked: the port is above 65535",
                collect("http://prom:99999/api/v1", none, null).error);
    }

    /** The whole address given as one secret, a login in it included: nothing of it is written, split or not. */
    @Test
    void aWholeAddressGivenAsASecretIsWrittenAsTheMask() throws Exception {
        String[] secrets = {
                "http://probe-user:probe-word-1234@some_host:48999/api/v1",
                "http://probe-user:probe-word-1234@some_host:48999/api/v1/",
                "http://probe-user:probe-word-1234@some_host:48999/api/v1?tenant=orange-tenant",
                "http://probe-user:probe-word-1234@127.0.0.1:9/api/v1?tenant=orange-tenant",
                "http://probe-user:probe-word-1234@some_host:48999/api/v1?tenant=orange-tenant\n",
                "http://probe-user:probe/word-1234@127.0.0.1:9/api/v1"};
        for (String secret : secrets) {
            Written w = collect("${secret.S}", environment("S", secret), null);
            assertEquals("FAILED", w.status, w.payload);
            for (String part : new String[] {"probe-user", "word-1234", "some_host", "orange-tenant"}) {
                assertFalse(w.all().contains(part), part + " of " + secret + " in " + w.all());
            }
        }
    }

    /** Java takes the digits a password begins with for the port, so the number is never named. */
    @Test
    void aPasswordThatBeginsWithDigitsIsNotNamedAsThePort() throws Exception {
        for (String host : new String[] {"127.0.0.1:9", "some_host:9090"}) {
            for (String password : new String[] {"99887/orange", "4711/orange", "99887?orange", "99887"}) {
                for (Written w : new Written[] {
                        collect("http://probe:${secret.S}@" + host + "/api/v1", environment("S", password), null),
                        collect("${secret.S}", environment("S", "http://probe:" + password + "@" + host + "/api/v1"), null)}) {
                    assertEquals("FAILED", w.status, w.payload);
                    assertFalse(w.all().contains(password.substring(0, 4)), w.all());
                    assertFalse(w.all().contains("orange"), w.all());
                }
            }
        }
    }

    /** The parts of an address that is itself a secret are secrets too: a server or a proxy repeats them one by one. */
    @Test
    void aPartOfAWholeAddressGivenAsASecretIsMaskedWhereTheServerRepeatsIt() throws Exception {
        String[] answers = {
                "no handler for /orange-path/api/v1/query_range?t=orange-tenant&query=up",
                "{\"path\":\"/orange-path/api/v1/query_range\",\"tenant\":\"orange-tenant\"}",
                "the tenant orange-tenant is not known",
                "no route orange-path",
                "the login probe-user:probe-word was refused",
                "probe-user is not allowed, nor is probe-word"};
        for (String answer : answers) {
            withServer(404, answer, (base, seen) -> {
                String address = base.replace("http://", "http://probe-user:probe-word@") + "/orange-path/api/v1?t=orange-tenant";
                Written w = collect("${secret.S}", environment("S", address), null);
                assertTrue(w.error.startsWith("HTTP 404") && w.error.contains("(***/query_range?query="), w.error);
                for (String part : new String[] {"orange-path", "orange-tenant", "probe-user", "probe-word"}) {
                    assertFalse(w.all().contains(part), part + " in " + w.all());
                }
            });
        }
    }

    /**
     * The parts of a secret address are masked in what the server said, and nowhere else: a tenant "1", a limit "5" or a
     * login "a" is in every sentence of the collector's own, and in its HTTP status.
     */
    @Test
    void aShortPartOfASecretAddressLeavesTheCollectorsOwnWordsReadable() throws Exception {
        String[] ends = {"/api/v1?orgId=1&token=" + MARKER, "/api/v1?max=5&token=" + MARKER, "/a/1?token=" + MARKER};
        for (String end : ends) {
            for (int status : new int[] {401, 500}) {
                withServer(status, "tenant 1 of 5, " + MARKER, (base, seen) -> {
                    String address = base.replace("http://", "http://a:" + MARKER + "-word@") + end;
                    Written w = collect("${secret.S}", environment("S", address), null);
                    String sentence = "HTTP " + status + (status == 401
                            ? " - check the bearer token --prometheus-token-env names" : "") + " (***/";
                    assertTrue(w.error.startsWith(sentence + "query_range?query=up&start=1700000000&end=1700000060&step=15s): "),
                            w.error);
                    assertTrue(w.scrape.startsWith(sentence + "targets?state=active): "), w.scrape);
                    assertNoPieceOf(MARKER, w.all(), end);
                });
            }
        }
        Written w = collect("${secret.S}", environment("S", "http://a:1@127.0.0.1:9/api/v1?o=e"), null);
        assertEquals("GET ***/query_range?query=up&start=1700000000&end=1700000060&step=15s failed: could not connect"
                + " (ConnectException) - nothing is listening at that address, or it is unreachable from here", w.error);
    }

    /** A part "1" is masked in the answer's bare numbers too, and that copy is no JSON; the answer was, and its reason is told. */
    @Test
    void aShortNumberInASecretAddressChangesNoReason() throws Exception {
        String quoted = ", \"error\": \"tenant 1 of " + MARKER + "\"}";
        String[][] answers = {
                {"{\"status\":\"error\",\"code\":1,\"errorType\":\"bad_data\"" + quoted,
                        "source answered status=error bad_data: tenant *** of ***",
                        "Prometheus answered tenant *** of ***"},
                {"{\"status\":\"success\",\"data\":{\"resultType\":\"vector\",\"result\":[{\"metric\":{},\"value\":[1700000001,\"1\"]}]}}",
                        "resultType is 'vector', not 'matrix' - query_range, not query", "it has no active target"},
                {"{\"status\":\"success\",\"data\":{\"resultType\":\"matrix\",\"result\":[],\"activeTargets\":[{\"scrapeUrl\":"
                        + "\"http://" + MARKER + "\",\"lastScrapeDuration\":0.0113}]}}",
                        "null", "no active target reports a scrapeInterval; an older Prometheus does not"},
                // No JSON as it came: the reason quotes the masked copy.
                {MARKER + " 1", "response is not JSON: Unexpected character ('*'", "the targets answer is not JSON"}};
        for (String[] answer : answers) {
            withServer(200, answer[0], (base, seen) -> {
                Written w = collect("${secret.S}", environment("S", base + "/api/v1?orgId=1&token=" + MARKER), null);
                assertTrue(String.valueOf(w.error).startsWith(answer[1]), w.error);
                assertEquals(answer[2], w.scrape);
                assertNoPieceOf(MARKER, w.all(), answer[0]);
            });
        }
    }

    /** What Java's own exception says of a secret address, and a 200 that is no answer, are masked by its parts too. */
    @Test
    void aPartOfASecretAddressIsMaskedInJavasWordsAndInARefusalSentAsOk() throws Exception {
        String address = "http://probe-user:probe-word@orange-host:9090/orange-path/api/v1?t=orange-tenant";
        PrometheusSource reader = new PrometheusSource((uri, headers) -> {
            throw new java.io.IOException("orange-host: no such host, asked for /orange-path/api/v1");
        }, new PrometheusSource.Timing() {
            @Override public long nowMillis() { return WINDOW.getEnd() + 60_000; }
            @Override public void sleep(long millis) { }
        }, environment("S", address), PrometheusSource.Settle.none());
        Written w = collect(reader, "${secret.S}", environment("S", address), null);
        assertTrue(w.error.endsWith("failed: IOException: ***: no such host, asked for /***/***/***"), w.error);
        assertFalse(w.all().contains("orange"), w.all());
        withServer(200, "{\"status\":\"error\",\"error\":\"no tenant orange-tenant at /orange-path\"}", (base, seen) -> {
            Written ok = collect("${secret.S}", environment("S", base + "/orange-path/api/v1?t=orange-tenant"), null);
            assertTrue(ok.scrape.contains("no tenant *** at /***"), ok.scrape);
            assertFalse(ok.all().contains("orange"), ok.all());
        });
    }

    /** A secret that holds only a piece of the address has its parts as well, wherever the piece begins. */
    @Test
    void aPartOfAPieceOfTheAddressGivenAsASecretIsMaskedWhereTheServerRepeatsIt() throws Exception {
        String answer = "no handler for /orange-path/api/v1/query_range?query=up&t=" + MARKER;
        withServer(404, answer, (base, seen) -> {
            String host = base.substring("http://".length());
            String[][] pieces = {
                    {"http://${secret.S}", host + "/orange-path/api/v1?t=" + MARKER},
                    {"http://${secret.S}", "probe-user:probe-word@" + host + "/orange-path/api/v1?t=" + MARKER},
                    {base + "/${secret.S}", "orange-path/api/v1?t=" + MARKER},
                    {base + "${secret.S}", "/orange-path/api/v1?t=" + MARKER},
                    {base + "/orange-path/api/v1?${secret.S}", "t=" + MARKER},
                    {base + "/orange-path/api/v1${secret.S}", "?tenant=probe-tenant&t=" + MARKER}};
            for (String[] piece : pieces) {
                Written w = collect(piece[0], environment("S", piece[1]), null);
                assertTrue(w.error.startsWith("HTTP 404 (") && w.error.contains("no handler for /"), w.error);
                assertNoPieceOf(MARKER, w.all(), piece[0]);
                if (piece[1].contains("orange-path")) {
                    assertFalse(w.all().contains("orange-path"), w.all());
                }
            }
        });
        // A token is no address: a "/" or an "=" in it cuts it into no parts, in the header as in a parameter.
        String token = "ab/orange+lamp==";
        withServer(401, "a cab called ab, lamp: " + token, (base, seen) -> {
            for (Written w : new Written[] {collect(base + "/api/v1", environment("T", token), "T"),
                    collect(base + "/api/v1?t=${secret.S}", environment("S", token), null)}) {
                assertTrue(w.error.endsWith("): a cab called ab, lamp: ***"), w.error);
            }
        });
    }

    /** A server repeats what it was sent as its own answer needs it written. */
    @Test
    void aSecretIsMaskedInEverySpellingAServerRepeatsItIn() throws Exception {
        String[][] spellings = {
                // the secret, then what the answer holds
                {"orange/lamp+token", "orange/lamp+token", "orange%2Flamp%2Btoken", "orange%2flamp%2btoken",
                        "orange/lamp%2Btoken", "orange/lamp token", "orange\\/lamp+token", "orange&#x2F;lamp&#43;token"},
                {"orange%2Flamp%20token", "orange%2Flamp%20token", "orange/lamp token", "orange/lamp+token",
                        "orange%252Flamp%2520token", "orange&#47;lamp token"},
                {"orange&lamp<token\"'", "orange&amp;lamp&lt;token&quot;&#39;", "orange&#38;lamp&#60;token&#34;&apos;",
                        "orange\\u0026lamp\\u003ctoken\\\"\\u0027", "orange%26lamp%3Ctoken%22%27"},
                {"orange\\lamp=token~", "orange\\\\lamp=token~", "orange%5Clamp%3Dtoken%7E", "orange\\lamp&#61;token~"}};
        for (String[] spelling : spellings) {
            for (int i = 1; i < spelling.length; i++) {
                assertEquals("token *** refused", Redaction.values("token " + spelling[i] + " refused",
                        Collections.singletonList(spelling[0])), spelling[0]);
            }
        }
        withServer(401, "<p>Bearer orange&amp;lamp&lt;token was refused</p>", (base, seen) -> {
            Written w = collect(base + "/api/v1", environment("T", "orange&lamp<token"), "T");
            assertTrue(w.error.contains("Bearer *** was refused"), w.error);
        });
        // What only looks like it stays: the letters of a secret are themselves.
        assertEquals("oranges, lamp", Redaction.values("oranges, lamp", Collections.singletonList("orange/lamp")));
    }

    /** Thousands of characters no plain text holds: masked, and no exception of its own. */
    @Test
    void aLongSecretOfSpecialCharactersIsMasked() {
        StringBuilder secret = new StringBuilder();
        StringBuilder encoded = new StringBuilder();
        for (int i = 0; i < 8000; i++) {
            secret.append("/+=&%\u00e9".charAt(i % 6));
            encoded.append(new String[] {"%2F", "%2B", "%3D", "%26", "%25", "%C3%A9"}[i % 6]);
        }
        assertEquals("a *** b", Redaction.values("a " + encoded + " b", Collections.singletonList(secret.toString())));
    }

    /** A good address whose server sends the request on to one Java cannot use: thrown inside the send. */
    @Test
    void aRedirectToAnAddressJavaCannotUseIsAFailedSource() throws Exception {
        for (String location : new String[] {"http://other_host:9090/api/v1/query_range?t=" + MARKER,
                "http://other host/api/v1?t=" + MARKER, "ftp://prom/x?t=" + MARKER}) {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
            server.createContext("/", exchange -> {
                exchange.getResponseHeaders().add("Location", location);
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
            });
            server.start();
            try {
                Written w = collect("http://127.0.0.1:" + server.getAddress().getPort() + "/api/v1?t=${secret.S}",
                        environment("S", MARKER), null);
                assertEquals("FAILED", w.status, w.payload);
                assertNoPieceOf(MARKER, w.all(), location);
            } finally {
                server.stop(0);
            }
        }
    }

    /** Whatever the client throws, its text is Java's and may quote what it was given: it is never written. */
    @Test
    void anyExceptionOfTheClientIsAFailedSourceWithoutItsText() throws Exception {
        RuntimeException[] thrown = {new IllegalArgumentException("unsupported URI http://h/?t=" + MARKER),
                new IllegalStateException(MARKER), new SecurityException("header Bearer " + MARKER),
                new java.io.UncheckedIOException(new java.io.IOException("Location: " + MARKER))};
        for (RuntimeException e : thrown) {
            PrometheusSource reader = new PrometheusSource((uri, headers) -> { throw e; }, new PrometheusSource.Timing() {
                @Override public long nowMillis() { return WINDOW.getEnd() + 60_000; }
                @Override public void sleep(long millis) { }
            }, environment("OTHER", "x"), PrometheusSource.Settle.none());
            Written w = collect(reader, "http://prom:9090/api/v1", environment("OTHER", "x"), null);
            assertEquals("FAILED", w.status);
            assertTrue(w.error.startsWith("GET http://prom:9090/api/v1/query_range?query=up&"), w.error);
            assertTrue(w.error.endsWith("failed: Java's HTTP client refused the request (" + e.getClass().getSimpleName()
                    + ")"), "its kind is named, and no cause that is a guess: " + w.error);
            assertNoPieceOf(MARKER, w.all(), "the collection");
        }
    }

    // ---- the rules by shape and by value --------------------------------------------

    /** A password with an unescaped "/", "?" or "#" ends the authority early, so the login is not where a URL has it. */
    @Test
    void aLoginWhosePasswordEndsTheAuthorityEarlyIsStillStripped() {
        assertEquals("http://h:9090/api/v1", Redaction.url("http://probe-user:pa/ss@h:9090/api/v1"));
        assertEquals("http://h:9090/api/v1", Redaction.url("http://probe-user:pa?ss@h:9090/api/v1"));
        assertEquals("http://h:9090/api/v1", Redaction.url("http://probe-user:pa#ss@h:9090/api/v1"));
        assertEquals("http://h:9090/api/v1", Redaction.url("http://probe-user:p/a@s/s@h:9090/api/v1"));
        // Digits before the "/" read as a port, so this one may be a path of its own: masked, not cut.
        assertEquals("http://***@h:9090/api/v1", Redaction.url("http://probe-user:12/34@h:9090/api/v1"));
        // A login of one word, half of it a secret; with none in it, an "@" in a path is the path's.
        assertEquals("http://***@h:9090/api/v1", Redaction.url("http://probe/***@h:9090/api/v1"));
        assertEquals("http://h/a@b/api/v1", Redaction.url("http://h/a@b/api/v1"));
        // An address with a port and an "@" that is a parameter's is left as it is.
        assertEquals("http://h:9090/api/v1?owner=ops@corp.com", Redaction.url("http://h:9090/api/v1?owner=ops@corp.com"));
        assertEquals("http://[::1]:9090/api/v1?owner=ops@corp.com",
                Redaction.url("http://[::1]:9090/api/v1?owner=ops@corp.com"));
        assertEquals("http://${env.H}:${env.P}/api/v1?owner=ops@corp.com",
                Redaction.url("http://${env.H}:${env.P}/api/v1?owner=ops@corp.com"));
    }

    /** One secret inside another: the shorter one first would leave the rest of the longer one standing. */
    @Test
    void theLongestSecretIsMaskedFirst() {
        assertEquals("user *** pass ***", Redaction.values("user alice pass alice-1234",
                java.util.Arrays.asList("alice", "alice-1234")));
    }
}
