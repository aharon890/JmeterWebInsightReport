package com.jmeterwebinsightreport.report.generator;

import com.jmeterwebinsightreport.ConsoleText;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Arranges a non-zero process status without throwing.
 *
 * <p>Extracted from the listener because both ingestion paths now need it and they must not
 * answer differently. The listener never had a choice — an exception thrown from
 * {@code testEnded} becomes:
 *
 * <pre>WARN o.a.j.e.StandardJMeterEngine: Error encountered during shutdown of
 * com.jmeterwebinsightreport.report.listener.WebInsightReportListener@4392fbe0</pre>
 *
 * <p>...and the process still exits 0, so throwing produces a warning in a log file nobody
 * reads and changes nothing. An Error does worse: JMeter's engine keeps it without a word, and
 * the listeners after this one never hear that the test ended.
 *
 * <p>The exporter <em>does</em> have a choice: an {@code ExportException} propagates and JMeter
 * exits 1 on its own. It is still the wrong one for a <em>configuration</em> error. JMeter
 * renders that exception as {@code ERROR o.a.j.JMeter: An error occurred:} followed by a full
 * stack trace through {@code ReportGenerator.exportData}, which reads as a plugin crash when
 * what actually happened is that someone typed {@code responseTimeish}. The findings, the
 * {@code CONFIG ERROR} marker and one {@code ERROR} line already say everything there is to
 * say; twelve frames of JMeter internals say nothing and bury it.
 *
 * <p>It also cost the tests a real check: {@code log_has_stacktrace} is how N08/N09 catch the
 * variant the file assertions cannot see — an exception caught and logged, leaving a complete
 * set of artifacts and a rule silently unjudged. A stack trace the suite has to expect is a
 * stack trace the suite can no longer notice.
 *
 * <p>A genuine artifact failure still throws on the exporter path. That one <em>is</em>
 * exceptional — an IO error — and JMeter's own reporting of it is appropriate.
 *
 * <p>Why {@link Runtime#halt} from a shutdown hook rather than {@code System.exit} inline: on
 * the listener path {@code testEnded} runs while other listeners still have theirs pending, so
 * exiting inline can cut off a {@code SimpleDataWriter} mid-flush and truncate the JTL —
 * trading a report for a corrupted results file. A hook runs after JMeter's own shutdown has
 * completed, and {@code halt} from inside one sets the process status even though JMeter
 * itself exits 0.
 */
public final class NonZeroExit {

    private static final Logger log = LoggerFactory.getLogger(NonZeroExit.class);

    private static final String EXITING = "WEB-INSIGHT-REPORT: exiting 1 because ";

    /** One shutdown hook per JVM, however many reasons it is given. */
    private static final AtomicBoolean HOOKED = new AtomicBoolean(false);

    /** The flag the exit is arranged for, the first one asked; null while nothing has gone wrong. */
    private static final AtomicReference<String> ARRANGED_FOR = new AtomicReference<>();

    /** What is still to do when the JVM ends, before the exit; null for nothing. */
    private static volatile Runnable whenTheJvmEnds;

    /**
     * Every call, counted - not only the first, which {@link #ARRANGED_FOR} already records. A test of a
     * path that must never arrange an exit (the listener panel's Rebuild button: in a GUI session it
     * would hang a {@code halt(1)} on the user's JMeter) compares this before and after; the boolean
     * cannot answer that once any earlier test in the same JVM has arranged one.
     */
    private static final AtomicInteger CALLS = new AtomicInteger();

    private NonZeroExit() {
    }

    /** How many times {@link #arrange} has been called in this JVM. For tests, through {@code NonZeroExitProbe}. */
    static int calls() {
        return CALLS.get();
    }

    /**
     * Registers the hook ahead of the work that may fail. It does nothing until {@link #arrange} is called, and
     * arranging then needs no memory: a listener whose report ran out of heap has none to build a thread with.
     */
    public static void prepare() {
        hooked();
    }

    /**
     * Runs {@code work} when the JVM ends, in the one hook: a hook of its own would run beside this one, and be cut
     * off by its {@code halt}. The last one given counts.
     */
    public static void whenTheJvmEnds(Runnable work) {
        whenTheJvmEnds = work;
        hooked();
    }

    /** Whether the hook is registered; false when the JVM is already shutting down and takes no more. */
    private static boolean hooked() {
        if (!HOOKED.compareAndSet(false, true)) {
            return true;
        }
        try {
            Runtime.getRuntime().addShutdownHook(new Thread(NonZeroExit::theJvmEnds, "webinsight-nonzero-exit"));
            return true;
        } catch (IllegalStateException alreadyShuttingDown) {
            HOOKED.set(false);
            return false;
        }
    }

    private static void theJvmEnds() {
        try {
            Runnable work = whenTheJvmEnds;
            if (work != null) {
                work.run();
            }
        } finally {
            exitIfArranged();
        }
    }

    private static void exitIfArranged() {
        String flag = ARRANGED_FOR.get();
        if (flag == null) {
            return;
        }
        try {
            System.err.println(ConsoleText.line(EXITING + flag + "=true"));
            System.err.flush();
        } finally {
            // Whatever became of the line: a JVM with no heap left cannot build it, and still has to exit 1.
            Runtime.getRuntime().halt(1);
        }
    }

    /**
     * The exit alone, before a word is said: one reference is set, so a JVM with a full heap can still do it. It
     * needs {@link #prepare} to have run; {@link #arrange} then says why, if there is memory to say it with.
     */
    public static void stand(String flag) {
        ARRANGED_FOR.compareAndSet(null, flag);
    }

    /**
     * Makes this JVM exit with status 1 when it ends, from a shutdown hook that halts it.
     *
     * @param flag the property that asked for this, e.g. {@code webinsight.report.failonassert}.
     *        Named rather than assumed: two different flags arrange this exit, and the message
     *        hardcoded {@code failonerror=true} for both — so an operator who had deliberately
     *        set {@code failonerror=false} and armed {@code failonassert} was told, on the one
     *        line CI shows them, that a flag they had turned off had failed their build.
     * @param reason what to log and print — already-formatted, user-facing text, not a throwable
     */
    public static void arrange(String flag, String reason) {
        // Every reason is logged; the hook is registered once. A run can have two things wrong at
        // the same time — a lost artifact and a broken gate — and both branches now report
        // independently, which is the point; what must not double is the exit itself, or the
        // shutdown prints "exiting 1 because …" twice and the second hook races a halted JVM.
        CALLS.incrementAndGet();
        // The exit before the log line: a log line that cannot be written must not cost the exit code.
        stand(flag);
        boolean hooked = hooked();
        log.error("{}=true — this run will exit 1: {}", flag, reason);
        if (!hooked) {
            // Too late to register a hook. Nothing useful left to do; the marker has already
            // been printed, which is the part CI can actually key on.
            log.error("Could not arrange a non-zero exit: shutdown is already in progress");
        }
    }

    /**
     * Ends the JVM with status 1, for a run that has nothing left to do. Unlike the halt that {@link #arrange} asks for, this
     * lets every shutdown hook end first: after a test that JMeter broke off, its own hook is what saves the results file.
     */
    public static void now(String flag) {
        System.err.println(ConsoleText.line(EXITING + flag + "=true"));
        System.exit(1);
    }

    /** {@link #arrange(String, String)} with {@code cause} in words, which are found only once the exit stands. */
    public static void arrange(String flag, Throwable cause) {
        stand(flag);
        arrange(flag, ReportArtifacts.describe(cause));
    }

    /** {@link #arrange(String, String)} for a FAIL, whose verdict line is written only once the exit stands. */
    public static void arrange(String flag, ReportArtifacts judged) {
        stand(flag);
        arrange(flag, judged.verdictLine());
    }

    /** The flag that makes a configuration error fatal. Defaults to true. */
    public static final String FAIL_ON_ERROR = "webinsight.report.failonerror";

    /** The flag that makes a FAIL verdict fatal. Defaults to false, and stays that way. */
    public static final String FAIL_ON_ASSERT = "webinsight.report.failonassert";

    /**
     * The flag that makes a server-data problem fatal — a collection that failed, coverage under
     * the floor, a server assert that cannot run, a refused or missing payload. Defaults to false:
     * the server tab is a bonus on top of the client report, and nothing about server data may
     * change the exit code unless a team asks for it. Set, it restores exactly the 4.0.x fold.
     */
    public static final String FAIL_ON_SERVER_ERROR = "webinsight.report.server.failonerror";
}
