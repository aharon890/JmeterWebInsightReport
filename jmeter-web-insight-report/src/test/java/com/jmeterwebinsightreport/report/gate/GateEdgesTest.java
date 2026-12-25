package com.jmeterwebinsightreport.report.gate;

import com.jmeterwebinsightreport.core.assertion.AssertionValidator;
import com.jmeterwebinsightreport.core.model.ReportData;
import com.jmeterwebinsightreport.core.servermetrics.Reducer;
import com.jmeterwebinsightreport.core.servermetrics.ServerKpi;
import com.jmeterwebinsightreport.report.servermetrics.ServerMetricsPayloadLoader;
import org.junit.jupiter.api.Test;

import static com.jmeterwebinsightreport.report.gate.ServerFixtures.annotations;
import static com.jmeterwebinsightreport.report.gate.ServerFixtures.block;
import static com.jmeterwebinsightreport.report.gate.ServerFixtures.evaluate;
import static com.jmeterwebinsightreport.report.gate.ServerFixtures.kpi;
import static com.jmeterwebinsightreport.report.gate.ServerFixtures.ok;
import static com.jmeterwebinsightreport.report.gate.ServerFixtures.payloadJson;
import static com.jmeterwebinsightreport.report.gate.ServerFixtures.run;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The edges of the two gates' evaluation that no other test held: each case here was a change of the code that every
 * test let pass (mutation testing, {@code test-plans/scripts/mutation-test.mjs java --scope judges}).
 */
class GateEdgesTest {

    private static AssertionValidator.Finding finding(ServerGateEvaluation e, String id) {
        for (AssertionValidator.Finding f : e.findings()) {
            if (id.equals(f.ruleId())) return f;
        }
        return null;
    }

    /** The evaluation of a file whose payload was refused with this sentence. */
    private static ServerGateEvaluation refused(String annotationsJson, String detail) throws Exception {
        return ServerGateEvaluation.of(annotations(annotationsJson), ServerMetricsPayloadLoader.Result.refused(
                ServerMetricsPayloadLoader.Refusal.UNREADABLE, "console: " + detail, detail), run());
    }

    // ---- a refused payload ------------------------------------------------------------------------

    @Test
    void aRefusedPayloadsSentenceIsEndedOnceWhateverItEndsWith() throws Exception {
        String declared = block(null, kpi("lag", "lag", 500, null));
        for (String[] s : new String[][] {{"p.json is empty", "p.json is empty."}, {"p.json is empty.", "p.json is empty."},
                {"a different version?", "a different version?"}, {"p.json is empty!", "p.json is empty!"}}) {
            ServerGateEvaluation e = refused(declared, s[0]);
            AssertionValidator.Finding f = finding(e, ServerGateEvaluation.PAYLOAD_FINDING_ID);
            assertNotNull(f, e.findings().toString());
            assertEquals(AssertionValidator.Severity.ERROR, f.severity());
            assertTrue(f.message().startsWith(s[1] + " The server asserts"), f.message());
            assertEquals(s[0], e.payloadDetail());
        }
    }

    @Test
    void aRefusedPayloadNothingNeededIsAWarningThatSaysWhy() throws Exception {
        AssertionValidator.Finding none = finding(refused("{\"testNotes\":\"n\"}", "p.json is empty"),
                ServerGateEvaluation.PAYLOAD_FINDING_ID);
        assertEquals(AssertionValidator.Severity.WARNING, none.severity());
        assertTrue(none.message().contains("this run declares no server asserts"), none.message());

        String parked = block(null, "{\"id\":\"off\",\"component\":\"server\",\"query\":\"lag\",\"reduce\":{\"kind\":\"max\"},"
                + "\"fail\":{\"gt\":1},\"enabled\":false}");
        AssertionValidator.Finding off = finding(refused(parked, "p.json is empty"), ServerGateEvaluation.PAYLOAD_FINDING_ID);
        assertEquals(AssertionValidator.Severity.WARNING, off.severity());
        assertTrue(off.message().contains("no enabled server assert sits in a declared component"), off.message());

        String nowhere = block(null, "{\"id\":\"lost\",\"query\":\"lag\",\"reduce\":{\"kind\":\"max\"},\"fail\":{\"gt\":1}}");
        AssertionValidator.Finding lost = finding(refused(nowhere, "p.json is empty"), ServerGateEvaluation.PAYLOAD_FINDING_ID);
        assertEquals(AssertionValidator.Severity.WARNING, lost.severity(), "an assert of no component needs no payload");
    }

    // ---- two ramp-ups --------------------------------------------------------------------------------

    @Test
    void aPayloadCollectedWithAnotherRampUpIsSaidWithBothNumbers() throws Exception {
        String declared = block(null, kpi("lag", "lag", 500, null));
        String payload = payloadJson("r", ok("lag", 100, 200, 300));
        ReportData slow = run();
        slow.getMetadata().setRampUpDurationMillis(30_000);
        String said = finding(evaluate(declared, payload, slow), "serverMetrics.collection").message();
        assertTrue(said.contains("a ramp-up of 0 ms (wir-collect --rampup not given)"), said);
        assertTrue(said.contains("webinsight.report.rampup is 30000 ms"), said);

        String given = payload.replace("\"end\":" + ServerFixtures.END, "\"end\":" + ServerFixtures.END
                + ",\"rampUpEnd\":" + (ServerFixtures.START + 15_000));
        said = finding(evaluate(declared, given, slow), "serverMetrics.collection").message();
        assertTrue(said.contains("a ramp-up of 15000 ms (wir-collect --rampup 15000)"), said);

        slow.getMetadata().setRampUpDurationMillis(15_000);
        assertNull(finding(evaluate(declared, given, slow), "serverMetrics.collection"), "the same ramp-up");
    }

    // ---- counts and the header ---------------------------------------------------------------------------

    @Test
    void onlyAnEnabledAssertOfAComponentWaitsForServerData() {
        ServerKpi.Builder good = ServerKpi.builder("metrics", "lag").id("k").gate("server").reducer(Reducer.parse("max"));
        assertTrue(ServerGateEvaluation.waitsForServerData(good.build()));
        assertFalse(ServerGateEvaluation.waitsForServerData(good.enabled(false).build()));
        assertFalse(ServerGateEvaluation.waitsForServerData(good.enabled(true).gate(null).build()));
        assertFalse(ServerGateEvaluation.waitsForServerData(
                ServerKpi.builder("metrics", "").id("k").gate("server").build()), "no query and no metric");
        assertTrue(ServerGateEvaluation.waitsForServerData(
                ServerKpi.builder("metrics", "").id("k").gate("server").metric("lag").build()));
    }

    @Test
    void theMarkersCountIsTheExitsCount() throws Exception {
        String broken = block(null, "{\"id\":\"typo\",\"component\":\"server\",\"query\":\"lag\",\"reduce\":{\"kind\":\"nope\"},"
                + "\"fail\":{\"gt\":1}}");
        ServerGateEvaluation e = evaluate(broken, null, run());
        assertEquals(1, e.fatalConfigErrors());
        assertEquals(1, e.reportableConfigErrors());
    }

    @Test
    void theHeadersChipHasItsStatesColour() throws Exception {
        String warnAt = "{\"id\":\"lag\",\"component\":\"server\",\"query\":\"lag\",\"reduce\":{\"kind\":\"max\"},"
                + "\"warn\":{\"gt\":200},\"fail\":{\"gt\":500}}";
        String[][] states = {{"100", "badge-pass"}, {"300", "badge-warn"}, {"700", "badge-fail"}};
        for (String[] s : states) {
            ServerGateEvaluation e = evaluate(block(null, warnAt), payloadJson("r", ok("lag", Double.parseDouble(s[0]))), run());
            assertEquals(s[1], e.headerChip().getBadgeClass(), s[0]);
        }
    }

    // ---- the client gate -----------------------------------------------------------------------------------

    @Test
    void whatTheLoaderSaidIsKeptWhenThereIsNoRuleToJudge() throws Exception {
        assertTrue(GateEvaluation.of(run(), annotations("{\"testNotes\":\"n\"}")).findings().isEmpty());
        assertTrue(GateEvaluation.of(run(), null).findings().isEmpty());
        GateEvaluation e = GateEvaluation.of(run(), annotations("{\"testNotes\":\"n\"}"), "asserts.json is not JSON");
        assertFalse(e.hasGate());
        assertEquals(1, e.findings().size(), e.findings().toString());
        assertTrue(e.findings().get(0).message().contains("asserts.json is not JSON"), e.findings().toString());
    }
}
