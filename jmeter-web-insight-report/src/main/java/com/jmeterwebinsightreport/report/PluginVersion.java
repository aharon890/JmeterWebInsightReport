package com.jmeterwebinsightreport.report;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/**
 * The plugin's own version, as Maven wrote it into the JAR, read once (spec 012, F-033): the CI/CD JSON's
 * {@code generator}, the JUnit {@code webinsight.version} property, the page footer and {@code print-asserts}'s
 * {@code producer} all name it. "unknown" where there is none, as in the classes a unit test runs from.
 */
public final class PluginVersion {

    /** The artifact's name, the one {@code print-asserts} has always written as its producer. */
    public static final String NAME = "jmeter-web-insight-report";

    private static final String POM_PROPERTIES =
            "/META-INF/maven/com.jmeterwebinsightreport/jmeter-web-insight-report/pom.properties";

    private static final String VERSION = read();

    private PluginVersion() {
    }

    /** The version, e.g. {@code 5.2.0}; "unknown" when the JAR carries none. */
    public static String get() {
        return VERSION;
    }

    private static String read() {
        try (InputStream in = PluginVersion.class.getResourceAsStream(POM_PROPERTIES)) {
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
