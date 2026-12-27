package com.jmeterwebinsightreport.core.stats;

import com.jmeterwebinsightreport.core.model.SecondRun;
import com.jmeterwebinsightreport.core.model.TestMetadata;
import com.jmeterwebinsightreport.core.parser.JtlParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** F-859: a results file with a second run behind the first one, and what is a pause and no second run. */
class SecondRunFinderTest {

    private static final long T0 = 1_700_000_000_000L;

    /** One row: when it was written is its place in the file, and what it counts are the threads that run then. */
    private static final class Row {
        final String thread;
        final long start;
        final long end;
        final long written;
        int count;

        Row(String thread, long start, long end, long written) {
            this.thread = thread;
            this.start = start;
            this.end = end;
            this.written = written;
        }
    }

    /** A run as JMeter writes it: users of one group that start one after another, work, wait and end. */
    private static final class Run {
        final List<Row> rows = new ArrayList<>();
        private final List<long[]> lives = new ArrayList<>();

        /** @param pageParts sub-results of every sample, written behind it with its count */
        Run group(String name, int users, long begin, long rampUp, int loops, long elapsed, long think, int pageParts, Random random) {
            for (int u = 0; u < users; u++) {
                long born = begin + rampUp * u / users;
                long at = born;
                for (int i = 0; i < loops; i++) {
                    at += random.nextInt((int) think + 1);
                    long end = at + 1 + random.nextInt((int) elapsed);
                    rows.add(new Row(name + "-" + (u + 1), at, end, end));
                    for (int p = 0; p < pageParts; p++) {
                        rows.add(new Row(name + "-" + (u + 1), at + (end - at) * p / pageParts, at + (end - at) * (p + 1) / pageParts, end));
                    }
                    at = end;
                }
                lives.add(new long[]{born, at});
            }
            return this;
        }

        List<Row> written() {
            for (Row row : rows) {
                row.count = (int) lives.stream().filter(l -> l[0] <= row.written && row.written <= l[1]).count();
            }
            rows.sort(Comparator.comparingLong(r -> r.written));
            return rows;
        }

        long end() {
            return lives.stream().mapToLong(l -> l[1]).max().orElse(0);
        }
    }

    private static void add(SecondRunFinder finder, List<Row> rows) {
        rows.forEach(r -> finder.add(r.count, r.start, r.end, null, r.thread, false));
    }

    private static SecondRun look(List<Row> rows) {
        SecondRunFinder finder = new SecondRunFinder();
        add(finder, rows);
        return finder.find();
    }

    @Test
    void aSecondRunBehindACompleteOne() {
        List<Row> rows = new Run().group("Users 1", 4, T0, 2000, 5, 200, 500, 0, new Random(1)).written();
        long firstEnd = rows.stream().mapToLong(r -> r.end).max().orElse(0);
        List<Row> second = new Run().group("Users 1", 4, firstEnd + 60_000, 2000, 5, 200, 500, 0, new Random(2)).written();
        long secondStart = second.stream().mapToLong(r -> r.start).min().orElse(0);
        rows.addAll(second);

        SecondRun seen = look(rows);

        assertNotNull(seen);
        assertEquals(firstEnd, seen.getSilentFrom(), "the silence begins with the first run's last sample");
        assertEquals(secondStart, seen.getSilentTo(), "and ends with the second one's first");
        assertEquals(4, seen.getThreads());
        assertEquals("Users 1-1", seen.getThread());
        assertEquals(1, seen.getCounted());
    }

    /** All its users were still counted when it was killed, so it is the start of the second one that tells. */
    @Test
    void aSecondRunBehindOneThatWasKilled() {
        List<Row> rows = new Run().group("Users 1", 5, T0, 1000, 20, 100, 300, 0, new Random(3)).written();
        rows = new ArrayList<>(rows.subList(0, 60));
        assertEquals(5, rows.get(59).count, "killed at full load");
        rows.addAll(new Run().group("Users 1", 5, T0 + 90_000, 3000, 20, 100, 300, 0, new Random(4)).written());

        SecondRun seen = look(rows);

        assertNotNull(seen);
        assertEquals(5, seen.getThreads());
        assertTrue(seen.isCountedAfter(), seen::toString);
        assertTrue(seen.getCounted() < 5, seen::toString);
    }

    @Test
    void severalGroupsWithSetUpAndTearDown() {
        List<Row> rows = new ArrayList<>();
        for (long at : new long[]{T0, T0 + 600_000}) {
            Run setUp = new Run().group("setUp Thread Group 1", 1, at, 0, 1, 50, 0, 0, new Random(5));
            Run users = new Run().group("Browse 1", 2, setUp.end() + 20, 0, 6, 200, 900, 0, new Random(6))
                    .group("Buy 2", 1, setUp.end() + 20, 0, 6, 200, 900, 0, new Random(7));
            Run tearDown = new Run().group("tearDown Thread Group 1", 1, users.end() + 20, 0, 1, 50, 0, 0, new Random(8));
            rows.addAll(setUp.written());
            rows.addAll(users.written());
            rows.addAll(tearDown.written());
        }

        SecondRun seen = look(rows);

        assertNotNull(seen);
        assertEquals(3, seen.getThreads(), "1-1, 1-2 and 2-1: a number is one thread, whatever part of the run it is in");
        assertEquals(1, seen.getCounted());
        assertTrue(seen.getSilentTo() - seen.getSilentFrom() > 500_000, seen::toString);
    }

    /** One run is never called two: hundreds of made-up ones with pauses of many seconds, whose users start and end apart. */
    @Test
    void aRunWithLongPausesIsOneRun() {
        Random random = new Random(859);
        int silent = 0;
        int counted = 0;
        for (int i = 0; i < 600; i++) {
            int users = 1 + random.nextInt(8);
            long rampUp = random.nextInt(3) * 20_000L;
            int loops = 1 + random.nextInt(8);
            long think = 1000L * random.nextInt(60);
            long elapsed = 1 + random.nextInt(4000);
            int parts = random.nextInt(4);
            Run run = new Run().group("Users 1", users, T0, rampUp, loops, elapsed, think, parts, random);
            if (random.nextBoolean()) {
                run.group("Others 2", users, T0 + random.nextInt(60_000), rampUp, 1 + random.nextInt(8), elapsed, think, parts, random);
            }
            List<Row> rows = run.written();
            SecondRun seen = look(rows);
            assertNull(seen, "run " + i);
            silent += rows.size() > 1 ? 1 : 0;

            // The same runs, with a second one behind each: seen when the first one ended, and it had more than one user
            List<Row> twice = new ArrayList<>(rows);
            twice.addAll(new Run().group("Users 1", users, run.end() + 5000, rampUp, loops, elapsed, think, parts, random).written());
            if (users > 1) {
                assertNotNull(look(twice), "run " + i + " and one behind it");
                counted++;
            }
        }
        assertTrue(silent > 400 && counted > 400, silent + " and " + counted);
    }

    /** Files that JMeter wrote, each of one run or a cut from one; and one of them with a second run behind it. */
    @Test
    void recordedFiles(@TempDir Path work) throws Exception {
        Path recorded = Path.of(SecondRunFinderTest.class.getResource("/jtl/valid-small.jtl").toURI()).getParent();
        List<Path> files;
        try (Stream<Path> all = Files.list(recorded)) {
            files = all.filter(f -> f.toString().endsWith(".jtl") && !f.endsWith("header-only.jtl")).sorted().collect(Collectors.toList());
        }
        assertTrue(files.size() > 30, files::toString);
        for (Path file : files) {
            assertNull(new JtlParser().parse(file.toFile(), "one").getMetadata().getSecondRun(), file.toString());
        }

        List<String> rows = new ArrayList<>(Files.readAllLines(recorded.resolve("transactions-ended-by-time.jtl")));
        for (String row : List.copyOf(rows.subList(1, rows.size()))) {
            int comma = row.indexOf(',');
            rows.add(Long.parseLong(row.substring(0, comma)) + 3_600_000 + row.substring(comma));
        }
        TestMetadata twice = new JtlParser().parse(Files.write(work.resolve("twice.jtl"), rows).toFile(), "twice").getMetadata();
        assertNotNull(twice.getSecondRun());
        assertEquals(7, twice.getSecondRun().getThreads(), twice.getSecondRun()::toString);
        assertEquals(4, twice.getSecondRun().getCounted(), twice.getSecondRun()::toString);
        assertTrue(twice.getSecondRun().getSilentTo() - twice.getSecondRun().getSilentFrom() > 3_500_000, twice.getSecondRun()::toString);
    }

    /** What the rows of a pause show as well: nothing is said, and FEATURES names it. */
    @Test
    void whatLooksLikeAPauseIsNotSaid() {
        List<Row> oneUser = new Run().group("Users 1", 1, T0, 0, 5, 200, 500, 0, new Random(1)).written();
        oneUser.addAll(new Run().group("Users 1", 1, T0 + 100_000, 0, 5, 200, 500, 0, new Random(1)).written());
        assertNull(look(oneUser), "one user");

        List<Row> another = new Run().group("Users 1", 4, T0, 0, 5, 200, 500, 0, new Random(1)).written();
        another.addAll(new Run().group("Clients 1", 4, T0 + 100_000, 0, 5, 200, 500, 0, new Random(1)).written());
        assertNull(look(another), "another plan: one group after the other");

        List<Row> killed = new ArrayList<>(new Run().group("Users 1", 4, T0, 0, 50, 200, 500, 0, new Random(1)).written().subList(0, 50));
        killed.addAll(new Run().group("Users 1", 4, T0 + 100_000, 0, 5, 200, 500, 0, new Random(1)).written());
        assertNull(look(killed), "all users at once behind a run that was killed");

        List<Row> twoGroups = new ArrayList<>();
        for (long at : new long[]{T0, T0 + 100_000}) {
            twoGroups.addAll(new Run().group("API-Browse 1", 1, at, 0, 5, 200, 500, 0, new Random(1))
                    .group("Web-Buy 2", 1, at + 5000, 0, 5, 200, 500, 0, new Random(2)).written());
        }
        assertNull(look(twoGroups), "one user in each group, and the names could be of two engines");
    }

    /** Every engine counts its own threads, and the numbers are the same on each. */
    @Test
    void severalEnginesOfOneRunAreOneRun() {
        Random random = new Random(290);
        int said = 0;
        for (int i = 0; i < 200; i++) {
            int users = 2 + random.nextInt(5);
            List<Row> rows = new ArrayList<>();
            for (String host : new String[]{"10.0.0.1:1099-Users 1", "10.0.0.2:1099-Users 1"}) {
                rows.addAll(new Run().group(host, users, T0, 0, 1 + random.nextInt(4), 300, 20_000, 0, random).written());
            }
            rows.sort(Comparator.comparingLong(r -> r.written));
            assertNull(look(rows), "run " + i);
            List<Row> twice = new ArrayList<>(rows);
            rows.forEach(r -> {
                Row later = new Row(r.thread, r.start + 3_600_000, r.end + 3_600_000, r.written + 3_600_000);
                later.count = r.count;
                twice.add(later);
            });
            said += look(twice) != null ? 1 : 0;
        }
        assertEquals(200, said, "two runs of them are two runs");
    }

    /** Each engine runs a group of its own, so the groups' numbers differ too, and each counts its own threads alone. */
    @Test
    void enginesWithAGroupEachAreOneRun() {
        for (String host : new String[]{"10.0.0.%d:1099", "load-%d", "eu-west-%d.example"}) {
            String browse = String.format(host, 1) + "-Browse 1-";
            String buy = String.format(host, 2) + "-Buy 2-";
            SecondRunFinder finder = new SecondRunFinder();
            for (long at : new long[]{T0, T0 + 30_000}) {
                finder.add(2, at, at + 100, null, browse + 1, false);
                finder.add(2, at + 10, at + 120, null, browse + 2, false);
                finder.add(2, at + 20, at + 130, null, buy + 1, false);
                finder.add(2, at + 30, at + 140, null, buy + 2, false);
            }
            assertNull(finder.find(), () -> "a pause: " + browse);

            // Another run an hour later: the first engine counts one thread, and its second one starts after that
            finder.add(1, T0 + 3_600_000, T0 + 3_600_100, null, browse + 1, false);
            finder.add(2, T0 + 3_600_200, T0 + 3_600_300, null, browse + 2, false);
            SecondRun seen = finder.find();
            assertNotNull(seen, () -> "a second run: " + browse);
            assertEquals(2, seen.getThreads());
            assertEquals(1, seen.getCounted());
        }
    }

    @Test
    void theCountOfAGroupIsHeldAgainstItsGroup() {
        SecondRunFinder finder = new SecondRunFinder();
        // grpThreads: each group has one thread, and both are there after the pause
        for (long at : new long[]{T0, T0 + 30_000}) {
            finder.add(1, at, at + 100, null, "Browse 1-1", true);
            finder.add(1, at + 10, at + 120, null, "Buy 2-1", true);
        }
        assertNull(finder.find());
    }

    /** A sample is written when it ends, so a long one comes behind the rows that made the silence. */
    @Test
    void theSilenceEndsWhereTheFirstSampleBegan() {
        SecondRunFinder finder = new SecondRunFinder();
        finder.add(2, T0, T0 + 100, null, "Users 1-1", false);
        finder.add(1, T0, T0 + 110, null, "Users 1-2", false);
        finder.add(2, T0 + 60_000, T0 + 60_100, null, "Users 1-1", false);
        assertNull(finder.find(), "the second user is not back yet");
        finder.add(2, T0 + 59_000, T0 + 62_000, null, "Users 1-2", false);
        finder.add(2, T0 + 62_010, T0 + 62_100, null, "Users 1-2", false);
        assertEquals(T0 + 59_000, finder.find().getSilentTo());
        assertEquals(T0 + 110, finder.find().getSilentFrom());
        finder.clear();
        assertNull(finder.find());
    }

    /** Sorted by time stamp, a sample stands before the ones that ended while it ran, and was counted after them. */
    @Test
    void aSortedFileOfOneRun() {
        SecondRunFinder finder = new SecondRunFinder();
        finder.add(2, T0, T0 + 100, null, "Users 1-1", false);
        finder.add(2, T0 + 5, T0 + 90, null, "Users 1-2", false);
        finder.add(1, T0 + 30_000, T0 + 30_800, null, "Users 1-1", false);
        finder.add(2, T0 + 30_010, T0 + 30_110, null, "Users 1-2", false);
        assertNull(finder.find());
    }

    /** The results of two JMeters that ran at the same time, one file put behind the other: no second run. */
    @Test
    void twoJMetersSideBySide() {
        Random random = new Random(875);
        for (int i = 0; i < 200; i++) {
            int users = 2 + random.nextInt(5);
            List<Row> rows = new ArrayList<>();
            for (int jmeter = 0; jmeter < 2; jmeter++) {
                rows.addAll(new Run().group("Users 1", users, T0, 5000, 2 + random.nextInt(4), 300, 20_000, 2, random).written());
            }
            assertNull(look(rows), "pair " + i);
        }
    }

    /**
     * The same two, their rows merged by time: a thread's name has two samples at one moment. Before a pause that both make,
     * the last row is of the one that has a single thread left, and the other one's three come back after it.
     */
    @Test
    void twoJMetersMergedByTime() {
        SecondRunFinder finder = new SecondRunFinder();
        for (long jmeter : new long[]{T0, T0 + 50}) {
            for (int user = 1; user <= 3; user++) {
                finder.add(3, jmeter + 10 * user, jmeter + 10 * user + 100, null, "Users 1-" + user, false);
            }
        }
        finder.add(1, T0 + 200, T0 + 300, null, "Users 1-1", false);
        for (int user = 1; user <= 3; user++) {
            finder.add(3, T0 + 30_000 + 10 * user, T0 + 30_100 + 10 * user, null, "Users 1-" + user, false);
        }
        assertNull(finder.find());
    }

    @Test
    void rowsThatNameNoThreadOrCountNoneShowNothing() {
        SecondRunFinder finder = new SecondRunFinder();
        for (long at : new long[]{T0, T0 + 30_000}) {
            finder.add(1, at, at + 100, null, "main", false);
            finder.add(1, at, at + 100, null, null, false);
            finder.add(0, at, at + 100, null, "Users 1-1", false);
            finder.add(0, at, at + 100, null, "Users 1-2", false);
        }
        assertNull(finder.find());
    }
}
