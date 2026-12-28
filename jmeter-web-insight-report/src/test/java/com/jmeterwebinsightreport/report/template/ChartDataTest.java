package com.jmeterwebinsightreport.report.template;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.StringWriter;
import java.util.AbstractList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F-421: whether the chart data goes into the page is found out without writing all of it. An 8-hour run of 100 requests makes
 * 250 million characters, and holding them needed more than JMeter's default 1 GB (run-cost-tests.sh L07 builds such a run).
 */
class ChartDataTest {

    /** Says how many of its numbers were asked for. */
    private static final class Numbers extends AbstractList<Integer> {
        private int asked;

        @Override
        public Integer get(int index) {
            asked = Math.max(asked, index + 1);
            return 1_000_000;
        }

        @Override
        public int size() {
            return 1_000_000;
        }
    }

    private static ChartData of(Object series) {
        return new ChartData(new ObjectMapper(), Map.of("series", series));
    }

    @Test
    void theTextIsGivenUpAsSoonAsItIsLongerThanThePageTakes() throws IOException {
        Numbers numbers = new Numbers();
        assertNull(of(numbers).jsonUpTo(100_000), "eight characters a number, a million of them");
        assertTrue(numbers.asked < 20_000, "written no further than the limit and one buffer: " + numbers.asked);
    }

    @Test
    void theLimitItselfStillFits() throws IOException {
        ChartData data = of(List.of(1, 2, 3));
        String text = "{\"series\":[1,2,3]}";
        assertEquals(text, data.json());
        assertEquals(text, data.jsonUpTo(text.length()));
        assertNull(data.jsonUpTo(text.length() - 1));
    }

    @Test
    void theFileBesideThePageHoldsTheSameText() throws IOException {
        ChartData data = of(List.of("caf\u00e9", 2.5));
        assertNull(data.jsonUpTo(1));
        StringWriter file = new StringWriter();
        data.sidecar("window.__WIR_DATA__=").writeTo(file);
        assertEquals("window.__WIR_DATA__=" + data.json() + ";", file.toString());
        assertEquals(file.toString().length(), data.sidecarLength(), "characters, not bytes");
    }
}
