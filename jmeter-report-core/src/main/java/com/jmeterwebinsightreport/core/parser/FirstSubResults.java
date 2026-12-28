package com.jmeterwebinsightreport.core.parser;

import java.util.HashMap;
import java.util.Map;

/**
 * Says of the rows named "Login-0" right after a "Login" on its thread whether they are a part of that request or the test
 * plan's next sampler, where one row does not show it: when it lies at the request's end and takes no time (F-861).
 *
 * <p>JMeter's Debug PostProcessor adds such a part to every request it stands under, and so can a script
 * ({@code SampleResult.addSubResult}, {@code storeSubResult}). Adding it moves the request's end to the part's, so one that
 * took no time starts in the millisecond in which its request ends. There the thread's next sampler can start too. The whole
 * file tells: a part often starts a millisecond earlier, inside its request, and never ends later than it; a sampler of the
 * plan never starts inside the one before it, and now and then takes some time or starts later.
 *
 * <p>JMeter times a request and its part by two readings of the clock, which may be a millisecond apart. So only what is
 * further than that beyond the request's end speaks for a sampler of the plan, and then as {@link TransactionKinds.Leaning}
 * weighs it. A name of which no row says anything is taken for a part, as few plans name a sampler so, and is counted for the
 * note.
 *
 * <p>A name is remembered with its thread group, and with one sign for all its numbers: "Order 17-0" and "Order 18-0" are
 * the same request of the plan.
 */
final class FirstSubResults {

    private static final String FIRST = "-0";
    private static final long CLOCK_MILLIS = 1;
    private static final int NAMES_REMEMBERED = 10_000;

    private static final class Name {
        private final TransactionKinds.Leaning leaning = new TransactionKinds.Leaning();
        /** Its rows that say nothing. */
        private int open;
    }

    private final Map<String, Name> names = new HashMap<>();
    /** The rows that say nothing of the names beyond those. */
    private int notRemembered;

    /** Whether the record may be a row of such a name, before it is split at that delimiter. */
    static boolean mayBeIn(String record, char delimiter) {
        for (int at = record.indexOf(FIRST); at >= 0; at = record.indexOf(FIRST, at + 1)) {
            int end = at + FIRST.length();
            if (end < record.length() && (record.charAt(end) == delimiter || record.charAt(end) == '"')) {
                return true;
            }
        }
        return false;
    }

    /** A row of a thread, and the request that is the row before it there. */
    void read(TransactionKinds.Row request, TransactionKinds.Row row) {
        if (row.label.length() != request.label.length() + FIRST.length() || !row.label.endsWith(FIRST)
                || !row.label.startsWith(request.label)) {
            return;
        }
        String key = keyOf(row.thread, row.label);
        Name name = names.get(key);
        if (name == null && names.size() < NAMES_REMEMBERED) {
            name = new Name();
            names.put(key, name);
        }
        boolean beyond = row.start >= request.end - CLOCK_MILLIS && row.end > request.end + CLOCK_MILLIS;
        boolean inside = !beyond && row.start < request.end;
        if (name == null) {
            notRemembered += beyond || inside ? 0 : 1;
        } else if (beyond || inside) {
            name.leaning.add(beyond ? -TransactionKinds.BY_MORE_THAN_THE_CLOCK : 1);
        } else {
            name.open++;
        }
    }

    /** Whether the row of that name at the end of the request before it is a part of the request. */
    boolean isOne(String thread, String label) {
        Name name = names.get(keyOf(thread, label));
        return name == null || !name.leaning.isAgainst();
    }

    /** How many such rows can be either. */
    int notKnown() {
        int notKnown = notRemembered;
        for (Name name : names.values()) {
            notKnown += name.leaning.kind() == TransactionKinds.Kind.NOT_KNOWN ? name.open : 0;
        }
        return notKnown;
    }

    private static String keyOf(String thread, String label) {
        StringBuilder key = new StringBuilder(TransactionKinds.groupOf(thread)).append('\n');
        boolean number = false;
        for (int i = 0; i < label.length() - FIRST.length(); i++) {
            char c = label.charAt(i);
            boolean digit = c >= '0' && c <= '9';
            if (!digit) {
                key.append(c);
            } else if (!number) {
                key.append('#');
            }
            number = digit;
        }
        return key.toString();
    }
}
