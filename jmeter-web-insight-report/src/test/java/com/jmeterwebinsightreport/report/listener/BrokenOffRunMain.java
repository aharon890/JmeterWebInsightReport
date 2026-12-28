package com.jmeterwebinsightreport.report.listener;

import org.apache.jmeter.JMeter;
import org.apache.jmeter.control.LoopController;
import org.apache.jmeter.engine.StandardJMeterEngine;
import org.apache.jmeter.samplers.AbstractSampler;
import org.apache.jmeter.samplers.Entry;
import org.apache.jmeter.samplers.SampleResult;
import org.apache.jmeter.testelement.AbstractTestElement;
import org.apache.jmeter.testelement.TestPlan;
import org.apache.jmeter.testelement.TestStateListener;
import org.apache.jmeter.threads.AbstractThreadGroup;
import org.apache.jmeter.threads.ListenerNotifier;
import org.apache.jmeter.threads.ThreadGroup;
import org.apache.jmeter.util.JMeterUtils;
import org.apache.jorphan.collections.HashTree;
import org.apache.jorphan.collections.ListedHashTree;

import java.io.File;

/**
 * One small test in a JVM of its own, run by JMeter's own engine as {@code jmeter -n} runs it: {@link BrokenOffRunTest} starts it
 * and reads what it says and its exit code.
 *
 * <p>Arguments: the output folder, how the test goes ({@code to-its-end}, {@code refused-group}, {@code failing-listener},
 * {@code exits-7} or {@code turned-on-by-another-thread}), then any property as {@code name=value}.
 */
public final class BrokenOffRunMain {

    /** Longer than the second JMeter's engine thread lives on once it has nothing to do. */
    private static final long SAMPLE_MILLIS = 2_500;

    static final String SAMPLE_ENDED = "the sample of the group before it ran to its end";
    /** JMeter saves the results file of a test without an end from a shutdown hook. */
    static final String HOOK_ENDED = "a shutdown hook that takes its time has ended";

    /** Static, as the next one, because JMeter gives each user a copy of the plan's elements made from their properties alone. */
    private static boolean exits;
    private static WebInsightReportListener report;

    private BrokenOffRunMain() {
    }

    public static void main(String[] args) throws Exception {
        System.setProperty(JMeter.JMETER_NON_GUI, "true");
        File properties = File.createTempFile("wir-broken-off-", ".properties");
        properties.deleteOnExit();
        JMeterUtils.loadJMeterProperties(properties.getPath());
        for (int i = 2; i < args.length; i++) {
            int eq = args[i].indexOf('=');
            JMeterUtils.setProperty(args[i].substring(0, eq), args[i].substring(eq + 1));
        }
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            pause(700);
            System.out.println(HOOK_ENDED);
        }));

        String how = args[1];
        exits = "exits-7".equals(how);
        report = new WebInsightReportListener();
        report.setProperty(WebInsightReportListener.REPORT_OUTPUT_DIR, args[0]);
        HashTree tree = new ListedHashTree();
        HashTree plan = tree.add(new TestPlan("plan"));
        if ("failing-listener".equals(how)) {
            plan.add(new FailsAtTheStart());
        }
        plan.add(oneUser(new ThreadGroup())).add(new SlowSample());
        if ("refused-group".equals(how)) {
            plan.add(oneUser(new RefusedGroup())).add(new SlowSample());
        }
        plan.add(report);
        if ("turned-on-by-another-thread".equals(how)) {
            plan.add(new TurnsTheReportOn());
        }
        StandardJMeterEngine engine = new StandardJMeterEngine();
        engine.configure(tree);
        engine.runTest();
    }

    private static AbstractThreadGroup oneUser(AbstractThreadGroup group) {
        LoopController loop = new LoopController();
        loop.setLoops(1);
        group.setName(group.getClass().getSimpleName());
        group.setNumThreads(1);
        group.setSamplerController(loop);
        return group;
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** As JMeter's Open Model Thread Group with a schedule it cannot read: the error leaves the engine's run. */
    public static final class RefusedGroup extends ThreadGroup {
        private static final long serialVersionUID = 1L;

        @Override
        public void start(int groupNum, ListenerNotifier notifier, ListedHashTree tree, StandardJMeterEngine engine) {
            throw new IllegalStateException("Unexpected input");
        }
    }

    /** As a Backend Listener with an address it cannot use. */
    public static final class FailsAtTheStart extends AbstractTestElement implements TestStateListener {
        private static final long serialVersionUID = 1L;

        @Override
        public void testStarted() {
            throw new IllegalStateException("no such address");
        }

        @Override
        public void testStarted(String host) {
            testStarted();
        }

        @Override
        public void testEnded() {
        }

        @Override
        public void testEnded(String host) {
        }
    }

    /** Turns the report's listener on again once it has heard the end, on a thread that is no engine's. */
    public static final class TurnsTheReportOn extends AbstractTestElement implements TestStateListener {
        private static final long serialVersionUID = 1L;

        @Override
        public void testStarted() {
        }

        @Override
        public void testStarted(String host) {
        }

        @Override
        public void testEnded() {
            Thread another = new Thread(() -> report.setRunningVersion(true));
            another.start();
            try {
                another.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        @Override
        public void testEnded(String host) {
            testEnded();
        }
    }

    public static final class SlowSample extends AbstractSampler {
        private static final long serialVersionUID = 1L;

        @Override
        public SampleResult sample(Entry e) {
            if (exits) {
                System.exit(7);
            }
            SampleResult result = new SampleResult();
            result.setSampleLabel("GET /a");
            result.sampleStart();
            pause(SAMPLE_MILLIS);
            result.setSuccessful(true);
            result.sampleEnd();
            System.out.println(SAMPLE_ENDED);
            return result;
        }
    }
}
