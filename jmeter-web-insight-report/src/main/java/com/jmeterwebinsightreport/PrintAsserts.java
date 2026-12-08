package com.jmeterwebinsightreport;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jmeterwebinsightreport.core.assertion.AssertionRule;
import com.jmeterwebinsightreport.core.assertion.AssertionValidator;
import com.jmeterwebinsightreport.core.assertion.JudgedResult;
import com.jmeterwebinsightreport.core.assertion.NotJudged;
import com.jmeterwebinsightreport.core.assertion.RuleResult;
import com.jmeterwebinsightreport.core.servermetrics.KpiResult;
import com.jmeterwebinsightreport.core.servermetrics.ServerKpi;
import com.jmeterwebinsightreport.core.servermetrics.collect.ServerMetricsPayload;
import com.jmeterwebinsightreport.report.annotation.AnnotationLoader;
import com.jmeterwebinsightreport.report.annotation.ReportAnnotations;
import com.jmeterwebinsightreport.report.gate.GateEvaluation;
import com.jmeterwebinsightreport.report.gate.ServerGateEvaluation;
import com.jmeterwebinsightreport.report.template.CiCdJsonSerializer;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * {@code print-asserts} (spec 006, iteration 3, the owner's A2): the asserts a runner's files declare, as JSON on
 * stdout, read the way a run reads them and written in the report JSON's own keys and numbers. perf hub calls it on
 * the plugin JAR a test uses, keeps what it prints as the test's current asserts, and compares it with each run's
 * JSON, so the two must spell every key and number alike: the entries are written by {@link CiCdJsonSerializer}'s own
 * writers ({@code putClientDeclaration}, {@code putServerDeclaration}, {@code putCriteria}, {@code putNotJudged},
 * {@code findingEntries}), and {@code PrintAssertsTest} holds them to the goldens' expected JSON.
 *
 * <p>Nothing is judged and no run is read. The files go through {@link AnnotationLoader} (both files read as one, as
 * {@code webinsight.report.serverasserts} reads them), {@link GateEvaluation} over no run and
 * {@link ServerGateEvaluation} over no payload, the run's step 1: so an assert the file alone makes unjudgeable says
 * so in the run's own words ({@code DISABLED}, {@code INVALID_RULE}), and every other one is printed as declared.
 *
 * <p>JDK and Jackson only: no {@code org.apache.jmeter} class is loaded, so it runs from the standalone bundle (C47).
 * stdout is the JSON alone, UTF-8 and LF on every OS; whatever a reader logs goes to stderr.
 */
public final class PrintAsserts {

    static final String USAGE = "usage: print-asserts --annotations FILE [--serverasserts FILE]"
            + " [--annotations FILE [--serverasserts FILE]]... [--serverasserts FILE]";
    private static final String MORE = "print-asserts --help lists every option";

    /** The document's {@code type} and {@code formatVersion}: what perf hub checks before it reads anything else. */
    static final String TYPE = "asserts";
    static final String FORMAT_VERSION = "1.0";
    static final String PRODUCER = "jmeter-web-insight-report";

    /** Maven writes the version here, into the JAR; the classes a unit test runs from have none. */
    private static final String POM_PROPERTIES =
            "/META-INF/maven/com.jmeterwebinsightreport/jmeter-web-insight-report/pom.properties";

    private PrintAsserts() {
    }

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    /** The whole command, testable: returns the exit code instead of calling {@code System.exit}. */
    public static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length == 1 && ("--help".equals(args[0]) || "-h".equals(args[0]))) {
            out.print(help());
            out.flush();
            return 0;
        }
        List<Input> inputs;
        try {
            inputs = parse(args);
        } catch (IllegalArgumentException e) {
            err.println("print-asserts: " + e.getMessage());
            err.println(USAGE);
            err.println(MORE);
            return 1;
        }
        // A reader's log line (the loader's "Loading annotations from", a finding logged as an error) must never reach
        // stdout, which is the JSON alone: under JMeter's lib/ the default logging configuration writes to System.out.
        PrintStream stdout = System.out;
        System.setOut(err);
        String json;
        try {
            json = document(inputs);
        } catch (IOException | RuntimeException e) {
            err.println("print-asserts: could not print the asserts: " + e);
            e.printStackTrace(err);
            return 1;
        } finally {
            System.setOut(stdout);
        }
        // Bytes, not a PrintStream's text: System.out writes in the console's code page, and the criteria's dot is
        // not ASCII.
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        out.write(bytes, 0, bytes.length);
        out.flush();
        return 0;
    }

    static String help() {
        return "print-asserts - the asserts a runner's files declare, as JSON on stdout (spec 006)\n"
                + "\n"
                + USAGE + "\n"
                + "\n"
                + "Options:\n"
                + "  --annotations FILE    a client asserts file (the annotations file, webinsight.report.annotations);\n"
                + "                        each one opens an input\n"
                + "  --serverasserts FILE  a server asserts file (webinsight.report.serverasserts): joins the\n"
                + "                        --annotations before it, or is an input on its own\n"
                + "\n"
                + "Each input is read as a run reads it (jmeter -g, build-report) and written in the report JSON's\n"
                + "own keys and numbers: each assert's id (the file's, else the one a run derives: idDerived), what\n"
                + "it judges, enabled, warn, fail and criteria. An assert the file alone makes unjudgeable carries\n"
                + "notJudged (INVALID_RULE or DISABLED) and reason; findings[] is the run's. Nothing is judged, and\n"
                + "no run is read.\n"
                + "\n"
                + "Exit codes: 0 when the JSON was printed, whatever the files held; 1 when nothing could be printed\n"
                + "(a usage fault, no input). A file that could not be read is its input's problem, and the other\n"
                + "file of the pair still prints.\n"
                + "\n"
                + "It needs no JMeter: the standalone bundle's JAR runs it as it is.\n";
    }

    /** One input: an annotations file, a server asserts file, or the two read as one. */
    static final class Input {
        final String annotations;
        String serverAsserts;

        Input(String annotations, String serverAsserts) {
            this.annotations = annotations;
            this.serverAsserts = serverAsserts;
        }
    }

    /**
     * The command line, paired as the contract pairs it: each {@code --annotations} opens an input, a following
     * {@code --serverasserts} joins it, and a {@code --serverasserts} with no open client file is an input on its own.
     */
    static List<Input> parse(String[] args) {
        List<Input> inputs = new ArrayList<>();
        Input open = null;
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (!"--annotations".equals(a) && !"--serverasserts".equals(a)) {
                throw new IllegalArgumentException(a.startsWith("-") ? "unknown option " + a
                        : "unexpected argument '" + a + "' - every file follows --annotations or --serverasserts");
            }
            if (i + 1 >= args.length || args[i + 1].startsWith("--")) {
                throw new IllegalArgumentException(a + " needs a file");
            }
            String file = args[++i];
            if ("--annotations".equals(a)) {
                open = new Input(file, null);
                inputs.add(open);
            } else if (open != null) {
                open.serverAsserts = file;
                open = null;
            } else {
                inputs.add(new Input(null, file));
            }
        }
        if (inputs.isEmpty()) {
            throw new IllegalArgumentException("no input: give --annotations, --serverasserts, or both");
        }
        return inputs;
    }

    static String document(List<Input> inputs) throws IOException {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("type", TYPE);
        doc.put("formatVersion", FORMAT_VERSION);
        Map<String, Object> producer = new LinkedHashMap<>();
        producer.put("name", PRODUCER);
        producer.put("version", version());
        doc.put("producer", producer);
        List<Map<String, Object>> printed = new ArrayList<>(inputs.size());
        for (Input in : inputs) {
            printed.add(input(in));
        }
        doc.put("inputs", printed);
        return new ObjectMapper().writer(CiCdJsonSerializer.lfPrettyPrinter()).writeValueAsString(doc) + "\n";
    }

    /** One input's entry: its files as given, the problem, both sides' asserts and the run's findings. */
    private static Map<String, Object> input(Input in) {
        File client = in.annotations == null ? null : new File(in.annotations);
        File server = in.serverAsserts == null ? null : new File(in.serverAsserts);
        AnnotationLoader.Result read = new AnnotationLoader().read(client, server);
        ReportAnnotations annotations = read.annotations();

        Map<String, Object> entry = new LinkedHashMap<>();
        if (in.annotations != null) {
            entry.put("annotationsFile", in.annotations);
        }
        if (in.serverAsserts != null) {
            entry.put("serverAssertsFile", in.serverAsserts);
        }
        List<String> problems = new ArrayList<>();
        if (read.problem() != null) {
            problems.add(read.problem());
        }
        // A server asserts file that could not be used arrives as its block's carried sentence, exactly as a run
        // refuses it (one block problem): the client file of the pair still prints.
        if (annotations.getServerMetrics() != null && annotations.getServerMetrics().getUnreadable() != null) {
            problems.add(annotations.getServerMetrics().getUnreadable());
        }
        entry.put("problem", problems.isEmpty() ? null : String.join("; ", problems));

        GateEvaluation clientSide = GateEvaluation.of(null, annotations, read.problem());
        ServerGateEvaluation serverSide = ServerGateEvaluation.of(annotations, (ServerMetricsPayload) null,
                clientSide.gate(), null);
        entry.put("assertions", clientEntries(clientSide));
        entry.put("serverAsserts", serverEntries(serverSide));
        List<AssertionValidator.Finding> findings = new ArrayList<>(clientSide.findings());
        findings.addAll(serverSide.findings());
        entry.put("findings", CiCdJsonSerializer.findingEntries(findings));
        return entry;
    }

    /** Each client rule as the run's {@code assertions[]} names it, then {@code enabled}, the bands and criteria. */
    private static List<Map<String, Object>> clientEntries(GateEvaluation clientSide) {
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
            }
            entries.add(entry);
        }
        return entries;
    }

    /**
     * Each server assert as the run's {@code serverAsserts[]} names it, then {@code enabled}, the bands and criteria.
     * The refusals are the run's at step 1, where nothing was collected: {@code unrunnableResultsWithUnknownTypes()},
     * the asserts the file makes unrunnable, the ones on a component of unknown type included.
     */
    private static List<Map<String, Object>> serverEntries(ServerGateEvaluation serverSide) {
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
            }
            entries.add(entry);
        }
        return entries;
    }

    /** The two reasons the file decides by itself; every other one needs a run. */
    private static boolean decidedByTheFile(NotJudged reason) {
        return reason == NotJudged.DISABLED || reason == NotJudged.INVALID_RULE;
    }

    /** The plugin's own version, from the JAR Maven wrote; "unknown" where there is none (a unit test's classes). */
    static String version() {
        try (InputStream in = PrintAsserts.class.getResourceAsStream(POM_PROPERTIES)) {
            if (in != null) {
                Properties p = new Properties();
                p.load(in);
                String v = p.getProperty("version");
                if (v != null && !v.trim().isEmpty()) {
                    return v.trim();
                }
            }
        } catch (IOException ignored) {
            // no version to name
        }
        return "unknown";
    }
}
