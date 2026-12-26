package com.jmeterwebinsightreport.core.servermetrics.collect;

import com.jmeterwebinsightreport.core.assertion.AssertionStatus;
import com.jmeterwebinsightreport.core.assertion.Predicate;
import com.jmeterwebinsightreport.core.servermetrics.KpiResult;
import com.jmeterwebinsightreport.core.servermetrics.Reducer;
import com.jmeterwebinsightreport.core.servermetrics.ServerGate;
import com.jmeterwebinsightreport.core.servermetrics.ServerKpi;
import com.jmeterwebinsightreport.core.servermetrics.ServerKpiEvaluator;
import com.jmeterwebinsightreport.core.servermetrics.ServerMetricsConfig;
import com.jmeterwebinsightreport.core.servermetrics.ServerSource;
import com.jmeterwebinsightreport.core.servermetrics.catalogue.CatalogueMetric;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.stream.DoubleStream;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * F-700: a catalogue count "per minute" read from another tool's export is what happened in a minute, whatever the
 * distance between the export's rows. The true number comes from the export itself: the largest growth of the counter
 * between two rows at most 60 seconds apart. The growth between two neighbouring rows multiplied up to a minute, which
 * it was, reads one event as 6 from Telegraf's default of a row every 10 seconds.
 */
class PerMinuteFromAnExportTest {

    private static final long START = 1_700_000_000_000L;
    private static final int RUN = 300;

    /** When the events happen, in seconds after the run's start, and the most of them in any minute. */
    private static final Object[][] EVENTS = {
        {"one", 1, new double[] {130.5}},
        {"two, 40 s apart", 2, new double[] {100.5, 140.5}},
        {"five within 8 s", 5, new double[] {150.5, 152.5, 154.5, 156.5, 158.5}},
        {"twelve within 19 s, across a full minute", 12, IntStream.range(0, 12).mapToDouble(i -> 170.5 + 1.7 * i).toArray()},
        {"a steady 12 a minute", 12, IntStream.range(-12, 60).mapToDouble(i -> 2.5 + 5 * i).toArray()},
        {"a steady 4 a minute", 4, IntStream.range(-4, 20).mapToDouble(i -> 7.5 + 15 * i).toArray()},
    };

    @TempDir
    Path dir;

    @Test
    void aCountPerMinuteIsTheMostInAnyMinuteWhateverTheRowsSpacing() throws Exception {
        StringBuilder wrong = new StringBuilder();
        for (Object[] e : EVENTS) {
            int most = (Integer) e[1];
            for (int spacing : new int[] {10, 15, 30}) {
                assertEquals(most, mostInAMinute((double[]) e[2], spacing), e[0] + ": the export's own answer");
                for (String tool : new String[] {"telegraf", "datadog", "cloudwatch"}) {
                    // At the limit, and one on each side of it.
                    String read = judge(tool, (double[]) e[2], spacing, Predicate.of(Predicate.Op.GT, most))
                            + " " + judge(tool, (double[]) e[2], spacing, Predicate.of(Predicate.Op.GTE, most))
                            + " " + judge(tool, (double[]) e[2], spacing, Predicate.of(Predicate.Op.GTE, most + 1));
                    String right = "PASS " + (double) most + " FAIL " + (double) most + " PASS " + (double) most;
                    if (!right.equals(read)) {
                        wrong.append(tool).append(", a row every ").append(spacing).append(" s, ").append(e[0])
                                .append(": ").append(read).append(", not ").append(right).append('\n');
                    }
                }
            }
        }
        assertEquals("", wrong.toString());
    }

    @Test
    void rowsAMinuteOrMoreApartAreReadAsTheyWere() throws Exception {
        double[] burst = (double[]) EVENTS[3][2];
        for (String tool : new String[] {"telegraf", "datadog", "cloudwatch"}) {
            assertEquals("PASS 1.0", judge(tool, new double[] {130.5}, 60, Predicate.of(Predicate.Op.GT, 1)), tool);
            // The burst's minute is not in the file: 6 fell before the row at 180 s and 6 after it.
            assertEquals("PASS 6.0", judge(tool, burst, 60, Predicate.of(Predicate.Op.GT, 6)), tool);
            // 12 in the 100 s between two rows: 7.2 a minute.
            assertEquals("PASS 7.2", judge(tool, burst, 100, Predicate.of(Predicate.Op.GT, 7.2)), tool);
        }
    }

    /** The row that reaches over the run's start counts, as it did; the minute before it is not the run's. */
    @Test
    void whatHappenedBeforeTheRunIsNotCountedInItsFirstMinute() throws Exception {
        Predicate any = Predicate.of(Predicate.Op.GT, 0);
        for (String tool : new String[] {"telegraf", "datadog", "cloudwatch"}) {
            assertEquals("PASS 0.0", judge(tool, new double[] {-35.5}, 10, any), tool);
            assertEquals("PASS 0.0", judge(tool, new double[] {-10.5}, 10, any), tool);
            assertEquals("FAIL 1.0", judge(tool, new double[] {-3.5}, 10, any), tool);
            assertEquals("FAIL 1.0", judge(tool, new double[] {0.5}, 10, any), tool);
            assertEquals("FAIL 1.0", judge(tool, new double[] {299.5}, 10, any), tool);
        }
    }

    /**
     * The run's first minute reads what it held whole, at every row of it: a count that climbs from 0 is no reading of
     * a server that does the same all the time, and pulled avg, min, slope and the low percentiles down with it. The
     * right number is Prometheus' {@code increase(x[1m])}, whose first point has the minute before the run: 12 at every
     * step, by its documented arithmetic (10 in the 50 s between the first and last sample of a minute, stretched to 60).
     */
    @Test
    void aSteadyCountReadsTheSameByEveryReducerInARunOfAnyLength() throws Exception {
        double[] twelveAMinute = IntStream.range(-36, 252).mapToDouble(i -> 2.5 + 5 * i).toArray();
        StringBuilder wrong = new StringBuilder();
        for (int run : new int[] {60, 120, 300, 1200}) {
            for (int spacing : new int[] {10, 60}) {
                for (String tool : new String[] {"telegraf", "datadog", "cloudwatch"}) {
                    for (String reducer : new String[] {"max", "avg", "min", "last", "p5", "p50", "p95", "slope"}) {
                        double right = reducer.equals("slope") ? 0 : 12;
                        // An export that reaches back before the run, and one of the run alone.
                        for (int from : new int[] {-180, 0}) {
                            if (reducer.equals("slope") && run == 60 && spacing == 60) {
                                continue;   // one or two points make no slope to judge
                            }
                            Export export = new Export(tool, twelveAMinute, spacing, from, run + 60);
                            String at = judge(export, run, Reducer.parse(reducer), Predicate.of(Predicate.Op.GTE, right));
                            String above = judge(export, run, Reducer.parse(reducer), Predicate.of(Predicate.Op.GT, right));
                            if (!at.equals("FAIL " + right) || !above.equals("PASS " + right)) {
                                wrong.append("run ").append(run).append(" s, ").append(tool).append(", a row every ")
                                        .append(spacing).append(" s from ").append(from).append(" s, ").append(reducer)
                                        .append(": ").append(at).append(", ").append(above).append('\n');
                            }
                        }
                    }
                }
            }
        }
        assertEquals("", wrong.toString());
    }

    /** Each event of the first minute counts once, wherever its rows lie against the run's start and its end. */
    @Test
    void anEventInTheFirstMinuteCountsOnce() throws Exception {
        StringBuilder wrong = new StringBuilder();
        for (int run : new int[] {45, 60, 300}) {
            for (int spacing : new int[] {10, 15, 25}) {
                for (int from : new int[] {-180, -177, 0, 3}) {
                    for (String tool : new String[] {"telegraf", "datadog", "cloudwatch"}) {
                        for (double event : new double[] {5.5, 20.5, 29.5}) {
                            String read = judge(new Export(tool, new double[] {event}, spacing, from, run + 60), run,
                                    Reducer.parse("max"), Predicate.of(Predicate.Op.GT, 0));
                            // In a row of the run, and for a raw total not in what its first row begins with.
                            int lastRow = from + (run - from) / spacing * spacing;
                            boolean seen = event <= lastRow && (event > from || !tool.equals("telegraf"));
                            if (!read.equals(seen ? "FAIL 1.0" : "PASS 0.0")) {
                                wrong.append("run ").append(run).append(" s, ").append(tool).append(", a row every ")
                                        .append(spacing).append(" s from ").append(from).append(" s, event at ")
                                        .append(event).append(": ").append(read).append('\n');
                            }
                        }
                    }
                }
            }
        }
        assertEquals("", wrong.toString());
        // What happens after the run is not in it, also when the run is over before its first minute is.
        assertEquals("PASS 0.0", judge(new Export("telegraf", new double[] {48.5}, 10, 0, 120), 45,
                Reducer.parse("max"), Predicate.of(Predicate.Op.GT, 0)));
    }

    /** One tool's file: its rows' spacing, and the seconds after the run's start of the first and the last of them. */
    private static final class Export {
        private final String tool;
        private final double[] events;
        private final int spacing;
        private final int from;
        private final int to;

        Export(String tool, double[] events, int spacing, int from, int to) {
            this.tool = tool;
            this.events = events;
            this.spacing = spacing;
            this.from = from;
            this.to = to;
        }
    }

    private static int countAt(double[] events, double second) {
        return (int) DoubleStream.of(events).filter(e -> e <= second).count();
    }

    private static int mostInAMinute(double[] events, int spacing) {
        int most = 0;
        for (int t = 0; t <= RUN; t += spacing) {
            for (int back = spacing; back <= 60; back += spacing) {
                most = Math.max(most, countAt(events, t) - countAt(events, t - back));
            }
        }
        return most;
    }

    /** The catalogue's own reducer over a run of {@link #RUN} seconds, the export holding the minute before it. */
    private String judge(String tool, double[] events, int spacing, Predicate fail) throws Exception {
        return judge(new Export(tool, events, spacing, -Math.max(60, spacing), RUN), RUN,
                CsvSourceTest.shop().type("shop").metric("requests").reducer(), fail);
    }

    /** The verdict and the number of the catalogue's per-minute "requests", read from this tool's export. */
    private String judge(Export export, int run, Reducer reducer, Predicate fail) throws Exception {
        StringBuilder rows = new StringBuilder("time,component,metric,instance,value\n");
        for (int t = export.from; t <= export.to; t += export.spacing) {
            int grown = countAt(export.events, t) - countAt(export.events, t - export.spacing);
            rows.append(START + t * 1000L).append(",web,");
            switch (export.tool) {
                case "telegraf":     // a raw total
                    rows.append("shop_requests_total,,").append(3 + countAt(export.events, t));
                    break;
                case "datadog":      // a rate per second
                    rows.append("shop.requests,,").append((double) grown / export.spacing);
                    break;
                default:             // a sum per period
                    rows.append("Requests,,").append(grown);
            }
            rows.append('\n');
        }
        Path file = Files.writeString(dir.resolve("export.csv"), rows);
        CatalogueMetric m = CsvSourceTest.shop().type("shop").metric("requests");
        ServerMetricsConfig config = ServerMetricsConfig.builder()
                .source(ServerSource.csv(ServerSource.COLLECTION_ID, file.toString(), export.spacing * 1000L, 0, export.tool))
                .gate(ServerGate.component("web", null, "shop", null))
                .kpi(ServerKpi.builder(ServerSource.COLLECTION_ID, m.identity(null)).id("requests").metric(m.name())
                        .unit(m.unit()).reducer(reducer).gate("web").fail(fail).build())
                .build();
        Map<ServerSource.Type, SeriesSource> readers = new EnumMap<>(ServerSource.Type.class);
        readers.put(ServerSource.Type.CSV, new CsvSource());
        ServerMetricsPayload payload = new Collector(readers, Collections.emptyMap(), CsvSourceTest.shop())
                .collect(config, null, new Collector.Run("abcdef0123456789", "Checkout",
                        new ServerMetricsPayload.Window(START, START + run * 1000L, null)), "now");
        KpiResult r = new ServerKpiEvaluator().evaluate(config, payload, null).get(0);
        return (r.status() == AssertionStatus.NOT_JUDGED ? String.valueOf(r.notJudgedDetail()) : r.status()) + " " + r.actual();
    }
}
