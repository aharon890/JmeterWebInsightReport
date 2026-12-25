package com.jmeterwebinsightreport.report.listener;

import com.jmeterwebinsightreport.core.model.ReportData;
import com.jmeterwebinsightreport.core.stats.LiveStatisticsEngine;
import org.apache.jmeter.control.LoopController;
import org.apache.jmeter.engine.StandardJMeterEngine;
import org.apache.jmeter.samplers.AbstractSampler;
import org.apache.jmeter.samplers.Entry;
import org.apache.jmeter.samplers.SampleResult;
import org.apache.jmeter.testelement.AbstractTestElement;
import org.apache.jmeter.testelement.TestPlan;
import org.apache.jmeter.testelement.TestStateListener;
import org.apache.jmeter.threads.ThreadGroup;
import org.apache.jmeter.util.JMeterUtils;
import org.apache.jorphan.collections.HashTree;
import org.apache.jorphan.collections.ListedHashTree;

import java.io.File;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * One small test in a JVM of its own, run by JMeter's own engine as {@code jmeter -n} runs it, whose report cannot be
 * built: {@link EndOfRunErrorTest} starts it and reads what it says and its exit code. JMeter's engine matters here:
 * it keeps an Error that leaves a listener's {@code testEnded}, so nothing logs it and the JVM ends with 0.
 *
 * <p>Arguments: the output folder, then {@code missing-class} or {@code out-of-memory}, then any property as
 * {@code name=value}.
 */
public final class EndOfRunErrorMain {

    /** What the listener after the report's prints: JMeter's Summariser writes its last line from there. */
    static final String LATER_LISTENER = "the listener after the report's has ended";

    /** The heap something else in this JVM holds, and never lets go. */
    private static final List<byte[]> HELD = new ArrayList<>(1 << 16);

    private EndOfRunErrorMain() {
    }

    public static void main(String[] args) throws Exception {
        File properties = File.createTempFile("wir-end-of-run-", ".properties");
        properties.deleteOnExit();
        JMeterUtils.loadJMeterProperties(properties.getPath());
        for (int i = 2; i < args.length; i++) {
            int eq = args[i].indexOf('=');
            JMeterUtils.setProperty(args[i].substring(0, eq), args[i].substring(eq + 1));
        }

        LoopController loop = new LoopController();
        loop.setLoops(1);
        ThreadGroup threads = new ThreadGroup();
        threads.setName("Thread Group");
        threads.setNumThreads(1);
        threads.setSamplerController(loop);
        FailingReport report = new FailingReport("out-of-memory".equals(args[1]));
        report.setProperty(WebInsightReportListener.REPORT_OUTPUT_DIR, args[0]);

        HashTree tree = new ListedHashTree();
        HashTree plan = tree.add(new TestPlan("plan"));
        plan.add(threads).add(new OneSample());
        plan.add(report);
        plan.add(new Later());
        StandardJMeterEngine engine = new StandardJMeterEngine();
        engine.configure(tree);
        engine.runTest();
    }

    /** The report's listener, with an engine that cannot hand over the run's numbers. */
    public static final class FailingReport extends WebInsightReportListener {
        private static final long serialVersionUID = 1L;
        private final boolean outOfMemory;

        public FailingReport(boolean outOfMemory) {
            this.outOfMemory = outOfMemory;
        }

        @Override
        public void testStarted(String host) {
            super.testStarted(host);
            try {
                Field engine = WebInsightReportListener.class.getDeclaredField("statsEngine");
                engine.setAccessible(true);
                engine.set(this, outOfMemory ? new FillsTheHeap() : new MissesAClass());
            } catch (ReflectiveOperationException e) {
                throw new AssertionError("the listener has no statsEngine field", e);
            }
        }
    }

    private static final class MissesAClass extends LiveStatisticsEngine {
        @Override
        public ReportData buildReportData(String testName) {
            throw new NoClassDefFoundError("com/example/TheRenderer");
        }
    }

    /** Takes the heap to its last kilobyte before it gives up. What it holds itself is the run's collected numbers. */
    private static final class FillsTheHeap extends LiveStatisticsEngine {
        private final byte[] collected = new byte[2 << 20];

        @Override
        public ReportData buildReportData(String testName) {
            int size = 1 << 20;
            while (true) {
                try {
                    HELD.add(new byte[size]);
                } catch (OutOfMemoryError e) {
                    if (size <= 1024) {
                        System.err.println(collected.length / 1024 + " KB collected");
                        throw e;
                    }
                    size /= 2;
                }
            }
        }
    }

    /** One successful sample, no network. */
    public static final class OneSample extends AbstractSampler {
        private static final long serialVersionUID = 1L;

        @Override
        public SampleResult sample(Entry e) {
            SampleResult result = new SampleResult();
            result.setSampleLabel("GET /a");
            result.sampleStart();
            result.setSuccessful(true);
            result.sampleEnd();
            return result;
        }
    }

    /** Any listener that comes after the report's in the plan. */
    public static final class Later extends AbstractTestElement implements TestStateListener {
        private static final long serialVersionUID = 1L;

        @Override
        public void testStarted() {
        }

        @Override
        public void testStarted(String host) {
        }

        @Override
        public void testEnded() {
            System.out.println(LATER_LISTENER);
        }

        @Override
        public void testEnded(String host) {
            testEnded();
        }
    }
}
