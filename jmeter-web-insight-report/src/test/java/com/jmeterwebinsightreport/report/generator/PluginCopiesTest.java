package com.jmeterwebinsightreport.report.generator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** F-712: two plugin JARs in one JMeter, where the older one runs and nothing said that there are two. */
class PluginCopiesTest {

    @TempDir
    Path dir;

    private File jar(String name, String entry) throws IOException {
        File jar = dir.resolve(name).toFile();
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar.toPath()))) {
            out.putNextEntry(new JarEntry(entry));
            out.write(1);
            out.closeEntry();
        }
        return jar;
    }

    /** A class path in this order, as JMeter makes one of lib/ext sorted by name. */
    private static String problem(File... jars) throws Exception {
        URL[] urls = new URL[jars.length];
        for (int i = 0; i < jars.length; i++) {
            urls[i] = jars[i].toURI().toURL();
        }
        try (URLClassLoader classPath = new URLClassLoader(urls, null)) {
            return PluginCopies.problem(classPath, "5.3.0");
        }
    }

    @Test
    void theCopyThatRunsAndTheOthersAreNamed() throws Exception {
        File older = jar("jmeter-web-insight-report-5.3.0.jar", PluginCopies.IN_EVERY_COPY);
        File newer = jar("jmeter-web-insight-report-5.4.0.jar", PluginCopies.IN_EVERY_COPY);
        File renamed = jar("plugin.jar", PluginCopies.IN_EVERY_COPY);
        assertEquals("more than one copy of this plugin is in JMeter. This run uses " + older + " (version 5.3.0); also there: "
                        + newer + ", " + renamed + ". Remove the copies you do not want and start JMeter again",
                problem(older, jar("another-plugin.jar", "org/example/Other.class"), newer, renamed));
    }

    @Test
    void oneCopyIsNoProblem() throws Exception {
        File only = jar("jmeter-web-insight-report-5.3.0.jar", PluginCopies.IN_EVERY_COPY);
        assertNull(problem(only, jar("another-plugin.jar", "org/example/Other.class")));
        assertNull(problem(only, only), "one JAR that is on the class path twice");
    }

    /** As with search_paths=../lib/ext. Called two copies, who removed "the other" had none left. */
    @Test
    void oneJarInTwoSpellingsOfItsPathIsOneCopy() throws Exception {
        File only = jar("jmeter-web-insight-report-5.3.0.jar", PluginCopies.IN_EVERY_COPY);
        Files.createDirectory(dir.resolve("bin"));
        File typed = new File(dir.toFile(), "bin/../" + only.getName());
        assertNull(problem(only, typed));
        assertNull(problem(typed, only));

        File newer = jar("jmeter-web-insight-report-5.4.0.jar", PluginCopies.IN_EVERY_COPY);
        assertEquals("more than one copy of this plugin is in JMeter. This run uses " + only + " (version 5.3.0); also there: "
                + newer + ". Remove the copies you do not want and start JMeter again", problem(only, typed, newer));
    }

    /** The name is written out, so a listener that moves would switch the check off without a word. */
    @Test
    void theClassEveryCopyHasIsTheListener() {
        assertNotNull(PluginCopies.class.getClassLoader().getResource(PluginCopies.IN_EVERY_COPY));
    }
}
