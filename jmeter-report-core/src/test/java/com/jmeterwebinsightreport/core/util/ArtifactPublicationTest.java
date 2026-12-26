package com.jmeterwebinsightreport.core.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The set, not the file.
 *
 * <p>Per-file atomicity says nothing about four files. Generation used to write HTML, then
 * serialise and write the payload, then serialise and write the JSON, then build and write the
 * XML — with all the expensive work happening BETWEEN the writes. A kill or a full disk anywhere
 * in that span left this run's HTML beside the previous run's JSON, with no concurrency involved
 * at all.
 */
class ArtifactPublicationTest {

    @TempDir
    Path dir;

    private File file(String name) {
        return new File(dir.toFile(), name);
    }

    private String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private long strayTempFiles() throws IOException {
        try (java.util.stream.Stream<Path> entries = Files.list(dir)) {
            return entries.filter(p -> p.getFileName().toString().startsWith(".")
                    && p.getFileName().toString().endsWith(".tmp")).count();
        }
    }

    @Test
    void nothingIsVisibleUntilPublish() throws IOException {
        File html = file("report.html");
        File json = file("report.json");

        try (ArtifactPublication publication = new ArtifactPublication()) {
            publication.stage(html, "<html>new</html>");
            publication.stage(json, "{\"new\":true}");

            assertFalse(html.exists(), "staged is not published");
            assertFalse(json.exists(), "staged is not published");

            assertTrue(publication.publish().isEmpty());

            assertEquals("<html>new</html>", read(html));
            assertEquals("{\"new\":true}", read(json));
        }
        assertEquals(0, strayTempFiles());
    }

    /**
     * The window that used to be the whole render is now four renames.
     *
     * <p>An abandoned publication — the process gave up between staging and publishing — must
     * leave the previous run's set completely intact. Before staging existed, this was the
     * mixed-set case: the HTML had already landed and the JSON never did.
     */
    @Test
    void anAbandonedPublicationLeavesThePreviousSetUntouched() throws IOException {
        File html = file("report.html");
        File json = file("report.json");
        AtomicFileWriter.write(html, "<html>PREVIOUS</html>");
        AtomicFileWriter.write(json, "{\"run\":\"PREVIOUS\"}");

        try (ArtifactPublication publication = new ArtifactPublication()) {
            publication.stage(html, "<html>NEW</html>");
            publication.stage(json, "{\"run\":\"NEW\"}");
            // ...and then something goes wrong before publish(). close() runs.
        }

        assertEquals("<html>PREVIOUS</html>", read(html));
        assertEquals("{\"run\":\"PREVIOUS\"}", read(json));
        assertEquals(0, strayTempFiles(),
                "and no debris — a leftover staging file makes the next -g -o run refuse to start");
    }

    @Test
    void publishOrderIsStagingOrder() throws IOException {
        // The payload is staged first and therefore published first: the page that loads it must
        // never appear in the directory ahead of it, or a reader opening the report mid-publish
        // gets a <script src> pointing at nothing.
        File data = file("web-insight-data.js");
        File html = file("report.html");

        try (ArtifactPublication publication = new ArtifactPublication()) {
            publication.stage(data, "window.__WIR_DATA__={};");
            publication.stage(html, "<html></html>");

            assertTrue(publication.isStaged(data));
            assertTrue(publication.isStaged(html));
            assertFalse(publication.isStaged(file("nothing.json")));

            publication.publish();
        }
        assertTrue(data.exists());
        assertTrue(html.exists());
    }

    /**
     * One artifact that cannot be published must not cost the operator the others.
     *
     * <p>Same judgement the JSON and XML writers have always made, applied to the publish step:
     * a report is still worth having when its CI/CD sibling fails. What must not happen is the
     * failure being silent, so every one is returned.
     */
    @Test
    void aFailedPublishIsReportedAndTheRestStillLand() throws IOException {
        File html = file("report.html");
        File blocked = file("report.json");
        assertTrue(blocked.mkdir(), "a directory in the .json's place — the move cannot succeed");

        List<ArtifactPublication.Failure> failures;
        try (ArtifactPublication publication = new ArtifactPublication()) {
            publication.stage(html, "<html>ok</html>");
            publication.stage(blocked, "{}");
            failures = publication.publish();
        }

        assertEquals(1, failures.size());
        assertEquals(blocked, failures.get(0).target());
        assertNotNull(failures.get(0).cause());

        // The message must name the TARGET. The NIO file exceptions carry the path they failed
        // on, which for a move is the SOURCE — so this reported itself as
        // "access denied: .report.json.26572-f3daf593.tmp", naming an internal staging file the
        // operator has never heard of, while the thing that was wrong was the destination.
        String message = failures.get(0).cause().getMessage();
        assertTrue(message.contains(blocked.getAbsolutePath()), message);
        assertFalse(message.contains(".tmp"), "the staging file is an implementation detail: "
                + message);
        assertEquals("<html>ok</html>", read(html), "the report still published");
        assertTrue(blocked.isDirectory(), "and the thing in the way is untouched");
        assertEquals(0, strayTempFiles(), "the unpublished staging file is still cleaned up");
    }

    /**
     * Nothing outlives the report.
     *
     * <p>With a directory sitting at the HTML's path, the HTML failed its rename and the CI/CD
     * JSON published happily behind it — leaving a machine-readable summary of a report that
     * does not exist, which a pipeline reads and believes. That is the mixed-set outcome this
     * class exists to prevent, arriving from the inside rather than from another process.
     */
    @Test
    void nothingIsPublishedOnceTheReportItselfHasFailed() throws IOException {
        File html = file("report.html");
        File json = file("report.json");
        assertTrue(html.mkdir(), "a directory where the report goes — the move cannot succeed");

        List<ArtifactPublication.Failure> failures;
        try (ArtifactPublication publication = new ArtifactPublication()) {
            publication.stage(html, "<html></html>");
            publication.stage(json, "{}");
            failures = publication.publish(html);
        }

        assertEquals(1, failures.size(), "it stopped at the report rather than carrying on");
        assertEquals(html, failures.get(0).target());
        assertFalse(json.exists(),
                "a summary of a report that never landed must not be left behind");
        assertEquals(0, strayTempFiles(), "and the abandoned staging files are cleaned up");
    }

    /**
     * A page whose chart data is a file of its own is no report without it: the data is staged first, so when it
     * cannot be published nothing else is, and the earlier set in the directory is whole.
     */
    @Test
    void nothingIsPublishedOnceTheChartDataHasFailed() throws IOException {
        File data = file("data.js");
        File html = file("report.html");
        File json = file("report.json");
        Files.writeString(html.toPath(), "earlier page");
        Files.writeString(json.toPath(), "earlier summary");
        assertTrue(new File(data, "keep").mkdirs(), "a folder that is not empty where the chart data goes");

        List<ArtifactPublication.Failure> failures;
        try (ArtifactPublication publication = new ArtifactPublication()) {
            publication.stage(data, "window.__WIR_DATA__ = {}");
            publication.stage(html, "new page");
            publication.stage(json, "new summary");
            failures = publication.publish(html, data);
        }

        assertEquals(1, failures.size(), "it stopped at the chart data rather than carrying on");
        assertEquals(data, failures.get(0).target());
        assertEquals("earlier page", Files.readString(html.toPath()));
        assertEquals("earlier summary", Files.readString(json.toPath()));
        assertEquals(0, strayTempFiles(), "and the abandoned staging files are cleaned up");
    }

    /** The other way round: the chart data is in place already when the page turns out not to be replaceable. */
    @Test
    void theEarlierChartDataIsPutBackWhenThePageCannotBePublished() throws IOException {
        File data = file("data.js");
        File html = file("report.html");
        File json = file("report.json");
        Files.writeString(data.toPath(), "earlier data");
        assertTrue(data.setLastModified(1_700_000_000_000L));
        Files.writeString(json.toPath(), "earlier summary");
        assertTrue(new File(html, "keep").mkdirs(), "a folder that is not empty where the page goes");

        List<ArtifactPublication.Failure> failures = publishAReport(new ArtifactPublication(), data, html, json);

        assertEquals(1, failures.size());
        assertEquals(html, failures.get(0).target());
        assertNull(failures.get(0).leftBehind());
        assertEquals("earlier data", read(data));
        assertEquals(1_700_000_000_000L, data.lastModified(), "as old as it was");
        assertEquals("earlier summary", read(json));
        assertEquals(0, strayTempFiles(), "and no copy of it stays");
    }

    @Test
    void chartDataWithNoEarlierOneIsTakenAwayAgain() throws IOException {
        File data = file("data.js");
        File html = file("report.html");
        assertTrue(new File(html, "keep").mkdirs());

        publishAReport(new ArtifactPublication(), data, html, file("report.json"));

        assertFalse(data.exists(), "nothing of a report that was not published stays");
        assertEquals(0, strayTempFiles());
    }

    @Test
    void aReportThatIsPublishedLeavesNoCopyOfTheEarlierOne() throws IOException {
        File data = file("data.js");
        File html = file("report.html");
        Files.writeString(data.toPath(), "earlier data");
        Files.writeString(html.toPath(), "earlier page");

        assertTrue(publishAReport(new ArtifactPublication(), data, html, file("report.json")).isEmpty());

        assertEquals("new data", read(data));
        assertEquals("new page", read(html));
        assertEquals(0, strayTempFiles());
    }

    /** Windows replaces no read-only file, and deletes none either, so the copy of one may not be read-only. */
    @Test
    void readOnlyChartDataLeavesNoCopyOfItself() throws IOException {
        File data = file("data.js");
        File html = file("report.html");
        Files.writeString(data.toPath(), "earlier data");
        assertTrue(new File(html, "keep").mkdirs());
        assertTrue(data.setReadOnly());
        try {
            publishAReport(new ArtifactPublication(), data, html, file("report.json"));

            assertEquals("earlier data", read(data));
            assertEquals(0, strayTempFiles());
        } finally {
            data.setWritable(true);
        }
    }

    /** The one thing that cannot be promised: something holds the new chart data when it has to go again. */
    @Test
    void chartDataThatCannotBePutBackIsNamedWithTheCopyThatHoldsIt() throws IOException {
        File data = file("data.js");
        File html = file("report.html");
        Files.writeString(data.toPath(), "earlier data");
        int[] ontoData = {0};
        ArtifactPublication publication = new ArtifactPublication((staged, target) -> {
            if (target.equals(html.toPath()) || ontoData[0]++ > 0) {
                throw new java.nio.file.AccessDeniedException(staged.toString());
            }
            AtomicFileWriter.publish(staged, target);
        });

        ArtifactPublication.Failure failure = publishAReport(publication, data, html, file("report.json")).get(0);

        assertEquals(html, failure.target(), "what went wrong first");
        assertTrue(failure.leftBehind().contains(data.getAbsolutePath()), failure.leftBehind());
        try (java.util.stream.Stream<Path> entries = Files.list(dir)) {
            Path copy = entries.filter(p -> p.toString().endsWith(".tmp")).findFirst().orElseThrow();
            assertEquals("earlier data", Files.readString(copy));
            assertTrue(failure.leftBehind().contains(copy.toString()), failure.leftBehind());
        }
    }

    private static final ArtifactPublication.Copier FULL_DISK = (from, to) -> {
        Files.writeString(to, "half of it");
        throw new java.nio.file.FileSystemException(to.toString(), null, "No space left on device");
    };

    /** The new report is written already and is only moved: no room for a copy of the earlier chart data stops nothing. */
    @Test
    void aFullDiskThatHasNoRoomForTheCopyDoesNotCostTheReport() throws IOException {
        File data = file("data.js");
        File html = file("report.html");
        File json = file("report.json");
        Files.writeString(data.toPath(), "earlier data");
        Files.writeString(html.toPath(), "earlier page");

        assertTrue(publishAReport(new ArtifactPublication(AtomicFileWriter::publish, FULL_DISK), data, html, json).isEmpty());

        assertEquals("new data", read(data));
        assertEquals("new page", read(html));
        assertEquals("new summary", read(json));
        assertEquals(0, strayTempFiles(), "nor does the half copy stay");
    }

    @Test
    void chartDataThatWasNotCopiedIsNamedWhenThePageThenFails() throws IOException {
        File data = file("data.js");
        File html = file("report.html");
        Files.writeString(data.toPath(), "earlier data");
        assertTrue(new File(html, "keep").mkdirs(), "a folder that is not empty where the page goes");

        ArtifactPublication.Failure failure = publishAReport(new ArtifactPublication(AtomicFileWriter::publish, FULL_DISK),
                data, html, file("report.json")).get(0);

        assertEquals(html, failure.target());
        assertEquals("new data", read(data));
        assertTrue(failure.leftBehind().contains(data.getAbsolutePath()), failure.leftBehind());
        assertTrue(failure.leftBehind().contains("No space left on device"), failure.leftBehind());
        assertEquals(0, strayTempFiles());
    }

    /** A folder where files may be written but their times not be set. */
    private static final ArtifactPublication.Copier NO_TIMES = new ArtifactPublication.Copier() {
        @Override
        public void copy(Path from, Path to) throws IOException {
            Files.copy(from, to);
        }

        @Override
        public void asOldAs(Path file, Path copy) throws IOException {
            throw new java.nio.file.AccessDeniedException(copy.toString());
        }
    };

    /** The copy is whole, and only its time is not the earlier file's: it is the way back all the same (F-829). */
    @Test
    void theEarlierChartDataIsPutBackWhereItsTimeCannotBeSet() throws IOException {
        File data = file("data.js");
        File html = file("report.html");
        Files.writeString(data.toPath(), "earlier data");
        assertTrue(new File(html, "keep").mkdirs(), "a folder that is not empty where the page goes");

        List<ArtifactPublication.Failure> failures = publishAReport(
                new ArtifactPublication(AtomicFileWriter::publish, NO_TIMES), data, html, file("report.json"));

        assertEquals(1, failures.size());
        assertEquals(html, failures.get(0).target());
        assertEquals("earlier data", read(data));
        assertNull(failures.get(0).leftBehind(), "nothing of this run is left there");
        assertEquals(0, strayTempFiles());
    }

    @Test
    void aReportThatIsPublishedLeavesNoCopyWhereItsTimeCannotBeSet() throws IOException {
        File data = file("data.js");
        File html = file("report.html");
        Files.writeString(data.toPath(), "earlier data");

        assertTrue(publishAReport(new ArtifactPublication(AtomicFileWriter::publish, NO_TIMES), data, html,
                file("report.json")).isEmpty());

        assertEquals("new data", read(data));
        assertEquals("new page", read(html));
        assertEquals(0, strayTempFiles());
    }

    /**
     * The same with Windows' own rule on the folder, and with read-only chart data: the rule also stops the read-only
     * mark from being taken off, and Windows deletes no file that has it (F-829).
     */
    @Test
    @EnabledOnOs(OS.WINDOWS)
    void aFolderThatRefusesFileTimesKeepsTheEarlierReportAndNoCopy() throws IOException {
        for (boolean readOnlyData : new boolean[] {false, true}) {
            Path folder = Files.createDirectory(dir.resolve("read-only-data-" + readOnlyData));
            File data = new File(folder.toFile(), "data.js");
            File html = new File(folder.toFile(), "report.html");
            Files.writeString(data.toPath(), "earlier data");
            assertTrue(new File(html, "keep").mkdirs());
            assertTrue(!readOnlyData || data.setReadOnly());
            AclFileAttributeView rules = Files.getFileAttributeView(folder, AclFileAttributeView.class);
            List<AclEntry> before = rules.getAcl();
            List<AclEntry> noTimes = new ArrayList<>(before);
            noTimes.add(0, AclEntry.newBuilder().setType(AclEntryType.DENY).setPrincipal(Files.getOwner(folder))
                    .setPermissions(AclEntryPermission.WRITE_ATTRIBUTES)
                    .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT).build());
            rules.setAcl(noTimes);
            try {
                Path probe = Files.writeString(folder.resolve("probe"), "");
                assertThrows(java.nio.file.AccessDeniedException.class,
                        () -> Files.setLastModifiedTime(probe, FileTime.fromMillis(0)), "the rule holds");
                Files.delete(probe);

                ArtifactPublication.Failure failure = publishAReport(new ArtifactPublication(), data, html,
                        new File(folder.toFile(), "report.json")).get(0);

                assertEquals(readOnlyData ? data : html, failure.target());
                assertEquals("earlier data", read(data));
                assertNull(failure.leftBehind(), "read-only data: " + readOnlyData);
                assertArrayEquals(new String[] {"data.js", "report.html"}, sortedNames(folder), "and no copy of it");
            } finally {
                rules.setAcl(before);
                data.setWritable(true);
            }
        }
    }

    private static String[] sortedNames(Path folder) {
        String[] names = folder.toFile().list();
        java.util.Arrays.sort(names);
        return names;
    }

    /** Not every failure is an IOException: whatever ends the move, the copy of the earlier file goes. */
    @Test
    void aMoveThatEndsInAnotherWayLeavesNoCopyOfTheEarlierOne() throws IOException {
        File data = file("data.js");
        Files.writeString(data.toPath(), "earlier data");
        ArtifactPublication publication = new ArtifactPublication((staged, target) -> {
            throw new SecurityException("not allowed");
        });

        assertThrows(SecurityException.class, () -> publishAReport(publication, data, file("report.html"), file("report.json")));

        assertEquals("earlier data", read(data));
        assertEquals(0, strayTempFiles());

        ArtifactPublication notCopied = new ArtifactPublication(AtomicFileWriter::publish, (from, to) -> {
            Files.writeString(to, "half of it");
            throw new SecurityException("not allowed");
        });
        assertThrows(SecurityException.class, () -> publishAReport(notCopied, data, file("report.html"), file("report.json")));
        assertEquals("earlier data", read(data));
        assertEquals(0, strayTempFiles(), "nor half a copy");
    }

    private static List<ArtifactPublication.Failure> publishAReport(ArtifactPublication publication, File data,
                                                                    File html, File json) throws IOException {
        try (ArtifactPublication p = publication) {
            p.stage(data, "new data");
            p.stage(html, "new page");
            p.stage(json, "new summary");
            return p.publish(html, data);
        }
    }

    @Test
    void closingAfterAFullPublishIsHarmless() throws IOException {
        File html = file("report.html");
        ArtifactPublication publication = new ArtifactPublication();
        publication.stage(html, "<html></html>");
        assertTrue(publication.publish().isEmpty());

        publication.close();
        publication.close();

        assertTrue(html.exists(), "close must not undo a completed publish");
    }
}
