package com.jmeterwebinsightreport;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jmeterwebinsightreport.report.annotation.AnnotationLoader;
import com.jmeterwebinsightreport.report.gate.GateEvaluation;
import com.jmeterwebinsightreport.report.gate.ServerGateEvaluation;
import com.jmeterwebinsightreport.report.template.CiCdJsonSerializer;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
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
 * <p>Nothing is judged and no run is read. The files go through {@link AnnotationLoader}, {@link GateEvaluation} over
 * no run and {@link ServerGateEvaluation} over no payload, the run's step 1: so an assert the file alone makes
 * unjudgeable says so in the run's own words ({@code DISABLED}, {@code INVALID_RULE}), and every other one is printed
 * as declared.
 *
 * <p>Each input answers in two parts that share nothing (iteration 14, the owner's D1, format 2.0):
 * {@link PrintAssertsClientPart} reads the client asserts file alone, and {@link PrintAssertsServerPart} the server
 * side as a run reads it (the server asserts file, else the client file's own block). Each part has its own
 * {@code file}, {@code problem}, list and {@code findings}, so nothing of one side can empty or mark the other. A part
 * is left out when its side was not asked about and the files hold nothing of it, and is never written empty.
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
    static final String FORMAT_VERSION = "2.0";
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
                + "Each input answers in two parts that share nothing (formatVersion 2.0): client {file, problem,\n"
                + "assertions, findings} and server {file, problem, serverAsserts, findings}. The server part reads\n"
                + "the server asserts file, else the client file's own serverMetrics block; a part is left out when\n"
                + "its side was not asked about and the files hold nothing of it. Each side is read as a run reads\n"
                + "it (jmeter -g, build-report) and written in the report JSON's own keys and numbers: each assert's\n"
                + "id (the file's, else the one a run derives: idDerived), what it judges, enabled, warn, fail and\n"
                + "criteria. An assert the file alone makes unjudgeable carries notJudged (INVALID_RULE or DISABLED)\n"
                + "and reason; findings[] is the run's. Nothing is judged, and no run is read.\n"
                + "\n"
                + "Exit codes: 0 when the JSON was printed, whatever the files held; 1 when nothing could be printed\n"
                + "(a usage fault, no input). A file that could not be read is its own part's problem, and the\n"
                + "other part still prints.\n"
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

    /** One input's entry: its client part, then its server part, each only when there is one (FR-009, FR-013). */
    private static Map<String, Object> input(Input in) {
        Map<String, Object> entry = new LinkedHashMap<>();
        Map<String, Object> client = PrintAssertsClientPart.of(in.annotations);
        if (client != null) {
            entry.put("client", client);
        }
        Map<String, Object> server = PrintAssertsServerPart.of(in.annotations, in.serverAsserts);
        if (server != null) {
            entry.put("server", server);
        }
        return entry;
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
