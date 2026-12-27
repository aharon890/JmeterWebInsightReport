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
                assertEquals(!more.endsWith("-q"), files.all(), form + more);
            }
        }
        for (String form : List.of("-p %s", "-p%s", "-p=%s", "--propfile %s", "--propfile=%s")) {
            PropertyFiles files = of(form.formatted(run) + " -g in.jtl");
            assertEquals(List.of("run", "user"), files.texts(), "in place of jmeter.properties: " + form);
            assertTrue(files.all(), form);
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
        assertTrue(files.all());
    }

    @Test
    void aFileThatIsNotFoundIsNotPassedOver() throws Exception {
        assertFalse(of("-q " + tmp.resolve("gone.properties")).all());
        assertEquals(List.of("main", "user"), of("-q " + tmp.resolve("gone.properties") + " -g in.jtl").texts());
        assertFalse(PropertyFiles.ofJMeter(null, main, user).all(), "a Java that keeps no command line");
        // JMeter passes over a user.properties that is not there, so nothing is missing
        assertTrue(PropertyFiles.ofJMeter("jmeter -g in.jtl", main, new File(main, "none")).all());
        assertTrue(PropertyFiles.ofJMeter("jmeter -g in.jtl", main, null).all());
        assertTrue(PropertyFiles.of(null, StandardCharsets.UTF_8).all(), "build-report without --properties");
    }
}
