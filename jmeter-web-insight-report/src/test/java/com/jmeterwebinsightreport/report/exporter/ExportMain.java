package com.jmeterwebinsightreport.report.exporter;

import org.apache.jmeter.util.JMeterUtils;

import java.io.File;

/**
 * One report over a results file in a JVM of its own, as {@code jmeter -g} makes it: {@link RebuiltVerdictTest} starts it
 * and reads what it says and its exit code. Arguments: the results file, then any property as {@code name=value}.
 */
public final class ExportMain {

    private ExportMain() {
    }

    public static void main(String[] args) throws Exception {
        File properties = File.createTempFile("wir-export-", ".properties");
        properties.deleteOnExit();
        JMeterUtils.loadJMeterProperties(properties.getPath());
        for (int i = 1; i < args.length; i++) {
            int eq = args[i].indexOf('=');
            JMeterUtils.setProperty(args[i].substring(0, eq), args[i].substring(eq + 1));
        }
        new WebInsightDataExporter().export(null, new File(args[0]), null);
    }
}
