package com.jmeterwebinsightreport.report.annotation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jmeterwebinsightreport.core.assertion.AssertionValidator;
import com.jmeterwebinsightreport.core.servermetrics.Reducer;
import com.jmeterwebinsightreport.core.servermetrics.ServerKpi;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The edges of reading an asserts file that no other test held: each case here was a change of the code that every
 * test let pass (mutation testing, {@code test-plans/scripts/mutation-test.mjs java --scope judges}).
 */
class AssertsFileEdgesTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static ReportAnnotations parse(String document) throws Exception {
        return JSON.readValue(document, ReportAnnotations.class);
    }

    /** One server assert on a custom component, {@code rest} its other fields. */
    private static ServerMetricsMapper.Result assertWith(String component, String rest) throws Exception {
        return new ServerMetricsMapper().map(parse("{\"serverMetrics\":{\"components\":{\"k\":" + component + "},"
                + "\"asserts\":[{\"id\":\"lag\",\"component\":\"k\",\"query\":\"lag\"," + rest + "}]}}").getServerMetrics());
    }

    private static final String CUSTOM = "{\"type\":\"custom\"}";

    private static String messages(ServerMetricsMapper.Result r) {
        List<String> out = new ArrayList<>();
        for (AssertionValidator.Finding f : r.findings()) {
            out.add(f.message());
        }
        return String.join("\n", out);
    }

    // ---- a server assert ---------------------------------------------------------------------------

    @Test
    void aBreachBudgetIsAnyShareFromNoneToAll() throws Exception {
        for (String share : new String[] {"0", "0.02", "1"}) {
            ServerMetricsMapper.Result r = assertWith(CUSTOM, "\"reduce\":{\"kind\":\"max\",\"over\":{\"breachBudget\":"
                    + share + "}},\"fail\":{\"gt\":1}");
            assertEquals("", messages(r), share);
            ServerKpi kpi = r.config().kpis().get(0);
            assertEquals(Reducer.of(Reducer.Kind.MAX).over(Reducer.Over.breachBudget(Double.parseDouble(share))).describe(),
                    kpi.reducer().describe());
        }
        for (String share : new String[] {"-0.01", "1.01", "\"2%\""}) {
            assertTrue(messages(assertWith(CUSTOM, "\"reduce\":{\"kind\":\"max\",\"over\":{\"breachBudget\":" + share
                    + "}},\"fail\":{\"gt\":1}")).contains("breachBudget must be a fraction 0..1"), share);
        }
    }

    @Test
    void onlyAnOperatorThatMeantACorridorIsToldHowOneIsWritten() throws Exception {
        for (String op : new String[] {"outside", "min", "max"}) {
            assertTrue(messages(assertWith(CUSTOM, "\"reduce\":{\"kind\":\"max\"},\"fail\":{\"" + op + "\":1}"))
                    .contains("A corridor is two bands"), op);
        }
        String other = messages(assertWith(CUSTOM, "\"reduce\":{\"kind\":\"max\"},\"fail\":{\"above\":1}"));
        assertTrue(other.contains("operator 'above' is not one of gt, gte, lt, lte"), other);
        assertFalse(other.contains("corridor"), other);
    }

    @Test
    void aLoadConditionPointsUpAndItsTargetIsAnObject() throws Exception {
        for (String op : new String[] {"lt", "lte"}) {
            String said = messages(assertWith(CUSTOM, "\"reduce\":{\"kind\":\"max\"},\"fail\":{\"gt\":1},\"requiresLoad\":"
                    + "{\"target\":{\"sampler\":\"A\"},\"" + op + "\":5}"));
            assertTrue(said.contains("requiresLoad." + op + " is not a load condition - write gte or gt"), said);
        }
        for (String target : new String[] {"\"GET /\"", "[\"GET /\"]", "5"}) {
            String said = messages(assertWith(CUSTOM, "\"reduce\":{\"kind\":\"max\"},\"fail\":{\"gt\":1},\"requiresLoad\":"
                    + "{\"target\":" + target + ",\"gte\":5}"));
            assertTrue(said.contains("requiresLoad.target must be an object"), said);
        }
    }

    @Test
    void aComponentWithNoTypeIsSaidToHaveNone() throws Exception {
        String said = messages(assertWith("{\"description\":\"Event bus\"}", "\"reduce\":{\"kind\":\"max\"},\"fail\":{\"gt\":1}"));
        assertFalse(said.contains("null"), said);
        assertTrue(said.contains("(none)"), said);
    }

    @Test
    void aValueOfAnotherKindIsNamedByItsKind() {
        assertEquals("null", ServerMetricsMapper.describe(null));
        assertEquals("the text \"5\"", ServerMetricsMapper.describe("5"));
        assertEquals("the number 5", ServerMetricsMapper.describe(5.0));
        assertEquals("StringBuilder", ServerMetricsMapper.describe(new StringBuilder("x")));
    }

    // ---- the retired loadValidity block ---------------------------------------------------------------

    @Test
    void aLoadValidityBlockThatDeclaresNothingAddsNoRule() throws Exception {
        assertNull(LoadValidityMigration.apply(null));
        for (String block : new String[] {"{}", "{\"target\":0,\"fail\":{\"tolerance\":0.1}}",
                "{\"target\":-5,\"fail\":{\"tolerance\":0.1}}", "{\"target\":100}"}) {
            ReportAnnotations a = parse("{\"testNotes\":\"n\"}");
            a.setLoadValidity(JSON.readValue(block, ReportAnnotations.LoadValidityConfig.class));
            assertNull(LoadValidityMigration.apply(a), block);
            assertNull(a.getLoadValidity(), "a block that makes no rule is gone all the same: " + block);
        }
    }

    @Test
    void aLoadValidityBlockBecomesOneRuleBesideTheOnesThereAreAndOnlyOnce() throws Exception {
        ReportAnnotations a = parse("{\"testNotes\":\"n\"}");
        a.setAssertions(null);
        String block = "{\"target\":100,\"fail\":{\"tolerance\":0.1}}";
        a.setLoadValidity(JSON.readValue(block, ReportAnnotations.LoadValidityConfig.class));
        assertEquals("load:throughput", LoadValidityMigration.apply(a));
        assertNotNull(a.getAssertions());
        assertEquals(1, a.getAssertions().size());
        assertEquals(90.0, ((Number) a.getAssertions().get(0).getFail().get("lt")).doubleValue(), 1e-9);

        a.setLoadValidity(JSON.readValue(block, ReportAnnotations.LoadValidityConfig.class));
        assertNull(LoadValidityMigration.apply(a), "the rule is there already");
        assertEquals(1, a.getAssertions().size());
    }
}
