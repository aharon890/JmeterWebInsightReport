package com.jmeterwebinsightreport.core.parser;

import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.Charset;

/**
 * The lines of a results file, each with the line end it was written with. A quoted field may hold a CR, an LF or both, so the
 * lines of a record put together again have to be the text that was written: {@code BufferedReader.readLine} drops which of the
 * three ended a line, and a CR in a label or a message became an LF (F-388).
 */
final class LinesAsWritten implements Closeable {

    /** The byte-order mark. JMeter's GUI writes one; it must not become part of the first
     *  field, or a header is refused with a misleading "Missing required JTL column: timeStamp".
     *  Written as a code point so the source encoding cannot alter it. */
    private static final char BOM = (char) 0xFEFF;

    private final Reader reader;
    private final char[] buffer = new char[1 << 16];
    private final StringBuilder line = new StringBuilder(256);
    private int at;
    private int end;

    LinesAsWritten(File file, Charset encoding) throws IOException {
        reader = new InputStreamReader(new FileInputStream(file), encoding);
        if (hasNext() && buffer[0] == BOM) {
            at = 1;
        }
    }

    /** The next line with its line end (LF, CR or CR LF; the last line may have none), or null at the end of the file. */
    String next() throws IOException {
        line.setLength(0);
        while (hasNext()) {
            int from = at;
            while (at < end && buffer[at] != '\n' && buffer[at] != '\r') {
                at++;
            }
            line.append(buffer, from, at - from);
            if (at < end) {
                char lineEnd = buffer[at++];
                line.append(lineEnd);
                if (lineEnd == '\r' && hasNext() && buffer[at] == '\n') {
                    line.append(buffer[at++]);
                }
                return line.toString();
            }
        }
        return line.length() == 0 ? null : line.toString();
    }

    /** A line, or a record of several, without the line end behind it. */
    static String withoutLineEnd(String text) {
        int length = text.length();
        if (length > 0 && text.charAt(length - 1) == '\n') {
            length--;
        }
        if (length > 0 && text.charAt(length - 1) == '\r') {
            length--;
        }
        return text.substring(0, length);
    }

    private boolean hasNext() throws IOException {
        if (at == end) {
            at = 0;
            end = Math.max(0, reader.read(buffer, 0, buffer.length));
        }
        return at < end;
    }

    @Override
    public void close() throws IOException {
        reader.close();
    }
}
