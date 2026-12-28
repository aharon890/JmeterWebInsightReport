package com.jmeterwebinsightreport.report.generator;

import com.jmeterwebinsightreport.ConsoleText;
import com.jmeterwebinsightreport.report.exporter.ReportRebuild;

import java.io.IOException;
import java.io.PrintStream;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The {@code webinsight.*} JMeter properties this run received, checked for the mistakes that
 * otherwise pass in silence. Both ingestion paths call it, so one rule answers on both.
 *
 * <p>Every property is read by its exact name, so a property that arrives under any other name is
 * simply never read — and the run then reports, correctly as far as it knows, that nothing was
 * declared. Four ways that happens, each seen in a real run:
 *
 * <ul>
 *   <li><b>PowerShell splits {@code -Jwebinsight.report.x=y} at the first dot</b> (Windows
 *       PowerShell 5.1 hands {@code ["-Jwebinsight", ".report.x=y"]} to a native program). JMeter
 *       then sets one property literally named {@code webinsight}. The annotations and the server
 *       data are lost, the report says nothing was declared, and the run exits 0. An ERROR.</li>
 *   <li><b>A properties file saved as UTF-16, or as UTF-8 with a byte order mark</b> (Windows PowerShell's
 *       {@code >}, {@code >>} and {@code Out-File}; Notepad). JMeter reads the file a byte a character, so
 *       every name of a UTF-16 file arrives with a NUL beside each letter, and the mark of UTF-8 joins the
 *       file's first name. The same loss as the split, so an ERROR as well (F-839), unless the run has
 *       the same value from elsewhere.</li>
 *   <li><b>A typo in a name</b> ({@code webinsight.report.servermetric}). A WARNING with the
 *       nearest known name.</li>
 *   <li><b>A Windows path in a {@code -q} properties file written with single backslashes.</b>
 *       {@code Properties.load} reads {@code \t}, {@code \f}, {@code \r} and {@code \n} as control
 *       characters, so {@code C:\tests\run} arrives as {@code C:<TAB>ests<CR>un}. A WARNING naming
 *       the fix (forward slashes).</li>
 * </ul>
 */
public final class PropertyCheck {

    /** What one finding is: an ERROR is a client config error; a WARNING is said and nothing else. */
    public enum Severity { ERROR, WARNING }

    /** One problem with the properties, in a sentence that names the fix. */
    public static final class Problem {
        private final Severity severity;
        private final String message;

        Problem(Severity severity, String message) {
            this.severity = severity;
            this.message = message;
        }

        public Severity severity() { return severity; }

        public String message() { return message; }

        @Override
        public String toString() { return severity + ": " + message; }
    }

    /**
     * The server-data reader options, {@code webinsight.report.servermetrics.<option>} — the names
     * {@link ReportRebuild#CSV_OPTIONS} reads, each by its exact name, so a misspelt one is a WARNING
     * like any other. Taken from that table, so an option added there is known here with no second
     * edit; it used to be a copy a test held equal.
     */
    static final List<String> SERVER_DATA_OPTIONS = serverDataOptions();

    private static List<String> serverDataOptions() {
        List<String> names = new ArrayList<>();
        for (String[] option : ReportRebuild.CSV_OPTIONS) {
            names.add(option[0]);
        }
        return Collections.unmodifiableList(names);
    }

    /** Every name the plugin reads. A name outside this set is unknown. */
    static final Set<String> KNOWN = Collections.unmodifiableSet(known(
            "webinsight.apdex.threshold",
            "webinsight.compare.errorrate.threshold",
            "webinsight.compare.mean.threshold",
            "webinsight.compare.p95.threshold",
            "webinsight.compare.p99.threshold",
            "webinsight.compare.throughput.threshold",
            "webinsight.error.body.maxsize",
            "webinsight.report.annotations",
            "webinsight.report.baseline",
            "webinsight.report.externaldata",
            "webinsight.report.externaldata.threshold",
            NonZeroExit.FAIL_ON_ASSERT,
            NonZeroExit.FAIL_ON_ERROR,
            "webinsight.report.filename",
            "webinsight.report.junit",
            "webinsight.report.output",
            "webinsight.report.rampup",
            "webinsight.report.rundata",
            "webinsight.report.resolved.annotations",
            "webinsight.report.resolved.serverasserts",
            "webinsight.report.resolved.filename",
            "webinsight.report.resolved.title",
            NonZeroExit.FAIL_ON_SERVER_ERROR,
            MinimumPoints.PROPERTY,
            "webinsight.report.serverasserts",
            "webinsight.report.servermetrics",
            "webinsight.report.title"));

    private static Set<String> known(String... names) {
        Set<String> all = new LinkedHashSet<>(Arrays.asList(names));
        for (String option : SERVER_DATA_OPTIONS) {
            all.add("webinsight.report.servermetrics." + option);
        }
        return all;
    }

    /** Properties whose value is a path, where backslash mangling shows. */
    static final Set<String> PATHS = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
            "webinsight.report.annotations",
            "webinsight.report.baseline",
            "webinsight.report.output",
            "webinsight.report.serverasserts",
            "webinsight.report.servermetrics")));

    /** The marker of what is said and changes nothing else. */
    public static final String WARNING = "WEB-INSIGHT-REPORT: WARNING - ";

    private PropertyCheck() {
    }

    /** Checks JMeter's property set as it stands. {@code files}: its properties files, asked for where one is spoiled. */
    public static List<Problem> check(Properties properties, Supplier<PropertyFiles> files) {
        if (properties == null) {
            return Collections.emptyList();
        }
        java.util.Map<String, String> map = new java.util.TreeMap<>();
        for (String name : properties.stringPropertyNames()) {
            map.put(name, properties.getProperty(name));
        }
        return check(map, Collections.emptySet(), files);
    }

    /** The rule itself, over plain names and values — what the tests drive. */
    public static List<Problem> check(Map<String, String> properties) {
        return check(properties, Collections.emptySet(), () -> PropertyFiles.UNKNOWN);
    }

    /**
     * The same where the names given on the command line are known, as in {@code build-report}: their values win over
     * every file's. JMeter merges {@code -J} and the files into one set and keeps no word of which is which.
     */
    public static List<Problem> check(Map<String, String> properties, Set<String> fromTheCommandLine,
                                      Supplier<PropertyFiles> files) {
        List<Problem> problems = new ArrayList<>();
        addLostToTheEncoding(properties, fromTheCommandLine, files, problems);
        for (Map.Entry<String, String> e : properties.entrySet()) {
            String name = e.getKey();
            String value = e.getValue() == null ? "" : e.getValue();
            if (name.equals("webinsight")) {
                problems.add(new Problem(Severity.ERROR, "JMeter received a property named \"webinsight\". "
                        + "That is what Windows PowerShell makes of an "
                        + "unquoted -Jwebinsight.report." + afterDot(value) + ": it splits the argument at "
                        + "the first dot, so the setting never reached the plugin. Put each whole -J argument in "
                        + "single quotes ('-Jwebinsight.report.annotations=a.json'; in double quotes PowerShell "
                        + "empties ${timestamp}), or put the settings in a properties file and pass "
                        + "-q run.properties, which works in every shell"));
                continue;
            }
            if (!name.startsWith("webinsight.")) {
                continue;
            }
            if (!KNOWN.contains(name)) {
                String near = nearest(name);
                problems.add(new Problem(Severity.WARNING, "the JMeter property " + withoutValue(name) + " is not one the "
                        + "Web Insight plugin reads, so it does nothing"
                        + (near != null ? " - did you mean " + near + "?" : "")));
            }
            if (MinimumPoints.PROPERTY.equals(name) && MinimumPoints.problem(value) != null) {
                problems.add(new Problem(Severity.WARNING, MinimumPoints.problem(value)));
            }
            if (PATHS.contains(name) && hasControlCharacter(value)) {
                problems.add(new Problem(Severity.WARNING, name + " holds a control character (a tab, "
                        + "form feed or line break): a Windows path written with single backslashes in a "
                        + "properties file is read that way (\\t is a tab, \\f a form feed, \\r and \\n line "
                        + "breaks). Write the path with forward slashes, e.g. C:/runs/checkout/server.csv"));
            }
        }
        return problems;
    }

    /** What the start of a file in another encoding looks like, read a byte a character or (build-report) as UTF-8. */
    private static final String[] BYTE_ORDER_MARKS = {
        "\u00FF\u00FE", "\u00FE\u00FF", "\u00EF\u00BB\u00BF", "\uFEFF", "\uFFFD\uFFFD"};

    private static final String UTF_16 = " holds text saved as UTF-16, which Windows PowerShell's >, >> and Out-File write and JMeter"
            + " cannot read. Save it as plain text";
    private static final String UTF_8_MARK = " is saved as UTF-8 with a byte order mark, which becomes part of the file's first"
            + " name. Save it without the mark";
    /**
     * ANSI is right in every Notepad: an older one writes a mark with what it calls UTF-8. None of the three keeps every
     * letter: ascii writes a "?" for it, JMeter reads UTF-8 a byte a character, and build-report reads ANSI as UTF-8.
     */
    private static final String PLAIN_TEXT = ": Set-Content -Encoding ascii in PowerShell, ANSI in Notepad, UTF-8 without BOM"
            + " in an editor that offers it. Write a letter that is not plain English as \\u and its number, such as \\u00DC"
            + " for a U with two dots: typed as it is, it can be lost";

    /** A line's name, up to what ends one, and its value. */
    private static final Pattern SETTING = Pattern.compile("(webinsight\\.[^=:\\s]+)\\s*[=:]?\\s*(.*)", Pattern.DOTALL);

    /** A file's first line as Java reads it: a backslash before the line's end joins the next one, two are one letter. */
    private static final Pattern FIRST_LINE = Pattern.compile("(?:[^\\\\\r\n]++|\\\\(?:\r\n|.|$))*+", Pattern.DOTALL);

    /**
     * The settings a file's encoding spoiled. A lost name shows in one of three places:
     * <ul>
     *   <li>in the name: a NUL beside each letter, or the mark before the first one;</li>
     *   <li>in the value of an empty name: a blank before a name ends it (an indented line);</li>
     *   <li>in the value of a good one: {@code >>} onto a file whose last line has no line end adds to that line.</li>
     * </ul>
     * One name can hide another: every indented line of UTF-16 has the same empty one, which the next line end takes over
     * as well. That such text was read still shows, so the files are read again, and what they say counts. A WARNING where
     * the one in UTF-16 holds no setting of this report; an ERROR where none is in UTF-16 any more, as a lost gate would end
     * with 0. A file that is not there is no reason by itself: JMeter passes over it, and any argument can look like one.
     */
    private static void addLostToTheEncoding(Map<String, String> properties, Set<String> fromTheCommandLine,
                                             Supplier<PropertyFiles> files, List<Problem> problems) {
        Map<String, Set<String>> utf16 = new TreeMap<>();
        Map<String, Set<String>> marked = new TreeMap<>();
        Set<String> addedTo = new TreeSet<>();
        boolean spoiled = false;
        boolean mayHide = false;
        for (Map.Entry<String, String> e : properties.entrySet()) {
            String name = e.getKey();
            String value = e.getValue() == null ? "" : e.getValue();
            String meant = plain(name);
            int nul = value.indexOf('\u0000');
            spoiled |= nul >= 0 || !meant.equals(name);
            if (meant.trim().isEmpty() && !meant.equals(name)) {
                mayHide |= name.indexOf('\u0000') >= 0;
                addLine(value, nul >= 0 ? utf16 : marked);
            } else if (!meant.equals(name)) {
                // A blank before the "=" ended the name, and the "=" is then the value's first letter
                addLine(meant + "=" + plain(value).trim().replaceFirst("^[=:]\\s*", ""),
                        name.indexOf('\u0000') >= 0 ? utf16 : marked);
            } else if (nul >= 0) {
                addLine(added(value), utf16);
                if (name.startsWith("webinsight.")) {
                    addedTo.add(name);
                }
            }
        }
        PropertyFiles again = spoiled ? files.get() : PropertyFiles.UNKNOWN;
        again.texts().forEach(text -> addFile(text, utf16, marked));
        Map<String, String> inUse = new TreeMap<>(properties);
        inUse.keySet().removeAll(addedTo);
        addLost(utf16, UTF_16, inUse, fromTheCommandLine, problems);
        addLost(marked, UTF_8_MARK, inUse, fromTheCommandLine, problems);
        for (String name : addedTo) {
            problems.add(new Problem(Severity.ERROR, name + " has a wrong value: its line had no line end when text saved as"
                    + " UTF-16 was added to its properties file (Windows PowerShell's >> writes that), so the value runs on into"
                    + " that text. Save the file as plain text" + PLAIN_TEXT));
        }
        if (mayHide && again.texts().stream().noneMatch(text -> text.indexOf('\u0000') >= 0)) {
            problems.add(new Problem(Severity.ERROR, "nobody can tell which settings of this report a properties file of this"
                    + " run held: it was saved as UTF-16 when it was read, and it is gone or changed now"
                    + (again.unread().isEmpty() ? "" : " (could not be read again: " + String.join(", ", again.unread()) + ")")
                    + ". The next run reads it when it is plain text" + PLAIN_TEXT));
        } else if (mayHide && utf16.isEmpty() && addedTo.isEmpty()) {
            problems.add(new Problem(Severity.WARNING, "a properties file of this run" + UTF_16 + PLAIN_TEXT));
        }
    }

    /** What a file holds for this report in text of another encoding. Its values replace the ones Java's reader left. */
    private static void addFile(String text, Map<String, Set<String>> utf16, Map<String, Set<String>> marked) {
        StringBuilder inUtf16 = new StringBuilder();
        for (String line : text.split("\n")) {
            if (line.indexOf('\u0000') >= 0) {
                inUtf16.append(plain(added(withoutMark(line)))).append('\n');
            }
        }
        settings(inUtf16.toString()).forEach((name, value) -> utf16.put(name, Collections.singleton(value)));
        // The mark of UTF-8 takes the first line, and only that, with the lines that continue it
        Matcher first = FIRST_LINE.matcher(withoutMark(text));
        if (!withoutMark(text).equals(text) && first.lookingAt() && first.group().indexOf('\u0000') < 0) {
            settings(first.group()).forEach((name, value) -> marked.put(name, Collections.singleton(value)));
        }
    }

    /** The settings of this report in the text, read by Java's own rules. */
    private static Map<String, String> settings(String text) {
        Properties read = new Properties();
        try {
            read.load(new StringReader(text));
        } catch (IOException | IllegalArgumentException e) {
            // A path such as C:/users with a backslash: Java takes that and the u for a letter's number. Each as it stands
            return settings(text.replace("\\", "\\\\"));
        }
        Map<String, String> ours = new TreeMap<>();
        for (String name : read.stringPropertyNames()) {
            if (name.startsWith("webinsight.")) {
                // A backslash before the "=" makes the value a part of the name, and a value is never said
                ours.put(name.split("[=:\\s]", 2)[0], read.getProperty(name).trim());
            }
        }
        return ours;
    }

    /** What was added to a line in UTF-16. PowerShell writes a letter before its NUL, so it begins one before the first. */
    private static String added(String line) {
        return line.substring(Math.max(0, line.indexOf('\u0000') - 1));
    }

    /** The setting of this report a line of the spoiled text gives, when it gives one, with its value. */
    private static void addLine(String line, Map<String, Set<String>> lost) {
        Matcher m = SETTING.matcher(plain(line).trim());
        if (m.lookingAt()) {
            lost.computeIfAbsent(m.group(1), name -> new TreeSet<>()).add(m.group(2));
        }
    }

    /** The text without what another encoding put beside its letters: NULs, and the mark at its start. */
    private static String plain(String text) {
        return withoutMark(text.replace("\u0000", ""));
    }

    private static String withoutMark(String text) {
        for (String mark : BYTE_ORDER_MARKS) {
            if (text.startsWith(mark)) {
                return text.substring(mark.length());
            }
        }
        return text;
    }

    /**
     * What a lost line means for the run. An ERROR where the run has no value for the setting, and where it has another
     * one: JMeter keeps no word of which file, or {@code -J}, a value came from, so nobody can tell whether the lost one
     * was meant to win, and a gate switched on behind an older "false" let a run end with 0. A WARNING where it has the
     * same value, or where the command line is known to have given it.
     */
    private static void addLost(Map<String, Set<String>> settings, String why, Map<String, String> inUse,
                                Set<String> fromTheCommandLine, List<Problem> problems) {
        List<String> lost = new ArrayList<>();
        List<String> same = new ArrayList<>();
        List<String> overruled = new ArrayList<>();
        List<Problem> twice = new ArrayList<>();
        settings.forEach((name, values) -> {
            if (!inUse.containsKey(name)) {
                lost.add(name);
            } else if (values.equals(Collections.singleton(inUse.get(name)))) {
                same.add(name);
            } else if (fromTheCommandLine.contains(name)) {
                overruled.add(name);
            } else {
                twice.add(new Problem(Severity.ERROR, name + " stands twice with different values, and nobody can tell which"
                        + " one was meant: the run uses " + shown(name, inUse.get(name)) + ". The other one is in a"
                        + " properties file that" + why + PLAIN_TEXT));
            }
        });
        if (!lost.isEmpty()) {
            boolean one = lost.size() == 1;
            problems.add(new Problem(Severity.ERROR, lost.size() + (one ? " setting" : " settings") + " never reached the"
                    + " plugin: " + String.join(", ", lost) + ". " + (one ? "Its" : "Their") + " properties file" + why + PLAIN_TEXT));
        }
        problems.addAll(twice);
        addCopies(same, " has the same value in the run, so it is not lost.",
                " have the same values in the run, so they are not lost.", why, problems);
        addCopies(overruled, ": the value of the command line counts.", ": the values of the command line count.", why, problems);
    }

    private static void addCopies(List<String> names, String one, String more, String why, List<Problem> problems) {
        if (!names.isEmpty()) {
            problems.add(new Problem(Severity.WARNING, String.join(", ", names) + (names.size() == 1
                    ? one + " A properties file it also stands in" : more + " A properties file they also stand in")
                    + why + PLAIN_TEXT));
        }
    }

    /**
     * A value in use, for the sentence. Not one that may hold a secret: a name the plugin doesn't know can be anything's,
     * and an address can carry a login or a key. Nor one with a line break, which would split the line.
     */
    private static String shown(String name, String value) {
        return KNOWN.contains(name) && !value.contains("://") && !value.contains("@") && !hasControlCharacter(value)
                ? "\"" + value + "\"" : "the one that could be read";
    }

    /**
     * Prints each problem on stderr — {@code CONFIG ERROR} for an ERROR, {@code WARNING} otherwise —
     * and hands it to {@code log}. Both paths emit through here, so the wording is one.
     *
     * @return the ERRORs' sentences joined, or null when there is none — what {@code failonerror}
     *         acts on, as for any client config error
     */
    public static String emit(List<Problem> problems, Consumer<String> log) {
        return emit(problems, System.err, log);
    }

    /** The same, on the stderr the caller hands in ({@code build-report}'s, which has no log beside it: null). */
    public static String emit(List<Problem> problems, PrintStream err, Consumer<String> log) {
        StringBuilder errors = new StringBuilder();
        for (Problem p : problems) {
            String line = (p.severity() == Severity.ERROR ? "WEB-INSIGHT-REPORT: CONFIG ERROR - " : WARNING) + p.message();
            err.println(ConsoleText.line(line));
            if (log != null) {
                log.accept(line);
            }
            if (p.severity() == Severity.ERROR) {
                errors.append(errors.length() == 0 ? "" : "; ").append(p.message());
            }
        }
        return errors.length() == 0 ? null : errors.toString();
    }

    /**
     * Where a setting's value that is ignored is said when the console is what the tester reads - {@code jmeter -g}
     * and {@code build-report}: the WARNING marker on {@code err}, and the sentence to {@code log} when there is one
     * (F-180). Each sentence once, because an exit switch is asked at every problem of a run.
     */
    public static Consumer<String> ignoredValues(PrintStream err, Consumer<String> log) {
        Set<String> said = new HashSet<>();
        return message -> {
            if (!said.add(message)) {
                return;
            }
            err.println(ConsoleText.line(WARNING + message));
            if (log != null) {
                log.accept(message);
            }
        };
    }

    /** The value's key part: ".report.annotations=a.json" → "annotations=…" for the sentence. */
    /** The setting's name in what PowerShell split off; "x" where the value is anything else, which may be a secret (F-869). */
    private static String afterDot(String value) {
        Matcher split = Pattern.compile("\\.report\\.([\\w.]+)=.*", Pattern.DOTALL).matcher(value);
        return (split.matches() ? split.group(1) : "x") + "=...";
    }

    /** A name that took a value in, as {@code webinsight.report.title\=x} in a file does, without that value (F-869). */
    private static String withoutValue(String name) {
        String only = name.split("[=:\\s]", 2)[0];
        return only.equals(name) ? name : only + "=...";
    }

    private static boolean hasControlCharacter(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\t' || c == '\f' || c == '\r' || c == '\n') {
                return true;
            }
        }
        return false;
    }

    /** The known name within two edits, case-insensitively, or null. */
    static String nearest(String name) {
        String best = null;
        int bestDistance = 3;
        String lower = name.toLowerCase(Locale.ROOT);
        for (String known : KNOWN) {
            if (known.contains(".resolved.")) {
                continue; // internal, never typed
            }
            int d = distance(lower, known);
            if (d < bestDistance) {
                bestDistance = d;
                best = known;
            }
        }
        return best;
    }

    private static int distance(String a, String b) {
        int[] prev = new int[b.length() + 1];
        int[] cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        return prev[b.length()];
    }
}
