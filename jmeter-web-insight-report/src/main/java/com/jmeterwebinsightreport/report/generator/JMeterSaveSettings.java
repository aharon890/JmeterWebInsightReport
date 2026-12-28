package com.jmeterwebinsightreport.report.generator;

import com.jmeterwebinsightreport.core.parser.ResultsFileFormat;
import org.apache.jmeter.report.core.SampleMetadata;
import org.apache.jmeter.samplers.SampleEvent;
import org.apache.jmeter.samplers.SampleSaveConfiguration;
import org.apache.jmeter.save.SaveService;
import org.apache.jmeter.util.JMeterUtils;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * How the JMeter this runs in saves results, asked of JMeter's own classes, as its HTML report asks them
 * ({@code CsvSampleReader}): a results file is then read by the settings it is read by there.
 */
public final class JMeterSaveSettings {

    private JMeterSaveSettings() {
    }

    /** JMeter's defaults where no JMeter runs ({@code build-report}). */
    public static ResultsFileFormat resultsFile() throws IOException {
        try {
            SampleMetadata saved = new SampleMetadata(SampleSaveConfiguration.staticConfig());
            List<String> columns = new ArrayList<>();
            for (int i = 0; i < saved.getColumnCount(); i++) {
                columns.add(saved.getColumnName(i));
            }
            String variables = JMeterUtils.getProperty(SampleEvent.SAMPLE_VARIABLES);
            if (variables != null) {
                columns.addAll(List.of(variables.split(",")));
            }
            return new ResultsFileFormat(encoding(), saved.getSeparator(), columns);
        } catch (LinkageError e) {
            return ResultsFileFormat.JMETER_DEFAULT;
        }
    }

    /** {@code _file_encoding} of the file {@code saveservice_properties} names, which JMeter reads from its own folder. */
    private static Charset encoding() throws IOException {
        String name = JMeterUtils.getJMeterHome() == null ? "" : SaveService.getFileEncoding("");
        try {
            return name.isEmpty() ? StandardCharsets.UTF_8 : Charset.forName(name);
        } catch (IllegalArgumentException e) {
            throw new IOException("The results file can't be read: this Java has no encoding \"" + name
                    + "\" (_file_encoding in JMeter's saveservice.properties)", e);
        }
    }
}
