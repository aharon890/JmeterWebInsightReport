package com.jmeterwebinsightreport.core.servermetrics;

import java.util.Locale;

/**
 * What an assert's NO DATA means (spec 009): {@code serverMetrics.asserts[].whenNoData}. It reads a result in the NO DATA
 * group of spec 008 only ({@link NotJudged#NO_MATCH}, {@link NotJudged#NO_VALUE}); an error, a skip and a disabled
 * assert are never read through it. Grafana's "If no data" and Datadog's "Notify if data is missing" are the same
 * switch. The default is {@link #NOT_JUDGED}, today's behaviour: the retired {@code onMissing} defaulted to fail, and a
 * renamed request then failed builds.
 */
public enum WhenNoData {
    NOT_JUDGED("notJudged"),
    PASS("pass"),
    FAIL("fail");

    private final String key;

    WhenNoData(String key) {
        this.key = key;
    }

    /** The JSON value this is written as. */
    public String key() {
        return key;
    }

    /** Read as {@link Across#fromKey} reads: trimmed, any case; {@code null} for a value that is none of them. */
    public static WhenNoData fromKey(String key) {
        if (key == null) return null;
        String k = key.trim().toLowerCase(Locale.ROOT);
        for (WhenNoData w : values()) {
            if (w.key.toLowerCase(Locale.ROOT).equals(k)) return w;
        }
        return null;
    }

    /** "notJudged, pass, fail" - for a refusal that says what would have been accepted. */
    public static String vocabulary() {
        StringBuilder sb = new StringBuilder();
        for (WhenNoData w : values()) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(w.key);
        }
        return sb.toString();
    }
}
