#!/usr/bin/env bash
# =============================================================================
#  Web Insight Report — Cost Tests: long and heavy runs (L01-L07)
#
#  What a long run costs, held to limits. L01-L04 build one generated results file, 8 hours of 10
#  samplers in 1,000,000 rows (generate-large-jtl.py, a fixed seed, so the same bytes every run), with
#  `jmeter -g` at JMeter's own default heap, and hold the build, its files and its first chart to
#  limits. L05-L06 run a small fixed local load (cost-overhead-test.jmx: JMeter's own dummy sampler, no
#  network) with and without the listener, held to JMeter's own summariser. L07 is a known difference.
#
#  The oracles are never WIR's own numbers: JMeter's log lines time the build's two parts (JMeter's own
#  dashboard, then WIR's exporter), the JVM's GC log and a Java agent (CostProbe.java) its memory and
#  CPU, the file system the sizes, Chromium the first chart, JMeter's summariser the load.
#
#  The limits are working answers, proposed from the measurements of M-WIR-COST-01 (2026-12-23, a
#  24-thread Windows PC, JMeter 5.6.3, Temurin 21) with the reason beside each. They are ratios or
#  ceilings with room to spare, so a slower machine passes; what fails them is a change that costs
#  much more than today. The release tier runs this alone, after its browser tests (run-release.sh's
#  COST_PHASE), because the lanes beside it would move the times.
#
#  A case that meets a candidate holds today's behaviour as KNOWN (the pattern of run-error-tests.sh
#  N11): it stays green while the difference is there, says so, and FAILs the day it is gone.
#
#  WIR_COST_PLANT=<fault> plants a fault, to show the checks red: small-heap (L01's build at -Xmx320m,
#  as a WIR that needs three times today's memory), slow-build (WIR's part of the build read five
#  times longer), big-payload (20 MB more in the sidecar before it is measured and drawn), slow-page
#  (the page blocks 6 s before its charts), slow-listener (a JSR223 Listener beside WIR's that sleeps
#  60 ms a sample, in the runs with the listener) and known-gone (L07 built as if the difference were
#  gone: with -Jwebinsight.report.externaldata=true at 2 GB).
#
#  Needs JMeter with the plugin deployed, Python 3, a JDK (javac, jar), Node and the Playwright
#  install under test-plans/playwright. About 4 minutes.
# =============================================================================
set -uo pipefail

. "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/../../scripts/lib/common.sh"

require_jmeter
require_python || exit 1
export PYTHONIOENCODING=utf-8

COST="$RESULTS_DIR/cost-tests"
GEN="$TEST_PLANS/scripts/generate-large-jtl.py"
CHECK="$TEST_PLANS/scripts/cost-check.py"
DRAW="$TEST_PLANS/scripts/measure-summary-draw.js"
PLAN="$TEST_PLANS/cost-overhead-test.jmx"
COST_PLANT="${WIR_COST_PLANT:-}"
COST_CHECKS="$COST/checks.tsv"
COST_PORTS_FROM=45900
COST_PORTS_TO=45949

# Known differences, each a candidate of M-WIR-COST-01; empty one once its difference is gone
KNOWN_AUTO_MODE_HEAP=C-0362  # auto mode holds the whole chart payload as one String: 8 h of 100 samplers need more than 1 GB

# --- The limits, with their reasons (M-WIR-COST-01, 2026-12-23) ----------------------------
# JMeter 5.6.3's own default heap (bin/jmeter and jmeter.bat): what a user who changed nothing has.
COST_HEAP_DEFAULT="-Xms1g -Xmx1g -XX:MaxMetaspaceSize=256m"
COST_HEAP_LABEL="1g"
# L02: WIR's part of the build, as a share of JMeter's own dashboard on the same file. Measured 0.19
# on this file (3.3 s of 17.4 s), 0.13 to 0.33 over files of 1 to 6 million rows, 8 to 48 hours and 10
# to 100 samplers (0.58 at 500 samplers).
LIMIT_WIR_SHARE=0.5
# L03: the files of this build. Measured 3,355,692 / 30,741,348 / 7,994 bytes; a quarter or more of room.
LIMIT_HTML_BYTES=4500000
LIMIT_SIDECAR_BYTES=40000000
LIMIT_JSON_BYTES=16000
# L04: Chromium over file://, the median of 3 page loads. Measured 0.66 s to the first chart and 0.67 s
# to every Summary chart (3.7 s for the 248 MB sidecar of 8 hours of 100 samplers); 5 s is room for a
# slower machine, and a page that takes as long as that larger one fails.
LIMIT_DRAW_SECONDS=5
# L05: the fixed load, 10 threads at 200 samples a second for 30 s (6000 planned), with the listener
# and without. JMeter's summariser must count the same load (within 2 %, and within 5 % of the plan),
# the same mean (within 1 ms) and no error; JMeter may run at most 5 s longer with the listener, which
# writes its report at the test's end. Measured, three pairs: 5970 to 5973 samples either way, a mean of
# 20 ms either way, 0 errors, 0.35 to 0.92 s longer with the listener. The timer leaves each sample 30 ms
# of slack, so this case sees a listener that disturbs the load or the samples' times; L06 sees its cost.
LIMIT_COUNT_SHARE=0.02
LIMIT_MEAN_MS=1
LIMIT_END_SECONDS=5
COST_LOAD_THREADS=10
COST_LOAD_SECONDS=30
COST_LOAD_PER_MINUTE=12000
COST_LOAD_PLANNED=6000
# L06: one thread with no sleep and no timer for 15 s: the listener's own cost a sample. The throughput
# with the listener must be at least this share of the throughput without. Measured, three pairs: 0.81 to
# 0.89 (206,000 to 226,000 samples a second with it, 254,000 to 260,000 without: under 1 microsecond a
# sample); half is room for a slower machine, and a listener that costs a millisecond a sample fails it.
LIMIT_UNTHROTTLED_SHARE=0.5
COST_FREE_SECONDS=15

print_banner "Web Insight Report — Cost Tests (long and heavy runs)"
[[ -n "$COST_PLANT" ]] && echo "  PLANTED FAULT: $COST_PLANT — the checks it reaches must fail" && echo ""

rm -rf "$COST"
mkdir -p "$COST"
: > "$COST_CHECKS"

check() { "$PYTHON" "$CHECK" "$@"; }
now_ms() { "$PYTHON" -c 'import time; print(int(time.time() * 1000))'; }
jpath() { _count_check_path "$1"; }
# cost_check <case> <PASS|FAIL|KNOWN> <note>: one line of checks.tsv, for the result lines
cost_check() { printf '%s\t%s\t%s\n' "$1" "$2" "$3" >> "$COST_CHECKS"; }
# cost_one <case> <name> <verdict line>: a case from one judge line ("<status>\t<note>")
cost_one() {
    local status="${3%%$'\t'*}" note="${3#*$'\t'}"
    [[ "$status" == PASS || "$status" == FAIL ]] || { status=FAIL; note="the checker said nothing: $3"; }
    cost_check "$1" "$status" "$note"
    record "$1" "$2" "$status" "$note"
}

# --- Setup: the probe, the file -----------------------------------------------------------
COST_READY=1
COST_SETUP=""
PROBE_JAR="$COST/probe/cost-probe.jar"
mkdir -p "$COST/probe/classes"
if ! { javac -nowarn -d "$(jpath "$COST/probe/classes")" "$(jpath "$TEST_PLANS/scripts/CostProbe.java")" \
        && printf 'Premain-Class: CostProbe\n' > "$COST/probe/manifest.txt" \
        && jar cfm "$(jpath "$PROBE_JAR")" "$(jpath "$COST/probe/manifest.txt")" -C "$(jpath "$COST/probe/classes")" . ; } \
        > "$COST/probe/build.log" 2>&1; then
    COST_READY=0; COST_SETUP="the probe did not build (javac, jar): see $COST/probe/build.log"
fi
command -v node >/dev/null 2>&1 && [[ -f "$TEST_PLANS/playwright/node_modules/playwright/package.json" ]] \
    || { COST_READY=0; COST_SETUP="${COST_SETUP:+$COST_SETUP; }no Node or no Playwright install under test-plans/playwright"; }

# cost_jvm_args <run dir>: no heap dump (JMeter's script asks for one, the size of the heap), the probe,
# the GC log, UTC
cost_jvm_args() {
    printf '%s' "-XX:-HeapDumpOnOutOfMemoryError -javaagent:$(jpath "$PROBE_JAR")=$(jpath "$1/probe.json") -Duser.timezone=UTC -Xlog:gc:file=$(jpath "$1/gc.log")"
}

# cost_g <results file> <run dir> <heap> [-J...]: jmeter -g over the file at that heap, measured
cost_g() {
    local file="$1" run="$2" heap="$3" t0 t1 rc
    shift 3
    rm -rf "$run"
    mkdir -p "$run"
    t0="$(now_ms)"
    (
      export HEAP="$heap" WIR_RUNTIME_LOG="$run/jmeter.log"
      export JVM_ARGS="$(cost_jvm_args "$run")"
      run_jmeter -g "$file" -o "$run/report" -Jwebinsight.report.failonerror=false "$@" > "$run/console.log" 2>&1
    )
    rc=$?
    t1="$(now_ms)"
    echo "$rc" > "$run/exit"
    awk -v a="$t0" -v b="$t1" 'BEGIN { printf "%.3f\n", (b - a) / 1000 }' > "$run/wall"
}

# cost_n <plan> <run dir> <with|without> [-J...]: the overhead plan once, -n, measured
cost_n() {
    local plan="$1" run="$2" variant="$3" t0 t1 rc
    shift 3
    rm -rf "$run"
    mkdir -p "$run"
    "$PYTHON" - "$plan" "$run/plan.jmx" "$variant" "$COST_PLANT" <<'PY'
import sys
src, out, variant, plant = sys.argv[1:5]
s = open(src, encoding='utf-8').read()
key = 'testname="Web Insight Report" enabled="true"'
assert s.count(key) == 1, 'the plan must hold one enabled Web Insight Report listener'
if variant == 'without':
    s = s.replace(key, 'testname="Web Insight Report" enabled="false"')
elif plant == 'slow-listener':
    slow = ('<JSR223Listener guiclass="TestBeanGUI" testclass="JSR223Listener" testname="Planted slow listener" '
            'enabled="true"><stringProp name="scriptLanguage">groovy</stringProp><stringProp name="script">'
            'Thread.sleep(60)</stringProp><stringProp name="cacheKey">true</stringProp></JSR223Listener>\n'
            '      <hashTree/>\n      ')
    at = s.index('<com.jmeterwebinsightreport.report.listener.WebInsightReportListener')
    s = s[:at] + slow + s[at:]
open(out, 'w', encoding='utf-8', newline='\n').write(s)
PY
    t0="$(now_ms)"
    (
      export HEAP="$COST_HEAP_DEFAULT" WIR_RUNTIME_LOG="$run/jmeter.log"
      export JVM_ARGS="$(cost_jvm_args "$run")"
      run_jmeter -n -t "$run/plan.jmx" \
          -Jjmeterengine.nongui.port=$COST_PORTS_FROM -Jjmeterengine.nongui.maxport=$COST_PORTS_TO \
          -Jsummariser.interval=600 -Jwebinsight.report.output="$run/listener" -Jwebinsight.report.title=CostOverhead \
          "$@" > "$run/console.log" 2>&1
    )
    rc=$?
    t1="$(now_ms)"
    echo "$rc" > "$run/exit"
    awk -v a="$t0" -v b="$t1" 'BEGIN { printf "%.3f\n", (b - a) / 1000 }' > "$run/wall"
}

if [[ $COST_READY -eq 0 ]]; then
    for c in L01 L02 L03 L04 L05 L06 L07; do
        cost_check "$c" FAIL "setup: $COST_SETUP"
        record "$c" "Cost tests" FAIL "setup: $COST_SETUP"
    done
    print_summary "COST TEST SUMMARY"
    exit $FAIL
fi

# =============================================================================
# L01-L04: an 8-hour run of 10 samplers, 1,000,000 rows, built with jmeter -g at JMeter's default heap
# =============================================================================
echo "[L01-L04] An 8-hour run of 10 samplers (1,000,000 rows) through jmeter -g at JMeter's default heap ..."
LONG_FILE="$COST/long-8h-10.jtl"
"$PYTHON" "$GEN" "$LONG_FILE" --rows 1000000 --samplers 10 --hours 8 --summary "$COST/long-8h-10.json" \
    > "$COST/long-8h-10.generate.log" 2>&1
LONG_HEAP="$COST_HEAP_DEFAULT"
LONG_LABEL="$COST_HEAP_LABEL"
if [[ "$COST_PLANT" == small-heap ]]; then
    LONG_HEAP="-Xms320m -Xmx320m -XX:MaxMetaspaceSize=256m"; LONG_LABEL="320m"
fi
LONG_RUN="$COST/long-8h-10"
cost_g "$LONG_FILE" "$LONG_RUN" "$LONG_HEAP"
rm -f "$LONG_FILE"
LONG_SIDECAR="$LONG_RUN/report/web-insight-data.js"
if [[ "$COST_PLANT" == big-payload && -f "$LONG_SIDECAR" ]]; then
    "$PYTHON" -c 'import sys; open(sys.argv[1], "a").write(" " * 20000000)' "$LONG_SIDECAR"
fi
if [[ "$COST_PLANT" == slow-page && -f "$LONG_RUN/report/web-insight-report.html" ]]; then
    "$PYTHON" - "$LONG_RUN/report/web-insight-report.html" <<'PY'
import sys
p = sys.argv[1]
s = open(p, encoding='utf-8').read()
s = s.replace('<head>', '<head><script>var __planted = Date.now() + 6000; while (Date.now() < __planted) {}</script>', 1)
open(p, 'w', encoding='utf-8', newline='\n').write(s)
PY
fi

cost_one L01 "An 8-hour run of 10 samplers builds at JMeter's default heap" "$(check judge build-ok "$LONG_RUN" "$LONG_LABEL")"
cost_one L02 "WIR's part of that build is at most half of JMeter's own dashboard" "$(check judge wir-share "$LONG_RUN" "$LIMIT_WIR_SHARE")"
cost_one L03 "That build's HTML, sidecar and JSON stay within their sizes" \
    "$(check judge sizes "$LONG_RUN" "$LIMIT_HTML_BYTES" "$LIMIT_SIDECAR_BYTES" "$LIMIT_JSON_BYTES")"
if [[ -f "$LONG_RUN/report/web-insight-report.html" ]]; then
    node "$DRAW" "$TEST_PLANS/playwright" "$LONG_RUN/report/web-insight-report.html" 3 60 > "$LONG_RUN/draw.json" 2>&1
else
    echo '{"error": "no report to open"}' > "$LONG_RUN/draw.json"
fi
cost_one L04 "Its first chart and every Summary chart draw in Chromium within the time limit" \
    "$(check judge draw "$LONG_RUN/draw.json" "$LIMIT_DRAW_SECONDS")"
rm -rf "$LONG_RUN/report"

# =============================================================================
# L05-L06: the listener's overhead on a small fixed local load, JMeter's summariser the answer
# =============================================================================
echo ""
echo "[L05] The listener at a fixed load: $COST_LOAD_THREADS threads, $((COST_LOAD_PER_MINUTE / 60))/s for $COST_LOAD_SECONDS s, with and without it ..."
for v in without with; do
    cost_n "$PLAN" "$COST/fixed-$v" "$v" -Jthreads=$COST_LOAD_THREADS -Jduration=$COST_LOAD_SECONDS \
        -Jsleep=20 -JratePerMinute=$COST_LOAD_PER_MINUTE
done
cost_one L05 "The listener changes nothing JMeter's summariser counts at a fixed load" \
    "$(check judge fixed-load "$COST/fixed-with" "$COST/fixed-without" "$LIMIT_COUNT_SHARE" "$LIMIT_MEAN_MS" \
        "$LIMIT_END_SECONDS" "$COST_LOAD_PLANNED")"

echo ""
echo "[L06] The listener's own cost a sample: one thread, no sleep, no timer, $COST_FREE_SECONDS s, with and without it ..."
for v in without with; do
    cost_n "$PLAN" "$COST/free-$v" "$v" -Jthreads=1 -Jduration=$COST_FREE_SECONDS -Jsleep=0 -JratePerMinute=600000000
done
cost_one L06 "The listener keeps at least half the throughput of an unthrottled thread" \
    "$(check judge unthrottled "$COST/free-with" "$COST/free-without" "$LIMIT_UNTHROTTLED_SHARE")"
rm -rf "$COST"/fixed-*/listener "$COST"/free-*/listener

# =============================================================================
# L07: an 8-hour run of 100 samplers at JMeter's default heap (known: $KNOWN_AUTO_MODE_HEAP)
# =============================================================================
# The report decides inline or sidecar by building the whole chart payload as one String first
# (WebInsightReportGenerator, step 5); only -Jwebinsight.report.externaldata=true streams it to disk.
# The payload grows with seconds x samplers, so 8 hours of 100 samplers need more than JMeter's 1 GB in
# the automatic mode, where the forced mode builds the same file at 1 GB and JMeter's own dashboard
# keeps at most 271 MB after a collection (M-WIR-COST-01: OutOfMemoryError in
# ReportDataSerializer.serializeChartData). Built with no option, as a user would. The plant builds it
# with the forced mode at 2 GB, a build that succeeds as it would once the difference is gone.
echo ""
echo "[L07] An 8-hour run of 100 samplers (1,000,000 rows) through jmeter -g at JMeter's default heap ..."
WIDE_FILE="$COST/long-8h-100.jtl"
"$PYTHON" "$GEN" "$WIDE_FILE" --rows 1000000 --samplers 100 --hours 8 --summary "$COST/long-8h-100.json" \
    > "$COST/long-8h-100.generate.log" 2>&1
WIDE_RUN="$COST/long-8h-100"
if [[ "$COST_PLANT" == known-gone ]]; then
    cost_g "$WIDE_FILE" "$WIDE_RUN" "-Xms1g -Xmx2g -XX:MaxMetaspaceSize=256m" -Jwebinsight.report.externaldata=true
else
    cost_g "$WIDE_FILE" "$WIDE_RUN" "$COST_HEAP_DEFAULT"
fi
rm -f "$WIDE_FILE"
L07_HEAP_LABEL="$COST_HEAP_LABEL"
[[ "$COST_PLANT" == known-gone ]] && L07_HEAP_LABEL="2g"
L07_LINE="$(check judge build-ok "$WIDE_RUN" "$L07_HEAP_LABEL")"
L07_BUILT="${L07_LINE%%$'\t'*}"
L07_NOTE="${L07_LINE#*$'\t'}"
if [[ -z "$KNOWN_AUTO_MODE_HEAP" ]]; then
    cost_one L07 "An 8-hour run of 100 samplers builds at JMeter's default heap" "$L07_LINE"
elif [[ "$L07_BUILT" == FAIL && "$(check build "$WIDE_RUN")" == *"oom=0"* ]]; then
    cost_check L07 FAIL "not built, and not for memory: $L07_NOTE"
    record L07 "An 8-hour run of 100 samplers builds at JMeter's default heap" FAIL "not built, and not for memory: $L07_NOTE"
elif [[ "$L07_BUILT" == FAIL ]]; then
    cost_check L07 KNOWN "known: $KNOWN_AUTO_MODE_HEAP, $L07_NOTE"
    record L07 "An 8-hour run of 100 samplers builds at JMeter's default heap" PASS "known: $KNOWN_AUTO_MODE_HEAP, $L07_NOTE"
else
    cost_check L07 FAIL "the difference $KNOWN_AUTO_MODE_HEAP reports is gone ($L07_NOTE): empty KNOWN_AUTO_MODE_HEAP"
    record L07 "An 8-hour run of 100 samplers builds at JMeter's default heap" FAIL "the difference $KNOWN_AUTO_MODE_HEAP reports is gone ($L07_NOTE): empty KNOWN_AUTO_MODE_HEAP"
fi
rm -rf "$WIDE_RUN/report"

print_summary "COST TEST SUMMARY"

exit $FAIL
