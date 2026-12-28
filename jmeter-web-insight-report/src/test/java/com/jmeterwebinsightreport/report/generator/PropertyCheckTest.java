package com.jmeterwebinsightreport.report.generator;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Settings that reach JMeter under a name nothing reads. Each case is one seen in a real run.
 */
class PropertyCheckTest {

    private static List<PropertyCheck.Problem> check(String... nameValue) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < nameValue.length; i += 2) {
            m.put(nameValue[i], nameValue[i + 1]);
        }
        return PropertyCheck.check(m);
    }

    @Test
    void thePowerShellSplitIsAConfigErrorThatNamesTheFix() {
        // jmeter.log of the run that found it: "Setting JMeter property: webinsight=.report.annotations=a.json"
        List<PropertyCheck.Problem> p = check("webinsight", ".report.annotations=report-annotations.json");
        assertEquals(1, p.size());
        assertEquals(PropertyCheck.Severity.ERROR, p.get(0).severity());
        String m = p.get(0).message();
        assertTrue(m.contains("PowerShell"), m);
        assertTrue(m.contains("-Jwebinsight.report.annotations=..."), m);
        // F-834: in double quotes PowerShell takes everything after a dollar sign out, ${timestamp} included
        assertTrue(m.contains("('-Jwebinsight.report.annotations=a.json'; in double quotes PowerShell empties ${timestamp})"), m);
        assertFalse(m.contains("(\"-J"), m);
        assertTrue(m.contains("-q run.properties, which works in every shell"), m);
        assertFalse(m.contains("report-annotations.json"), m);
    }

    /** F-869: a build's log is read by many, and what was typed in the wrong place may be a secret: the name is said, never the value. */
    @Test
    void aValueInTheWrongPlaceIsNeverRepeated() {
        String[][] typed = {
                {"webinsight", "https://user:made-up-token@host/x", "-Jwebinsight.report.x=..."},
                {"webinsight", "https://user:made-up-token=1@host/x", "-Jwebinsight.report.x=..."},
                {"webinsight", ".report.title=made-up-token", "-Jwebinsight.report.title=..."},
                {"webinsight.report.titel=made-up-token", "", "property webinsight.report.titel=... is not one"},
                {"webinsight.report.titel made-up-token", "", "property webinsight.report.titel ... is not one"},
                {"webinsight.report.titel=made-up-token", "", "did you mean webinsight.report.title?"}};
        assertAll(Arrays.stream(typed).map(t -> () -> {
            List<PropertyCheck.Problem> p = check(t[0], t[1]);
            assertFalse(p.toString().contains("made-up-token"), p.toString());
            assertEquals(1, p.size(), t[0]);
            assertTrue(p.get(0).message().contains(t[2]), p.get(0).message());
        }));
    }

    /** Windows PowerShell splits every setting at its first dot, the few that are not webinsight.report.* too. */
    @Test
    void everySettingThatPowerShellSplitsIsNamed() {
        assertAll(PropertyCheck.KNOWN.stream().filter(name -> !name.contains(".resolved.")).map(name -> () -> {
            String m = check("webinsight", name.substring("webinsight".length()) + "=20").get(0).message();
            assertTrue(m.contains("unquoted -J" + name + "=...: it splits"), m);
        }));
    }

    /**
     * What a file with these bytes says: read as JMeter's -q reads it, a byte a character, and as build-report does, as
     * UTF-8. The two must say the same.
     */
    private static List<PropertyCheck.Problem> checkFile(byte[]... parts) throws Exception {
        return checkFileBeside(new java.util.Properties(), parts);
    }

    /** The same, with settings the run was given another way: -J, or --property. */
    private static List<PropertyCheck.Problem> checkFileBeside(java.util.Properties given, byte[]... parts) throws Exception {
        return checkFileBeside(given, true, parts);
    }

    /** And with a file that is there to be read again, or not. */
    private static List<PropertyCheck.Problem> checkFileBeside(java.util.Properties given, boolean found, byte[]... parts)
            throws Exception {
        java.io.ByteArrayOutputStream file = new java.io.ByteArrayOutputStream();
        for (byte[] part : parts) {
            file.write(part);
        }
        java.util.Properties jmeter = new java.util.Properties();
        jmeter.load(new java.io.ByteArrayInputStream(file.toByteArray()));
        jmeter.putAll(given);
        java.util.Properties buildReport = new java.util.Properties();
        buildReport.load(new java.io.InputStreamReader(new java.io.ByteArrayInputStream(file.toByteArray()),
                java.nio.charset.StandardCharsets.UTF_8));
        buildReport.putAll(given);
        List<PropertyCheck.Problem> said = PropertyCheck.check(jmeter, () -> again(file.toByteArray(), ISO, found));
        assertEquals(said.toString(), PropertyCheck.check(buildReport,
                () -> again(file.toByteArray(), java.nio.charset.StandardCharsets.UTF_8, found)).toString());
        return said;
    }

    private static PropertyFiles again(byte[] file, java.nio.charset.Charset charset, boolean found) {
        return found ? new PropertyFiles(List.of(new String(file, charset)), List.of()) : PropertyFiles.UNKNOWN;
    }

    private static final java.nio.charset.Charset ISO = java.nio.charset.StandardCharsets.ISO_8859_1;
    private static final java.nio.charset.Charset ASCII = java.nio.charset.StandardCharsets.US_ASCII;
    private static final java.nio.charset.Charset LE = java.nio.charset.StandardCharsets.UTF_16LE;
    private static final java.nio.charset.Charset BE = java.nio.charset.StandardCharsets.UTF_16BE;
    private static final byte[] LE_MARK = {(byte) 0xFF, (byte) 0xFE};
    private static final byte[] BE_MARK = {(byte) 0xFE, (byte) 0xFF};
    private static final byte[] UTF8_MARK = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};

    private static void assertSaid(PropertyCheck.Severity severity, String start, PropertyCheck.Problem p) {
        assertEquals(severity, p.severity(), p.toString());
        assertTrue(p.message().startsWith(start), p.message());
        assertFalse(p.message().contains("not-a-secret"), "a value may be a secret: " + p.message());
        assertFalse(p.message().indexOf('\0') >= 0, p.message());
        assertTrue(p.message().endsWith("Set-Content -Encoding ascii in PowerShell, ANSI in Notepad, UTF-8 without BOM in an"
                + " editor that offers it. Write a letter that is not plain English as \\u and its number, such as \\u00DC for"
                + " a U with two dots: typed as it is, it can be lost"), p.message());
    }

    /**
     * PowerShell's >> onto a good file whose last line has no line end: the first line added joins that line's value, so
     * no name shows its loss. With failonassert there, a run that must fail ended with 0.
     */
    @Test
    void aLineThatUtf16TextWasAddedToIsAConfigErrorAndSoIsWhatWasAdded() throws Exception {
        String good = "webinsight.report.junit=true\r\nwebinsight.report.title=not-a-secret";
        String first = "1 setting never reached the plugin: webinsight.report.failonassert. Its properties file holds text saved as UTF-16";
        String title = "webinsight.report.title has a wrong value: ";
        for (byte[][] added : new byte[][][] {
                {"webinsight.report.failonassert=true\r\n".getBytes(LE)},
                {LE_MARK, "webinsight.report.failonassert = true".getBytes(LE)},
                {"  webinsight.report.failonassert:true\n".getBytes(LE)}}) {
            byte[] last = added.length == 1 ? new byte[0] : added[1];
            List<PropertyCheck.Problem> p = checkFile(good.getBytes(ASCII), added[0], last);
            assertEquals(2, p.size(), p.toString());
            assertSaid(PropertyCheck.Severity.ERROR, first, p.get(0));
            assertSaid(PropertyCheck.Severity.ERROR, title, p.get(1));
        }
        // Two lines added: the second one's own name shows it
        List<PropertyCheck.Problem> two = checkFile(good.getBytes(ASCII), TWO_SETTINGS.getBytes(LE));
        assertEquals(2, two.size(), two.toString());
        assertSaid(PropertyCheck.Severity.ERROR, "2 settings never reached the plugin: webinsight.report.annotations,"
                + " webinsight.report.failonassert. Their", two.get(0));
        // After another tool's line only what was added is this report's to say
        List<PropertyCheck.Problem> other = checkFile("jmeter.save.saveservice.output_format=csv".getBytes(ASCII),
                "webinsight.report.failonassert=true\r\n".getBytes(LE));
        assertEquals(1, other.size(), other.toString());
        assertSaid(PropertyCheck.Severity.ERROR, first, other.get(0));
        // Something else added, or UTF-16 the other way round: the value is wrong all the same, and only that is said
        for (byte[] added : new byte[][] {"#webinsight.report.title=x\r\n".getBytes(LE),
                "jmeter.reportgenerator.exporter.webinsight.classname=x\r\n".getBytes(LE),
                "webinsight.report.failonassert=true\r\n".getBytes(BE)}) {
            List<PropertyCheck.Problem> p = checkFile(good.getBytes(ASCII), added);
            assertEquals(1, p.size(), p.toString());
            assertSaid(PropertyCheck.Severity.ERROR, title, p.get(0));
        }
    }

    /** A blank before a name ends an empty one, so the lost name stands in the value. */
    @Test
    void anIndentedSettingOfAFileInAnotherEncodingIsAConfigError() throws Exception {
        String indented = "  webinsight.report.annotations = not-a-secret.json";
        for (byte[][] file : new byte[][][] {
                {LE_MARK, indented.getBytes(LE)}, {LE_MARK, (indented + "\r\n").getBytes(LE)},
                {BE_MARK, indented.getBytes(BE)}, {"jmeter.x=1\r\n".getBytes(ASCII), indented.getBytes(LE)}}) {
            List<PropertyCheck.Problem> p = checkFile(file);
            assertEquals(1, p.size(), p.toString());
            assertSaid(PropertyCheck.Severity.ERROR, "1 setting never reached the plugin: webinsight.report.annotations."
                    + " Its properties file holds text saved as UTF-16", p.get(0));
        }
        List<PropertyCheck.Problem> marked = checkFile(UTF8_MARK, indented.getBytes(ASCII));
        assertEquals(1, marked.size(), marked.toString());
        assertSaid(PropertyCheck.Severity.ERROR, "1 setting never reached the plugin: webinsight.report.annotations. Its"
                + " properties file is saved as UTF-8 with a byte order mark", marked.get(0));
    }

    private static final String INDENTED = "  webinsight.report.annotations = not-a-secret.json\r\n"
            + "\twebinsight.report.failonassert=true\r\n";

    /**
     * Java gives every indented line of UTF-16 the same empty name, and each overwrites the last: of these files it keeps
     * one setting or none. Read again, each file names them all.
     */
    @Test
    void theIndentedSettingsOfAFileInUtf16AreAllNamed() throws Exception {
        String two = "2 settings never reached the plugin: webinsight.report.annotations, webinsight.report.failonassert."
                + " Their properties file holds text saved as UTF-16";
        for (String before : new String[] {"", "summariser.name=nightly\r\n", "    # the settings of the night\r\n", "\r\n"}) {
            for (String after : new String[] {"", "\r\n", "summariser.name=nightly\r\n"}) {
                String text = before + INDENTED + after;
                for (byte[][] file : new byte[][][] {{LE_MARK, text.getBytes(LE)}, {BE_MARK, text.getBytes(BE)},
                        {"jmeter.x=1\r\n".getBytes(ASCII), text.getBytes(LE)}}) {
                    List<PropertyCheck.Problem> p = checkFile(file);
                    assertEquals(1, p.size(), text + p);
                    assertSaid(PropertyCheck.Severity.ERROR, two, p.get(0));
                }
            }
        }
        // One of them in a value: the added text begins behind it
        List<PropertyCheck.Problem> added = checkFile("jmeter.x=1".getBytes(ASCII), INDENTED.getBytes(LE));
        assertEquals(1, added.size(), added.toString());
        assertSaid(PropertyCheck.Severity.ERROR, two, added.get(0));
    }

    /** A gate switched on again on an indented line, behind an older "false": nothing was said of it but a WARNING. */
    @Test
    void theValueOfAnIndentedSettingIsComparedToo() throws Exception {
        java.util.Properties given = new java.util.Properties();
        given.setProperty(FAIL_ON_ASSERT, "false");
        List<PropertyCheck.Problem> p = checkFileBeside(given, LE_MARK, ("# run\r\n  " + FAIL_ON_ASSERT + "=true\r\n").getBytes(LE));
        assertEquals(1, p.size(), p.toString());
        assertSaid(PropertyCheck.Severity.ERROR, FAIL_ON_ASSERT + " stands twice with different values", p.get(0));
        given.setProperty(FAIL_ON_ASSERT, "true");
        p = checkFileBeside(given, LE_MARK, ("# run\r\n  " + FAIL_ON_ASSERT + "=true\r\n").getBytes(LE));
        assertEquals(1, p.size(), p.toString());
        assertSaid(PropertyCheck.Severity.WARNING, FAIL_ON_ASSERT + " has the same value in the run", p.get(0));
        // Java takes the backslashes of a Windows path out of UTF-16, so the same path looked like another one
        given.setProperty("webinsight.report.annotations", "C:\\runs\\rules.json");
        for (String path : new String[] {"C:\\\\runs\\\\rules.json", "C\\:\\\\runs\\\\rules.json"}) {
            p = checkFileBeside(given, LE_MARK, ("webinsight.report.annotations=" + path + "\r\n").getBytes(LE));
            assertEquals(1, p.size(), p.toString());
            assertSaid(PropertyCheck.Severity.WARNING, "webinsight.report.annotations has the same value in the run", p.get(0));
        }
        // A backslash and a u that Java can't read as a letter is no reason to stop
        p = checkFile(LE_MARK, "  webinsight.report.annotations=C:\\users\\rules.json\r\n\r\n".getBytes(LE));
        assertEquals(1, p.size(), p.toString());
        assertSaid(PropertyCheck.Severity.ERROR, "1 setting never reached the plugin: webinsight.report.annotations. Its", p.get(0));
    }

    /**
     * Where the file is not there to be read again, nobody can tell what stood on its indented lines: a CONFIG ERROR,
     * beside what is known, because a WARNING would let a gate that was lost end with 0.
     */
    @Test
    void aFileInUtf16ThatIsNotFoundAgainIsAConfigError() throws Exception {
        String notFound = "nobody can tell which settings of this report a properties file of this run held: it was saved as"
                + " UTF-16 when it was read, and it is gone or changed now";
        for (String text : new String[] {"# run\r\n" + INDENTED, "summariser.name=nightly\r\n", "\r\n"}) {
            List<PropertyCheck.Problem> p = checkFileBeside(new java.util.Properties(), false, LE_MARK, text.getBytes(LE));
            assertEquals(1, p.size(), p.toString());
            assertSaid(PropertyCheck.Severity.ERROR, notFound, p.get(0));
        }
        List<PropertyCheck.Problem> p = checkFileBeside(new java.util.Properties(), false, LE_MARK, INDENTED.getBytes(LE));
        assertEquals(2, p.size(), p.toString());
        assertSaid(PropertyCheck.Severity.ERROR, "1 setting never reached the plugin: webinsight.report.annotations. Its", p.get(0));
        assertSaid(PropertyCheck.Severity.ERROR, notFound, p.get(1));
        // Every file was found and none is in UTF-16: it was changed since, and is not the one that was read
        java.util.Properties jmeter = new java.util.Properties();
        jmeter.setProperty("\0", "");
        p = PropertyCheck.check(jmeter, () -> new PropertyFiles(List.of("webinsight.report.junit=true"), List.of()));
        assertEquals(1, p.size(), p.toString());
        assertSaid(PropertyCheck.Severity.ERROR, notFound, p.get(0));
        // One of them is in UTF-16, without a setting: that explains what was read. Another one that is not there may never
        // have been, so it stops no run
        p = PropertyCheck.check(jmeter, () -> new PropertyFiles(List.of("a\0=\0b\0"), List.of("gone.properties")));
        assertEquals(1, p.size(), p.toString());
        assertSaid(PropertyCheck.Severity.WARNING, "a properties file of this run holds text saved as UTF-16", p.get(0));
        // The files are looked for only where a file is spoiled
        assertTrue(PropertyCheck.check(new java.util.Properties(), () -> {
            throw new AssertionError("no file is spoiled");
        }).isEmpty());
    }

    /** A line that ends in a backslash goes on in the next one, the first line behind a mark too. */
    @Test
    void theFirstSettingBehindAMarkIsReadWithTheLinesThatContinueIt() throws Exception {
        java.util.Properties given = new java.util.Properties();
        given.setProperty("webinsight.report.title", "Nightly run");
        for (String text : new String[] {"webinsight.report.title=Nightly run\r\n", "webinsight.report.title=Nightly \\\r\n    run\r\n",
                "webinsight.report.title=Nightly \\\n  \\\nrun\nwebinsight.report.junit=true", "webinsight.report.title=Night\\\rly run\r"}) {
            List<PropertyCheck.Problem> p = checkFileBeside(given, UTF8_MARK, text.getBytes(ASCII));
            assertEquals(1, p.size(), text + p);
            assertSaid(PropertyCheck.Severity.WARNING, "webinsight.report.title has the same value in the run", p.get(0));
        }
        // A backslash of its own ends no line, and the line after it was read
        List<PropertyCheck.Problem> p = checkFile(UTF8_MARK, "webinsight.report.baseline=C:\\\\\r\nwebinsight.report.junit=true".getBytes(ASCII));
        assertEquals(1, p.size(), p.toString());
        assertSaid(PropertyCheck.Severity.ERROR, "1 setting never reached the plugin: webinsight.report.baseline. Its", p.get(0));
        // Behind a mark Java takes a comment for a name, so the line it "continues" in is lost
        p = checkFile(UTF8_MARK, "# in C:\\runs\\\r\nwebinsight.report.junit=true".getBytes(ASCII));
        assertEquals(1, p.size(), p.toString());
        assertSaid(PropertyCheck.Severity.ERROR, "1 setting never reached the plugin: webinsight.report.junit. Its", p.get(0));
    }

    /** A backslash before the sign that ends a name makes the value a part of it: not of the name that is said. */
    @Test
    void aValueThatIsPartOfALostNameIsNotShown() throws Exception {
        for (String end : new String[] {"\\=", "\\:", "\\ "}) {
            String line = "  webinsight.report.annotations" + end + "not-a-secret.json\r\n";
            for (byte[][] file : new byte[][][] {{LE_MARK, line.getBytes(LE)}, {BE_MARK, line.getBytes(BE)}, {UTF8_MARK, line.getBytes(ASCII)}}) {
                List<PropertyCheck.Problem> p = checkFile(file);
                assertEquals(1, p.size(), end + p);
                assertSaid(PropertyCheck.Severity.ERROR, "1 setting never reached the plugin: webinsight.report.annotations. Its", p.get(0));
            }
        }
    }

    /** Two files with the mark and an indented first line: both names are the mark alone, and the second hid the first. */
    @Test
    void theFirstSettingOfEachFileWithAMarkIsNamed() throws Exception {
        String user = "  webinsight.report.failonassert=true\r\nwebinsight.report.junit=true\r\n";
        java.util.Properties jmeter = new java.util.Properties();
        List<String> texts = new java.util.ArrayList<>();
        for (String text : new String[] {user, "  # run\r\nwebinsight.report.title=A\r\n"}) {
            byte[] file = ("\uFEFF" + text).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            jmeter.load(new java.io.ByteArrayInputStream(file));
            texts.add(new String(file, ISO));
        }
        List<PropertyCheck.Problem> p = PropertyCheck.check(jmeter, () -> new PropertyFiles(texts, List.of()));
        assertEquals(1, p.size(), p.toString());
        assertSaid(PropertyCheck.Severity.ERROR, "1 setting never reached the plugin: webinsight.report.failonassert. Its"
                + " properties file is saved as UTF-8 with a byte order mark", p.get(0));
    }

    /** A file in UTF-16 with no setting of this report: said, and no error. A comment that {@code >>} added looks the same. */
    @Test
    void aFileInUtf16ThatNamesNoSettingIsAWarning() throws Exception {
        for (String text : new String[] {"# run\r\n  # webinsight.report.annotations=not-a-secret\r\n",
                "summariser.name=nightly\r\n  jmeter.save.saveservice.output_format=csv\r\n", "jmeter.save.saveservice.output_format=csv\r\n", "# checked\r\n", "\r\n"}) {
            for (byte[] bytes : new byte[][] {text.getBytes(LE), text.getBytes(BE)}) {
                List<PropertyCheck.Problem> p = checkFile(bytes.length > 1 && bytes[0] == 0 ? BE_MARK : LE_MARK, bytes);
                assertEquals(1, p.size(), p.toString());
                assertSaid(PropertyCheck.Severity.WARNING, "a properties file of this run holds text saved as UTF-16", p.get(0));
            }
        }
        assertTrue(checkFile(("# run\r\n\r\n  " + TWO_SETTINGS + "\r\n").getBytes(ASCII)).isEmpty(), "plain text says nothing");
    }

    private static final String FAIL_ON_ASSERT = "webinsight.report.failonassert";

    /** A setting the run has with the same value is not lost: its copy in the broken file fails no run. */
    @Test
    void aLostCopyWithTheValueInUseIsAWarning() throws Exception {
        java.util.Properties given = new java.util.Properties();
        given.setProperty(FAIL_ON_ASSERT, "true");
        String same = FAIL_ON_ASSERT + " has the same value in the run, so it is not lost. A properties file it also stands in ";
        for (String line : new String[] {"=true\r\n", " = true\r\n", ":true", "  true"}) {
            for (String text : new String[] {FAIL_ON_ASSERT + line, "  " + FAIL_ON_ASSERT + line}) {
                for (byte[][] file : new byte[][][] {{LE_MARK, text.getBytes(LE)}, {BE_MARK, text.getBytes(BE)}}) {
                    List<PropertyCheck.Problem> p = checkFileBeside(given, file);
                    assertEquals(1, p.size(), text + p);
                    assertSaid(PropertyCheck.Severity.WARNING, same + "holds text saved as UTF-16", p.get(0));
                }
                List<PropertyCheck.Problem> p = checkFileBeside(given, UTF8_MARK, text.getBytes(ASCII));
                assertEquals(1, p.size(), text + p);
                assertSaid(PropertyCheck.Severity.WARNING, same + "is saved as UTF-8 with a byte order mark", p.get(0));
            }
        }
    }

    /**
     * Another value is: nobody can tell which one was meant, and a gate that {@code >>} switched on behind an older
     * "false" let the run end with 0.
     */
    @Test
    void aLostValueThatIsNotTheOneInUseIsAConfigError() throws Exception {
        String twice = " stands twice with different values, and nobody can tell which one was meant: the run uses ";
        String utf16 = ". The other one is in a properties file that holds text saved as UTF-16";
        // Both in one file, the second one added by >>
        for (String[] c : new String[][] {{FAIL_ON_ASSERT, "false", "true"}, {"webinsight.report.title", "A", "B"},
                {"webinsight.report.servermetrics", "old.csv", "new.csv"}, {"webinsight.report.junit", "", "true"}}) {
            for (String equals : new String[] {"=", " = "}) {
                List<PropertyCheck.Problem> p = checkFile((c[0] + "=" + c[1] + "\r\n").getBytes(ASCII),
                        (c[0] + equals + c[2] + "\r\n").getBytes(LE));
                assertEquals(1, p.size(), p.toString());
                assertSaid(PropertyCheck.Severity.ERROR, c[0] + twice + "\"" + c[1] + "\"" + utf16, p.get(0));
            }
        }
        // One in user.properties or in -J: which of the two JMeter doesn't say
        java.util.Properties given = new java.util.Properties();
        given.setProperty(FAIL_ON_ASSERT, "false");
        for (String text : new String[] {FAIL_ON_ASSERT + "=true\r\n", "  " + FAIL_ON_ASSERT + " = true"}) {
            List<PropertyCheck.Problem> p = checkFileBeside(given, LE_MARK, text.getBytes(LE));
            assertEquals(1, p.size(), p.toString());
            assertSaid(PropertyCheck.Severity.ERROR, FAIL_ON_ASSERT + twice + "\"false\"" + utf16, p.get(0));
            p = checkFileBeside(given, UTF8_MARK, text.getBytes(ASCII));
            assertEquals(1, p.size(), p.toString());
            assertSaid(PropertyCheck.Severity.ERROR, FAIL_ON_ASSERT + twice + "\"false\". The other one is in a properties file"
                    + " that is saved as UTF-8 with a byte order mark", p.get(0));
        }
        // The value in use is not shown where it may hold a secret, or would break the line
        for (String[] c : new String[][] {{"webinsight.report.tokn", "not-a-secret"},
                {"webinsight.report.servermetrics", "https://host/a.csv?sig=not-a-secret"},
                {"webinsight.report.baseline", "me:not-a-secret@host/a.jtl"}, {"webinsight.report.annotations", "not-a-secret\\n.json"}}) {
            List<PropertyCheck.Problem> p = checkFile((c[0] + "=" + c[1] + "\r\n").getBytes(ASCII), (c[0] + "=x\r\n").getBytes(LE));
            assertSaid(PropertyCheck.Severity.ERROR, c[0] + twice + "the one that could be read" + utf16, p.get(0));
        }
    }

    /** Where the command line is known, as build-report's is, its value wins over every file: nothing to tell apart. */
    @Test
    void aValueOfTheCommandLineWinsOverALostOne() {
        java.util.Map<String, String> settings = new java.util.TreeMap<>();
        settings.put(FAIL_ON_ASSERT, "false");
        settings.put(FAIL_ON_ASSERT.replaceAll("(.)", "$1\0"), "\0t\0r\0u\0e\0");
        java.util.function.Supplier<PropertyFiles> file = () -> new PropertyFiles(List.of(FAIL_ON_ASSERT.replaceAll("(.)", "$1\0")
                + "=\0t\0r\0u\0e\0"), List.of());
        List<PropertyCheck.Problem> p = PropertyCheck.check(settings, java.util.Collections.singleton(FAIL_ON_ASSERT), file);
        assertEquals(1, p.size(), p.toString());
        assertSaid(PropertyCheck.Severity.WARNING, FAIL_ON_ASSERT + ": the value of the command line counts. A properties file"
                + " it also stands in holds text saved as UTF-16", p.get(0));
        assertEquals(PropertyCheck.Severity.ERROR, PropertyCheck.check(settings).get(0).severity());
    }

    /** A setting whose own line took the added text has no value to compare: one sentence must not deny the other. */
    @Test
    void aSettingAddedToItsOwnLineIsLostAndNotACopy() throws Exception {
        List<PropertyCheck.Problem> p = checkFile((FAIL_ON_ASSERT + "=false").getBytes(ASCII), (FAIL_ON_ASSERT + "=true\r\n").getBytes(LE));
        assertEquals(2, p.size(), p.toString());
        assertSaid(PropertyCheck.Severity.ERROR, "1 setting never reached the plugin: " + FAIL_ON_ASSERT + ". Its", p.get(0));
        assertSaid(PropertyCheck.Severity.ERROR, FAIL_ON_ASSERT + " has a wrong value: ", p.get(1));
    }

    @Test
    void ofTwoLostSettingsOnlyTheOneTheRunDoesNotHaveIsAnError() throws Exception {
        java.util.Properties given = new java.util.Properties();
        given.setProperty(FAIL_ON_ASSERT, "true");
        // What the run has no other value for is still an error
        List<PropertyCheck.Problem> p = checkFileBeside(given, LE_MARK, TWO_SETTINGS.getBytes(LE));
        assertEquals(2, p.size(), p.toString());
        assertSaid(PropertyCheck.Severity.ERROR, "1 setting never reached the plugin: webinsight.report.annotations. Its", p.get(0));
        assertSaid(PropertyCheck.Severity.WARNING, FAIL_ON_ASSERT + " has the same value", p.get(1));
    }

    private static final String TWO_SETTINGS = "webinsight.report.annotations=C:/runs/rules.json\r\n"
            + "webinsight.report.failonassert=true\r\n";

    /** F-839: PowerShell's >, >> and Out-File write UTF-16, whose names nothing reads; the run said "nothing was declared". */
    @Test
    void theSettingsOfAFileInUtf16AreAConfigErrorThatNamesThem() throws Exception {
        byte[] little = {(byte) 0xFF, (byte) 0xFE};
        byte[] big = {(byte) 0xFE, (byte) 0xFF};
        java.nio.charset.Charset le = java.nio.charset.StandardCharsets.UTF_16LE;
        java.nio.charset.Charset be = java.nio.charset.StandardCharsets.UTF_16BE;
        String said = "2 settings never reached the plugin: webinsight.report.annotations, webinsight.report.failonassert."
                + " Their properties file holds text saved as UTF-16";
        for (List<PropertyCheck.Problem> p : List.of(
                checkFile(little, TWO_SETTINGS.getBytes(le)),
                checkFile(big, TWO_SETTINGS.getBytes(be)),
                checkFile(little, ("# webinsight.report.title=x\r\n#webinsight.report.title=x\r\n\r\n" + TWO_SETTINGS).getBytes(le)),
                checkFile("jmeter.save.saveservice.output_format=csv\r\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                        TWO_SETTINGS.getBytes(le)))) {
            assertEquals(1, p.size(), p.toString());
            assertEquals(PropertyCheck.Severity.ERROR, p.get(0).severity());
            assertTrue(p.get(0).message().startsWith(said), p.get(0).message());
            assertTrue(p.get(0).message().contains("Set-Content -Encoding ascii"), p.get(0).message());
            assertFalse(p.get(0).message().contains("rules.json"), "a value may be a secret: " + p.get(0).message());
        }
        // >> onto a good file: what stood in it is read, what was added is lost
        List<PropertyCheck.Problem> added = checkFile(
                "webinsight.report.title=Checkout\r\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                "webinsight.report.failonassert=true\r\n".getBytes(le));
        assertEquals(1, added.size(), added.toString());
        assertTrue(added.get(0).message().startsWith("1 setting never reached the plugin: webinsight.report.failonassert. Its"),
                added.get(0).message());
    }

    /** The mark of UTF-8 joins the first name of the file, so that one setting is lost and the others are read. */
    @Test
    void theFirstSettingOfAFileWithAByteOrderMarkIsAConfigError() throws Exception {
        byte[] mark = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        java.nio.charset.Charset utf8 = java.nio.charset.StandardCharsets.UTF_8;
        List<PropertyCheck.Problem> p = checkFile(mark, TWO_SETTINGS.getBytes(utf8));
        assertEquals(1, p.size(), p.toString());
        assertEquals(PropertyCheck.Severity.ERROR, p.get(0).severity());
        assertTrue(p.get(0).message().startsWith("1 setting never reached the plugin: webinsight.report.annotations. Its"
                + " properties file is saved as UTF-8 with a byte order mark"), p.get(0).message());
        assertTrue(checkFile(mark, ("# run\r\n" + TWO_SETTINGS).getBytes(utf8)).isEmpty(), "a comment takes the mark");
        assertTrue(checkFile(TWO_SETTINGS.getBytes(utf8)).isEmpty(), "and without the mark all is read");
        assertTrue(checkFile(mark, "jmeter.save.saveservice.output_format=csv\r\n".getBytes(utf8)).isEmpty(), "not ours");
    }

    @Test
    void everyNameThePluginReadsIsKnownAndSaysNothing() {
        for (String name : PropertyCheck.KNOWN) {
            // A name whose value is checked too is given a good one; every other value is read as text.
            String value = MINIMUM_POINTS.equals(name) ? "10" : "x";
            assertTrue(check(name, value).isEmpty(), name);
        }
        assertTrue(check("webinsight.report.servermetrics.timezone", "UTC").isEmpty(), "a reader option");
        assertTrue(check("jmeter.save.saveservice.output_format", "csv").isEmpty(), "not ours");
    }

    @Test
    void aMisspeltReaderOptionIsAWarningWithTheOptionItMeant() {
        // The CLI flag's hyphen, and a doubled letter: both were accepted by a prefix and never read.
        List<PropertyCheck.Problem> p = check("webinsight.report.servermetrics.time-zone", "Europe/Berlin");
        assertEquals(1, p.size(), p.toString());
        assertEquals(PropertyCheck.Severity.WARNING, p.get(0).severity());
        assertTrue(p.get(0).message().startsWith("the JMeter property webinsight.report.servermetrics.time-zone is"
                + " not one the Web Insight plugin reads"), p.get(0).message());
        assertTrue(p.get(0).message().endsWith("did you mean webinsight.report.servermetrics.timezone?"),
                p.get(0).message());
        assertEquals("webinsight.report.servermetrics.step", PropertyCheck.nearest("webinsight.report.servermetrics.stepp"));
    }

    /** Spec 010: the scrape interval and the rate window are reader options -g and Rebuild hand to the collector. */
    @Test
    void theScrapeIntervalAndTheRateWindowAreKnownReaderOptions() {
        for (String name : new String[] {"webinsight.report.servermetrics.scrapeinterval",
                "webinsight.report.servermetrics.ratewindow"}) {
            assertTrue(PropertyCheck.KNOWN.contains(name), name);
            assertTrue(check(name, "30s").isEmpty(), name);
        }
    }

    /**
     * The reader options are {@code ReportRebuild.CSV_OPTIONS}, the table the in-process collection
     * reads, and {@code PropertyCheck} now takes its list from it. This still pins the result: an
     * option the collection reads and the check warns about as inert, or one the check passes and
     * nothing reads, fails here.
     */
    @Test
    void theReaderOptionsAreTheOnesTheExporterReads() throws Exception {
        List<String> read = new java.util.ArrayList<>();
        for (String[] option : com.jmeterwebinsightreport.report.exporter.ReportRebuild.CSV_OPTIONS) {
            read.add(option[0]);
        }
        assertEquals(read, PropertyCheck.SERVER_DATA_OPTIONS);
        for (String option : read) {
            assertTrue(PropertyCheck.KNOWN.contains("webinsight.report.servermetrics." + option), option);
        }
    }

    /**
     * Every {@code "webinsight.…"} string literal in either module's main sources and resources is
     * a name {@link PropertyCheck} knows, so a property read somewhere new and not added to KNOWN
     * fails here rather than printing "does nothing" on every run that sets it. Two literals are
     * not property names and are exempt by name: {@code webinsight.report.servermetrics.}, the
     * prefix the exporter concatenates with each reader option (pinned by the test above), and
     * {@code webinsight.runId}, a JUnit XML {@code <property>} the plugin writes, never reads.
     */
    @Test
    void everyPropertyNameInTheSourcesIsKnown() throws Exception {
        java.util.Set<String> exempt = new java.util.HashSet<>(java.util.Arrays.asList(
                "webinsight.report.servermetrics.", "webinsight.runId"));
        java.util.regex.Pattern literal = java.util.regex.Pattern.compile("([\"'])(webinsight\\.[a-zA-Z0-9.]+)\\1");
        java.nio.file.Path root = repoRoot();
        java.util.Set<String> unknown = new java.util.TreeSet<>();
        int scanned = 0;
        for (String module : new String[] {"jmeter-report-core", "jmeter-web-insight-report"}) {
            for (String tree : new String[] {"src/main/java", "src/main/resources"}) {
                java.nio.file.Path dir = root.resolve(module).resolve(tree);
                if (!java.nio.file.Files.isDirectory(dir)) {
                    continue;
                }
                List<java.nio.file.Path> files;
                try (java.util.stream.Stream<java.nio.file.Path> walk = java.nio.file.Files.walk(dir)) {
                    files = walk.filter(java.nio.file.Files::isRegularFile)
                            .filter(p -> p.toString().matches(".*\\.(java|js|html|properties)$"))
                            .collect(java.util.stream.Collectors.toList());
                }
                for (java.nio.file.Path file : files) {
                    String text = new String(java.nio.file.Files.readAllBytes(file), java.nio.charset.StandardCharsets.UTF_8);
                    java.util.regex.Matcher m = literal.matcher(text);
                    while (m.find()) {
                        scanned++;
                        String name = m.group(2);
                        if (!exempt.contains(name) && !PropertyCheck.KNOWN.contains(name)) {
                            unknown.add(name + " (" + root.relativize(file) + ")");
                        }
                    }
                }
            }
        }
        assertTrue(scanned > 20, "the scan found the literals it exists for: " + scanned);
        assertTrue(unknown.isEmpty(), "read by the plugin and missing from PropertyCheck.KNOWN: " + unknown);
    }

    /** The checkout's root, found above the module the test runs in. */
    private static java.nio.file.Path repoRoot() {
        java.nio.file.Path start = java.nio.file.Paths.get(System.getProperty("user.dir")).toAbsolutePath();
        for (java.nio.file.Path d = start; d != null; d = d.getParent()) {
            if (java.nio.file.Files.isDirectory(d.resolve("jmeter-report-core/src/main/java"))
                    && java.nio.file.Files.isDirectory(d.resolve("jmeter-web-insight-report/src/main/java"))) {
                return d;
            }
        }
        throw new AssertionError("no checkout above " + start + ": this test reads both modules' main sources");
    }

    @Test
    void aTypoIsAWarningWithTheNearestName() {
        List<PropertyCheck.Problem> p = check("webinsight.report.servermetric", "s.json");
        assertEquals(1, p.size());
        assertEquals(PropertyCheck.Severity.WARNING, p.get(0).severity());
        assertTrue(p.get(0).message().endsWith("did you mean webinsight.report.servermetrics?"), p.get(0).message());
        assertNull(PropertyCheck.nearest("webinsight.something.else.entirely"));
    }

    @Test
    void aBackslashMangledPathIsNamedWithTheFix() {
        // "C:\tests\run\a.json" in a -q file: Properties.load reads \t as a tab and \r as a CR.
        List<PropertyCheck.Problem> p = check("webinsight.report.annotations", "C:\tests\run\u0007.json");
        assertEquals(1, p.size(), p.toString());
        assertTrue(p.get(0).message().contains("forward slashes"), p.get(0).message());
        assertTrue(check("webinsight.report.annotations", "C:/tests/run/a.json").isEmpty());
    }

    @Test
    void theServerAssertsFileIsAKnownPathProperty() {
        // Spec 005: a name the plugin reads, and a path, so a -q file's backslashes are named as for its neighbours.
        assertTrue(check("webinsight.report.serverasserts", "C:/tests/run/server.json").isEmpty());
        assertTrue(check("webinsight.report.resolved.serverasserts", "C:/tests/run/server.json").isEmpty());
        List<PropertyCheck.Problem> p = check("webinsight.report.serverasserts", "C:\tests\run\u0007.json");
        assertEquals(1, p.size(), p.toString());
        assertTrue(p.get(0).message().contains("forward slashes"), p.get(0).message());
    }

    private static final String MINIMUM_POINTS = "webinsight.report.server.minimumpoints";

    @Test
    void theMinimumPointsPropertyIsKnownAndAValueThatIsNotAWholeNumberOfOneOrMoreIsAWarning() {
        // Spec 006, C7: absent is no minimum; a bad value is said, and ignored - never a config error.
        assertTrue(PropertyCheck.KNOWN.contains(MINIMUM_POINTS));
        for (String good : new String[] {"1", "10", " 12 "}) {
            assertTrue(check(MINIMUM_POINTS, good).isEmpty(), good);
        }
        for (String bad : new String[] {"0", "-3", "ten", "2.5", "99999999999"}) {
            List<PropertyCheck.Problem> p = check(MINIMUM_POINTS, bad);
            assertEquals(1, p.size(), bad + ": " + p);
            assertEquals(PropertyCheck.Severity.WARNING, p.get(0).severity());
            assertEquals(MINIMUM_POINTS + " = \"" + bad + "\" is not a whole number of 1 or more, so it is ignored: "
                    + "every server assert is judged on the points it has", p.get(0).message());
        }
        assertTrue(check(MINIMUM_POINTS, "").isEmpty(), "an empty value is no minimum, as an absent one is");
        assertEquals(Integer.valueOf(12), MinimumPoints.parse(" 12 "));
        assertNull(MinimumPoints.parse("0"));
        assertNull(MinimumPoints.parse(null));
    }

    @Test
    void emitReturnsTheErrorsOnlyAndNullWhenThereAreNone() {
        assertNull(PropertyCheck.emit(Collections.<PropertyCheck.Problem>emptyList(), null));
        assertNull(PropertyCheck.emit(check("webinsight.report.servermetric", "x"), null));
        assertNotNull(PropertyCheck.emit(check("webinsight", ".report.title=x"), null));
    }
}
