package com.jmeterwebinsightreport.core.parser;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * How the JMeter that reads a results file writes one: its encoding ({@code _file_encoding}), the character between two
 * fields ({@code jmeter.save.saveservice.default_delimiter}) and its columns, for a file that was saved without the row that
 * names them ({@code print_field_names=false}). JMeter's own HTML report reads a file by the same three (F-279, F-293, F-295).
 */
public final class ResultsFileFormat {

    /** JMeter's defaults, for a file read where no JMeter runs: it is refused when no row names its columns. */
    public static final ResultsFileFormat JMETER_DEFAULT = new ResultsFileFormat(StandardCharsets.UTF_8, ',', List.of());

    private final Charset encoding;
    private final char delimiter;
    private final List<String> columns;

    /** @param columns the names of the columns in their order, the {@code sample_variables} last; empty when they aren't known */
    public ResultsFileFormat(Charset encoding, char delimiter, List<String> columns) {
        this.encoding = encoding;
        this.delimiter = delimiter;
        this.columns = List.copyOf(columns);
    }

    public Charset encoding() {
        return encoding;
    }

    public char delimiter() {
        return delimiter;
    }

    public List<String> columns() {
        return columns;
    }

    /** The same for a file that has to name its columns itself: a baseline may be another JMeter's. */
    public ResultsFileFormat withoutColumns() {
        return new ResultsFileFormat(encoding, delimiter, List.of());
    }
}
