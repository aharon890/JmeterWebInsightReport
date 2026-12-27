package com.jmeterwebinsightreport.report.generator;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which files a JMeter run read, by the command line Java keeps: no quotes in it, a blank between the arguments. */
class PropertyFilesTest {

    @TempDir
    Path tmp;
    private File main;
    private File user;

    @BeforeEach
    void theFilesJMeterAlwaysReads() throws Exception {
        main = file("jmeter.properties", "main");
        user = file("user.properties", "user");
    }

    private File file(String name, String text) throws Exception {
        Path file = tmp.resolve(name);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, text).toFile();
    }

    private PropertyFiles of(String arguments) {
        return PropertyFiles.ofJMeter("bin/ApacheJMeter.jar " + arguments, main, user);
    }

    @Test
    void everyFormOfTheOptionThatJMeterTakesLeadsToTheFile() throws Exception {
        String run = file("run.properties", "run").getPath();
        for (String form : List.of("-q %s", "-q%s", "-q=%s", "-nq %s", "--addprop %s", "--addprop=%s")) {
            for (String more : List.of("", " -l out.jtl", " -Jwebinsight.report.title=A -q")) {
                PropertyFiles files = of("-n -t plan.jmx " + form.formatted(run) + more);
                assertEquals(List.of("main", "user", "run"), files.texts(), form + more);
                assertEquals(List.of(), files.unread(), form + more);
            }
        }
        for (String form : List.of("-p %s", "-p%s", "-p=%s", "--propfile %s", "--propfile=%s")) {
            PropertyFiles files = of(form.formatted(run) + " -g in.jtl");
            assertEquals(List.of("run", "user"), files.texts(), "in place of jmeter.properties: " + form);
        }
    }

    @Test
    void aPathMayHoldBlanksAndTheOptionMayStandMoreThanOnce() throws Exception {
        String first = file("a b/run one.properties", "one").getPath();
        // A file whose name the longer one starts with is not the one that was meant
        file("a b/run", "wrong");
        String second = file("two.properties", "two").getPath();
        PropertyFiles files = of("-q " + first + " -q " + second + " -g in put.jtl -o out");
        assertEquals(List.of("main", "user", "one", "two"), files.texts());
        assertEquals(List.of(), files.unread());
    }

    /**
     * Java keeps no quotes, so a title or a folder can look like an option, and a -q file may never have been there:
     * JMeter passes over it. Such a run is not stopped: the file that is in UTF-16 was found, and says what it holds.
     */
    @Test
    void whatOnlyLooksLikeAFileThatIsGoneStopsNoRun() throws Exception {
        byte[] comment = "# checked\r\n".getBytes(StandardCharsets.UTF_16LE);
        for (File spoiled : List.of(user, main)) {
            Files.write(spoiled.toPath(), comment);
            for (String arguments : List.of("-Jwebinsight.report.title=Checkout -peak load -g r.jtl",
                    "-Jwebinsight.report.title=Nightly -quick run -g r.jtl", "-n -t load -p tests/plan.jmx",
                    "-g r.jtl -q " + tmp.resolve("gone.properties"))) {
                List<PropertyCheck.Problem> said = check(spoiled, arguments);
                assertEquals(1, said.size(), arguments + said);
                assertEquals(PropertyCheck.Severity.WARNING, said.get(0).severity(), arguments + said);
            }
            Files.writeString(spoiled.toPath(), "");
        }
    }

    /** What the check says of a run whose reader had this file, by JMeter's reader of it. */
    private List<PropertyCheck.Problem> check(File read, String arguments) throws Exception {
        java.util.Properties jmeter = new java.util.Properties();
        try (java.io.InputStream in = Files.newInputStream(read.toPath())) {
            jmeter.load(in);
        }
        return PropertyCheck.check(jmeter, () -> of(arguments));
    }

    /**
     * A listener's report is made at the end of the run, and the last run's warning asks for this very repair: the file
     * is there, and in plain text. The message says so, and names a file that is gone, but nothing that is none.
     */
    @Test
    void aFileThatWasRepairedOrDeletedDuringTheRunIsSaidToBe() throws Exception {
        byte[] spoiled = "webinsight.report.junit=true\r\n".getBytes(StandardCharsets.UTF_8);
        byte[] comment = "# nightly\r\n".getBytes(StandardCharsets.UTF_16LE);
        File file = tmp.resolve("my run.properties").toFile();
        java.util.Properties jmeter = new java.util.Properties();
        jmeter.load(new java.io.SequenceInputStream(new java.io.ByteArrayInputStream(spoiled), new java.io.ByteArrayInputStream(comment)));
        String said = "nobody can tell which settings of this report a properties file of this run held: it was saved as UTF-16"
                + " when it was read, and it is gone or changed now";
        String arguments = "-Jpassword=not-a-secret -q " + file + " -Jtoken=not-a-secret -t plan.jmx -l out.properties";
        Files.write(file.toPath(), "webinsight.report.junit=true\r\n# nightly\r\n".getBytes(StandardCharsets.UTF_8));
        List<PropertyCheck.Problem> repaired = PropertyCheck.check(jmeter, () -> of(arguments));
        assertEquals(1, repaired.size(), repaired.toString());
        assertEquals(PropertyCheck.Severity.ERROR, repaired.get(0).severity());
        assertTrue(repaired.get(0).message().startsWith(said + ". The next run reads it when it is plain text: Set-Content"),
                repaired.get(0).message());
        Files.delete(file.toPath());
        List<PropertyCheck.Problem> gone = PropertyCheck.check(jmeter, () -> of(arguments));
        assertEquals(1, gone.size(), gone.toString());
        assertTrue(gone.get(0).message().startsWith(said + " (could not be read again: run.properties). The next run reads it when it is plain"
                + " text: Set-Content"), gone.get(0).message());
        // What only looks like an option may be any text, a secret too: named is only what ends as such a file does
        List<PropertyCheck.Problem> other = PropertyCheck.check(jmeter,
                () -> of("-Jtoken=not -pa-secret -Jkey=not-a-secret.properties -q not-a-secret -Jk=secret.properties -g r.jtl"));
        assertEquals(1, other.size(), other.toString());
        assertTrue(other.get(0).message().startsWith(said + ". The next run"), other.get(0).message());
        assertFalse(gone.toString().contains("not-a-secret") || other.toString().contains("secret"), other.toString());
        // The password joined to MySQL's -p, inside another argument: the name is the last word only
        for (String between : List.of(" ", "\t", ";", ",", "=")) {
            List<PropertyCheck.Problem> joined = PropertyCheck.check(jmeter,
                    () -> of("-Jmysql.args=-u root -pnot-a-secret" + between + "client.properties"));
            assertFalse(joined.toString().contains("not-a-secret"), joined.toString());
            assertTrue(joined.get(0).message().contains(" (could not be read again: client.properties). "), joined.toString());
        }
    }

    @Test
    void aFileThatIsNotFoundIsNamedByItsLastWord() throws Exception {
        for (String gone : List.of("gone.properties", "a b/gone one.properties", "C:\\my runs\\gone.properties")) {
            for (String option : List.of("-q ", "--addprop=", "-p ")) {
                PropertyFiles files = of(option + gone + " -g in.jtl -Jx=y.properties");
                assertEquals(List.of(gone.replaceAll(".*[/\\\\ ]", "")), files.unread(), option + gone);
                assertEquals(List.of("main", "user"), files.texts(), option + gone);
            }
        }
        assertEquals(List.of("any file given with -q"), PropertyFiles.ofJMeter(null, main, user).unread(),
                "a Java that keeps no command line");
        // JMeter passes over a user.properties that is not there, so nothing is missing
        assertEquals(List.of(), PropertyFiles.ofJMeter("jmeter -g in.jtl", main, new File(main, "none")).unread());
        assertEquals(List.of(), PropertyFiles.ofJMeter("jmeter -g in.jtl", main, null).unread());
        assertEquals(List.of(), PropertyFiles.of(null, StandardCharsets.UTF_8).unread(), "build-report without --properties");
        assertEquals(List.of("gone.properties"), PropertyFiles.of(tmp.resolve("gone.properties").toFile(), StandardCharsets.UTF_8).unread());
    }
}
