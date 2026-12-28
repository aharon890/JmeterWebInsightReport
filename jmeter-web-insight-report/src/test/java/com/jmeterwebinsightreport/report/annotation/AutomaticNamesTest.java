package com.jmeterwebinsightreport.report.annotation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jmeterwebinsightreport.core.assertion.AssertionRule;
import com.jmeterwebinsightreport.core.assertion.AssertionValidator;
import com.jmeterwebinsightreport.core.assertion.AutomaticNames;
import com.jmeterwebinsightreport.core.servermetrics.ServerKpi;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Rules written without a name never share one (Decision 20): {@code automatic-names.json} through the
 * mappers a run reads its files with. The page's half is {@code automatic-names.test.js}, over the same file.
 */
class AutomaticNamesTest {

    private static final ObjectMapper JSON = AnnotationLoader.newObjectMapper();

    private static JsonNode cases(String part) throws IOException {
        Path file = Paths.get("..", "jmeter-report-core", "src", "test", "resources",
                "assertion", "automatic-names.json").normalize();
        try (InputStream in = Files.newInputStream(file)) {
            JsonNode found = JSON.readTree(in).path(part);
            assertTrue(found.size() > 0, "no cases under " + part);
            return found;
        }
    }

    private static List<String> texts(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asText()));
        return out;
    }

    private static ReportAnnotations annotations(String key, JsonNode value) throws IOException {
        return JSON.treeToValue(JSON.createObjectNode().set(key, value), ReportAnnotations.class);
    }

    private static List<DynamicTest> each(String part, NamesOf namesOf) throws IOException {
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode c : cases(part)) {
            tests.add(DynamicTest.dynamicTest(c.get("name").asText(),
                    () -> assertEquals(texts(c.get("names")), namesOf.names(c))));
        }
        return tests;
    }

    private interface NamesOf {
        List<String> names(JsonNode theCase) throws IOException;
    }

    /** A rule that is nothing but its names. */
    private record Named(String id, String wholeName) implements AutomaticNames.Nameable<Named> {
        @Override public boolean idDeclared() { return wholeName == null; }
        @Override public Named named(String automaticName) { return new Named(automaticName, wholeName); }
    }

    @TestFactory
    List<DynamicTest> theNamesAlone() throws IOException {
        return each("rules", c -> {
            List<Named> rules = new ArrayList<>();
            c.get("rules").forEach(r -> rules.add(new Named(r.get("name").asText(),
                    r.get("whole").isNull() ? null : r.get("whole").asText())));
            return AutomaticNames.unique(rules).stream().map(Named::id).toList();
        });
    }

    @TestFactory
    List<DynamicTest> clientRules() throws IOException {
        return each("client", c -> client(c.get("assertions")).stream().map(AssertionRule::id).toList());
    }

    @TestFactory
    List<DynamicTest> serverAsserts() throws IOException {
        return each("server", c -> {
            ServerMetricsMapper.Result read =
                    new ServerMetricsMapper().map(annotations("serverMetrics", c.get("serverMetrics")).getServerMetrics());
            for (AssertionValidator.Finding f : read.findings()) {
                assertFalse(f.message().contains("have the id"), "an automatic name was called a repeated one: " + f);
            }
            return read.config().kpis().stream().map(ServerKpi::id).toList();
        });
    }

    private static List<AssertionRule> client(JsonNode assertions) throws IOException {
        return new AssertionRuleMapper().map(annotations("assertions", assertions).getAssertions()).rules();
    }

    @Test
    void noAutomaticNameIsCalledADuplicate() throws IOException {
        for (JsonNode c : cases("client")) {
            for (AssertionValidator.Finding f : new AssertionValidator().validate(client(c.get("assertions")), null)) {
                assertFalse(f.message().contains("duplicate id"), c.get("name").asText() + ": " + f);
            }
        }
    }

    /** Only the name changes: a rule that lost its limit, its problems or its label on the way would be judged as another one. */
    @Test
    void aClientRuleUnderAnotherNameIsTheSameRule() throws IOException {
        AssertionRule rule = client(JSON.readTree("[{\"description\":\"d\",\"target\":{\"sampler\":\"A\"},\"metric\":\"p95\","
                + "\"warn\":{\"gt\":1},\"fail\":{\"gt\":2},\"enabled\":false,\"observe\":true}]")).get(0);
        assertEquals("a-p95", rule.id());
        assertFalse(rule.declarationProblems().isEmpty(), "the retired key is one");
        AssertionRule other = rule.named("other");
        assertEquals("other", other.id());
        assertFalse(other.idDeclared(), "still nobody's own name: it is never written into the file");
        same(rule, other, List.of(AssertionRule::description, AssertionRule::target, AssertionRule::metricName, AssertionRule::metric,
                AssertionRule::warn, AssertionRule::fail, AssertionRule::enabled, AssertionRule::declarationProblems));
        assertEquals(10, ownFields(AssertionRule.class), "a new field? named() must carry it, and this list name it");
    }

    @Test
    void aServerAssertUnderAnotherNameIsTheSameAssert() throws IOException {
        ServerKpi kpi = new ServerMetricsMapper().map(annotations("serverMetrics", JSON.readTree(
                "{\"components\":{\"db\":{\"type\":\"postgres\"}},\"requiresLoad\":{\"target\":{\"scope\":\"overall\"},"
                        + "\"metric\":\"throughput\",\"gte\":5},\"asserts\":[{\"description\":\"d\",\"component\":\"db\","
                        + "\"metric\":\"connections-used-pct\",\"across\":\"avg\",\"whenNoData\":\"fail\",\"warn\":{\"gt\":1},"
                        + "\"fail\":{\"gt\":2},\"enabled\":false,\"divideBy\":2}]}")).getServerMetrics()).config().kpis().get(0);
        ServerKpi other = kpi.named("other");
        assertEquals("other", other.id());
        assertFalse(other.idDeclared());
        assertEquals("serverMetrics.asserts[0]", other.declarationLabel(), "problems stay filed under the place in the file");
        same(kpi, other, List.of(ServerKpi::description, ServerKpi::enabled, ServerKpi::source, ServerKpi::query, ServerKpi::unit,
                ServerKpi::reducer, ServerKpi::across, ServerKpi::whenNoData, ServerKpi::requiresLoad, ServerKpi::load, ServerKpi::warn,
                ServerKpi::fail, ServerKpi::gate, ServerKpi::pack, ServerKpi::metric, ServerKpi::ceiling, ServerKpi::declarationProblems));
        assertEquals(20, ownFields(ServerKpi.class), "a new field? named() must carry it, and this list name it");
        ServerKpi alone = ServerKpi.builder("s", "q").build();
        assertEquals("s-q", alone.declarationLabel());
        assertEquals("other", alone.named("other").declarationLabel(), "without a label: its id, whichever it has");
    }

    /** Without the ones a tool adds to a class it measures, as the mutation tests do. */
    private static long ownFields(Class<?> type) {
        return Arrays.stream(type.getDeclaredFields()).filter(f -> !f.isSynthetic()).count();
    }

    private static <T> void same(T one, T other, List<Function<T, Object>> parts) {
        for (int i = 0; i < parts.size(); i++) {
            assertSame(parts.get(i).apply(one), parts.get(i).apply(other), "part " + i + " of " + one);
        }
    }
}
