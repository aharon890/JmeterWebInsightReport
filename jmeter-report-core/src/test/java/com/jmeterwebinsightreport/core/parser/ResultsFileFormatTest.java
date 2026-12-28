package com.jmeterwebinsightreport.core.parser;

import com.jmeterwebinsightreport.core.rundata.RunSample;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A results file saved with other settings than JMeter's own, read by those settings, as JMeter's HTML report reads it: another
 * encoding (F-279), another delimiter (F-293) and no row that names the columns (F-295).
 */
class ResultsFileFormatTest {

    private static final String HEADER = "timeStamp,elapsed,label,responseCode,responseMessage,threadName,success";
    private static final List<String> COLUMNS = Arrays.asList(HEADER.split(","));
    /** Labels that are one byte a letter in ISO-8859-1, and two in UTF-8. */
    private static final String CAFE = "GET /caf\u00e9";
    private static final String KASE = "GET /K\u00e4se \u00a3";

    @TempDir
    Path folder;

    private File file(Charset encoding, String... lines) throws IOException {
        return Files.write(folder.resolve("results.jtl"), (String.join("\n", lines) + "\n").getBytes(encoding)).toFile();
    }

    private static List<RunSample> read(File file, ResultsFileFormat format) throws IOException {
        List<RunSample> samples = new ArrayList<>();
        JtlParser parser = new JtlParser();
        parser.setFormat(format);
        parser.setSampleTap(samples::add);
        parser.parse(file, "run");
        return samples;
    }

    private static List<String> names(List<RunSample> samples) {
        return samples.stream().map(s -> s.name).collect(Collectors.toList());
    }

    /** What a sample is, to compare two readings of one run. */
    private static List<String> told(List<RunSample> samples) {
        return samples.stream().map(s -> String.join("|", s.id, String.valueOf(s.parent), String.valueOf(s.kind), s.name,
                String.valueOf(s.start), String.valueOf(s.end), String.valueOf(s.elapsed), String.valueOf(s.success), s.code,
                s.message, s.user, String.valueOf(s.bytes), String.valueOf(s.threads), String.valueOf(s.topLevel)))
                .collect(Collectors.toList());
    }

    private static ResultsFileFormat with(Charset encoding) {
        return new ResultsFileFormat(encoding, ',', List.of());
    }

    private static ResultsFileFormat with(char delimiter, List<String> columns) {
        return new ResultsFileFormat(StandardCharsets.UTF_8, delimiter, columns);
    }

    private static List<String> linesOf(String recorded) throws IOException, URISyntaxException {
        return Files.readAllLines(Path.of(Objects.requireNonNull(
                ResultsFileFormatTest.class.getResource("/jtl/" + recorded)).toURI()), StandardCharsets.UTF_8);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ISO-8859-1", "windows-1252", "UTF-16", "UTF-16LE", "UTF-8"})
    void aFileIsReadInTheEncodingJMeterSavesIn(String encoding) throws IOException {
        File file = file(Charset.forName(encoding), HEADER,
                "1000,10," + CAFE + ",200,tr\u00e8s bien,\u00dcser 1-1,true", "2000,20," + KASE + ",200,OK,\u00dcser 1-1,true");

        List<RunSample> samples = read(file, with(Charset.forName(encoding)));

        assertEquals(List.of(CAFE, KASE), names(samples));
        assertEquals("tr\u00e8s bien", samples.get(0).message);
        assertEquals("\u00dcser 1-1", samples.get(0).user);
    }

    @Test
    void namesThatDifferInOneLetterStayTwoNames() throws IOException {
        // Read as UTF-8 each such letter became the same replacement character, and two requests one row
        File file = file(StandardCharsets.ISO_8859_1, HEADER, "1000,10,GET /\u00e4,200,OK,U 1-1,true",
                "2000,20,GET /\u00f6,200,OK,U 1-1,true");
        List<String> names = names(read(file, with(StandardCharsets.ISO_8859_1)));
        assertNotEquals(names.get(0), names.get(1));
    }

    @ParameterizedTest
    @ValueSource(strings = {";", "\t", "|"})
    void aFileIsReadWithTheDelimiterOfItsSettingOrOfItsHeaderRow(String between) throws IOException {
        char delimiter = between.charAt(0);
        // Values that hold a comma, the delimiter itself and a line break; a sample variable, whose name JMeter quotes
        File file = file(StandardCharsets.UTF_8, HEADER.replace(",", between) + between + "\"user-id\"",
                String.join(between, "1000", "10", "Pay, then go", "200", "OK", "U 1-1", "true", "7"),
                String.join(between, "2000", "20", "\"a" + between + "b\"", "500", "\"No\nstock\"", "U 1-1", "false", "8"));

        for (ResultsFileFormat format : List.of(with(delimiter, List.of()), ResultsFileFormat.JMETER_DEFAULT)) {
            List<RunSample> samples = read(file, format);

            assertEquals(List.of("Pay, then go", "a" + between + "b"), names(samples));
            assertEquals("No\nstock", samples.get(1).message);
            assertEquals(List.of(true, false), samples.stream().map(s -> s.success).collect(Collectors.toList()));
        }
    }

    @Test
    void aCommaFileIsReadWhereTheSettingIsAnotherDelimiter() throws IOException {
        File file = file(StandardCharsets.UTF_8, HEADER, "1000,10,GET /a;b,200,OK,U 1-1,true");
        assertEquals(List.of("GET /a;b"), names(read(file, with(';', List.of()))));
    }

    @ParameterizedTest
    @ValueSource(strings = {",", ";"})
    void aHeaderRowThatLacksAColumnIsRefusedByThatColumnsName(String between) throws IOException {
        File file = file(StandardCharsets.UTF_8, HEADER.replace("label,", "").replace(",", between),
                String.join(between, "1000", "10", "200", "OK", "U 1-1", "true"));
        assertEquals("Missing required JTL column: label",
                assertThrows(IOException.class, () -> read(file, ResultsFileFormat.JMETER_DEFAULT)).getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"valid-small", "transactions-three-levels", "transactions-one-in-another", "nesting-frame-with-pictures"})
    void aFileWithNoHeaderRowReadsAsTheSameFileWithOne(String recorded) throws IOException, URISyntaxException {
        List<String> lines = linesOf(recorded + ".jtl");
        List<String> columns = Arrays.asList(lines.get(0).split(","));
        List<RunSample> expected = read(file(StandardCharsets.UTF_8, lines.toArray(new String[0])), ResultsFileFormat.JMETER_DEFAULT);
        File rowsOnly = file(StandardCharsets.UTF_8, lines.subList(1, lines.size()).toArray(new String[0]));

        List<RunSample> samples = read(rowsOnly, with(',', columns));

        // Every row, the first too: JMeter's own report leaves that one out
        assertEquals(told(expected), told(samples));
    }

    @Test
    void aRowsLastFieldsAreTheSampleVariables() throws IOException {
        List<String> columns = new ArrayList<>(COLUMNS);
        columns.add("userId");
        File file = file(StandardCharsets.UTF_8, "1000;10;a;200;OK;U 1-1;true;7", "2000;20;b;200;OK;U 1-1;true;8");
        assertEquals(List.of("a", "b"), names(read(file, with(';', columns))));
    }

    @Test
    void aByteOrderMarkCostsNoSampleWithoutAHeaderRow() throws IOException {
        File file = file(StandardCharsets.UTF_8, (char) 0xFEFF + "1000,10,a,200,OK,U 1-1,true", "2000,20,b,200,OK,U 1-1,true");
        assertEquals(List.of("a", "b"), names(read(file, with(',', COLUMNS))));
    }

    @Test
    void rowsThatAreNotWhatTheSettingsWriteAreRefusedByTheirNumberOfFields() throws IOException {
        File file = file(StandardCharsets.UTF_8, "1000,10,a,200,OK,U 1-1,true,5", "2000,20,b,200,OK,U 1-1,true,5");
        String said = assertThrows(IOException.class, () -> read(file, with(',', COLUMNS))).getMessage();
        assertTrue(said.contains("8 fields where its settings write 7 (" + HEADER + ")"), said);
        assertTrue(said.contains("jmeter.save.saveservice.*") && said.contains("print_field_names=true"), said);
    }

    @Test
    void rowsAreRefusedWhereNoSettingNamesTheirColumns() throws IOException {
        File file = file(StandardCharsets.UTF_8, "1000,10,a,200,OK,U 1-1,true");
        String said = assertThrows(IOException.class, () -> read(file, ResultsFileFormat.JMETER_DEFAULT)).getMessage();
        assertTrue(said.startsWith("Missing required JTL column: timeStamp"), said);
        assertTrue(said.contains("no header row") && said.contains("jmeter.save.saveservice.print_field_names=true"), said);
    }
}
