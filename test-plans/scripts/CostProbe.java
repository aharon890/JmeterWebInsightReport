import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.OperatingSystemMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * What the JVM itself spent, for the cost check (run-cost-tests.sh, check family W29).
 *
 * <p>A Java agent, so it measures any JVM the same way and needs nothing from the plan or from
 * JMeter: {@code -javaagent:cost-probe.jar=<out.json>} (run-cost-tests.sh puts it in JVM_ARGS for
 * {@code jmeter -g} and {@code jmeter -n}). It watches the heap every 20 ms and, when the JVM exits
 * (after the listener's testEnded and every report exporter), writes one JSON object: the process
 * CPU time, the JVM's uptime, the largest heap in use it saw, the heap's ceiling (-Xmx), each heap
 * pool's own peak, each collector's count and time, and the most threads alive at once. Every
 * number is the JVM's own counter (java.lang.management), never the plugin's.
 */
public final class CostProbe {

    private CostProbe() {
    }

    public static void premain(String out) {
        if (out == null || out.trim().isEmpty()) {
            return;
        }
        MemoryMXBean memory = ManagementFactory.getMemoryMXBean();
        AtomicLong peak = new AtomicLong();
        Thread watcher = new Thread(() -> {
            while (true) {
                try {
                    peak.accumulateAndGet(memory.getHeapMemoryUsage().getUsed(), Math::max);
                } catch (OutOfMemoryError e) {
                    // The heap is full: this reading is lost, and the build's own OutOfMemoryError is the
                    // one to report. An uncaught one here logs this thread's death beside it.
                }
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "cost-probe");
        watcher.setDaemon(true);
        watcher.start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> write(out.trim(), memory, peak), "cost-probe-exit"));
    }

    private static void write(String out, MemoryMXBean memory, AtomicLong peak) {
        try {
            peak.accumulateAndGet(memory.getHeapMemoryUsage().getUsed(), Math::max);
        } catch (OutOfMemoryError e) {
            // as in the watcher: the peak it already holds stands
        }
        OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
        long cpu = os instanceof com.sun.management.OperatingSystemMXBean
                ? ((com.sun.management.OperatingSystemMXBean) os).getProcessCpuTime() : -1L;
        StringBuilder pools = new StringBuilder();
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() == MemoryType.HEAP) {
                pools.append(pools.length() == 0 ? "" : ", ")
                        .append(quote(pool.getName())).append(": ").append(mb(pool.getPeakUsage().getUsed()));
            }
        }
        StringBuilder gcs = new StringBuilder();
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            gcs.append(gcs.length() == 0 ? "" : ", ")
                    .append("{\"name\": ").append(quote(gc.getName()))
                    .append(", \"count\": ").append(gc.getCollectionCount())
                    .append(", \"ms\": ").append(gc.getCollectionTime()).append('}');
        }
        String json = "{\"cpuSeconds\": " + (cpu < 0 ? "null" : fixed(cpu / 1.0e9))
                + ", \"uptimeSeconds\": " + fixed(ManagementFactory.getRuntimeMXBean().getUptime() / 1000.0)
                + ", \"heapPeakMB\": " + mb(peak.get())
                + ", \"heapMaxMB\": " + mb(memory.getHeapMemoryUsage().getMax())
                + ", \"heapPoolPeakMB\": {" + pools + "}"
                + ", \"gc\": [" + gcs + "]"
                + ", \"threadsPeak\": " + ManagementFactory.getThreadMXBean().getPeakThreadCount()
                + "}\n";
        try {
            Files.write(Paths.get(out), json.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            System.err.println("cost-probe: could not write " + out + ": " + e.getMessage());
        }
    }

    private static String mb(long bytes) {
        return fixed(bytes / 1048576.0);
    }

    private static String fixed(double value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private static String quote(String text) {
        return '"' + text.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }
}
