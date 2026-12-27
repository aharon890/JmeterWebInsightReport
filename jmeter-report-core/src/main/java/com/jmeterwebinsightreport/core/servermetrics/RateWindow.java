package com.jmeterwebinsightreport.core.servermetrics;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The window of the catalogue's {@code rate(...[window])} queries (spec 010): the text the
 * {@code ${rateWindow}} placeholder is filled with, beside {@code ${match}} and {@code ${andMatch}}.
 *
 * <p>A rate needs two scrapes inside its window, so the window follows the scrape interval: four of
 * them, and on a range query whose step is coarser than three scrapes, one step and one scrape, so no stretch
 * of the run falls between two points' windows. That is Grafana's whole {@code $__rate_interval} rule,
 * max(4 x scrape, step + scrape) (code review 2026-12-12: spec 010 took only its first half). At the default
 * 15 s that is {@code 1m}, the window every catalogue query was written with before the placeholder, so a
 * collection at the default resolves every query to the text it always had. It is written as a Prometheus duration in the largest whole unit
 * ({@code 1m}, {@code 40s}, {@code 90s}, {@code 4h}): {@link Durations#format}'s {@code 1.5m} is not one.
 *
 * <p>A window read from a payload keeps the text it was written with, so the mapper and the page, which
 * fills the same text from its copy of the payload, resolve one query.
 */
public final class RateWindow {

    /** The placeholder a query template (or an assert's own query) writes for the window. */
    public static final String PLACEHOLDER = "${rateWindow}";

    /** The scrape interval assumed when none is given or read, 15 s. Not Prometheus's own default, which is a minute. */
    public static final long DEFAULT_SCRAPE_INTERVAL_MILLIS = 15_000L;

    /** How many scrape intervals the window spans: Grafana's {@code $__rate_interval}. */
    public static final int SCRAPES = 4;

    /** Four times 15 s: {@code 1m}. */
    public static final RateWindow DEFAULT = forScrapeInterval(DEFAULT_SCRAPE_INTERVAL_MILLIS);

    /** Prometheus's duration grammar (model.ParseDuration): units largest first, each at most once. */
    private static final Pattern PROMETHEUS_DURATION = Pattern.compile(
            "(?:(\\d+)y)?(?:(\\d+)w)?(?:(\\d+)d)?(?:(\\d+)h)?(?:(\\d+)m)?(?:(\\d+)s)?(?:(\\d+)ms)?");
    private static final long[] UNIT_MILLIS = {
            365L * 86_400_000L, 7L * 86_400_000L, 86_400_000L, 3_600_000L, 60_000L, 1_000L, 1L};

    private final long millis;
    private final String text;

    private RateWindow(long millis, String text) {
        this.millis = millis;
        this.text = text;
    }

    /** Four times the scrape interval. */
    public static RateWindow forScrapeInterval(long scrapeIntervalMillis) {
        if (scrapeIntervalMillis <= 0) {
            throw new IllegalArgumentException("a scrape interval must be positive: " + scrapeIntervalMillis);
        }
        return of(SCRAPES * scrapeIntervalMillis);
    }

    /**
     * Grafana's {@code $__rate_interval} for a range query at {@code stepMillis}: four scrape intervals, or one step
     * and one scrape interval when that is wider, so every stretch of the run is inside some point's window.
     */
    public static RateWindow forScrapeAndStep(long scrapeIntervalMillis, long stepMillis) {
        if (stepMillis <= 0) {
            throw new IllegalArgumentException("a step must be positive: " + stepMillis);
        }
        RateWindow fourScrapes = forScrapeInterval(scrapeIntervalMillis);
        long stepAndScrape = stepMillis + scrapeIntervalMillis;
        return stepAndScrape > fourScrapes.millis ? of(stepAndScrape) : fourScrapes;
    }

    /** A window given in milliseconds, written in the largest whole unit. */
    public static RateWindow of(long millis) {
        if (millis <= 0) {
            throw new IllegalArgumentException("a rate window must be positive: " + millis);
        }
        return new RateWindow(millis, format(millis));
    }

    /** A window as written (a payload's {@code rateWindow}), or {@code null} when it is not a Prometheus duration. */
    public static RateWindow parse(String text) {
        Long millis = parseMillis(text);
        return millis == null ? null : new RateWindow(millis, text);
    }

    /**
     * The window two settings ask for: {@code window} as it is written, else four times {@code scrapeInterval}, else
     * the default. One that is absent, blank or no duration says nothing here; who reads it for a collection refuses
     * a bad one itself.
     */
    public static RateWindow given(String window, String scrapeInterval) {
        RateWindow asWritten = window == null ? null : parse(window.trim());
        if (asWritten != null) {
            return asWritten;
        }
        Long scrape = scrapeInterval == null ? null : Durations.parseMillis(scrapeInterval.trim());
        return scrape != null && scrape > 0 ? forScrapeInterval(scrape) : DEFAULT;
    }

    /**
     * Milliseconds of a Prometheus duration — {@code 15s}, {@code 1m30s}, {@code 500ms}, {@code 1d}, as a
     * target's {@code scrapeInterval} is written — or {@code null} when the text is not one, or is zero.
     * No space, no fraction, no sign: Prometheus refuses each.
     */
    public static Long parseMillis(String text) {
        if (text == null || text.isEmpty()) return null;
        Matcher m = PROMETHEUS_DURATION.matcher(text);
        if (!m.matches()) return null;
        long total = 0;
        try {
            for (int i = 0; i < UNIT_MILLIS.length; i++) {
                String n = m.group(i + 1);
                if (n != null) {
                    total = Math.addExact(total, Math.multiplyExact(Long.parseLong(n), UNIT_MILLIS[i]));
                }
            }
        } catch (ArithmeticException | NumberFormatException e) {
            return null;
        }
        return total > 0 ? total : null;
    }

    /** The largest whole unit of ms, s, m, h, d: 60000 is {@code 1m}, 90000 {@code 90s}, 1500 {@code 1500ms}. */
    public static String format(long millis) {
        if (millis % 86_400_000L == 0) return millis / 86_400_000L + "d";
        if (millis % 3_600_000L == 0) return millis / 3_600_000L + "h";
        if (millis % 60_000L == 0) return millis / 60_000L + "m";
        if (millis % 1_000L == 0) return millis / 1_000L + "s";
        return millis + "ms";
    }

    /** {@code query} with every {@code ${rateWindow}} filled by {@code window}, the default when it is null. */
    public static String fill(RateWindow window, String query) {
        return (window == null ? DEFAULT : window).fill(query);
    }

    /** {@code query} with every {@code ${rateWindow}} filled; null stays null. */
    public String fill(String query) {
        return query == null || !query.contains(PLACEHOLDER) ? query : query.replace(PLACEHOLDER, text);
    }

    /**
     * {@link #fill(String)} for a query that counts per minute. {@code increase()} is the growth over its whole
     * window, so each {@code increase(...[${rateWindow}])} is divided back to a minute: {@code increase(x[4m]) * 60 /
     * 240}. A one-minute window, the default, is per minute already and gets nothing added, so its query is the text
     * every payload holds. Not {@code 60 * rate()}, which is the same number but for the last digit: a count exactly
     * on its limit could then land above it.
     *
     * <p>A window under a minute is not used: the count is taken over {@code 1m}. Prometheus stretches a count to the
     * edges of its window, by up to a scrape interval at each, and a short window multiplies that: at a 5 s scrape
     * five events in one burst read 20 a minute over {@code [20s]}, and 5.5 over {@code [1m]}.
     */
    public String fillPerMinute(String query) {
        if (query == null) return null;
        return millis < MINUTE_MILLIS ? DEFAULT.fill(query) : fill(query.replace(COUNT_END, COUNT_END + perMinute()));
    }

    private String perMinute() {
        if (millis == MINUTE_MILLIS) return "";
        return millis % 1_000L == 0 ? " * 60 / " + millis / 1_000L : " * 60000 / " + millis;
    }

    private static final String COUNT_END = "[" + PLACEHOLDER + "])";
    private static final long MINUTE_MILLIS = 60_000L;

    public long millis() { return millis; }

    /** The window as a query writes it: {@code 1m}, {@code 4m}. */
    public String text() { return text; }

    /** Whether this is the window every query had before the placeholder: the text {@code 1m}. */
    public boolean isDefault() {
        return DEFAULT_TEXT.equals(text);
    }

    private static final String DEFAULT_TEXT = "1m";

    @Override
    public boolean equals(Object o) {
        return o instanceof RateWindow && ((RateWindow) o).text.equals(text);
    }

    @Override
    public int hashCode() {
        return text.hashCode();
    }

    @Override
    public String toString() {
        return text;
    }
}
