package com.jmeterwebinsightreport.core.parser;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The columns of a results file and the character between its fields. They are read from its first line, and where that is a
 * sample already ({@code jmeter.save.saveservice.print_field_names=false}) from the settings of the JMeter that reads it, as
 * JMeter's own HTML report does ({@code CsvSampleReader}).
 */
final class ResultsHeader {

    private static final Logger log = LoggerFactory.getLogger(ResultsHeader.class);

    private static final String[] REQUIRED = {"timeStamp", "elapsed", "label", "responseCode", "success"};

    private final Map<String, Integer> columns;
    private final int fields;
    private final char delimiter;
    private final boolean inTheFile;

    private ResultsHeader(Map<String, Integer> columns, int fields, char delimiter, boolean inTheFile) {
        this.columns = columns;
        this.fields = fields;
        this.delimiter = delimiter;
        this.inTheFile = inTheFile;
    }

    /** @param first the file's first record, null for an empty file */
    static ResultsHeader of(String first, ResultsFileFormat format, File file) throws IOException {
        if (first == null) {
            throw new IOException("Empty JTL file: " + file);
        }
        rejectXmlJtl(first, file);
        // No column of JMeter's begins with a digit, and every sample does: with its time, or how long it took
        return Character.isDigit(first.isEmpty() ? ' ' : first.charAt(0))
                ? ofTheSettings(first, format, file) : ofTheFile(first, format, file);
    }

    private static ResultsHeader ofTheFile(String line, ResultsFileFormat format, File file) throws IOException {
        char delimiter = format.delimiter();
        Map<String, Integer> columns = positions(JtlParser.parseCsvLine(line, delimiter));
        if (firstMissing(columns) != null) {
            // Saved with another delimiter than this JMeter's: the one between the names, as JMeter takes it
            char between = afterTheFirstName(line, delimiter);
            Map<String, Integer> others = positions(JtlParser.parseCsvLine(line, between));
            if (others.size() > columns.size()) {
                delimiter = between;
                columns = others;
            }
        }
        String missing = firstMissing(columns);
        if (missing != null) {
            throw new IOException("Missing required JTL column: " + missing);
        }
        if (delimiter != format.delimiter()) {
            log.warn("{} is read with the delimiter '{}' of its header row, where jmeter.save.saveservice.default_delimiter is '{}'",
                    file.getName(), delimiter, format.delimiter());
        }
        return new ResultsHeader(columns, columns.size(), delimiter, true);
    }

    private static ResultsHeader ofTheSettings(String row, ResultsFileFormat format, File file) throws IOException {
        List<String> names = format.columns();
        if (names.isEmpty()) {
            throw new IOException("Missing required JTL column: timeStamp (" + file.getName() + " has no header row;"
                    + " jmeter.save.saveservice.print_field_names=true writes one)");
        }
        String wrote = String.join(String.valueOf(format.delimiter()), names);
        int found = JtlParser.parseCsvLine(row, format.delimiter()).length;
        if (found != names.size()) {
            throw new IOException(file.getName() + " has no header row, and its rows are not what this JMeter saves: "
                    + found + (found == 1 ? " field" : " fields") + " where its settings write " + names.size() + " (" + wrote
                    + "). Give it the jmeter.save.saveservice.* settings the file was saved with, or save the file with"
                    + " print_field_names=true");
        }
        Map<String, Integer> columns = positions(names.toArray(new String[0]));
        String missing = firstMissing(columns);
        if (missing != null) {
            throw new IOException("Missing required JTL column: " + missing);
        }
        log.warn("{} has no header row: its columns are taken from this JMeter's jmeter.save.saveservice.* settings ({})",
                file.getName(), wrote);
        return new ResultsHeader(columns, names.size(), format.delimiter(), false);
    }

    /** Where each column is, by its name. */
    Map<String, Integer> columns() {
        return columns;
    }

    /** How many fields a record has at least. */
    int fields() {
        return fields;
    }

    /** Whether the file's first line is the header, not a sample. */
    boolean isInTheFile() {
        return inTheFile;
    }

    char delimiter() {
        return delimiter;
    }

    String[] split(String record) {
        return JtlParser.parseCsvLine(record, delimiter);
    }

    private static Map<String, Integer> positions(String[] names) {
        Map<String, Integer> map = new LinkedHashMap<>();
        for (int i = 0; i < names.length; i++) {
            map.put(names[i].trim(), i);
        }
        return map;
    }

    private static String firstMissing(Map<String, Integer> columns) {
        for (String name : REQUIRED) {
            if (!columns.containsKey(name)) {
                return name;
            }
        }
        return null;
    }

    /** The first character that is none of a name's, or the given one when there is none. */
    private static char afterTheFirstName(String line, char otherwise) {
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (!Character.isLetterOrDigit(c) && c != '_') {
                return c;
            }
        }
        return otherwise;
    }

    /**
     * JMeter can also write results as XML. That yields nonsense headers and then a
     * misleading "Missing required JTL column" error, so name the real problem instead.
     */
    private static void rejectXmlJtl(String first, File file) throws IOException {
        if (first.trim().startsWith("<")) {
            throw new IOException("XML-format JTL is not supported: " + file.getName()
                    + ". Re-run with jmeter.save.saveservice.output_format=csv, "
                    + "or convert the file to CSV.");
        }
    }
}
