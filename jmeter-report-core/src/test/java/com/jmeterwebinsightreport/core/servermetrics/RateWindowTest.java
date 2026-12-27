package com.jmeterwebinsightreport.core.servermetrics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Spec 010: the catalogue's rate window, four scrape intervals (Grafana's {@code $__rate_interval}), written as a
 * Prometheus duration in the largest whole unit, and the one function that fills {@code ${rateWindow}}.
 */
class RateWindowTest {

    @Test
    void theDefaultIsFourTimesFifteenSecondsWrittenAsOneMinute() {
        assertEquals("1m", RateWindow.DEFAULT.text());
        assertEquals(60_000L, RateWindow.DEFAULT.millis());
        assertTrue(RateWindow.DEFAULT.isDefault());
        assertEquals(15_000L, RateWindow.DEFAULT_SCRAPE_INTERVAL_MILLIS);
        assertEquals(RateWindow.DEFAULT, RateWindow.forScrapeInterval(15_000));
        assertTrue(RateWindow.forScrapeInterval(15_000).isDefault());
    }

    @Test
    void theWindowIsFourScrapeIntervalsInTheLargestWholeUnit() {
        assertEquals("40s", RateWindow.forScrapeInterval(10_000).text());
        assertEquals("2m", RateWindow.forScrapeInterval(30_000).text());
        assertEquals("4m", RateWindow.forScrapeInterval(60_000).text());
        assertEquals("90s", RateWindow.forScrapeInterval(22_500).text());
        assertEquals("4h", RateWindow.forScrapeInterval(3_600_000).text());
        assertEquals("1d", RateWindow.forScrapeInterval(6 * 3_600_000L).text());
        assertEquals("1332ms", RateWindow.forScrapeInterval(333).text());
        assertFalse(RateWindow.forScrapeInterval(60_000).isDefault());
    }

    /** Code review 2026-12-12 (1.2): Grafana's whole $__rate_interval, max(4 x scrape, step + scrape). */
    @Test
    void aStepCoarserThanThreeScrapesWidensTheWindowToOneStepAndOneScrape() {
        assertEquals(RateWindow.DEFAULT, RateWindow.forScrapeAndStep(15_000, 15_000));
        assertEquals("1m", RateWindow.forScrapeAndStep(15_000, 45_000).text(), "45 s + 15 s is the 4 x 15 s window");
        assertEquals("75s", RateWindow.forScrapeAndStep(15_000, 60_000).text());
        assertEquals("315s", RateWindow.forScrapeAndStep(15_000, 300_000).text());
        assertEquals("16s", RateWindow.forScrapeAndStep(4_000, 5_000).text());
        assertEquals("4m", RateWindow.forScrapeAndStep(60_000, 60_000).text());
    }

    @Test
    void theStepRuleRefusesWhatTheScrapeRuleRefuses() {
        assertThrows(IllegalArgumentException.class, () -> RateWindow.forScrapeAndStep(0, 15_000));
        assertThrows(IllegalArgumentException.class, () -> RateWindow.forScrapeAndStep(15_000, 0));
    }

    @Test
    void aWindowIsWrittenInTheLargestWholeUnit() {
        assertEquals("1m", RateWindow.format(60_000));
        assertEquals("40s", RateWindow.format(40_000));
        assertEquals("2m", RateWindow.format(120_000));
        assertEquals("4h", RateWindow.format(4 * 3_600_000L));
        assertEquals("90s", RateWindow.format(90_000));
        assertEquals("1d", RateWindow.format(86_400_000L));
        assertEquals("7d", RateWindow.format(7 * 86_400_000L));
        assertEquals("1500ms", RateWindow.format(1_500));
        assertEquals("61m", RateWindow.format(61 * 60_000L));
    }

    @Test
    void aGivenWindowKeepsItsMillisAndIsWrittenTheSameWay() {
        assertEquals("90s", RateWindow.of(90_000).text());
        assertEquals("1m", RateWindow.of(60_000).text());
        assertTrue(RateWindow.of(60_000).isDefault());
        assertThrows(IllegalArgumentException.class, () -> RateWindow.of(0));
        assertThrows(IllegalArgumentException.class, () -> RateWindow.of(-1));
        assertThrows(IllegalArgumentException.class, () -> RateWindow.forScrapeInterval(0));
    }

    /** What Prometheus writes for a target's scrapeInterval (model.Duration), compound forms included. */
    @Test
    void aPrometheusDurationIsReadInEveryUnitPrometheusWrites() {
        assertEquals(Long.valueOf(15_000), RateWindow.parseMillis("15s"));
        assertEquals(Long.valueOf(60_000), RateWindow.parseMillis("1m"));
        assertEquals(Long.valueOf(90_000), RateWindow.parseMillis("1m30s"));
        assertEquals(Long.valueOf(500), RateWindow.parseMillis("500ms"));
        assertEquals(Long.valueOf(3_600_000), RateWindow.parseMillis("1h"));
        assertEquals(Long.valueOf(86_400_000), RateWindow.parseMillis("1d"));
        assertEquals(Long.valueOf(7 * 86_400_000L), RateWindow.parseMillis("1w"));
        assertEquals(Long.valueOf(365 * 86_400_000L), RateWindow.parseMillis("1y"));
        assertEquals(Long.valueOf(3_600_000 + 1_000 + 5), RateWindow.parseMillis("1h1s5ms"));
    }

    @Test
    void anythingElseIsNotAPrometheusDuration() {
        for (String text : new String[] {null, "", " ", "1.5m", "m", "15", "-1m", "1m1m", "30s1m", "1M", " 1m",
                "1m ", "0s", "0m0s", "1 m", "${rateWindow}"}) {
            assertNull(RateWindow.parseMillis(text), "'" + text + "' read as a Prometheus duration");
        }
    }

    @Test
    void aWrittenWindowIsKeptAsWrittenSoBothSidesFillTheSameText() {
        RateWindow w = RateWindow.parse("60s");
        assertEquals("60s", w.text());
        assertEquals(60_000L, w.millis());
        assertNull(RateWindow.parse("1.5m"));
        assertNull(RateWindow.parse(null));
    }

    /** The window the reader's two settings ask for: the window as given, else four times the scrape interval, else 1m. */
    @Test
    void theTwoSettingsGiveOneWindow() {
        assertEquals("4m", RateWindow.given("4m", null).text());
        assertEquals("60s", RateWindow.given(" 60s ", "").text(), "as it was written: the names are compared as text");
        assertEquals("4m", RateWindow.given(null, "60s").text());
        assertEquals("2m", RateWindow.given("", "30s").text());
        assertEquals("2m", RateWindow.given("2m", "60s").text(), "the window wins");
        assertEquals(RateWindow.DEFAULT, RateWindow.given(null, null));
        assertEquals(RateWindow.DEFAULT, RateWindow.given("a while", "often"), "neither can be read");
        assertEquals("4m", RateWindow.given("a while", "60s").text());
    }

    /** A count over the window, brought to one minute: whole seconds, or milliseconds when the window has a part of one. */
    @Test
    void aCountOverTheWindowIsBroughtToOneMinute() {
        String count = "sum(increase(a{b=\"c\"}[${rateWindow}]) and on (d) e) or sum(increase(f[${rateWindow}]))";
        assertEquals("sum(increase(a{b=\"c\"}[4m]) * 60 / 240 and on (d) e) or sum(increase(f[4m]) * 60 / 240)",
                RateWindow.forScrapeInterval(60_000).fillPerMinute(count));
        assertEquals("increase(a[90s]) * 60 / 90", RateWindow.of(90_000).fillPerMinute("increase(a[${rateWindow}])"));
        assertEquals("increase(a[1m30s]) * 60 / 90", RateWindow.parse("1m30s").fillPerMinute("increase(a[${rateWindow}])"));
        assertEquals("increase(a[60500ms]) * 60000 / 60500",
                RateWindow.of(60_500).fillPerMinute("increase(a[${rateWindow}])"));
    }

    /**
     * Prometheus stretches a count to the edges of its window, by up to a scrape interval at each: over the 20 s of a
     * 5 s scrape one event reads 1.33, and three times that as a minute. A count is taken over a whole minute at least.
     */
    @Test
    void aCountIsNeverTakenOverLessThanAMinuteAndARateKeepsItsWindow() {
        for (RateWindow w : new RateWindow[] {RateWindow.forScrapeInterval(5_000), RateWindow.forScrapeInterval(10_000),
                RateWindow.forScrapeInterval(333), RateWindow.parse("59s")}) {
            assertEquals("sum(increase(a{b=\"c\"}[1m]) and on (d) e) or sum(increase(f[1m]))", w.fillPerMinute(
                    "sum(increase(a{b=\"c\"}[${rateWindow}]) and on (d) e) or sum(increase(f[${rateWindow}]))"), w.text());
            assertEquals("rate(a[" + w.text() + "])", w.fill("rate(a[${rateWindow}])"));
        }
    }

    @Test
    void aOneMinuteWindowIsPerMinuteAlreadyHoweverItIsWritten() {
        assertEquals("increase(a[1m])", RateWindow.DEFAULT.fillPerMinute("increase(a[${rateWindow}])"));
        assertEquals("increase(a[60s])", RateWindow.parse("60s").fillPerMinute("increase(a[${rateWindow}])"));
    }

    @Test
    void fillReplacesEveryPlaceholderAndLeavesEverythingElse() {
        RateWindow w = RateWindow.forScrapeInterval(60_000);
        assertEquals("rate(a[4m]) / rate(b[4m])", w.fill("rate(a[${rateWindow}]) / rate(b[${rateWindow}])"));
        assertEquals("up{env=\"${env.name}\"}", w.fill("up{env=\"${env.name}\"}"));
        assertEquals("rate(a[1m])", RateWindow.fill(null, "rate(a[${rateWindow}])"));
        assertNull(w.fill(null));
        assertEquals("sum(x)", RateWindow.DEFAULT.fill("sum(x)"));
    }
}
