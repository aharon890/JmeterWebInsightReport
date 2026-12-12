package com.jmeterwebinsightreport;

import com.jmeterwebinsightreport.core.assertion.AssertionRule;
import com.jmeterwebinsightreport.core.assertion.JudgedResult;
import com.jmeterwebinsightreport.core.assertion.NotJudged;
import com.jmeterwebinsightreport.core.assertion.RuleResult;
import com.jmeterwebinsightreport.report.annotation.AnnotationLoader;
import com.jmeterwebinsightreport.report.gate.GateEvaluation;
import com.jmeterwebinsightreport.report.template.CiCdJsonSerializer;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The client part of a {@code print-asserts} input (spec 006, iteration 14, the owner's D1): the client asserts file,
 * read alone the way a run reads it, and nothing of any {@code serverMetrics} block it may still hold. That block is
 * the server side's matter ({@link PrintAssertsServerPart}), so nothing in it can empty or mark this part. The two parts
 * share only the frame {@link PrintAsserts} writes and {@link CiCdJsonSerializer}'s writers.
 */
final class PrintAssertsClientPart {

    private PrintAssertsClientPart() {
    }

    /**
     * {@code file}, {@code problem}, {@code assertions} and {@code findings}; null when no client file was given (the
     * client side was not asked about).
     */
    static Map<String, Object> of(String annotations) {
        if (annotations == null) {
            return null;
        }
        AnnotationLoader.Result read = new AnnotationLoader().read(new File(annotations));
        GateEvaluation clientSide = GateEvaluation.of(null, read.annotations(), read.problem());
        Map<String, Object> part = new LinkedHashMap<>();
        part.put("file", annotations);
        part.put("problem", read.problem());
        part.put("assertions", entries(clientSide));
        part.put("findings", CiCdJsonSerializer.findingEntries(clientSide.findings()));
        return part;
    }

    /** Each client rule as the run's {@code assertions[]} names it, then {@code enabled}, the bands and criteria. */
    private static List<Map<String, Object>> entries(GateEvaluation clientSide) {
        List<Map<String, Object>> entries = new ArrayList<>();
        if (clientSide.gate() == null) {
            return entries;
        }
        for (JudgedResult judged : clientSide.gate().results()) {
            RuleResult result = (RuleResult) judged;
            AssertionRule rule = result.rule();
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", rule.id());
            entry.put("idDerived", !rule.idDeclared());
            CiCdJsonSerializer.putClientDeclaration(entry, rule);
            entry.put("enabled", rule.enabled());
            CiCdJsonSerializer.putCriteria(entry, rule.warn(), rule.fail(), rule.describeCriteria());
            if (decidedByTheFile(result.notJudged())) {
                CiCdJsonSerializer.putNotJudged(entry, result);
                CiCdJsonSerializer.putNotJudgedGroup(entry, result);
            }
            entries.add(entry);
        }
        return entries;
    }

    /** The two reasons the file decides by itself; every other one needs a run. */
    private static boolean decidedByTheFile(NotJudged reason) {
        return reason == NotJudged.DISABLED || reason == NotJudged.INVALID_RULE;
    }
}
