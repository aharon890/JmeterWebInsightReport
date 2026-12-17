package com.jmeterwebinsightreport;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * How a console line is spelt (the plans audit of 17 Dec 2026, F-058). {@code ascii}'s own cases stay in
 * {@code WirCollectTest}, where they were written.
 */
class ConsoleTextTest {

    @Test
    void aReasonsEmDashIsAHyphenBetweenItsSpaces() {
        assertEquals("the annotations file does not exist: a.json - nothing was declared, so nothing was judged",
                ConsoleText.line("the annotations file does not exist: a.json — nothing was declared, so nothing"
                        + " was judged"));
    }

    @Test
    void theTypographyIsSpeltAsWirCollectSpellsItAndEveryOtherCharacterAsWritten() {
        String text = "requiresLoad not met: ≥ 100 /s · café שלום …";
        assertEquals("requiresLoad not met: >= 100 /s | café שלום ...", ConsoleText.line(text));
        assertEquals("requiresLoad not met: >= 100 /s | caf\\u00e9 \\u05e9\\u05dc\\u05d5\\u05dd\\u00a0...",
                ConsoleText.ascii(text), "ascii spells the same typography and escapes what line keeps");
    }

    @Test
    void textWithNoTypographyIsReturnedAsItIs() {
        String path = "WEB-INSIGHT-REPORT: OK /reports/café/web-insight-report.html";
        assertSame(path, ConsoleText.line(path));
        assertNull(ConsoleText.line(null));
    }

    /**
     * Every line the plugin writes to a console goes through {@link ConsoleText}: a message written tomorrow with an
     * em dash reaches the console through a print, so the prints are what is held, not the messages.
     */
    @Test
    void everyConsolePrintInThePluginGoesThroughConsoleText() throws IOException {
        Pattern call = Pattern.compile("(System\\.(out|err)|\\b(err|out|collectorErr|stream))\\.print(ln)?\\(");
        List<String> bare = new ArrayList<>();
        int prints = 0;
        for (Path root : new Path[]{Paths.get("src/main/java"), Paths.get("../jmeter-report-core/src/main/java")}) {
            List<Path> sources;
            try (Stream<Path> files = Files.walk(root)) {
                sources = files.filter(p -> p.toString().endsWith(".java")).collect(Collectors.toList());
            }
            for (Path source : sources) {
                List<String> lines = Files.readAllLines(source, StandardCharsets.UTF_8);
                for (int i = 0; i < lines.size(); i++) {
                    String trimmed = lines.get(i).trim();
                    if (trimmed.startsWith("*") || trimmed.startsWith("//") || trimmed.startsWith("/*")) {
                        continue;
                    }
                    Matcher m = call.matcher(lines.get(i));
                    while (m.find()) {
                        prints++;
                        String argument = lines.get(i).substring(m.end());
                        if (!argument.startsWith("ConsoleText.") && !argument.startsWith(")")) {
                            bare.add(source.getFileName() + ":" + (i + 1) + ": " + trimmed);
                        }
                    }
                }
            }
        }
        assertTrue(prints > 40, "the check found " + prints + " console prints: is it reading the sources?");
        assertTrue(bare.isEmpty(), "console prints that skip ConsoleText:\n" + String.join("\n", bare));
    }
}
