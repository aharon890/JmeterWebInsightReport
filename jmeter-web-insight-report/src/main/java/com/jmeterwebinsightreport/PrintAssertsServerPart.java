package com.jmeterwebinsightreport;

import com.jmeterwebinsightreport.core.assertion.AssertionValidator;
import com.jmeterwebinsightreport.core.assertion.NotJudged;
import com.jmeterwebinsightreport.core.servermetrics.KpiResult;
import com.jmeterwebinsightreport.core.servermetrics.ServerKpi;
import com.jmeterwebinsightreport.core.servermetrics.collect.ServerMetricsPayload;
import com.jmeterwebinsightreport.report.annotation.AnnotationLoader;
import com.jmeterwebinsightreport.report.annotation.ReportAnnotations;
import com.jmeterwebinsightreport.report.annotation.ServerMetricsJson;
import com.jmeterwebinsightreport.report.annotation.ServerMetricsMapper;
import com.jmeterwebinsightreport.report.gate.ServerGateEvaluation;
import com.jmeterwebinsightreport.report.template.CiCdJsonSerializer;

import java.io.File;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The server part of a {@code print-asserts} input (spec 006, iteration 14, the owner's D1): the server side as a run
 * reads it, and nothing of the client side. With a server asserts file named, its block (A29: a {@code serverMetrics}
 * block left in the annotations file is not read, and the loader's warning about it is this part's finding); with an
 * annotations file alone, that file's own block when it declares anything (a combined file). Its {@code problem} is the
 * block's own, never the annotations file's read problem, which is the client part's. The two parts share only the
 * frame {@link PrintAsserts} writes and {@link CiCdJsonSerializer}'s writers.
 */
final class PrintAssertsServerPart {

    private PrintAssertsServerPart() {
    }

    /**
     * {@code file}, {@code problem}, {@code serverAsserts} and {@code findings}; null when the server side was not asked
     * about ({@code --serverasserts}) and the annotations file holds no block that declares anything.
     */
    static Map<String, Object> of(String annotations, String serverAsserts) {
        File client = annotations == null ? null : new File(annotations);
        AnnotationLoader loader = new AnnotationLoader();
        AnnotationLoader.Result read;
        String file;
        if (serverAsserts != null) {
            read = loader.read(client, new File(serverAsserts));
            file = serverAsserts;
        } else if (client != null) {
            read = loader.read(client);
            if (!loader.declaresServerAsserts(read.annotations().getServerMetrics())) {
                return null;
            }
            file = annotations;
        } else {
            return null;
        }
        // Only the block goes on: nothing else of the annotations file reaches the server side.
        ServerMetricsJson block = read.annotations().getServerMetrics();
        ReportAnnotations onlyTheBlock = new ReportAnnotations();
        onlyTheBlock.setServerMetrics(block);
        ServerGateEvaluation serverSide = ServerGateEvaluation.of(onlyTheBlock, (ServerMetricsPayload) null, null);

        // The loader's warnings are all about the server side (an old block not read, keys beside serverMetrics):
        // findings of this part, in the loader's words, under the id the mapper's block findings use.
        List<AssertionValidator.Finding> findings = new ArrayList<>();
        for (String warning : read.warnings()) {
            findings.add(AssertionValidator.finding(AssertionValidator.Severity.WARNING, ServerMetricsMapper.BLOCK_ID,
                    warning));
        }
        findings.addAll(serverSide.findings());

        Map<String, Object> part = new LinkedHashMap<>();
        part.put("file", file);
        part.put("problem", block == null ? null : block.getUnreadable());
        part.put("serverAsserts", entries(serverSide));
        part.put("findings", CiCdJsonSerializer.findingEntries(findings));
        return part;
    }

    /**
     * Each server assert as the run's {@code serverAsserts[]} names it, then {@code enabled}, the bands and criteria.
     * The refusals are the run's at step 1, where nothing was collected: {@code unrunnableResultsWithUnknownTypes()},
     * the asserts the file makes unrunnable, the ones on a component of unknown type included.
     */
    private static List<Map<String, Object>> entries(ServerGateEvaluation serverSide) {
        Map<ServerKpi, KpiResult> refused = new IdentityHashMap<>();
        for (KpiResult r : serverSide.unrunnableResultsWithUnknownTypes()) {
            refused.put(r.kpi(), r);
        }
        List<Map<String, Object>> entries = new ArrayList<>();
        for (ServerKpi kpi : serverSide.config().kpis()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", kpi.id());
            entry.put("idDerived", !kpi.idDeclared());
            CiCdJsonSerializer.putServerDeclaration(entry, kpi);
            entry.put("enabled", kpi.enabled());
            CiCdJsonSerializer.putCriteria(entry, kpi.warn(), kpi.fail(), kpi.describeCriteria());
            KpiResult result = !kpi.enabled() ? KpiResult.notJudged(kpi, NotJudged.DISABLED) : refused.get(kpi);
            if (result != null) {
                CiCdJsonSerializer.putNotJudged(entry, result);
                CiCdJsonSerializer.putNotJudgedGroup(entry, result);
            }
            entries.add(entry);
        }
        return entries;
    }
}
