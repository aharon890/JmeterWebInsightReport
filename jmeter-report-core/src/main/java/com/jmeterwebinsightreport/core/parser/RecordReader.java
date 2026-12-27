package com.jmeterwebinsightreport.core.parser;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

/**
 * The records of a JMeter results file, each as the lines it is made of. A quoted field may contain newlines (JMeter writes
 * multi-line assertion text and response messages), so a line with an odd number of quotes is taken to open a field that a
 * later line closes.
 *
 * <p>A line cut off inside its quotes looks the same: a JMeter that is killed leaves half a line, and the next run with the
 * same results file goes on in it. Up to 999 good rows behind it became one record with it, which could even be read as a
 * sample, as its first fields were right (F-865). So a record of several lines is held against the header, and where it is
 * none and rows stand behind its first line, that line is given alone and the others are read again.
 */
final class RecordReader implements Closeable {

    /** Safety valve: an unbalanced quote in a malformed file must not swallow the whole file. */
    private static final int MAX_LINES_PER_RECORD = 1000;

    private final BufferedReader reader;
    /** Lines that were read and given back. */
    private final Deque<String> again = new ArrayDeque<>();
    private int columns;
    private int start;
    private int elapsed;
    private int success;

    RecordReader(File file) throws IOException {
        reader = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8));
    }

    /** What a record is held against. The header itself is read before. */
    void setHeaders(Map<String, Integer> headers) {
        columns = headers.size();
        start = headers.get("timeStamp");
        elapsed = headers.get("elapsed");
        success = headers.get("success");
    }

    static String joined(List<String> lines) {
        return lines.size() == 1 ? lines.get(0) : String.join("\n", lines);
    }

    /** The next record's lines, or null at the end of the file. */
    List<String> next() throws IOException {
        List<String> lines = upToTheClosingQuote();
        if (lines == null || lines.size() == 1 || columns == 0 || isARecord(joined(lines), true)) {
            return lines;
        }
        List<String> behind = lines.subList(1, lines.size());
        if (behind.stream().noneMatch(line -> isARecord(line, false)) && !aRecordBeginsWith(behind)) {
            return lines;
        }
        giveBack(behind);
        return List.of(lines.get(0));
    }

    private boolean aRecordBeginsWith(List<String> lines) throws IOException {
        giveBack(lines);
        List<String> record = upToTheClosingQuote();
        giveBack(record);
        boolean begins = isARecord(joined(record), true);
        for (int i = 0; i < lines.size(); i++) {
            again.removeFirst();
        }
        return begins;
    }

    private void giveBack(List<String> lines) {
        for (int i = lines.size() - 1; i >= 0; i--) {
            again.addFirst(lines.get(i));
        }
    }

    private String line() throws IOException {
        return again.isEmpty() ? reader.readLine() : again.removeFirst();
    }

    private List<String> upToTheClosingQuote() throws IOException {
        String line = line();
        if (line == null) {
            return null;
        }
        List<String> lines = new ArrayList<>(1);
        lines.add(line);
        if (isBalanced(line)) {
            return lines;
        }
        String next;
        while (lines.size() < MAX_LINES_PER_RECORD && (next = line()) != null) {
            lines.add(next);
            if (!isBalanced(next)) {
                // This line closes the open quote (an odd count flips the state back).
                break;
            }
        }
        return lines;
    }

    /** @param joined it is made of several lines, so what is one field too many is another row's */
    private boolean isARecord(String record, boolean joined) {
        String[] fields = JtlParser.parseCsvLine(record);
        return (joined ? fields.length == columns : fields.length >= columns)
                && isANumber(fields[start]) && isANumber(fields[elapsed])
                && ("true".equalsIgnoreCase(fields[success].trim()) || "false".equalsIgnoreCase(fields[success].trim()));
    }

    private static boolean isANumber(String field) {
        try {
            Long.parseLong(field.trim());
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** True when the line has an even number of quote characters, i.e. no field left open. */
    private static boolean isBalanced(String line) {
        int quotes = 0;
        for (int i = 0; i < line.length(); i++) {
            if (line.charAt(i) == '"') quotes++;
        }
        return (quotes & 1) == 0;
    }

    @Override
    public void close() throws IOException {
        reader.close();
    }
}
