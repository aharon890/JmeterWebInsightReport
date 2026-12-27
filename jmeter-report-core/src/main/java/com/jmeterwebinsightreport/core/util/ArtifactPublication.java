package com.jmeterwebinsightreport.core.util;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Stage a whole artifact set, then put it on disk in one tight sequence.
 *
 * <p><b>Why per-file atomicity was not enough.</b> {@link AtomicFileWriter} guarantees that each
 * file is either its old contents or its new contents, never a prefix of the new ones. It says
 * nothing about the <em>set</em>. Report generation used to write HTML, then serialise and write
 * the payload, then serialise and write the CI/CD JSON, then build and write the JUnit XML — with
 * all the expensive work happening <em>between</em> the writes. A kill, a full disk or an ACL
 * change anywhere in that span left this run's HTML beside the previous run's JSON: mixed
 * content, no concurrency required. Worse, the HTML landed before the payload it references, so a
 * failed payload write left a brand-new report pointing at the previous run's chart data, from a
 * process that exited 0.
 *
 * <p>Staging everything first shrinks the exposed window from "the whole render" — seconds to
 * minutes on a large run — to "four renames". It does <b>not</b> make the set atomic: no
 * filesystem primitive replaces N files at once, on POSIX or NTFS. That residual window is why
 * every artifact also carries a run identity, so a set that does get mixed says so instead of
 * being believed.
 *
 * <p><b>Publish order is the reverse of the dependency order.</b> The payload goes first and the
 * HTML that loads it second, so a reader who opens the directory mid-publish never finds a page
 * whose {@code <script src>} points at a file that is not there yet. The JSON and XML follow;
 * nothing reads them at open time.
 *
 * <p>Not thread-safe: one instance belongs to one report generation.
 */
public final class ArtifactPublication implements AutoCloseable {

    /** One artifact that could not be moved into place. */
    public static final class Failure {
        private final File target;
        private final IOException cause;
        private final String leftBehind;

        Failure(File target, IOException cause, String leftBehind) {
            this.target = target;
            this.cause = cause;
            this.leftBehind = leftBehind;
        }

        public File target() {
            return target;
        }

        public IOException cause() {
            return cause;
        }

        /**
         * For a critical artifact: what of the abandoned set could not be taken back out of the directory, in words;
         * null when the directory is as it was.
         */
        public String leftBehind() {
            return leftBehind;
        }
    }

    private static final class Staged {
        private final File target;
        private final Path staging;

        Staged(File target, Path staging) {
            this.target = target;
            this.staging = staging;
        }
    }

    /**
     * A file that is replaced, and the copy of what was there: {@code earlier} is null when nothing was, and when the
     * copy could not be made, which {@code notCopied} says.
     */
    private static final class Replaced {
        private final Path target;
        private final Path earlier;
        private final IOException notCopied;

        Replaced(Path target, Path earlier, IOException notCopied) {
            this.target = target;
            this.earlier = earlier;
            this.notCopied = notCopied;
        }
    }

    /** {@link AtomicFileWriter#publish}, or a test's own that fails where a file system rarely does. */
    interface Mover {
        void move(Path staged, Path target) throws IOException;
    }

    /** {@link #copyOf}, or a test's own: a disk with no room left. */
    interface Copier {
        void copy(Path from, Path to) throws IOException;

        /** Gives the copy the file's own time, which some folders refuse. */
        default void asOldAs(Path file, Path copy) throws IOException {
            Files.setLastModifiedTime(copy, Files.getLastModifiedTime(file));
        }
    }

    private final List<Staged> staged = new ArrayList<>(4);
    private final Mover mover;
    private final Copier copier;

    public ArtifactPublication() {
        this(AtomicFileWriter::publish);
    }

    ArtifactPublication(Mover mover) {
        this(mover, ArtifactPublication::copyOf);
    }

    ArtifactPublication(Mover mover, Copier copier) {
        this.mover = mover;
        this.copier = copier;
    }

    /**
     * Write the content to a staging file beside its target, and stop.
     *
     * <p>Throws on failure, and the caller decides how much that matters: a payload that cannot
     * be staged is fatal to the report, a JUnit XML that cannot be staged is worth recording and
     * carrying on from. Nothing is left behind on a throw.
     */
    public void stage(File target, AtomicFileWriter.ContentWriter content) throws IOException {
        staged.add(new Staged(target, AtomicFileWriter.stage(target, content)));
    }

    /** @see #stage(File, AtomicFileWriter.ContentWriter) */
    public void stage(File target, String content) throws IOException {
        stage(target, writer -> writer.write(content));
    }

    /** Has this target already been staged? */
    public boolean isStaged(File target) {
        for (Staged s : staged) {
            if (s.target.equals(target)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Move every staged file into place, in staging order.
     *
     * <p>Does not stop at the first failure, unless the file is named critical
     * ({@link #publish(File...)}). One unwritable {@code .json} path must not cost the
     * operator the report that was already staged successfully beside it — that is the same
     * judgement the JSON and XML writers have always made, applied to the publish step. Every
     * failure is returned so the caller can mark that artifact and decide whether the set is
     * complete enough to call the run a success.
     *
     * <p>Published entries are dropped from the pending list, so {@link #close} after a partial
     * publish cleans up exactly the ones that never landed.
     *
     * @return the artifacts that could not be published, in order; empty when the whole set landed
     */
    public List<Failure> publish() {
        return publish(new File[0]);
    }

    /**
     * Publish the set, abandoning the rest once one of {@code critical} cannot be published.
     *
     * <p>The report is what every other artifact describes. Publishing a CI/CD JSON beside a
     * report that never landed produces a summary of a file that does not exist — a pipeline
     * reads it, believes it, and gates on numbers whose report cannot be opened. That is the
     * mixed-set outcome this class exists to prevent, arriving from the inside.
     *
     * <p>Measured: with a directory sitting at the HTML's path, the HTML failed its rename and
     * the JSON published happily behind it. Anything not reached stays staged, so {@link #close}
     * removes it and the directory is left as it was.
     *
     * <p>A large report is two files, the page and its chart data, and is no report without either. So
     * while a critical artifact is still to come, each file that is replaced is copied first, and put back
     * when that one cannot be published: the earlier report in the directory is whole again, and a file
     * that was not there before is gone again. A copy, not a rename of the earlier file: whatever stops
     * the replacement, a read-only file or a folder at its name, must go on stopping it.
     *
     * <p>What this cannot promise. A process killed between the two renames leaves the new chart data beside
     * the earlier page, and a file that cannot be put back stays as it is, which {@link Failure#leftBehind()}
     * says. A file that cannot be copied first, as on a disk with no room left, is replaced all the same: the
     * new report is on the disk already and only has to be moved, and a report that can be had is worth more
     * than the way back to the earlier one. A copy that is whole is that way back, also in a folder that does not
     * let its time be set: the earlier file is then put back as it was, and only looks newer than it is.
     *
     * @param critical the artifacts nothing may outlive; one that was never staged is ignored
     */
    public List<Failure> publish(File... critical) {
        List<File> stopAt = Arrays.asList(critical);
        int criticalToCome = 0;
        for (Staged s : staged) {
            criticalToCome += stopAt.contains(s.target) ? 1 : 0;
        }
        List<Failure> failures = new ArrayList<>(0);
        List<Replaced> replaced = new ArrayList<>(1);
        try {
            for (Staged s : new ArrayList<>(staged)) {
                boolean isCritical = stopAt.contains(s.target);
                criticalToCome -= isCritical ? 1 : 0;
                Replaced now = criticalToCome > 0 ? keep(s.target) : null;
                boolean moved = false;
                try {
                    mover.move(s.staging, s.target.toPath());
                    moved = true;
                    staged.remove(s);
                    if (now != null) {
                        replaced.add(now);
                    } else {
                        // The report is complete: nothing after this takes it back
                        for (Replaced r : replaced) {
                            delete(r.earlier);
                        }
                        replaced.clear();
                    }
                } catch (IOException e) {
                    // Name the TARGET, not the staging file.
                    //
                    // The NIO file exceptions carry the path they failed on, which for a move is the
                    // SOURCE — so a failure to publish reported itself as
                    // "access denied: .web-insight-report.json.26572-f3daf593.tmp", naming an
                    // internal temp file the operator has never heard of and cannot act on, while
                    // the thing that was wrong was the destination. Measured, on a run where a
                    // directory sat at the .json's path.
                    failures.add(new Failure(s.target, new IOException(
                            "could not be moved into place: " + s.target.getAbsolutePath()
                                    + " (" + reason(e) + ")", e), isCritical ? putBack(replaced) : null));
                    if (isCritical) {
                        break;
                    }
                } finally {
                    if (!moved && now != null) {
                        delete(now.earlier);
                    }
                }
            }
        } finally {
            // Anything still here was replaced before an Error, which leaves no failure to return
            putBack(replaced);
        }
        return failures.isEmpty() ? Collections.emptyList() : failures;
    }

    /** What is at {@code target} before it is replaced: a copy of the file, beside it, and as old where that may be set. */
    private Replaced keep(File target) {
        if (!target.isFile()) {
            return new Replaced(target.toPath(), null, null);
        }
        Path copy = null;
        boolean whole = false;
        try {
            copy = AtomicFileWriter.stagingSibling(target);
            copier.copy(target.toPath(), copy);
            try {
                copier.asOldAs(target.toPath(), copy);
            } catch (IOException e) {
                // A folder may take a file and refuse its time: the copy is whole, and only not as old (F-829)
            }
            whole = true;
            return new Replaced(target.toPath(), copy, null);
        } catch (IOException e) {
            return new Replaced(target.toPath(), null, e);
        } finally {
            if (!whole) {
                delete(copy);
            }
        }
    }

    /** Undoes what was replaced, and forgets it. Null when all of it is undone, else what is not, in words. */
    private String putBack(List<Replaced> replaced) {
        StringBuilder left = new StringBuilder();
        for (Replaced r : replaced) {
            if (r.notCopied != null) {
                left.append(left.length() == 0 ? "" : "; ").append(r.target.toAbsolutePath())
                        .append(" is this run's: the earlier one could not be copied before it was replaced (")
                        .append(reason(r.notCopied)).append(")");
                continue;
            }
            try {
                if (r.earlier != null) {
                    mover.move(r.earlier, r.target);
                } else {
                    Files.deleteIfExists(r.target);
                }
            } catch (IOException e) {
                left.append(left.length() == 0 ? "" : "; ").append(r.target.toAbsolutePath())
                        .append(" is this run's and could not be ")
                        .append(r.earlier == null ? "taken away again"
                                : "put back: the earlier one is in " + r.earlier.toAbsolutePath())
                        .append(" (").append(reason(e)).append(")");
            }
        }
        replaced.clear();
        return left.length() == 0 ? null : left.toString();
    }

    /**
     * The file with its permissions, except the read-only mark on Windows: a file that has it cannot be deleted there,
     * and a folder that refuses file times refuses to take the mark off as well, so the copy would stay (F-829).
     */
    private static void copyOf(Path from, Path to) throws IOException {
        if (File.separatorChar == '\\' && !from.toFile().canWrite()) {
            try (InputStream content = Files.newInputStream(from)) {
                Files.copy(content, to);
            }
        } else {
            Files.copy(from, to);
        }
    }

    private static void delete(Path file) {
        try {
            if (file != null) {
                Files.deleteIfExists(file);
            }
        } catch (IOException ignored) {
            // Best effort; the sweep will collect it once this process is gone.
        }
    }

    /**
     * The short "why" for a failed move, without repeating the path the caller already has.
     *
     * <p>{@code FileSystemException.getMessage()} is the offending filename and nothing else, so
     * it says nothing on its own; {@link java.nio.file.FileSystemException#getReason()} is the
     * half that explains, and the exception type is the fallback when even that is absent.
     */
    private static String reason(IOException e) {
        if (e instanceof java.nio.file.AccessDeniedException) {
            return "access denied";
        }
        if (e instanceof java.nio.file.FileSystemException) {
            String reason = ((java.nio.file.FileSystemException) e).getReason();
            if (reason != null && !reason.trim().isEmpty()) {
                return reason.trim();
            }
            return e.getClass().getSimpleName();
        }
        String message = e.getMessage();
        return message != null && !message.trim().isEmpty()
                ? message.trim() : e.getClass().getSimpleName();
    }

    /**
     * Delete anything staged that was never published.
     *
     * <p>Not merely tidiness. A leftover staging file in a {@code jmeter -g -o} output directory
     * makes JMeter refuse the <em>next</em> run outright, because it will not write into a
     * directory that is not empty — so an abandoned publication would turn one failed run into
     * every subsequent run failing at startup.
     */
    @Override
    public void close() {
        for (Staged s : staged) {
            delete(s.staging);
        }
        staged.clear();
    }
}
