package com.jmeterwebinsightreport.report.listener;

import com.jmeterwebinsightreport.report.generator.NonZeroExit;
import org.apache.jmeter.JMeter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * Notices a run that JMeter breaks off without telling the report's listener that it ended (F-715). Its engine then ends on an error that
 * nobody reads - an Open Model schedule it cannot parse, another listener that fails at the start - and JMeter exits 0 as after a
 * good test, with no report. The one sign of it is the engine's thread: it is over, and no end came.
 *
 * <p>Ctrl+C, a kill and an exit of JMeter's own end the JVM while that thread still runs, so none of them is taken for this and
 * each keeps its exit code. Only for {@code jmeter -n} on this computer: JMeter's window has no exit code to give, and with remote
 * engines the engine is in another JVM.
 */
final class BrokenOffRuns implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(BrokenOffRuns.class);

    /** The watch over the engine that runs now, one for all listeners of its plan. */
    private static BrokenOffRuns watch;

    private final Thread engine;
    private final List<WebInsightReportListener> listeners = new ArrayList<>();

    private BrokenOffRuns(Thread engine) {
        this.engine = engine;
    }

    /** Called on the engine's thread, before it tells the first listener that the test started. */
    static void watch(WebInsightReportListener listener) {
        Thread current = Thread.currentThread();
        if (!JMeter.isNonGUI() || !current.getName().startsWith("StandardJMeterEngine")) {
            return;
        }
        synchronized (BrokenOffRuns.class) {
            if (watch == null || watch.engine != current) {
                watch = new BrokenOffRuns(current);
                // No daemon: once the engine is gone, this may be the last thread that keeps the JVM from exiting 0.
                new Thread(watch, "Web Insight Report: watching JMeter's engine").start();
            }
            // Here and not where it is turned on: an engine that is not watched must never be waited for
            listener.watched();
            watch.listeners.add(listener);
        }
    }

    @Override
    public void run() {
        try {
            engine.join();
            boolean exit = false;
            for (WebInsightReportListener listener : endOfWatch()) {
                exit |= listener.brokenOff();
            }
            if (exit) {
                waitForTheOtherThreads();
                NonZeroExit.now(NonZeroExit.FAIL_ON_ERROR);
            }
        } catch (InterruptedException e) {
            log.debug("No longer watching JMeter's engine", e);
        }
    }

    private List<WebInsightReportListener> endOfWatch() {
        synchronized (BrokenOffRuns.class) {
            if (watch == this) {
                watch = null;
            }
            return listeners;
        }
    }

    /**
     * Until this thread is the last that keeps the JVM going: a Thread Group that started before JMeter broke the test off runs
     * to its end, as it does without this plugin.
     */
    private static void waitForTheOtherThreads() throws InterruptedException {
        for (Thread other = anotherThread(); other != null; other = anotherThread()) {
            other.join();
        }
    }

    private static Thread anotherThread() {
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            // Java's launcher waits for the end of all others in the thread of that name
            if (thread != Thread.currentThread() && !thread.isDaemon() && thread.isAlive()
                    && !"DestroyJavaVM".equals(thread.getName())) {
                return thread;
            }
        }
        return null;
    }
}
