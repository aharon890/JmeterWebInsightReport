package com.jmeterwebinsightreport.report.generator;

import com.jmeterwebinsightreport.report.PluginVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.InvalidPathException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Says that this JMeter holds more than one copy of the plugin (F-712). JMeter takes every class from the first copy, and it
 * sorts {@code lib/ext} by name, so an older JAR left beside a new one is the one that runs: a check only the newer one knows
 * is then not made. A release from before this class cannot say it, so it speaks when the copy that runs is this one or later.
 *
 * <p>The class path is asked, not the folder: a copy may have any name ({@code plugin.jar} in a container) and lie elsewhere
 * ({@code search_paths}, {@code user.classpath}).
 */
public final class PluginCopies {

    private static final Logger log = LoggerFactory.getLogger(PluginCopies.class);

    /** In every release, because saved test plans name it. */
    static final String IN_EVERY_COPY = "com/jmeterwebinsightreport/report/listener/WebInsightReportListener.class";

    private static final AtomicBoolean ASKED = new AtomicBoolean();

    private PluginCopies() {
    }

    /** Once a JMeter: what holds more than one copy stays so until it is started again. Never throws. */
    public static void warnOnce(PrintStream err, Consumer<String> logWarning) {
        if (!ASKED.compareAndSet(false, true)) {
            return;
        }
        try {
            String problem = problem(PluginCopies.class.getClassLoader(), PluginVersion.get());
            if (problem != null) {
                PropertyCheck.ignoredValues(err, logWarning).accept(problem);
            }
        } catch (Exception | LinkageError e) {
            log.debug("Could not look for other copies of the plugin", e);
        }
    }

    /** The sentence for the tester, or null with one copy (or none, as in classes that lie in a folder). */
    static String problem(ClassLoader classPath, String version) throws IOException, URISyntaxException {
        List<File> copies = copies(classPath);
        if (copies.size() < 2) {
            return null;
        }
        return "more than one copy of this plugin is in JMeter. This run uses " + copies.get(0) + " (version " + version
                + "); also there: " + copies.stream().skip(1).map(File::toString).collect(Collectors.joining(", "))
                + ". Remove the copies you do not want and start JMeter again";
    }

    /**
     * The JARs that hold the plugin, the one whose classes are used first. JMeter resolves the path of {@code lib/ext} and takes
     * {@code search_paths} as they are typed, so one JAR can be on the class path in two spellings: it is one copy, and who
     * removed "the other" would have none.
     */
    private static List<File> copies(ClassLoader classPath) throws IOException, URISyntaxException {
        Map<File, File> jars = new LinkedHashMap<>();
        for (URL found : Collections.list(classPath.getResources(IN_EVERY_COPY))) {
            if (found.openConnection() instanceof JarURLConnection) {
                File jar = new File(((JarURLConnection) found.openConnection()).getJarFileURL().toURI());
                jars.putIfAbsent(resolved(jar), jar);
            }
        }
        return new ArrayList<>(jars.values());
    }

    /** The file itself, links followed: {@code getCanonicalFile} leaves a link as it is on Windows. */
    private static File resolved(File jar) {
        try {
            return jar.toPath().toRealPath().toFile();
        } catch (IOException | InvalidPathException e) {
            return jar.getAbsoluteFile();
        }
    }
}
