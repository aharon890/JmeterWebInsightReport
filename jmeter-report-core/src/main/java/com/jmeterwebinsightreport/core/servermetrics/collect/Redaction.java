package com.jmeterwebinsightreport.core.servermetrics.collect;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What a resolved URL looks like once it is written somewhere a person can read it.
 *
 * <p>The payload, the report and the sidecar all carry the URL that was queried, because a
 * reader diagnosing {@code SOURCE_FAILED} needs to know where the collector went. They must
 * not carry what it authenticated with. Two rules, and the order matters:
 * <ul>
 *   <li>{@link #values} — <b>by value</b>: every secret the collector actually resolved (a
 *       {@code ${secret.*}} it substituted, an {@code auth.*Env} it read) is replaced wherever
 *       it appears, in a URL path, in a parameter of any name, in an error message that quotes
 *       the URL or a response body. This is the rule that cannot be fooled by naming: the
 *       collector knows the values because it put them there.</li>
 *   <li>{@link #url} — <b>by shape</b>: userinfo ({@code https://alice:s3cret@host}) and query
 *       parameters whose name looks like a credential. This catches what the first rule cannot
 *       see — a credential the author typed into the URL instead of declaring — and it is the
 *       last line, not the first.</li>
 * </ul>
 * The first rule was missing once: a {@code ${secret.TOKEN}} in a parameter called {@code t}, or
 * in the path, went into {@code resolvedUrl} and every HTML report verbatim, because nothing
 * masking by name had a reason to look at {@code t}.
 */
public final class Redaction {

    /** What a masked value is written as — the same token {@code ServerMetricsJson} uses. */
    public static final String MASK = "***";

    /**
     * What a credential-carrying query parameter's name contains. One definition, read by
     * {@link #url} here and by the report's published-document mask, so the payload's
     * {@code resolvedUrl} and the annotations document written beside it mask the same parameters.
     */
    private static final String SECRET_PARAM_NAME = "token|key|secret|password|passwd|auth|credential|sig";

    private static final Pattern SECRET_PARAM =
            Pattern.compile("(?i)(^|[?&])([^=&]*(?:" + SECRET_PARAM_NAME + ")[^=&]*)=([^&]*)");

    private static final Pattern SECRET_PARAM_NAME_PATTERN = Pattern.compile("(?i)" + SECRET_PARAM_NAME);

    private Redaction() {
    }

    /** True for a query-parameter name {@link #url} masks the value of ({@code api_key}, {@code token}, {@code sig}…). */
    public static boolean isSecretParamName(String name) {
        return name != null && SECRET_PARAM_NAME_PATTERN.matcher(name).find();
    }

    /**
     * The URL with userinfo removed and secret-looking query parameters masked.
     *
     * <p>Userinfo is everything in the authority before its LAST {@code @}, read textually
     * whenever {@code URI} does not hand it over. {@code URI.getUserInfo()} is null for
     * {@code https://bob:p@ssw0rd@host} — a second {@code @} makes the authority registry-based —
     * so that URL went into {@code resolvedUrl} whole, password included; and the textual
     * fallback cut at the FIRST {@code @}, which left {@code ssw0rd@} behind. The mapper refuses
     * such a source since M7d X, so this is the last line, not the first.
     */
    public static String url(String url) {
        if (url == null) {
            return null;
        }
        String withoutUserInfo = url;
        try {
            URI u = new URI(url);
            if (u.getUserInfo() != null) {
                withoutUserInfo = new URI(u.getScheme(), null, u.getHost(), u.getPort(), u.getPath(),
                        u.getQuery(), u.getFragment()).toString();
            } else {
                withoutUserInfo = stripAuthorityUserInfo(url);
            }
        } catch (URISyntaxException | NumberFormatException e) {
            // Not a URI we can take apart (NumberFormatException: an IPv4 byte past an int inside
            // an IPv6 literal); fall through to the textual rule, which still removes a user:pass@
            // and masks secret-looking parameters.
            withoutUserInfo = stripAuthorityUserInfo(url);
        }
        return SECRET_PARAM.matcher(withoutUserInfo).replaceAll("$1$2=" + MASK);
    }

    /**
     * {@code url} without the userinfo of a {@code scheme://} authority: everything from after
     * {@code ://} up to and including the last {@code @} before the first {@code /}, {@code ?} or
     * {@code #} - or, where the password holds one of those three unescaped, up to the {@code @} after it
     * ({@link #loginCutShort}). Any other {@code @} in the path or the query is not userinfo and is left alone.
     *
     * <p>One case cannot be told apart: {@code http://bob:12/34@host} may be a login whose password begins with digits,
     * or a host, a port and a path with an {@code @} in it. It is not cut, and what stands before the {@code @} is
     * written as {@link #MASK}. With no {@code :} before the path, {@code http://h/a@b}, the {@code @} is read as the
     * path's, unless a masked secret stands right before it.
     */
    static String stripAuthorityUserInfo(String url) {
        int scheme = url.indexOf("://");
        if (scheme < 0) {
            return url;
        }
        int start = scheme + 3;
        int end = authorityEnd(url, start);
        int at = url.lastIndexOf('@', end - 1);
        if (at < start && loginCutShort(url)) {
            at = url.lastIndexOf('@');
        }
        if (at >= start) {
            return url.substring(0, start) + url.substring(at + 1);
        }
        if (end > start && end < url.length() && url.charAt(end) == '/') {
            boolean port = url.substring(start, end).indexOf(':') > 0;
            int pathEnd = end;
            while (pathEnd < url.length() && url.charAt(pathEnd) != '?' && url.charAt(pathEnd) != '#') {
                pathEnd++;
            }
            int inPath = url.lastIndexOf('@', pathEnd - 1);
            if (inPath > end && (port || url.startsWith(MASK, inPath - MASK.length()))) {
                return url.substring(0, start) + MASK + url.substring(inPath);
            }
        }
        return url;
    }

    /** Where the authority that begins at {@code start} ends: the first {@code /}, {@code ?} or {@code #}, or the end. */
    private static int authorityEnd(String url, int start) {
        for (int i = start; i < url.length(); i++) {
            char c = url.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                return i;
            }
        }
        return url.length();
    }

    /** A host, or an IPv6 address in brackets, and a port of digits or a placeholder: what an authority with no login is. */
    private static final Pattern HOST_AND_PORT = Pattern.compile("(?:\\[[^\\]]*]|[^:]*)(?::(?:\\d*|.*\\$\\{.*))?");

    /**
     * True for {@code scheme://name:pass/word@host}: a login whose password holds an unescaped {@code /}, {@code ?} or
     * {@code #}, which ends the authority before its {@code @}. What is left there, {@code name:pass}, is no host and
     * port, and an {@code @} follows. A URL parser reads no login in it, so the rules that look for one passed it by,
     * and the address was written whole, password included.
     */
    public static boolean loginCutShort(String url) {
        int scheme = url == null ? -1 : url.indexOf("://");
        if (scheme < 0) {
            return false;
        }
        int start = scheme + 3;
        int end = authorityEnd(url, start);
        String authority = url.substring(start, end);
        return authority.indexOf('@') < 0 && url.indexOf('@', end) >= 0 && !HOST_AND_PORT.matcher(authority).matches();
    }

    /**
     * {@code text} with every one of {@code secrets} replaced by {@link #MASK}, wherever it
     * occurs, in the usual {@linkplain #spellings spellings} only: base64, say, stays readable. Every non-empty value is masked
     * whatever its length: a one-character secret would
     * mask every occurrence of that character in a URL, which is a cosmetic cost on display text
     * — the alternative is a secret in every artifact the run produces. The longest first: a secret
     * inside another one, masked before it, left the rest of the longer one standing.
     */
    public static String values(String text, Collection<String> secrets) {
        if (text == null || secrets == null || secrets.isEmpty()) {
            return text;
        }
        Set<String> all = new LinkedHashSet<>();
        for (String secret : secrets) {
            if (secret != null) {
                all.add(secret);
            }
        }
        for (String secret : new ArrayList<>(all)) {
            all.add(percentDecoded(secret));
        }
        all.remove("");
        List<String> longestFirst = new ArrayList<>(all);
        longestFirst.sort(Comparator.comparingInt(String::length).reversed());
        String out = text;
        for (String secret : longestFirst) {
            out = respelled(out.replace(secret, MASK), secret);
        }
        return out;
    }

    /**
     * What a server or Java's client said of a request to {@code url}, without the {@code secrets}: whole, as
     * {@link #values} masks them, and with every part of the address that a secret gave. A server repeats the step of the
     * path, the parameter or the login it was sent, never the piece of the address as it was typed. For their words only:
     * a part can be as short as a tenant {@code 1}, which is in every sentence of the collector's own.
     */
    static String answer(String text, String url, Collection<String> secrets) {
        List<String> all = new ArrayList<>(secrets);
        all.addAll(secretParts(url, secrets));
        return values(text, all);
    }

    /**
     * The parts of {@code url} that hold a secret or a piece of one: the name and the password of its login, its host,
     * each step of its path, what each parameter holds, its fragment. Where an {@code @} may end the login or stand in the
     * path, both ways.
     */
    private static Set<String> secretParts(String url, Collection<String> secrets) {
        BitSet secret = new BitSet(url.length());
        for (String s : secrets) {
            for (int at = s == null || s.isEmpty() ? -1 : url.indexOf(s); at >= 0; at = url.indexOf(s, at + 1)) {
                secret.set(at, at + s.length());
            }
        }
        Set<String> parts = new LinkedHashSet<>();
        int start = Math.max(0, url.indexOf("://") + 3);
        addPlace(parts, url, start, secret);
        for (int at : new int[] {url.lastIndexOf('@', authorityEnd(url, start) - 1), url.lastIndexOf('@')}) {
            if (at >= start) {
                int colon = url.indexOf(':', start);
                addPart(parts, url, start, colon < 0 || colon > at ? at : colon, secret);
                addPart(parts, url, colon < 0 || colon > at ? at : colon + 1, at, secret);
                addPlace(parts, url, at + 1, secret);
            }
        }
        return parts;
    }

    /** The parts of {@code host:port/path?name=value&name=value#fragment}. The port and a parameter's name are none. */
    private static void addPlace(Set<String> parts, String url, int start, BitSet secret) {
        int hostEnd = authorityEnd(url, start);
        int port = url.indexOf(':', url.startsWith("[", start) ? Math.max(start, url.indexOf(']', start)) : start);
        addPart(parts, url, start, port < 0 || port > hostEnd ? hostEnd : port, secret);
        char inside = '/';
        for (int i = hostEnd; i < url.length(); ) {
            char c = url.charAt(i);
            inside = c == '#' || inside == '#' ? '#' : c == '?' || inside == '?' ? '?' : '/';
            int from = i + 1;
            int end = from;
            while (end < url.length() && inside != '#' && url.charAt(end) != '#'
                    && (inside == '?' ? url.charAt(end) != '&' : url.charAt(end) != '/' && url.charAt(end) != '?')) {
                end++;
            }
            end = inside == '#' ? url.length() : end;
            int name = inside == '?' ? url.indexOf('=', from) : -1;
            addPart(parts, url, name < 0 || name >= end ? from : name + 1, end, secret);
            i = end;
        }
    }

    private static void addPart(Set<String> parts, String url, int from, int to, BitSet secret) {
        int first = secret.nextSetBit(from);
        if (first >= 0 && first < to) {
            parts.add(url.substring(from, to));
        }
    }

    /** {@code secret} with each {@code %XX} as the character it stands for; itself when a {@code %} is no such thing. */
    private static String percentDecoded(String secret) {
        try {
            return URLDecoder.decode(secret.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return secret;
        }
    }

    /** {@code text} without {@code secret} in any mix of the {@link #spellings} of its characters. */
    private static String respelled(String text, String secret) {
        List<String[]> characters = new ArrayList<>();
        boolean another = false;
        for (int i = 0; i < secret.length(); i += Character.charCount(secret.codePointAt(i))) {
            characters.add(spellings(secret.codePointAt(i)));
            another |= characters.get(characters.size() - 1).length > 1;
        }
        if (!another || characters.size() < 2) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.length());
        int copied = 0;
        for (int from = 0; from < text.length(); from++) {
            int end = from;
            for (int i = 0; i < characters.size() && end >= 0; i++) {
                end = endOfOne(text, end, characters.get(i));
            }
            if (end >= 0) {
                out.append(text, copied, from).append(MASK);
                copied = end;
                from = end - 1;
            }
        }
        return out.append(text, copied, text.length()).toString();
    }

    /** Where the first of {@code spellings} that stands in {@code text} at {@code from} ends, or -1. */
    private static int endOfOne(String text, int from, String[] spellings) {
        for (String spelling : spellings) {
            // Upper or lower case matters to a letter that is itself, not to the hexadecimal digits of another one
            if (text.regionMatches(spellings.length > 1, from, spelling, 0, spelling.length())) {
                return from + spelling.length();
            }
        }
        return -1;
    }

    /**
     * How a server may write one character of what it was sent: a letter or a digit as itself; any other also
     * percent-encoded, as an HTML entity, or escaped in JSON. A {@code +} may come back as the blank it stands for in
     * a form, and a blank as a {@code +}. The character itself last, as others begin with it.
     */
    private static String[] spellings(int c) {
        String itself = new String(Character.toChars(c));
        if (c < 128 && Character.isLetterOrDigit(c)) {
            return new String[] {itself};
        }
        StringBuilder percent = new StringBuilder();
        for (byte b : itself.getBytes(StandardCharsets.UTF_8)) {
            percent.append(String.format("%%%02X", b & 0xFF));
        }
        StringBuilder json = new StringBuilder();
        for (char unit : itself.toCharArray()) {
            json.append(String.format("\\u%04x", (int) unit));
        }
        List<String> all = new ArrayList<>(Arrays.asList(percent.toString(), json.toString(), "&#" + c + ";",
                String.format("&#%03d;", c), String.format("&#x%x;", c), String.format("&#x%02x;", c), "\\" + itself));
        int named = "&<>\"'".indexOf(c);
        if (named >= 0) {
            all.add(new String[] {"&amp;", "&lt;", "&gt;", "&quot;", "&apos;"}[named]);
        }
        if (c == '+' || c == ' ') {
            all.addAll(Arrays.asList("%20", "%2B", c == '+' ? " " : "+"));
        }
        all.add(itself);
        return all.toArray(new String[0]);
    }
}
