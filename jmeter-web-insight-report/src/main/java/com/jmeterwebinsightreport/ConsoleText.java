package com.jmeterwebinsightreport;

/**
 * How a line WIR writes to a console is spelt: one table, for {@code wir-collect} and the report alike.
 *
 * <p>What a console line says is mostly written for the page, the CI/CD JSON and JUnit, which are UTF-8, so it
 * carries typography: an em dash between a reason's parts, an arrow, a {@code >=} sign, the criteria's middle dot. A
 * console writes in its code page, and a Windows console writes an em dash as byte 0x97, which a CI log read as UTF-8
 * cannot decode (the re-test of 16 Dec 2026, F-015, and the plans audit of 17 Dec, F-058: the asserts file's reasons
 * still reached the CONFIG ERROR line with one). So every console line goes through here, and the page, the JSON,
 * JUnit and jmeter.log keep the text as written.
 *
 * <p>Two strengths, one table ({@link #typographyFor}): {@link #ascii} is {@code wir-collect}'s, every character
 * outside ASCII spelt or escaped; {@link #line} is the report's markers' and warnings', its typography spelt and every
 * other character as written, so a path or a sampler name in the tester's own letters reads as it did.
 */
public final class ConsoleText {

    private ConsoleText() {
    }

    /**
     * An option or a setting as it was typed, without the value that stands in the same word: {@code --out=...} for
     * {@code --out=my.json}. A build's log is read by many, and a value in the wrong place may be a secret (F-869).
     */
    public static String withoutValue(String typed) {
        String name = nameOf(typed);
        return name.equals(typed) ? typed : name + (typed.charAt(name.length()) > ' ' ? typed.charAt(name.length()) : ' ') + "...";
    }

    /** The name an option or a setting begins with, up to an equals sign, a colon or a blank. */
    public static String nameOf(String typed) {
        return typed.split("[=:\\s]", 2)[0];
    }

    /**
     * {@code text} as the report's console lines write it: the typography in ASCII ({@code "a — b"} is
     * {@code "a - b"}, {@code ≥} is {@code >=}), every other character as written. Null stays null; text with no
     * typography is returned as it is.
     */
    public static String line(String text) {
        if (text == null) {
            return null;
        }
        StringBuilder sb = null;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            String spelt = c < 0x80 ? null : typographyFor(c);
            if (spelt == null) {
                if (sb != null) {
                    sb.append(c);
                }
                continue;
            }
            if (sb == null) {
                sb = new StringBuilder(text.length() + 16).append(text, 0, i);
            }
            sb.append(spelt);
        }
        return sb == null ? text : sb.toString();
    }

    /**
     * {@code text} as ASCII, for the console. What is printed here is mostly written elsewhere -
     * the mapper's findings, the collector's and the sources' errors - for the page and the payload,
     * which are UTF-8, so it carries typography (an em dash, an arrow, a {@code >=} sign); and a query
     * or a path from the user's file may carry anything. The typography gets its ASCII spelling;
     * anything else becomes its Java escape (a backslash, {@code u} and four hex digits: an e-acute
     * is {@code u00e9}), which says exactly what was there and still greps. The payload and the
     * report keep the original text.
     *
     * <p>Control characters are escaped too (SF25): a tab as backslash-t, a line feed as
     * backslash-n, a carriage return as backslash-r, and any other one (DEL included) as its Java
     * escape. A multi-line PromQL query - which the U7 trim leaves alone inside - printed a raw line
     * break and split one outcome over two lines of a console that promises one line per outcome.
     */
    public static String ascii(String text) {
        StringBuilder sb = null;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0x20 && c < 0x7f) {
                if (sb != null) {
                    sb.append(c);
                }
                continue;
            }
            if (sb == null) {
                sb = new StringBuilder(text.length() + 16).append(text, 0, i);
            }
            sb.append(asciiFor(c));
        }
        return sb == null ? text : sb.toString();
    }

    /** Code points, not character literals: a no-break space is invisible in a literal. */
    private static String asciiFor(char c) {
        switch (c) {
            case 0x09:
                return "\\t";   // tab
            case 0x0a:
                return "\\n";   // line feed
            case 0x0d:
                return "\\r";   // carriage return
            default:
                String spelt = typographyFor(c);
                return spelt != null ? spelt : String.format("\\u%04x", (int) c);
        }
    }

    /**
     * The ASCII spelling of a typographic character, or null when {@code c} is none. No case for U+00A0, the
     * no-break space: it is the invisible character a pasted query most often carries, and spelt as a plain space it
     * read exactly like the padding a query is trimmed of - an EMPTY series with no visible cause. {@link #ascii}
     * gives it its escape, and {@link #line} leaves it as written.
     */
    private static String typographyFor(char c) {
        switch (c) {
            case 0x2014: case 0x2013: case 0x2012: case 0x2010: case 0x2011: case 0x2212:
                return "-";     // em, en and figure dash, hyphens, minus sign
            case 0x00b7: case 0x2022:
                return "|";     // middle dot, bullet: the criteria separator ("warn > 650 ms  |  fail > 800 ms")
            case 0x2192:
                return "->";    // rightwards arrow
            case 0x21d2:
                return "=>";    // rightwards double arrow
            case 0x2265:
                return ">=";
            case 0x2264:
                return "<=";
            case 0x2026:
                return "...";   // ellipsis
            case 0x2018: case 0x2019:
                return "'";     // single curly quotes
            case 0x201c: case 0x201d:
                return "\"";    // double curly quotes
            case 0x00d7:
                return "x";     // multiplication sign
            default:
                return null;
        }
    }
}
