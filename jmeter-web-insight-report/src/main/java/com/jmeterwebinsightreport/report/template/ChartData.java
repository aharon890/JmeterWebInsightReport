package com.jmeterwebinsightreport.report.template;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jmeterwebinsightreport.core.util.AtomicFileWriter;

import java.io.FilterWriter;
import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;
import java.util.Map;

/**
 * The chart data of one report, built once: written into the page while it is short, into a file beside it when it is long.
 *
 * <p>How long it is shows only while it is written, and an 8-hour run of 100 requests makes 250 million characters. They were
 * all written into one String to count them, which needs twice the memory of the report itself and more than JMeter's default
 * 1 GB (F-421). So the text for the page is given up as soon as it is longer than the page takes, and the file is streamed.
 */
public final class ChartData {

    private final ObjectMapper mapper;
    private final Map<String, Object> data;
    private long sidecarLength;

    ChartData(ObjectMapper mapper, Map<String, Object> data) {
        this.mapper = mapper;
        this.data = data;
    }

    /** The JSON text, however long. */
    String json() throws JsonProcessingException {
        return mapper.writeValueAsString(data);
    }

    /** The JSON text, or null when it is longer than {@code longest} characters; it is written no further than that. */
    public String jsonUpTo(long longest) throws IOException {
        StringWriter text = new StringWriter();
        try {
            mapper.writeValue(new Counted(text, longest), data);
        } catch (TooLong e) {
            return null;
        }
        return text.toString();
    }

    /**
     * The same data as the file the page's {@code <script src>} loads, streamed: it is never one String.
     *
     * @param assignmentPrefix the JS assignment the page expects
     */
    public AtomicFileWriter.ContentWriter sidecar(String assignmentPrefix) {
        // Through the one sidecar writer, which writes a __proto__ key in the form the browser keeps as a key (N2)
        AtomicFileWriter.ContentWriter file = ObjectLiteralWriter.assignment(assignmentPrefix, writer -> {
            // AUTO_CLOSE_TARGET must be off: writeValue would otherwise close the writer and
            // the trailing ";" would never be written (and the report would fail to parse).
            JsonGenerator generator = mapper.getFactory().createGenerator(writer);
            generator.disable(JsonGenerator.Feature.AUTO_CLOSE_TARGET);
            mapper.writeValue(generator, data);
            generator.flush();
        });
        return writer -> {
            Counted counted = new Counted(writer, Long.MAX_VALUE);
            file.writeTo(counted);
            counted.flush();
            sidecarLength = counted.written;
        };
    }

    /** How many characters the file has, once {@link #sidecar} wrote it. */
    public long sidecarLength() {
        return sidecarLength;
    }

    private static final class TooLong extends IOException {
        private static final long serialVersionUID = 1L;
    }

    /** Counts the characters written, and refuses more than {@code longest}. */
    private static final class Counted extends FilterWriter {
        private final long longest;
        private long written;

        Counted(Writer out, long longest) {
            super(out);
            this.longest = longest;
        }

        private void count(int characters) throws TooLong {
            written += characters;
            if (written > longest) {
                throw new TooLong();
            }
        }

        @Override
        public void write(int c) throws IOException {
            count(1);
            out.write(c);
        }

        @Override
        public void write(char[] text, int from, int length) throws IOException {
            count(length);
            out.write(text, from, length);
        }

        @Override
        public void write(String text, int from, int length) throws IOException {
            count(length);
            out.write(text, from, length);
        }
    }
}
