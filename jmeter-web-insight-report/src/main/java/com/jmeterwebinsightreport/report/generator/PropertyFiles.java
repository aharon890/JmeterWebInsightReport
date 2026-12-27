package com.jmeterwebinsightreport.report.generator;

import org.apache.jmeter.util.JMeterUtils;

import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The properties files of this run, read again. Of a file in UTF-16 Java's own reader keeps one indented line at most:
 * all of them arrive under one empty name, and each overwrites the last, as the line end after it does. What is left is
 * the same whether they held settings of this report or not, so only the files can tell (F-839).
 *
 * @param texts  what the files hold, read as the run read them and in the same order: the last one's value counts
 * @param unread the names, without their folders, of files that could not be read again; of a file that is not there the
 *               last word of its name. Not every one: an argument that only looks like an option leads to no file, and may
 *               be any text
 */
public record PropertyFiles(List<String> texts, List<String> unread) {

    static final PropertyFiles UNKNOWN = new PropertyFiles(List.of(), List.of());

    /**
     * JMeter's options for a properties file, in every form its parser takes: {@code -q f}, {@code -qf}, {@code -q=f},
     * {@code -nq f}, {@code --addprop f}, {@code --addprop=f}, and the same with {@code -p}, {@code --propfile}.
     */
    private static final Pattern OPTION = Pattern.compile("\\s(?:-[nsrfXe]*([qp])|--(addprop|propfile)(?=[=\\s]))[=\\s]?\\s*");

    /** The one file {@code build-report} is given; null for none. */
    public static PropertyFiles of(File file, Charset charset) {
        return read(file == null ? List.of() : List.of(file), new ArrayList<>(), charset);
    }

    /** JMeter's own: it keeps the text of none, and names them only in its log and on its command line. */
    public static PropertyFiles ofJMeter() {
        String user = JMeterUtils.getPropDefault("user.properties", "");
        return ofJMeter(System.getProperty("sun.java.command"), new File(JMeterUtils.getJMeterBinDir(), "jmeter.properties"),
                user.isEmpty() ? null : JMeterUtils.findFile(user));
    }

    /**
     * @param command the command line as Java keeps it: the arguments with a blank between them and no quotes, so where
     *                a path ends is known only by the file that is there
     * @param main    jmeter.properties, unless {@code -p} names another
     */
    static PropertyFiles ofJMeter(String command, File main, File user) {
        List<File> given = new ArrayList<>();
        List<String> unread = new ArrayList<>();
        if (command == null) {
            unread.add("any file given with -q");
        }
        Matcher option = OPTION.matcher(command == null ? "" : command);
        while (option.find()) {
            String text = command.substring(option.end());
            File file = fileAtTheStartOf(text);
            if (file == null) {
                // Up to the next option, and of that the last word only, when it ends as such a file does: any other text
                // may be a secret, as in "-Jmysql.args=-u root -psecret client.properties"
                String[] words = text.split("\\s-", 2)[0].split("[\\s/\\\\,;:=]");
                String last = words.length == 0 ? "" : words[words.length - 1];
                if (last.endsWith(".properties")) {
                    unread.add(last);
                }
            } else if ("p".equals(option.group(1)) || "propfile".equals(option.group(2))) {
                main = file;
            } else {
                given.add(file);
            }
        }
        List<File> files = new ArrayList<>();
        files.add(main);
        // JMeter passes over a user.properties that is not there
        if (user != null && user.canRead()) {
            files.add(user);
        }
        files.addAll(given);
        return read(files, unread, StandardCharsets.ISO_8859_1);
    }

    /** The longest start of the text that names a file: a path may hold blanks, and more options may follow it. */
    private static File fileAtTheStartOf(String text) {
        for (int end = text.length(); end > 0; end = text.lastIndexOf(' ', end - 1)) {
            File file = new File(text.substring(0, end));
            if (file.isFile()) {
                return file;
            }
        }
        return null;
    }

    private static PropertyFiles read(List<File> files, List<String> unread, Charset charset) {
        List<String> texts = new ArrayList<>();
        for (File file : files) {
            try {
                texts.add(new String(Files.readAllBytes(file.toPath()), charset));
            } catch (IOException e) {
                unread.add(file.getName());
            }
        }
        return new PropertyFiles(texts, unread);
    }
}
