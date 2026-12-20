package com.jmeterwebinsightreport.report.relations;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The relations a report of any results file must keep, as pure checks over what the report writes: the page's chart
 * data and the CI/CD JSON, the two documents every surface reads. Each check returns what it found wrong, so a test can
 * hold a real report to it and a planted fault can show that it sees one.
 *
 * <p>None of them asks what a number should be. Each asks how two numbers stand to each other, or to the rows of the
 * file the report was built from: a relation holds whatever the data, so it can be held over a thousand files no one
 * worked out by hand.
 */
final class Relations {

    /**
     * How far apart two floating numbers may be and still be one number: a standard deviation is a running sum
     * (Welford), so the order of the samples moves its last digits, about 1e-13 of it.
     */
    static final double RELATIVE = 1e-9;

    private Relations() {
    }

    /** What a check found, and how many comparisons it made. */
    static final class Problems {
        final List<String> found = new ArrayList<>();
        long checks;

        void check(boolean ok, Supplier<String> what) {
            checks++;
            if (!ok) {
                found.add(what.get());
            }
        }

        boolean ok() {
            return found.isEmpty();
        }
    }

    // ================================================================ W16-001: the same file shuffled

    /**
     * The chart data with every list the report writes in first-seen order put in an order of its own: the samplers,
     * the error groups and records, the children of a transaction. First-seen is the display order by design (the
     * Samplers table lists rows as JMeter's Aggregate Report does, as they arrive), so it is the one thing a shuffle
     * may move. The metric catalogue and the rule vocabulary are the build's, not the run's, and are left out.
     */
    static JsonNode canonicalChartData(JsonNode chart) {
        ObjectNode c = chart.deepCopy();
        c.remove("serverCatalogue");
        c.remove("assertMetrics");
        mergeExact(c);
        sortArray(c, "samplers", n -> n.path("name").asText());
        for (JsonNode s : c.path("samplers")) {
            sortStrings((ObjectNode) s, "children");
            sortStrings((ObjectNode) s, "alsoInside");
        }
        sortArray(c, "errorSummaries", Relations::errorGroupKey);
        sortArray(c, "errorsBySampler", n -> n.path("name").asText());
        // one entry a sampler and type, written without the sampler's name: the whole entry is its key
        sortArray(c, "errorsByType", JsonNode::toString);
        sortArray(c, "errorRecords", JsonNode::toString);
        JsonNode hierarchy = c.path("transactionHierarchy");
        if (hierarchy.isObject()) {
            List<String> names = new ArrayList<>();
            hierarchy.fieldNames().forEachRemaining(names::add);
            for (String name : names) {
                sortStrings((ObjectNode) hierarchy, name);
            }
        }
        return c;
    }

    /**
     * A figure written to two decimals carries its exact value beside it, in {@code exact}, only where the two differ
     * (ReportDataSerializer.exact): a standard deviation that sits on a hundredth in one order of the samples and a
     * float's noise off it in another has the key in one report and not the other. So each figure is read as its
     * exact value where there is one, and compared within {@link #RELATIVE}.
     */
    static void mergeExact(JsonNode node) {
        if (node.isObject()) {
            ObjectNode o = (ObjectNode) node;
            JsonNode exact = o.get("exact");
            if (exact != null && exact.isObject()) {
                exact.fields().forEachRemaining(e -> o.set(e.getKey(), e.getValue()));
                o.remove("exact");
            }
            o.elements().forEachRemaining(Relations::mergeExact);
        } else if (node.isArray()) {
            node.elements().forEachRemaining(Relations::mergeExact);
        }
    }

    /** A figure's exact value where the report wrote one, else the figure. */
    static JsonNode exactOr(JsonNode row, String key) {
        JsonNode exact = row.path("exact").path(key);
        return exact.isMissingNode() ? row.path(key) : exact;
    }

    /** The CI/CD JSON without the time it was written, its samplers in an order of their own. */
    static JsonNode canonicalCiCd(JsonNode cicd) {
        ObjectNode c = cicd.deepCopy();
        c.remove("generatedAt");
        mergeExact(c);
        sortArray(c, "samplers", n -> n.path("name").asText());
        for (JsonNode s : c.path("samplers")) {
            sortStrings((ObjectNode) s, "children");
            sortStrings((ObjectNode) s, "alsoInside");
        }
        return c;
    }

    /** Every place two canonical documents differ, numbers equal within {@link #RELATIVE}. */
    static Problems sameReport(String what, JsonNode expected, JsonNode actual) {
        Problems p = new Problems();
        walk(what, expected, actual, p);
        return p;
    }

    private static void walk(String path, JsonNode a, JsonNode b, Problems p) {
        if (p.found.size() >= 20) {
            return;
        }
        if (a.isNumber() && b.isNumber()) {
            double x = a.asDouble();
            double y = b.asDouble();
            p.check(close(x, y), () -> path + ": " + a + " in the file, " + b + " in the shuffled file");
        } else if (a.isObject() && b.isObject()) {
            Set<String> keys = new TreeSet<>();
            a.fieldNames().forEachRemaining(keys::add);
            b.fieldNames().forEachRemaining(keys::add);
            for (String k : keys) {
                JsonNode x = a.get(k);
                JsonNode y = b.get(k);
                if (x == null || y == null) {
                    p.check(false, () -> path + "." + k + ": " + (x == null ? "absent" : "present")
                            + " in the file, " + (y == null ? "absent" : "present") + " in the shuffled file");
                } else {
                    walk(path + "." + k, x, y, p);
                }
            }
        } else if (a.isArray() && b.isArray()) {
            p.check(a.size() == b.size(), () -> path + ": " + a.size() + " entries in the file, " + b.size()
                    + " in the shuffled file");
            for (int i = 0; i < Math.min(a.size(), b.size()); i++) {
                walk(path + "[" + i + "]", a.get(i), b.get(i), p);
            }
        } else {
            p.check(a.equals(b), () -> path + ": " + abbreviated(a) + " in the file, " + abbreviated(b)
                    + " in the shuffled file");
        }
    }

    static boolean close(double x, double y) {
        if (x == y) {
            return true;
        }
        return Math.abs(x - y) <= RELATIVE * Math.max(Math.abs(x), Math.abs(y));
    }

    // ================================================================ W16-002: a file split in two

    /**
     * The whole file's report against the reports of its two halves. Counts add up: samples and errors on every row
     * and every second, hits, bytes, response codes, the distribution and the heatmap, the error groups. The extremes
     * combine (min of the mins, max of the maxes, the busier second's threads), the mean is the halves' means
     * weighted by their samples, and the run spans both halves. A percentile, a rate over the run and an Apdex score
     * are not additive and are not asked.
     */
    static Problems splitAddsUp(JsonNode whole, JsonNode a, JsonNode b) {
        Problems p = new Problems();
        JsonNode ow = whole.path("overall");
        JsonNode oa = a.path("overall");
        JsonNode ob = b.path("overall");
        for (String k : new String[]{"totalSamples", "totalErrors"}) {
            sum(p, "overall." + k, ow.path(k), oa.path(k), ob.path(k));
        }
        for (String k : new String[]{"topLevelSampleCount", "topLevelErrorCount", "requestSampleCount",
                "requestErrorCount"}) {
            sum(p, k, whole.path(k), a.path(k), b.path(k));
        }
        extremes(p, "overall", ow, oa, ob);
        p.check(ow.path("maxThreads").asLong() == Math.max(oa.path("maxThreads").asLong(),
                        ob.path("maxThreads").asLong()),
                () -> "overall.maxThreads: " + ow.path("maxThreads") + ", the halves " + oa.path("maxThreads")
                        + " and " + ob.path("maxThreads"));
        weightedMean(p, "overall.mean", exactOr(ow, "mean"), ow.path("totalSamples"),
                exactOr(oa, "mean"), oa.path("totalSamples"), exactOr(ob, "mean"), ob.path("totalSamples"));
        JsonNode ww = whole.path("runWindow");
        p.check(ww.path("start").asLong() == Math.min(a.path("runWindow").path("start").asLong(),
                        b.path("runWindow").path("start").asLong()),
                () -> "runWindow.start: " + ww.path("start") + ", the halves start " + a.path("runWindow").path("start")
                        + " and " + b.path("runWindow").path("start"));
        p.check(ww.path("end").asLong() == Math.max(a.path("runWindow").path("end").asLong(),
                        b.path("runWindow").path("end").asLong()),
                () -> "runWindow.end: " + ww.path("end") + ", the halves end " + a.path("runWindow").path("end")
                        + " and " + b.path("runWindow").path("end"));

        // Each sampler
        Map<String, JsonNode> sw = byKey(whole.path("samplers"), n -> n.path("name").asText());
        Map<String, JsonNode> sa = byKey(a.path("samplers"), n -> n.path("name").asText());
        Map<String, JsonNode> sb = byKey(b.path("samplers"), n -> n.path("name").asText());
        Set<String> halves = new TreeSet<>(sa.keySet());
        halves.addAll(sb.keySet());
        p.check(halves.equals(new TreeSet<>(sw.keySet())),
                () -> "samplers: " + new TreeSet<>(sw.keySet()) + " in the whole file, " + halves + " in its halves");
        JsonNode missing = MissingNode.getInstance();
        for (String name : sw.keySet()) {
            JsonNode w = sw.get(name);
            JsonNode x = sa.getOrDefault(name, missing);
            JsonNode y = sb.getOrDefault(name, missing);
            String at = "sampler \"" + name + "\"";
            sum(p, at + " count", w.path("count"), x.path("count"), y.path("count"));
            sum(p, at + " errorCount", w.path("errorCount"), x.path("errorCount"), y.path("errorCount"));
            extremes(p, at, w, x, y);
            weightedMean(p, at + " mean", exactOr(w, "mean"), w.path("count"), exactOr(x, "mean"), x.path("count"),
                    exactOr(y, "mean"), y.path("count"));
            sumArrays(p, at + " responseTimeDistribution",
                    whole.path("responseTimeDistribution").path("perSampler").path(name),
                    a.path("responseTimeDistribution").path("perSampler").path(name),
                    b.path("responseTimeDistribution").path("perSampler").path(name));
        }

        // Each second
        Set<Long> secondsW = new TreeSet<>(longs(whole.path("timestamps")));
        Set<Long> secondsHalves = new TreeSet<>(longs(a.path("timestamps")));
        secondsHalves.addAll(longs(b.path("timestamps")));
        p.check(secondsW.equals(secondsHalves), () -> "timestamps: " + secondsW.size()
                + " seconds in the whole file, " + secondsHalves.size() + " in the union of its halves");
        perSecondSum(p, "totalSeries.samples", whole, a, b, c -> c.path("totalSeries").path("samples"));
        perSecondSum(p, "hits (throughputs)", whole, a, b, c -> c.path("throughputs"));
        perSecondSum(p, "totalSeries.receivedBytes", whole, a, b, c -> c.path("totalSeries").path("receivedBytes"));
        perSecondSum(p, "totalSeries.sentBytes", whole, a, b, c -> c.path("totalSeries").path("sentBytes"));
        perSecondMax(p, "totalSeries.max", whole, a, b, c -> c.path("totalSeries").path("max"));
        perSecondMax(p, "activeThreads", whole, a, b, c -> c.path("activeThreads"));
        perSecondWeighted(p, "totalSeries.errorRate x samples / 100", whole, a, b,
                c -> c.path("totalSeries").path("errorRate"), c -> c.path("totalSeries").path("samples"), 100);
        perSecondWeighted(p, "totalSeries.responseTime x samples", whole, a, b,
                c -> c.path("totalSeries").path("responseTime"), c -> c.path("totalSeries").path("samples"), 1);
        Set<String> codes = new TreeSet<>();
        whole.path("responseCodes").fieldNames().forEachRemaining(codes::add);
        a.path("responseCodes").fieldNames().forEachRemaining(codes::add);
        b.path("responseCodes").fieldNames().forEachRemaining(codes::add);
        for (String code : codes) {
            perSecondSum(p, "responseCodes \"" + code + "\"", whole, a, b, c -> c.path("responseCodes").path(code));
        }
        for (String name : sw.keySet()) {
            perSecondSum(p, "perSamplerSeries \"" + name + "\" samples", whole, a, b,
                    c -> c.path("perSamplerSeries").path(name).path("samples"));
            perSecondMax(p, "perSamplerSeries \"" + name + "\" max", whole, a, b,
                    c -> c.path("perSamplerSeries").path(name).path("max"));
            heatmapSum(p, name, whole, a, b);
        }

        // The error groups
        Map<String, JsonNode> ew = byKey(whole.path("errorSummaries"), Relations::errorGroupKey);
        Map<String, JsonNode> ea = byKey(a.path("errorSummaries"), Relations::errorGroupKey);
        Map<String, JsonNode> eb = byKey(b.path("errorSummaries"), Relations::errorGroupKey);
        Set<String> groups = new TreeSet<>(ew.keySet());
        groups.addAll(ea.keySet());
        groups.addAll(eb.keySet());
        for (String g : groups) {
            JsonNode w = ew.getOrDefault(g, missing);
            JsonNode x = ea.getOrDefault(g, missing);
            JsonNode y = eb.getOrDefault(g, missing);
            sum(p, "error group " + g + " occurrenceCount", w.path("occurrenceCount"), x.path("occurrenceCount"),
                    y.path("occurrenceCount"));
            sum(p, "error group " + g + " topLevelOccurrenceCount", w.path("topLevelOccurrenceCount"),
                    x.path("topLevelOccurrenceCount"), y.path("topLevelOccurrenceCount"));
            p.check(w.path("firstTimestamp").asLong() == minOf(x.path("firstTimestamp"), y.path("firstTimestamp")),
                    () -> "error group " + g + " firstTimestamp: " + w.path("firstTimestamp") + ", the halves "
                            + x.path("firstTimestamp") + " and " + y.path("firstTimestamp"));
            p.check(w.path("lastTimestamp").asLong() == maxOf(x.path("lastTimestamp"), y.path("lastTimestamp")),
                    () -> "error group " + g + " lastTimestamp: " + w.path("lastTimestamp") + ", the halves "
                            + x.path("lastTimestamp") + " and " + y.path("lastTimestamp"));
        }
        // errorsByType has one entry a sampler and type: summed by type, each file's adds up
        Map<String, Long> tw = countsByType(whole.path("errorsByType"));
        Map<String, Long> ta = countsByType(a.path("errorsByType"));
        Map<String, Long> tb = countsByType(b.path("errorsByType"));
        Set<String> types = new TreeSet<>(tw.keySet());
        types.addAll(ta.keySet());
        types.addAll(tb.keySet());
        for (String t : types) {
            long w = tw.getOrDefault(t, 0L);
            long x = ta.getOrDefault(t, 0L);
            long y = tb.getOrDefault(t, 0L);
            p.check(w == x + y, () -> "errorsByType " + t + ": " + w + " in the whole file, " + x + " + " + y
                    + " in its halves");
        }
        return p;
    }

    private static Map<String, Long> countsByType(JsonNode errorsByType) {
        Map<String, Long> out = new TreeMap<>();
        for (JsonNode e : errorsByType) {
            out.merge(e.path("errorType").asText(), e.path("count").asLong(), Long::sum);
        }
        return out;
    }

    private static void sum(Problems p, String what, JsonNode w, JsonNode a, JsonNode b) {
        p.check(w.asLong() == a.asLong() + b.asLong(),
                () -> what + ": " + w.asLong() + " in the whole file, " + a.asLong() + " + " + b.asLong()
                        + " in its halves");
    }

    private static void extremes(Problems p, String what, JsonNode w, JsonNode a, JsonNode b) {
        p.check(w.path("min").asLong() == minOf(a.path("min"), b.path("min")),
                () -> what + " min: " + w.path("min") + ", the halves " + a.path("min") + " and " + b.path("min"));
        p.check(w.path("max").asLong() == maxOf(a.path("max"), b.path("max")),
                () -> what + " max: " + w.path("max") + ", the halves " + a.path("max") + " and " + b.path("max"));
    }

    private static void weightedMean(Problems p, String what, JsonNode mw, JsonNode nw, JsonNode ma, JsonNode na,
                                     JsonNode mb, JsonNode nb) {
        double expected = (ma.asDouble() * na.asLong() + mb.asDouble() * nb.asLong()) / nw.asLong();
        p.check(close(mw.asDouble(), expected), () -> what + ": " + mw + " in the whole file, "
                + expected + " from its halves (" + ma + " on " + na + ", " + mb + " on " + nb + ")");
    }

    private static void sumArrays(Problems p, String what, JsonNode w, JsonNode a, JsonNode b) {
        for (int i = 0; i < w.size(); i++) {
            int k = i;
            long expected = a.path(k).asLong() + b.path(k).asLong();
            p.check(w.get(k).asLong() == expected, () -> what + "[" + k + "]: " + w.get(k) + " in the whole file, "
                    + a.path(k).asLong() + " + " + b.path(k).asLong() + " in its halves");
        }
    }

    private static void perSecondSum(Problems p, String what, JsonNode whole, JsonNode a, JsonNode b,
                                     Function<JsonNode, JsonNode> series) {
        Map<Long, Double> w = perSecond(whole, series.apply(whole));
        Map<Long, Double> x = perSecond(a, series.apply(a));
        Map<Long, Double> y = perSecond(b, series.apply(b));
        Set<Long> seconds = new TreeSet<>(w.keySet());
        seconds.addAll(x.keySet());
        seconds.addAll(y.keySet());
        for (Long t : seconds) {
            double expected = x.getOrDefault(t, 0.0) + y.getOrDefault(t, 0.0);
            double got = w.getOrDefault(t, 0.0);
            p.check(Math.abs(got - expected) < 1e-6, () -> what + " at " + t + ": " + got + " in the whole file, "
                    + x.get(t) + " + " + y.get(t) + " in its halves");
        }
    }

    private static void perSecondMax(Problems p, String what, JsonNode whole, JsonNode a, JsonNode b,
                                     Function<JsonNode, JsonNode> series) {
        Map<Long, Double> w = perSecond(whole, series.apply(whole));
        Map<Long, Double> x = perSecond(a, series.apply(a));
        Map<Long, Double> y = perSecond(b, series.apply(b));
        Set<Long> seconds = new TreeSet<>(w.keySet());
        seconds.addAll(x.keySet());
        seconds.addAll(y.keySet());
        for (Long t : seconds) {
            Double xs = x.get(t);
            Double ys = y.get(t);
            Double expected = xs == null ? ys : ys == null ? xs : Double.valueOf(Math.max(xs, ys));
            Double got = w.get(t);
            p.check(expected != null && got != null && Math.abs(got - expected) < 1e-6,
                    () -> what + " at " + t + ": " + got + " in the whole file, the halves " + xs + " and " + ys);
        }
    }

    /**
     * A value written to two decimals times its weight, summed: what the halves' values stand for adds up to the
     * whole's within what the rounding can move, half a hundredth per value. One sample's error or one millisecond
     * of a mean moves it by far more.
     */
    private static void perSecondWeighted(Problems p, String what, JsonNode whole, JsonNode a, JsonNode b,
                                          Function<JsonNode, JsonNode> series, Function<JsonNode, JsonNode> weights,
                                          double divisor) {
        Map<Long, Double> vw = perSecond(whole, series.apply(whole));
        Map<Long, Double> va = perSecond(a, series.apply(a));
        Map<Long, Double> vb = perSecond(b, series.apply(b));
        Map<Long, Double> nw = perSecond(whole, weights.apply(whole));
        Map<Long, Double> na = perSecond(a, weights.apply(a));
        Map<Long, Double> nb = perSecond(b, weights.apply(b));
        for (Long t : vw.keySet()) {
            double got = vw.get(t) * nw.getOrDefault(t, 0.0) / divisor;
            double expected = va.getOrDefault(t, 0.0) * na.getOrDefault(t, 0.0) / divisor
                    + vb.getOrDefault(t, 0.0) * nb.getOrDefault(t, 0.0) / divisor;
            double slack = 0.005 * (nw.getOrDefault(t, 0.0) + na.getOrDefault(t, 0.0) + nb.getOrDefault(t, 0.0))
                    / divisor + 1e-9;
            p.check(Math.abs(got - expected) <= slack, () -> what + " at " + t + ": " + got + " in the whole file, "
                    + expected + " from its halves");
        }
    }

    private static void heatmapSum(Problems p, String name, JsonNode whole, JsonNode a, JsonNode b) {
        Map<Long, JsonNode> w = heatmapBySecond(whole, name);
        Map<Long, JsonNode> x = heatmapBySecond(a, name);
        Map<Long, JsonNode> y = heatmapBySecond(b, name);
        Set<Long> seconds = new TreeSet<>(w.keySet());
        seconds.addAll(x.keySet());
        seconds.addAll(y.keySet());
        JsonNode none = MissingNode.getInstance();
        for (Long t : seconds) {
            JsonNode cw = w.getOrDefault(t, none);
            JsonNode cx = x.getOrDefault(t, none);
            JsonNode cy = y.getOrDefault(t, none);
            for (int k = 0; k < GeneratedResultsFile.BIN_EDGES.length + 1; k++) {
                int bin = k;
                long expected = cx.path(bin).asLong() + cy.path(bin).asLong();
                p.check(cw.path(bin).asLong() == expected, () -> "heatmap \"" + name + "\" at " + t + " bin " + bin
                        + ": " + cw.path(bin).asLong() + " in the whole file, " + cx.path(bin).asLong() + " + "
                        + cy.path(bin).asLong() + " in its halves");
            }
        }
    }

    private static Map<Long, JsonNode> heatmapBySecond(JsonNode chart, String name) {
        Map<Long, JsonNode> out = new HashMap<>();
        JsonNode ts = chart.path("heatmapData").path("timestamps");
        JsonNode cells = chart.path("heatmapData").path("perSampler").path(name);
        for (int i = 0; i < cells.size(); i++) {
            out.put(ts.get(i).asLong(), cells.get(i));
        }
        return out;
    }

    // ================================================================ W16-003: percentiles in order

    private static final String[] SAMPLER_CHAIN = {"min", "median", "p75", "p90", "p95", "p99", "p999", "max"};
    private static final String[] CICD_CHAIN = {"min", "median", "p90", "p95", "p99", "max"};
    private static final String[] SECOND_CHAIN = {"p50", "p90", "p95", "p99", "max"};

    /**
     * min ≤ median ≤ p75 ≤ p90 ≤ p95 ≤ p99 ≤ p99.9 ≤ max, and the mean between min and max, wherever the report
     * writes them: each sampler and the whole run in the chart data and in the CI/CD JSON, and every second of every
     * sampler's series and of the whole run's.
     *
     * <p>One stated exception, JMeter's own: a row standing for several samples (SampleCount) adds its whole elapsed
     * time to the mean's sum and each sample's time, divided as a long, to the extremes ({@code StatCalculator.addValue}
     * with a sample count; measured on JMeter 5.6.3: one row of 27533 ms and 5 samples is a mean of 5506.6 and a max of
     * 5506). So in a file of such rows the mean may stand above the max by less than a millisecond, never by one.
     */
    static Problems percentilesInOrder(JsonNode chart, JsonNode cicd, boolean severalSamplesARow) {
        Problems p = new Problems();
        double meanOverMax = severalSamplesARow ? 1 : 0;
        for (JsonNode s : chart.path("samplers")) {
            chain(p, "chart sampler \"" + s.path("name").asText() + "\"", s, SAMPLER_CHAIN);
            meanBetween(p, "chart sampler \"" + s.path("name").asText() + "\"", s, s.path("mean"), meanOverMax);
            meanBetween(p, "chart sampler \"" + s.path("name").asText() + "\" exact", s, exactOr(s, "mean"),
                    meanOverMax);
        }
        JsonNode overall = chart.path("overall");
        chain(p, "chart overall", overall, SAMPLER_CHAIN);
        meanBetween(p, "chart overall", overall, overall.path("mean"), meanOverMax);
        meanBetween(p, "chart overall exact", overall, exactOr(overall, "mean"), meanOverMax);
        for (JsonNode s : cicd.path("samplers")) {
            chain(p, "CI/CD sampler \"" + s.path("name").asText() + "\"", s, CICD_CHAIN);
            meanBetween(p, "CI/CD sampler \"" + s.path("name").asText() + "\"", s, s.path("mean"), meanOverMax);
        }
        JsonNode total = cicd.path("total");
        chain(p, "CI/CD total", total, CICD_CHAIN);
        meanBetween(p, "CI/CD total", total, total.path("mean"), meanOverMax);

        JsonNode ts = chart.path("timestamps");
        Iterator<Map.Entry<String, JsonNode>> series = chart.path("perSamplerSeries").fields();
        while (series.hasNext()) {
            Map.Entry<String, JsonNode> e = series.next();
            secondsInOrder(p, "sampler \"" + e.getKey() + "\"", e.getValue(), ts, meanOverMax);
        }
        secondsInOrder(p, "the whole run", chart.path("totalSeries"), ts, meanOverMax);
        return p;
    }

    private static void chain(Problems p, String what, JsonNode row, String[] keys) {
        for (int i = 1; i < keys.length; i++) {
            String lo = keys[i - 1];
            String hi = keys[i];
            p.check(row.path(lo).asDouble() <= row.path(hi).asDouble(),
                    () -> what + ": " + lo + " " + row.path(lo) + " above " + hi + " " + row.path(hi));
        }
    }

    private static void meanBetween(Problems p, String what, JsonNode row, JsonNode mean, double overMax) {
        double m = mean.asDouble();
        double max = row.path("max").asDouble();
        p.check(row.path("min").asDouble() <= m && (overMax == 0 ? m <= max : m < max + overMax),
                () -> what + ": mean " + mean + " outside min " + row.path("min") + " to max " + row.path("max"));
    }

    private static void secondsInOrder(Problems p, String what, JsonNode s, JsonNode ts, double overMax) {
        for (int i = 0; i < ts.size(); i++) {
            int at = i;
            if (s.path("p50").path(at).isNull() || s.path("p50").path(at).isMissingNode()) {
                continue;
            }
            for (int k = 1; k < SECOND_CHAIN.length; k++) {
                String lo = SECOND_CHAIN[k - 1];
                String hi = SECOND_CHAIN[k];
                p.check(s.path(lo).path(at).asDouble() <= s.path(hi).path(at).asDouble(),
                        () -> what + " at " + ts.get(at) + ": " + lo + " " + s.path(lo).path(at) + " above " + hi + " "
                                + s.path(hi).path(at));
            }
            double mean = s.path("responseTime").path(at).asDouble();
            double max = s.path("max").path(at).asDouble();
            p.check(0 <= mean && (overMax == 0 ? mean <= max : mean < max + overMax),
                    () -> what + " at " + ts.get(at) + ": mean " + s.path("responseTime").path(at) + " outside 0 to max "
                            + s.path("max").path(at));
        }
    }

    // ================================================================ W16-004: a chart's bins sum to its samples

    /**
     * Every count a chart splits adds back up to the count it splits. A sampler's distribution bins sum to its Samples
     * cell; its heatmap cells in a second sum to its samples that ended in that second, and over the seconds to its
     * distribution; its per-second samples sum to its count, and the whole run's (and its hits) to the run's. The
     * response codes of a second sum to the results that ended in it (one a row, JMeter's Codes per Second, which
     * leaves a transaction's own result out) and, where a row is one sample, to the samples of the samplers that are
     * no transaction.
     */
    static Problems binsSumToSamples(JsonNode chart, GeneratedResultsFile file) {
        Problems p = new Problems();
        JsonNode ts = chart.path("timestamps");
        JsonNode heat = chart.path("heatmapData");
        p.check(heat.path("timestamps").equals(ts), () -> "heatmapData.timestamps are not the chart's timestamps");
        JsonNode distribution = chart.path("responseTimeDistribution").path("perSampler");
        for (JsonNode s : chart.path("samplers")) {
            String name = s.path("name").asText();
            long count = s.path("count").asLong();
            JsonNode bins = distribution.path(name);
            long binned = total(bins);
            p.check(binned == count, () -> "sampler \"" + name + "\": its distribution bins sum to " + binned
                    + ", its Samples cell is " + count);
            JsonNode cells = heat.path("perSampler").path(name);
            JsonNode samples = chart.path("perSamplerSeries").path(name).path("samples");
            long[] overSeconds = new long[bins.size()];
            long perSecondTotal = 0;
            for (int i = 0; i < ts.size(); i++) {
                int at = i;
                long inCells = total(cells.path(at));
                long ended = samples.path(at).asLong();
                perSecondTotal += ended;
                p.check(inCells == ended, () -> "sampler \"" + name + "\" at " + ts.get(at) + ": heatmap cells sum to "
                        + inCells + ", " + ended + " samples ended in that second");
                for (int b = 0; b < overSeconds.length; b++) {
                    overSeconds[b] += cells.path(at).path(b).asLong();
                }
            }
            for (int b = 0; b < overSeconds.length; b++) {
                int bin = b;
                long seconds = overSeconds[b];
                p.check(seconds == bins.get(bin).asLong(), () -> "sampler \"" + name + "\" bin " + bin
                        + ": the heatmap's seconds sum to " + seconds + ", the distribution says " + bins.get(bin));
            }
            long secondsTotal = perSecondTotal;
            p.check(secondsTotal == count, () -> "sampler \"" + name + "\": its seconds' samples sum to "
                    + secondsTotal + ", its Samples cell is " + count);
        }
        long runSamples = chart.path("overall").path("totalSamples").asLong();
        long runSeconds = total(chart.path("totalSeries").path("samples"));
        p.check(runSeconds == runSamples, () -> "the whole run's seconds sum to " + runSeconds + " samples, its total is "
                + runSamples);
        long hits = total(chart.path("throughputs"));
        p.check(hits == runSamples, () -> "the whole run's hits sum to " + hits + ", its total is " + runSamples);

        // Response codes, a second at a time
        Map<Long, Long> rowsEnded = new HashMap<>();
        for (GeneratedResultsFile.Row r : file.rows) {
            if (!r.transaction) {
                rowsEnded.merge(r.end() / 1000 * 1000, 1L, Long::sum);
            }
        }
        boolean oneSampleARow = file.shape != GeneratedResultsFile.Shape.BATCHED;
        List<String> requestSamplers = new ArrayList<>();
        for (JsonNode s : chart.path("samplers")) {
            if (!s.path("isTransactionController").asBoolean()) {
                requestSamplers.add(s.path("name").asText());
            }
        }
        JsonNode codes = chart.path("responseCodes");
        for (int i = 0; i < ts.size(); i++) {
            int at = i;
            long t = ts.get(at).asLong();
            long coded = 0;
            Iterator<JsonNode> each = codes.elements();
            while (each.hasNext()) {
                coded += each.next().path(at).asLong();
            }
            long codedTotal = coded;
            long rows = rowsEnded.getOrDefault(t, 0L);
            p.check(codedTotal == rows, () -> "at " + t + ": response codes sum to " + codedTotal + ", " + rows
                    + " results that are no transaction ended in that second");
            if (oneSampleARow) {
                long requests = 0;
                for (String name : requestSamplers) {
                    requests += chart.path("perSamplerSeries").path(name).path("samples").path(at).asLong();
                }
                long requestTotal = requests;
                p.check(codedTotal == requestTotal, () -> "at " + t + ": response codes sum to " + codedTotal
                        + ", the samplers that are no transaction ended " + requestTotal + " samples");
            }
        }
        return p;
    }

    // ================================================================ W16-005: a value on a bin edge

    /** The bin a sample of this many ms lands in: the one it starts, {@code [lo, hi)} (JMeter's dashboard). */
    static int binOf(long ms) {
        int k = 0;
        while (k < GeneratedResultsFile.BIN_EDGES.length && ms >= GeneratedResultsFile.BIN_EDGES[k]) {
            k++;
        }
        return k;
    }

    /**
     * Each sampler's distribution and heatmap against the bins worked out from the file's rows: a sample of exactly
     * 50 or 100 ms in the bin that starts there ("50-100", "100-200"), a row of several samples binned at its elapsed
     * time divided by its count (B6), a heatmap cell in the second the sample ended. {@code onEdge} counts the samples
     * that sat exactly on each edge, so a test can show the edges were there to be judged.
     */
    static Problems edgesLandWhereTheDocsSay(JsonNode chart, GeneratedResultsFile file, long[] onEdge) {
        Problems p = new Problems();
        int bins = GeneratedResultsFile.BIN_EDGES.length + 1;
        Map<String, long[]> expected = new TreeMap<>();
        Map<String, Map<Long, long[]>> expectedSeconds = new TreeMap<>();
        for (GeneratedResultsFile.Row r : file.rows) {
            long each = r.each();
            int bin = binOf(each);
            expected.computeIfAbsent(r.label, k -> new long[bins])[bin] += r.samples;
            expectedSeconds.computeIfAbsent(r.label, k -> new HashMap<>())
                    .computeIfAbsent(r.end() / 1000 * 1000, k -> new long[bins])[bin] += r.samples;
            for (int e = 0; e < GeneratedResultsFile.BIN_EDGES.length; e++) {
                if (each == GeneratedResultsFile.BIN_EDGES[e]) {
                    onEdge[e] += r.samples;
                }
            }
        }
        JsonNode labels = chart.path("responseTimeDistribution").path("binLabels");
        for (Map.Entry<String, long[]> e : expected.entrySet()) {
            String name = e.getKey();
            JsonNode got = chart.path("responseTimeDistribution").path("perSampler").path(name);
            for (int b = 0; b < bins; b++) {
                int bin = b;
                long want = e.getValue()[b];
                p.check(got.path(bin).asLong() == want, () -> "sampler \"" + name + "\" bin " + labels.path(bin).asText()
                        + ": " + got.path(bin) + " in the report, " + want + " from the file's rows");
            }
        }
        Map<Long, Integer> index = new HashMap<>();
        JsonNode ts = chart.path("heatmapData").path("timestamps");
        for (int i = 0; i < ts.size(); i++) {
            index.put(ts.get(i).asLong(), i);
        }
        for (Map.Entry<String, Map<Long, long[]>> e : expectedSeconds.entrySet()) {
            String name = e.getKey();
            JsonNode cells = chart.path("heatmapData").path("perSampler").path(name);
            for (Map.Entry<Long, long[]> second : e.getValue().entrySet()) {
                Integer at = index.get(second.getKey());
                p.check(at != null, () -> "sampler \"" + name + "\": no heatmap column for " + second.getKey()
                        + ", where its samples ended");
                if (at == null) {
                    continue;
                }
                for (int b = 0; b < bins; b++) {
                    int bin = b;
                    long want = second.getValue()[b];
                    p.check(cells.path(at).path(bin).asLong() == want, () -> "sampler \"" + name + "\" at "
                            + second.getKey() + " bin " + labels.path(bin).asText() + ": " + cells.path(at).path(bin)
                            + " in the heatmap, " + want + " from the file's rows");
                }
            }
        }
        return p;
    }

    // ================================================================ helpers

    static String errorGroupKey(JsonNode n) {
        return n.path("samplerName").asText() + "|" + n.path("errorType").asText() + "|"
                + n.path("responseCode").asText() + "|" + n.path("responseMessage").asText()
                + (n.path("transactionRow").asBoolean() ? "|transaction" : "");
    }

    private static void sortArray(ObjectNode parent, String key, Function<JsonNode, String> by) {
        JsonNode array = parent.get(key);
        if (array == null || !array.isArray()) {
            return;
        }
        List<JsonNode> items = new ArrayList<>();
        array.forEach(items::add);
        items.sort(Comparator.comparing(by));
        ArrayNode sorted = parent.putArray(key);
        items.forEach(sorted::add);
    }

    private static void sortStrings(ObjectNode parent, String key) {
        sortArray(parent, key, JsonNode::asText);
    }

    private static Map<String, JsonNode> byKey(JsonNode array, Function<JsonNode, String> key) {
        Map<String, JsonNode> out = new LinkedHashMap<>();
        for (JsonNode n : array) {
            out.put(key.apply(n), n);
        }
        return out;
    }

    private static Map<Long, Double> perSecond(JsonNode chart, JsonNode values) {
        Map<Long, Double> out = new HashMap<>();
        JsonNode ts = chart.path("timestamps");
        for (int i = 0; i < values.size(); i++) {
            JsonNode v = values.get(i);
            if (v != null && v.isNumber()) {
                out.put(ts.get(i).asLong(), v.asDouble());
            }
        }
        return out;
    }

    private static List<Long> longs(JsonNode array) {
        List<Long> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asLong()));
        return out;
    }

    private static long total(JsonNode array) {
        long t = 0;
        for (JsonNode n : array) {
            t += n.asLong();
        }
        return t;
    }

    private static long minOf(JsonNode a, JsonNode b) {
        if (a.isMissingNode() || a.isNull()) {
            return b.asLong();
        }
        if (b.isMissingNode() || b.isNull()) {
            return a.asLong();
        }
        return Math.min(a.asLong(), b.asLong());
    }

    private static long maxOf(JsonNode a, JsonNode b) {
        if (a.isMissingNode() || a.isNull()) {
            return b.asLong();
        }
        if (b.isMissingNode() || b.isNull()) {
            return a.asLong();
        }
        return Math.max(a.asLong(), b.asLong());
    }

    private static String abbreviated(JsonNode n) {
        String s = n.toString();
        return s.length() > 120 ? s.substring(0, 120) + "..." : s;
    }
}
