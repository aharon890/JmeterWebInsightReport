package com.jmeterwebinsightreport.core.parser;

import com.jmeterwebinsightreport.core.comparison.BaselineReader;
import com.jmeterwebinsightreport.core.rundata.RunSample;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** F-388: a CR in a quoted field was read as an LF, and one before an LF was lost. */
class LinesAsWrittenTest {

    private static final String HEADER = "timeStamp,elapsed,label,responseCode,responseMessage,threadName,success,failureMessage,URL";

    @TempDir
    Path folder;

    private File file(String text) throws IOException {
        return Files.write(folder.resolve("results.jtl"), text.getBytes(StandardCharsets.UTF_8)).toFile();
    }

    private static List<RunSample> read(File file) throws IOException {
        List<RunSample> samples = new ArrayList<>();
        JtlParser parser = new JtlParser();
        parser.setSampleTap(samples::add);
        parser.parse(file, "run");
        return samples;
    }

    /** Printed as Java writes it: a test's message with a bare CR in it can't be read. */
    private static String shown(String text) {
        return text.replace("\r", "\\r").replace("\n", "\\n");
    }

    @ParameterizedTest
    @ValueSource(strings = {"\n", "\r\n"})
    void everyFieldKeepsTheLineEndsWrittenInIt(String rowEnd) throws IOException {
        for (String text : List.of("\rfirst", "in\rside", "last\r", "a\r\nb", "a\n\rb", "a\r\rb", "a\nb", "a\r\n\r\nb\n")) {
            String quoted = "\"" + text + "\"";
            File file = file(HEADER + rowEnd
                    + "1000,10," + quoted + ",500," + quoted + "," + quoted + ",false," + quoted + ",http://a.test/1" + rowEnd
                    + "2000,20,next,500,No,U 1-1,false,,http://a.test/2" + rowEnd);

            List<RunSample> samples = read(file);

            assertEquals(2, samples.size(), shown(text));
            RunSample sample = samples.get(0);
            assertEquals(shown(text), shown(sample.name));
            assertEquals(shown(text), shown(sample.message));
            assertEquals(shown(text), shown(sample.user));
            assertEquals(shown(text), shown(sample.failureMessage));
            assertEquals("http://a.test/1", sample.url, "a row's own end is no part of its last field");
            assertEquals("next", samples.get(1).name);
            assertEquals(Set.of(shown(text), "next"), BaselineReader.read(file).getSamplerStatistics().stream()
                    .map(s -> shown(s.getSamplerName())).collect(Collectors.toSet()),
                    "a baseline is read the same way");
        }
    }

    @Test
    void rowsThatAStrayQuoteJoinedAreReadWithoutTheirLineEnds() throws IOException {
        File file = file(HEADER + "\r\n1000,10,\"broken,200,OK,U 1-1,true,,http://a.test/0\r\n"
                + "2000,20,a,500,No,U 1-1,false,,http://a.test/1\r\n3000,30,b,500,No,U 1-1,false,,http://a.test/2\r\n");
        assertEquals(List.of("a http://a.test/1", "b http://a.test/2"),
                read(file).stream().map(s -> s.name + " " + s.url).collect(Collectors.toList()));
    }

    @Test
    void rowsEndedByACrAloneAreStillRows() throws IOException {
        File file = file(HEADER + "\r1000,10,a,500,No,U 1-1,false,,http://a.test/1\r2000,20,b,500,No,U 1-1,false,,http://a.test/2");
        assertEquals(List.of("a http://a.test/1", "b http://a.test/2"),
                read(file).stream().map(s -> s.name + " " + s.url).collect(Collectors.toList()));
    }

    @Test
    void theLinesPutTogetherAreTheFile() throws IOException {
        // Line ends on both sides of where the reader's buffer ends, 65,536 characters in
        for (int length = 65_532; length <= 65_538; length++) {
            String text = "a".repeat(length) + "\r\nb\r\r\nc\n\nd\re";
            List<String> lines = new ArrayList<>();
            try (LinesAsWritten reader = new LinesAsWritten(file(text), StandardCharsets.UTF_8)) {
                for (String line = reader.next(); line != null; line = reader.next()) {
                    lines.add(line);
                }
            }
            assertEquals(text, String.join("", lines), "a first line of " + length);
            assertEquals(List.of("b\\r", "\\r\\n", "c\\n", "\\n", "d\\r", "e"),
                    lines.subList(1, lines.size()).stream().map(LinesAsWrittenTest::shown).collect(Collectors.toList()));
        }
    }
}
