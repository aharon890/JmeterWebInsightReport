#!/usr/bin/env bash
# =============================================================================
#  Web Insight Report — Error Handling & Negative Scenario Tests
#  Tests N01-N35: robustness under edge-case and invalid inputs; N10-N20 are results files as users
#  save them (each save setting, a cut file, two runs in one file, a stopped JMeter, as a baseline);
#  N21-N25 are many and odd inputs (500 odd sampler names, 709 errors, bodies at the size limit, a
#  binary body, rules over more than 200 samplers); N26-N27 are distributed runs (two jmeter-server
#  engines and a controller on 127.0.0.1, then one engine killed); N28-N32 are hostile text (markup in
#  every field a JMeter or k6 run carries, a hostile sidecar, the collector's bearer token); N33 is a
#  JMeter whose heap is full when the listener builds its report; N34 is a JMeter with two copies of the
#  plugin; N35 is a test that JMeter breaks off
#
#  Assumes the plugin is already deployed (run ./scripts/build-and-deploy.sh).
# =============================================================================
set -uo pipefail

. "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/../../scripts/lib/common.sh"

require_jmeter

RESULTS_BASE="$RESULTS_DIR/error-tests"
SINGLE="$TEST_PLANS/single-sampler-test.jmx"

print_banner "Web Insight Report — Error Handling & Negative Tests"

mkdir -p "$RESULTS_BASE"

# Fresh directory per test — these tests assert on file presence, so stale
# artifacts from a previous run would mask a genuine failure.
fresh_dir() {
    rm -rf "$1"
    mkdir -p "$1"
}

# =============================================================================
# N01: Zero/near-zero samples (duration=1, 1 thread)
# =============================================================================
echo "[N01] Zero/near-zero samples (duration=1, 1 thread) ..."
N01_DIR="$RESULTS_BASE/N01"
fresh_dir "$N01_DIR"

run_jmeter -n -t "$SINGLE" -l "$N01_DIR/results.jtl" \
    -Jthreads=1 -Jduration=1 -Jrampup=0 \
    -Jwebinsight.report.output="$N01_DIR" \
    -Jwebinsight.report.filename=N01-report.html \
    -Jwebinsight.report.title=N01-ZeroSamples \
    > "$N01_DIR/jmeter-stdout.log" 2>&1

N01_STATUS="PASS"
N01_NOTE=""

if ! file_exists "$N01_DIR/N01-report.html"; then
    N01_STATUS="FAIL"; N01_NOTE="HTML report not generated"
elif ! file_size_gt "$N01_DIR/N01-report.html" 1000; then
    N01_STATUS="FAIL"; N01_NOTE="HTML report suspiciously small"
fi

if ! file_exists "$N01_DIR/N01-report.json"; then
    N01_STATUS="FAIL"; N01_NOTE="$(append_note "$N01_NOTE" "JSON not generated")"
fi

if log_has_stacktrace "$N01_DIR/jmeter-stdout.log"; then
    N01_STATUS="FAIL"; N01_NOTE="$(append_note "$N01_NOTE" "Stack trace in log")"
fi

record "N01" "Zero/near-zero samples" "$N01_STATUS" "$N01_NOTE"

# =============================================================================
# N02: Invalid annotations JSON — graceful handling
# =============================================================================
echo ""
echo "[N02] Invalid annotations JSON ..."
N02_DIR="$RESULTS_BASE/N02"
fresh_dir "$N02_DIR"

# Broken JSON at the auto-detected annotations location.
echo '{this is broken!!!' > "$N02_DIR/report-annotations.json"

run_jmeter -n -t "$SINGLE" -l "$N02_DIR/results.jtl" \
    -Jthreads=2 -Jduration=5 -Jrampup=1 \
    -Jwebinsight.report.output="$N02_DIR" \
    -Jwebinsight.report.filename=N02-report.html \
    -Jwebinsight.report.title=N02-BadAnnotations \
    > "$N02_DIR/jmeter-stdout.log" 2>&1

N02_STATUS="PASS"
N02_NOTE=""

if ! file_exists "$N02_DIR/N02-report.html"; then
    N02_STATUS="FAIL"; N02_NOTE="HTML not generated despite bad annotations"
elif ! file_size_gt "$N02_DIR/N02-report.html" 1000; then
    N02_STATUS="FAIL"; N02_NOTE="HTML suspiciously small"
fi

if ! file_exists "$N02_DIR/N02-report.json"; then
    N02_STATUS="FAIL"; N02_NOTE="$(append_note "$N02_NOTE" "JSON not generated")"
fi

if grep -qi "Failed to load annotations" "$N02_DIR/jmeter-stdout.log" 2>/dev/null; then
    N02_NOTE="$(append_note "$N02_NOTE" "Annotations warning logged (good)")"
fi

record "N02" "Invalid annotations JSON" "$N02_STATUS" "$N02_NOTE"

# =============================================================================
# N03: Missing baseline.jtl reference
# =============================================================================
echo ""
echo "[N03] Missing baseline.jtl reference ..."
N03_DIR="$RESULTS_BASE/N03"
fresh_dir "$N03_DIR"

run_jmeter -n -t "$SINGLE" -l "$N03_DIR/results.jtl" \
    -Jthreads=2 -Jduration=5 -Jrampup=1 \
    -Jwebinsight.report.output="$N03_DIR" \
    -Jwebinsight.report.filename=N03-report.html \
    -Jwebinsight.report.title=N03-MissingBaseline \
    -Jwebinsight.report.baseline=/nonexistent/fake.jtl \
    > "$N03_DIR/jmeter-stdout.log" 2>&1

N03_STATUS="PASS"
N03_NOTE=""

if ! file_exists "$N03_DIR/N03-report.html"; then
    N03_STATUS="FAIL"; N03_NOTE="HTML not generated"
elif ! file_size_gt "$N03_DIR/N03-report.html" 1000; then
    N03_STATUS="FAIL"; N03_NOTE="HTML suspiciously small"
fi

if ! file_exists "$N03_DIR/N03-report.json"; then
    N03_STATUS="FAIL"; N03_NOTE="$(append_note "$N03_NOTE" "JSON not generated")"
fi

# No Compare tab expected, since the baseline is missing.
#
# Look for the marker in the serialized payload, not for the tab markup. Every report
# ships the Compare tab hidden and inlines the report.js that references it, so
# "tab-compare" matches a report with no baseline at all — this branch reported
# "Compare tab unexpectedly present" on every single run while still passing, which
# is worse than no check: a contradictory note trains you to ignore it.
# The escaped \"hasComparison\":true appears only when a baseline was actually applied.
if file_exists "$N03_DIR/N03-report.html"; then
    if assert_contains "$N03_DIR/N03-report.html" '\"hasComparison\":true'; then
        N03_STATUS="FAIL"
        N03_NOTE="$(append_note "$N03_NOTE" "comparison data present despite a missing baseline")"
    else
        N03_NOTE="$(append_note "$N03_NOTE" "No comparison data (correct)")"
    fi
fi

if log_has_stacktrace "$N03_DIR/jmeter-stdout.log"; then
    N03_STATUS="FAIL"; N03_NOTE="$(append_note "$N03_NOTE" "Stack trace in log")"
fi

record "N03" "Missing baseline.jtl reference" "$N03_STATUS" "$N03_NOTE"

# =============================================================================
# N04: Very long report title (500+ chars)
# =============================================================================
echo ""
echo "[N04] Very long report title (500+ chars) ..."
N04_DIR="$RESULTS_BASE/N04"
fresh_dir "$N04_DIR"

# Build the title in bash rather than shelling out to python3.
LONG_TITLE="LongTitle_"
for _ in $(seq 1 49); do LONG_TITLE+="ABCDEFGHIJ"; done

run_jmeter -n -t "$SINGLE" -l "$N04_DIR/results.jtl" \
    -Jthreads=2 -Jduration=5 -Jrampup=1 \
    -Jwebinsight.report.output="$N04_DIR" \
    -Jwebinsight.report.filename=N04-report.html \
    -Jwebinsight.report.title="$LONG_TITLE" \
    > "$N04_DIR/jmeter-stdout.log" 2>&1

N04_STATUS="PASS"
N04_NOTE=""

if ! file_exists "$N04_DIR/N04-report.html"; then
    N04_STATUS="FAIL"; N04_NOTE="HTML not generated"
elif ! file_size_gt "$N04_DIR/N04-report.html" 1000; then
    N04_STATUS="FAIL"; N04_NOTE="HTML suspiciously small"
fi

if ! file_exists "$N04_DIR/N04-report.json"; then
    N04_STATUS="FAIL"; N04_NOTE="$(append_note "$N04_NOTE" "JSON not generated")"
fi

if file_exists "$N04_DIR/N04-report.html"; then
    if assert_contains "$N04_DIR/N04-report.html" "LongTitle_"; then
        N04_NOTE="$(append_note "$N04_NOTE" "Long title present in HTML")"
    else
        N04_NOTE="$(append_note "$N04_NOTE" "Title not found in HTML")"
    fi
fi

record "N04" "Very long report title" "$N04_STATUS" "$N04_NOTE"

# =============================================================================
# N05: Empty sampler name in JTL (via the -g -o pipeline)
# =============================================================================
echo ""
echo "[N05] Empty sampler name in JTL ..."
N05_DIR="$RESULTS_BASE/N05"
fresh_dir "$N05_DIR"

# All standard JMeter columns — the -g pipeline requires responseMessage,
# threadName, dataType, etc. even when the label is blank.
cat > "$N05_DIR/empty-label.jtl" << 'JTLEOF'
timeStamp,elapsed,label,responseCode,responseMessage,threadName,dataType,success,failureMessage,bytes,sentBytes,grpThreads,allThreads,URL,Latency,IdleTime,Connect
1700000000000,100,,200,OK,Thread-1,text,true,,512,64,1,1,null,50,0,10
1700000000100,150,Normal,200,OK,Thread-1,text,true,,1024,128,1,1,null,60,0,12
1700000000200,200,,200,OK,Thread-1,text,true,,768,96,1,1,null,55,0,11
1700000000300,120,Normal,500,Internal Server Error,Thread-1,text,false,,256,64,1,1,null,45,0,8
1700000000400,180,,200,OK,Thread-1,text,true,,640,80,1,1,null,52,0,9
JTLEOF

run_jmeter -g "$N05_DIR/empty-label.jtl" -o "$N05_DIR/report" \
    -Jwebinsight.report.title=N05-EmptyLabel \
    -Jwebinsight.report.filename=N05-report.html \
    > "$N05_DIR/jmeter-stdout.log" 2>&1

N05_STATUS="PASS"
N05_NOTE=""
N05_REPORT_DIR="$N05_DIR/report"

if ! file_exists "$N05_REPORT_DIR/N05-report.html"; then
    # -g -o may not pick up the -J filename override; the default name is fine.
    if file_exists "$N05_REPORT_DIR/web-insight-report.html"; then
        N05_NOTE="Report generated as default filename"
    else
        N05_STATUS="FAIL"; N05_NOTE="HTML not generated from empty-label JTL"
    fi
fi

if ! file_exists "$N05_REPORT_DIR/N05-report.json" && ! file_exists "$N05_REPORT_DIR/web-insight-report.json"; then
    N05_STATUS="FAIL"; N05_NOTE="$(append_note "$N05_NOTE" "JSON not generated")"
fi

if log_has_stacktrace "$N05_DIR/jmeter-stdout.log"; then
    N05_STATUS="FAIL"; N05_NOTE="$(append_note "$N05_NOTE" "Stack trace in log")"
fi

record "N05" "Empty sampler name in JTL" "$N05_STATUS" "$N05_NOTE"

# =============================================================================
# N06: Report overwrite (same filename, no timestamp)
# =============================================================================
echo ""
echo "[N06] Report overwrite (same filename) ..."
N06_DIR="$RESULTS_BASE/N06"
fresh_dir "$N06_DIR"

run_jmeter -n -t "$SINGLE" -l "$N06_DIR/results-run1.jtl" \
    -Jthreads=2 -Jduration=5 -Jrampup=1 \
    -Jwebinsight.report.output="$N06_DIR" \
    -Jwebinsight.report.filename=overwrite-test.html \
    -Jwebinsight.report.title=N06-Run1-First \
    > "$N06_DIR/jmeter-stdout-run1.log" 2>&1

FIRST_MD5="$(file_md5 "$N06_DIR/overwrite-test.html")"

run_jmeter -n -t "$SINGLE" -l "$N06_DIR/results-run2.jtl" \
    -Jthreads=2 -Jduration=5 -Jrampup=1 \
    -Jwebinsight.report.output="$N06_DIR" \
    -Jwebinsight.report.filename=overwrite-test.html \
    -Jwebinsight.report.title=N06-Run2-Second \
    > "$N06_DIR/jmeter-stdout-run2.log" 2>&1

N06_STATUS="PASS"
N06_NOTE=""

if ! file_exists "$N06_DIR/overwrite-test.html"; then
    N06_STATUS="FAIL"; N06_NOTE="HTML not generated on second run"
else
    SECOND_MD5="$(file_md5 "$N06_DIR/overwrite-test.html")"

    if [[ "$FIRST_MD5" == "$SECOND_MD5" && "$FIRST_MD5" != "none" ]]; then
        N06_NOTE="File not overwritten (same hash) -- may be coincidence with identical data"
    fi

    if assert_contains "$N06_DIR/overwrite-test.html" "N06-Run2-Second"; then
        N06_NOTE="$(append_note "$N06_NOTE" "Second run title present (correct overwrite)")"
    elif assert_contains "$N06_DIR/overwrite-test.html" "N06-Run1-First"; then
        N06_STATUS="FAIL"; N06_NOTE="$(append_note "$N06_NOTE" "First run title still present (not overwritten)")"
    fi

    HTML_COUNT="$(find "$N06_DIR" -maxdepth 1 -name "overwrite-test*.html" | wc -l | tr -d ' ')"
    if [[ "$HTML_COUNT" -gt 1 ]]; then
        N06_STATUS="FAIL"; N06_NOTE="$(append_note "$N06_NOTE" "Multiple HTML files found ($HTML_COUNT)")"
    fi
fi

record "N06" "Report overwrite" "$N06_STATUS" "$N06_NOTE"

# =============================================================================
# N07: Empty report title property — should fall back to the default
# =============================================================================
echo ""
echo "[N07] Empty report title property ..."
N07_DIR="$RESULTS_BASE/N07"
fresh_dir "$N07_DIR"

run_jmeter -n -t "$SINGLE" -l "$N07_DIR/results.jtl" \
    -Jthreads=2 -Jduration=5 -Jrampup=1 \
    -Jwebinsight.report.output="$N07_DIR" \
    -Jwebinsight.report.filename=N07-report.html \
    -Jwebinsight.report.title= \
    > "$N07_DIR/jmeter-stdout.log" 2>&1

N07_STATUS="PASS"
N07_NOTE=""

if ! file_exists "$N07_DIR/N07-report.html"; then
    N07_STATUS="FAIL"; N07_NOTE="HTML not generated with empty title"
elif ! file_size_gt "$N07_DIR/N07-report.html" 1000; then
    N07_STATUS="FAIL"; N07_NOTE="HTML suspiciously small"
fi

if ! file_exists "$N07_DIR/N07-report.json"; then
    N07_STATUS="FAIL"; N07_NOTE="$(append_note "$N07_NOTE" "JSON not generated")"
fi

if file_exists "$N07_DIR/N07-report.html"; then
    if assert_contains "$N07_DIR/N07-report.html" "JMeter Web Insight Report"; then
        N07_NOTE="$(append_note "$N07_NOTE" "Default title used (correct)")"
    else
        N07_NOTE="$(append_note "$N07_NOTE" "Default title not found")"
    fi
fi

record "N07" "Empty report title" "$N07_STATUS" "$N07_NOTE"

# =============================================================================
# N08: A well-formed annotations file whose RULES are broken
#
# N02 covers a file that will not parse. It cannot reach the evaluator at all —
# the loader gives up before a rule exists — so the whole family of "the JSON is
# fine, the rule inside it is not" was uncovered end to end.
#
# That is exactly where the code=regex:[ crash lived: the file parsed, the rule
# parsed, and the pattern blew up inside the per-error matching loop, out through
# AssertionEvaluator, taking report generation with it. Every unit and parity test
# in the repo passed. Nothing here ran, because nothing here declares a bad rule.
#
# The docs promise "none of it is fatal — the report is still generated", and that
# is an end-to-end property by construction: it is a claim about a file existing
# after a run. So it is asserted where it can fail, on the artifacts.
#
# The one healthy rule is the other half. Five broken rules must be isolated to
# themselves; a loader that discarded the whole array on the first bad entry would
# still write the report and still look like a pass without it. Do not trim it as
# redundant — gate.passed == 1 is the only assertion here that proves the evaluator
# was reached at all.
#
# Proven to fail on the bug: reverting MetricRef to the pre-fix lazy compile and
# redeploying makes N08 fail with "HTML not generated despite unreadable rules;
# JSON not generated", while N01-N07 all still pass. That is what the scenario is
# worth — not that it passes today.
# =============================================================================
echo ""
echo "[N08] Well-formed annotations, broken rules ..."
N08_DIR="$RESULTS_BASE/N08"
fresh_dir "$N08_DIR"

# Valid JSON. Every rule in it is individually unreadable, one per rejection path
# the code has — the taxonomy is the point, not the count:
#
#   1. a pattern that will not compile            MetricRef.parse
#   2. a selector key that is not a key           MetricRef.parse
#   3. a class= token outside the closed set      MetricRef.classToken
#   4. a metric that does not exist               MetricRef.parse, before any selector
#   5. a target pattern that will not compile     AssertionEvaluator, at resolution
#
# 5 is deliberately not a parse-time rejection. It is caught at a different site,
# around target resolution, which is the catch that existed and was assumed to cover
# the metric lookup two lines below it — that assumption is what the crash was. A
# scenario that exercised only parse-time paths would have gone green on the bug.
write_n08_rules() {
    cat > "$1" <<'JSON'
{
  "assertions": [
    {
      "id": "n08-bad-regex",
      "description": "Uncompilable pattern — INVALID at parse, never an exception",
      "target": { "scope": "overall" },
      "metric": "errorRate:code=regex:[",
      "fail": { "gt": 0 }
    },
    {
      "id": "n08-bad-selector",
      "description": "Selector key that is not class= or code=",
      "target": { "scope": "overall" },
      "metric": "errorRate:clss=nonProtocol",
      "fail": { "gt": 0 }
    },
    {
      "id": "n08-bad-class",
      "description": "class= is a closed vocabulary and this is not in it",
      "target": { "scope": "overall" },
      "metric": "errorRate:class=funcional",
      "fail": { "gt": 0 }
    },
    {
      "id": "n08-bad-metric",
      "description": "No such metric",
      "target": { "scope": "overall" },
      "metric": "responseTimeish",
      "fail": { "gt": 0 }
    },
    {
      "id": "n08-bad-target",
      "description": "Unreadable TARGET rather than metric — a different catch site",
      "target": { "match": "regex:[" },
      "metric": "p95",
      "fail": { "gt": 0 }
    },
    {
      "id": "n08-healthy",
      "description": "Must still be judged, alongside five that cannot be",
      "target": { "scope": "overall" },
      "metric": "throughput",
      "fail": { "lt": 0.001 }
    }
  ]
}
JSON
}

write_n08_rules "$N08_DIR/report-annotations.json"

# WIR_RUNTIME_LOG puts JMeter's own log4j2 output in this directory. Without it,
# -j is not passed and log4j2 writes to jmeter.log in the runner's CWD — so the
# "caught and logged" half of the check below would grep a file the exception was
# never written to. jmeter-runtime.log rather than jmeter.log, because the stdout
# capture already owns that name and one would truncate the other.
#
# Set in a subshell rather than as a `VAR=value cmd` prefix. run_jmeter is a shell FUNCTION,
# and an assignment prefix on a function persists in the calling shell after it returns —
# unlike on an external command. Nothing is wrong today because N09 overwrites it, but add an
# N10 and it would silently inherit N09's path and grep the wrong file for a stack trace.
# (`env VAR=… run_jmeter` is not the fix either: env execs a binary and cannot see a function.)
(
  export WIR_RUNTIME_LOG="$N08_DIR/jmeter-runtime.log"
  run_jmeter -n -t "$SINGLE" -l "$N08_DIR/results.jtl" \
      -Jthreads=2 -Jduration=5 -Jrampup=1 \
      -Jwebinsight.report.output="$N08_DIR" \
      -Jwebinsight.report.filename=N08-report.html \
      -Jwebinsight.report.title=N08-BrokenRules \
      > "$N08_DIR/jmeter-stdout.log" 2>&1
)
N08_RC=$?

N08_STATUS="PASS"
N08_NOTE=""

# Five rules the FILE got wrong means the gate was not built from what the file declared, so
# the run fails -- the same category as an unwritable output directory, under the same flag.
# The artifacts below are still asserted: failing a build must not cost the report that
# explains why.
if [[ "$N08_RC" -eq 0 ]]; then
    N08_STATUS="FAIL"
    N08_NOTE="$(append_note "$N08_NOTE" "five unrunnable rules left the exit code at 0")"
fi

if ! file_exists "$N08_DIR/N08-report.html"; then
    N08_STATUS="FAIL"; N08_NOTE="HTML not generated despite unreadable rules"
elif ! file_size_gt "$N08_DIR/N08-report.html" 1000; then
    N08_STATUS="FAIL"; N08_NOTE="HTML suspiciously small"
fi

if ! file_exists "$N08_DIR/N08-report.json"; then
    N08_STATUS="FAIL"; N08_NOTE="$(append_note "$N08_NOTE" "JSON not generated")"
else
    # The verdict, not just the file. Five rules unreadable and the sixth judged:
    # a loader that dropped the array on the first bad entry, or an evaluator that
    # counted a rule it could not read as a pass, writes a report either way.
    # gate.notJudged.invalidRule, not gate.invalid. INVALID was a STATUS that outranked FAIL,
    # so a rule the file got wrong failed a build with no measured number having exceeded
    # anything. It is a reason now and it gates nothing -- but it is still counted on its own,
    # precisely so a pipeline that wants a broken rule to stop the build can ask for it.
    if ! grep -qE '"invalidRule"[[:space:]]*:[[:space:]]*5([,[:space:]}]|$)' "$N08_DIR/N08-report.json"; then
        N08_STATUS="FAIL"
        N08_NOTE="$(append_note "$N08_NOTE" "gate.notJudged.invalidRule is not 5 -- broken rules were not counted")"
    fi
    if ! grep -qE '"passed"[[:space:]]*:[[:space:]]*1([,[:space:]}]|$)' "$N08_DIR/N08-report.json"; then
        N08_STATUS="FAIL"
        N08_NOTE="$(append_note "$N08_NOTE" "the healthy rule was not evaluated alongside the broken ones")"
    fi
fi

# The crash surfaced two ways at once — a stack trace and a missing file — and the
# artifact checks above already cover the second. This covers the variant they
# cannot see: an exception caught and logged, leaving a complete set of artifacts
# and a rule silently unjudged. That lands in JMeter's own log via log4j2, which is
# why the run above sets WIR_RUNTIME_LOG; grepping only the stdout capture would
# have made this check a duplicate of the file assertions rather than an addition.
for N08_LOG in "$N08_DIR/jmeter-stdout.log" "$N08_DIR/jmeter-runtime.log"; do
    if [[ -f "$N08_LOG" ]] && log_has_stacktrace "$N08_LOG"; then
        N08_STATUS="FAIL"
        N08_NOTE="$(append_note "$N08_NOTE" "Stack trace in $(basename "$N08_LOG")")"
    fi
done

record "N08" "Broken rules in valid annotations" "$N08_STATUS" "$N08_NOTE"

# =============================================================================
# N09: the same broken rules, through the -g -o exporter
#
# Not symmetry for its own sake — the exporter fails differently in three ways:
#
#   * An uncaught exception PROPAGATES here and JMeter exits 1, where the listener
#     swallows it and leaves no report. N08 asserts on files, which is the
#     listener's failure mode; the exit code is this path's, and is asserted below.
#
#     Note what that does NOT explain: the non-zero exit this stage asserts. A
#     broken rule is not an uncaught exception — it goes through NonZeroExit on
#     both paths, deliberately, because throwing renders a typo'd metric name as
#     twelve frames of JMeter internals and the stack-trace check at the bottom of
#     this stage could then never fire again. So the exit code here is arranged the
#     same way the listener arranges it, and the two paths differ in nothing.
#   * failonerror now defaults to true, so a partial write is a non-zero exit
#     rather than a quiet omission.
#   * ReportData is rebuilt by re-parsing the JTL instead of coming from
#     LiveStatisticsEngine. "Same evaluator" is true of the evaluator and not of
#     what it is handed.
#
# The docs make the not-fatal promise for both paths without qualification, so it
# is asserted on both.
#
# Two traps, both encoded below. The exporter skips when a listener report is
# already present, so the output directory must be its own; and -g -o demands an
# EMPTY directory, which is why the annotations file lives outside it and is named
# explicitly rather than auto-detected. Use `rm -rf dir`, never `dir/*` — the
# publish lock is a dotfile and the glob misses it, leaving a directory that looks
# empty and is refused.
# =============================================================================
echo ""
echo "[N09] Broken rules through the -g -o exporter ..."
N09_DIR="$RESULTS_BASE/N09"
fresh_dir "$N09_DIR"
N09_OUT="$N09_DIR/report"     # deliberately not created — -g -o wants it absent or empty

# The run must HAVE errors: the crash was inside the per-error matching loop, so a
# clean JTL never enters it and would pass against the bug. One of each class.
cat > "$N09_DIR/with-errors.jtl" << 'JTLEOF'
timeStamp,elapsed,label,responseCode,responseMessage,threadName,dataType,success,failureMessage,bytes,sentBytes,grpThreads,allThreads,URL,Latency,IdleTime,Connect
1700000000000,100,Checkout,200,OK,Thread-1,text,true,,512,64,1,1,http://x/checkout,50,0,10
1700000000100,150,Checkout,503,Service Unavailable,Thread-1,text,false,,1024,128,1,1,http://x/checkout,60,0,12
1700000000200,200,Checkout,200,OK,Thread-1,text,false,Assertion failed,768,96,1,1,http://x/checkout,55,0,11
1700000000300,120,Checkout,Non HTTP response code: java.net.ConnectException,Non HTTP response message,Thread-1,text,false,,0,0,1,1,http://x/checkout,0,0,0
1700000000400,180,Browse,200,OK,Thread-1,text,true,,640,80,1,1,http://x/browse,52,0,9
JTLEOF

# Outside the output directory: -g -o refuses a non-empty one, so it cannot be
# auto-detected from there and must be named.
write_n08_rules "$N09_DIR/rules.json"

# Subshell for the same reason as N08 — see the note there.
(
  export WIR_RUNTIME_LOG="$N09_DIR/jmeter-runtime.log"
  run_jmeter -g "$N09_DIR/with-errors.jtl" -o "$N09_OUT" \
      -Jwebinsight.report.annotations="$N09_DIR/rules.json" \
      -Jwebinsight.report.title=N09-BrokenRulesExporter \
      -Jwebinsight.report.filename=N09-report.html \
      > "$N09_DIR/jmeter-stdout.log" 2>&1
)
N09_EXIT=$?

N09_STATUS="PASS"
N09_NOTE=""

# This path's own failure mode, and the reasoning here has been INVERTED deliberately.
#
# It read: every artifact was writable and no rule failed to WRITE, only to be READ, so
# failonerror has nothing to fire on and the run must exit 0. That is exactly the gap this
# stage now guards. A rule that could not be read means the gate was not built from what the
# file declared, which is the plugin failing to do what it was told -- and that is what
# failonerror has always meant. Five unreadable rules and a green exit is a gate that stopped
# gating and told nobody.
#
# N08 is the same claim on the listener path. Both exist so the two ingestion paths cannot
# answer differently for the same annotations file, which is the way a change like this gets
# half-done.
if [[ "$N09_EXIT" -eq 0 ]]; then
    N09_STATUS="FAIL"
    N09_NOTE="exporter exited 0 with five rules it could not read"
fi

# -g -o may not honour the -J filename override; the default name is equally valid.
N09_HTML="$N09_OUT/N09-report.html"
N09_JSON="$N09_OUT/N09-report.json"
if ! file_exists "$N09_HTML"; then
    N09_HTML="$N09_OUT/web-insight-report.html"
    N09_JSON="$N09_OUT/web-insight-report.json"
fi

if ! file_exists "$N09_HTML"; then
    N09_STATUS="FAIL"
    N09_NOTE="$(append_note "$N09_NOTE" "HTML not generated despite unreadable rules")"
elif ! file_size_gt "$N09_HTML" 1000; then
    N09_STATUS="FAIL"; N09_NOTE="$(append_note "$N09_NOTE" "HTML suspiciously small")"
fi

if ! file_exists "$N09_JSON"; then
    N09_STATUS="FAIL"; N09_NOTE="$(append_note "$N09_NOTE" "JSON not generated")"
else
    if ! grep -qE '"invalidRule"[[:space:]]*:[[:space:]]*5([,[:space:]}]|$)' "$N09_JSON"; then
        N09_STATUS="FAIL"
        N09_NOTE="$(append_note "$N09_NOTE" "gate.notJudged.invalidRule is not 5 on the exporter path")"
    fi
    if ! grep -qE '"passed"[[:space:]]*:[[:space:]]*1([,[:space:]}]|$)' "$N09_JSON"; then
        N09_STATUS="FAIL"
        N09_NOTE="$(append_note "$N09_NOTE" "the healthy rule was not evaluated on the exporter path")"
    fi
fi

for N09_LOG in "$N09_DIR/jmeter-stdout.log" "$N09_DIR/jmeter-runtime.log"; do
    if [[ -f "$N09_LOG" ]] && log_has_stacktrace "$N09_LOG"; then
        N09_STATUS="FAIL"
        N09_NOTE="$(append_note "$N09_NOTE" "Stack trace in $(basename "$N09_LOG")")"
    fi
done

record "N09" "Broken rules via -g -o exporter" "$N09_STATUS" "$N09_NOTE"

# =============================================================================
# N10-N20: results files as users save them (M-WIR-ROBUSTNESS-01, check family W25)
#
# The same samples saved by JMeter under each save setting (test-plans/save-settings-test.jmx: a label
# with a comma, quotes and a non-ASCII letter, one beyond Latin-1, a transaction, a two-line failure
# message), a file cut at a chosen byte, two runs in one file, a JMeter stopped and shut down, and each
# of those files given as a baseline. The oracle is never WIR's own output: JMeter's Aggregate Report
# over the same file (R07's referee, referee_check), JMeter's own dashboard over the same file (`-g`
# writes statistics.json before WIR's exporter runs) and the file's own records
# (results-file-facts.py). Done when each variant gives the same numbers, or a refusal that names the
# setting, and a row dropped is said to the reader.
#
# A case that meets a candidate holds today's behaviour as KNOWN (the known-difference pattern of
# run-family-fh-tests.sh H12): it stays green while the difference is there, says so in its note, and
# FAILs the day it is gone, so the marker below is emptied and the case expects the answer it names.
#
# Not checks, by design: a JMeter killed mid-run, and `-g` over a file still being written. Both leave
# a file whose last record is cut (JMeter buffers its writes), and JMeter's own reader refuses it before
# WIR's exporter runs, naming the line: N16 holds that on the same bytes. A killed JMeter writes no
# listener report, since testEnded never runs.
#
# WIR_ROBUSTNESS_PLANT=<fault> plants a fault, to show the checks red: drop-row (every -g reads its
# file less its last record, as a reader that lost a row: each count held to JMeter must fail),
# known-gone (each known difference reads as gone: each KNOWN case must fail) and refusal-silent (a
# refusal no longer names its setting or line: N13, N14 and N16's refusals must fail).
# =============================================================================
echo ""
echo "[N10-N20] Results files as users save them ..."
ROBUST="$RESULTS_BASE/robustness"
fresh_dir "$ROBUST"
SAVE_PLAN="$TEST_PLANS/save-settings-test.jmx"
FACTS="$TEST_PLANS/scripts/results-file-facts.py"
ROBUST_PLANT="${WIR_ROBUSTNESS_PLANT:-}"
# JMeter's stop port: it takes the first free one from the first, and prints it
ROBUST_PORTS_FROM=45400
ROBUST_PORTS_TO=45499
# Known differences, each a candidate of M-WIR-ROBUSTNESS-01; empty one once its difference is gone
KNOWN_BASELINE_LOG=C-0294  # a baseline that loses a row is said only in jmeter.log
ROBUST_CHECKS="$ROBUST/checks.tsv"
: > "$ROBUST_CHECKS"

ROBUST_READY=1
require_python > "$ROBUST/python.log" 2>&1 || ROBUST_READY=0
if [[ $ROBUST_READY -eq 1 ]]; then
    referee_compile "$ROBUST/referee" > "$ROBUST/referee-compile.log" 2>&1 || ROBUST_READY=0
fi

facts() { PYTHONIOENCODING=utf-8 "$PYTHON" "$FACTS" "$@"; }

# fact <key> <facts line>: one value of a "key=value key=value" line
fact() { printf '%s\n' "$2" | tr ' ' '\n' | sed -n "s/^$1=//p" | head -1; }

# robust_check <case> <sub-case> <PASS|FAIL|KNOWN> <note>: one line of checks.tsv, for the result lines
robust_check() { printf '%s\t%s\t%s\t%s\n' "$1" "$2" "$3" "$4" >> "$ROBUST_CHECKS"; }

# robust_plan_run <dir> <title> [-J...]: the plan once, with the listener and the In-test-plan writer
robust_plan_run() {
    local dir="$1" title="$2"
    shift 2
    fresh_dir "$dir"
    (
      export WIR_RUNTIME_LOG="$dir/jmeter.log"
      run_jmeter -n -t "$SAVE_PLAN" -l "$dir/results.jtl" \
          -Jjmeterengine.nongui.port=$ROBUST_PORTS_FROM -Jjmeterengine.nongui.maxport=$ROBUST_PORTS_TO \
          -Jin_test_plan_results_file="$dir/in-test-plan.jtl" \
          -Jwebinsight.report.output="$dir/listener" -Jwebinsight.report.filename=report.html \
          -Jwebinsight.report.title="$title" "$@" > "$dir/console.log" 2>&1
    )
}

# robust_g <results file> <out dir> <title> [-J...]: jmeter -g over the file; its exit status.
# Under the planted drop-row it reads a copy of the file less its last record.
robust_g() {
    local file="$1" out="$2" title="$3" read="$1"
    shift 3
    rm -rf "$out" "$out.planted.jtl"
    if [[ "$ROBUST_PLANT" == drop-row ]]; then
        read="$out.planted.jtl"
        facts drop-last "$file" "$read" > /dev/null 2>&1
    fi
    (
      export WIR_RUNTIME_LOG="$out.log"
      run_jmeter -g "$read" -o "$out" -Jwebinsight.report.filename=report.html \
          -Jwebinsight.report.title="$title" "$@" > "$out.console" 2>&1
    )
}

# robust_console <out dir>: what the reader of a -g run was told, the refusal-silent plant applied
robust_console() {
    if [[ "$ROBUST_PLANT" == refusal-silent ]]; then
        sed -e 's/timestamp_format//g' -e 's/field names header//g' -e 's/line [0-9][0-9]*//g' \
            -e 's/sample <[0-9][0-9]*>//g' "$1.console"
    else
        cat "$1.console"
    fi
}

# robust_refer <id> <report.json> <every row file> <in-test-plan file> [rebuilt report.json]:
# referee_check, its summary line in ROBUST_REFERRED; status 0 when every check passed
robust_refer() {
    local id="$1" rc
    shift
    referee_check "$id" "$@" > "$ROBUST/$id.referee.txt" 2>&1
    rc=$?
    ROBUST_REFERRED="$(grep -m1 'checks:' "$ROBUST/$id.referee.txt" | sed 's/^ *//')"
    [[ -n "$ROBUST_REFERRED" ]] || ROBUST_REFERRED="the referee said nothing (see $ROBUST/$id.referee.txt)"
    return $rc
}

# robust_known <known marker> <seen 0|1>: the known-difference rule. Prints KNOWN or GONE when a marker
# is set, NONE when it is empty; the known-gone plant reads every difference as gone
robust_known() {
    local seen="$2"
    [[ "$ROBUST_PLANT" == known-gone ]] && seen=0
    if [[ -z "$1" ]]; then echo NONE
    elif [[ "$seen" -eq 1 ]]; then echo KNOWN
    else echo GONE
    fi
}

# robust_stop <dir> <title> <stoptest.sh|shutdown.sh>: a long run of the plan, ended through JMeter's
# stop port by JMeter's own script once samples are being written
robust_stop() {
    local dir="$1" title="$2" script="$3" pid port="" i
    fresh_dir "$dir"
    (
      export WIR_RUNTIME_LOG="$dir/jmeter.log"
      run_jmeter -n -t "$SAVE_PLAN" -l "$dir/results.jtl" -Jloops=200 \
          -Jjmeterengine.nongui.port=$ROBUST_PORTS_FROM -Jjmeterengine.nongui.maxport=$ROBUST_PORTS_TO \
          -Jin_test_plan_results_file="$dir/in-test-plan.jtl" \
          -Jwebinsight.report.output="$dir/listener" -Jwebinsight.report.filename=report.html \
          -Jwebinsight.report.title="$title" > "$dir/console.log" 2>&1
    ) &
    pid=$!
    for ((i = 0; i < 120; i++)); do
        port="$(sed -n 's/.*message on port \([0-9][0-9]*\).*/\1/p' "$dir/console.log" 2>/dev/null | head -1)"
        [[ -n "$port" ]] && break
        sleep 0.5
    done
    sleep 4
    if [[ -n "$port" ]]; then
        bash "$JMETER_HOME/bin/$script" "$port" > "$dir/stop-client.log" 2>&1
    else
        echo "no stop port in the console" > "$dir/stop-client.log"
    fi
    wait "$pid"
}

# -----------------------------------------------------------------------------
# N10: the default file. The listener's report and the -g report of its results.jtl, each held to
# JMeter's Aggregate Report: the whole run over the In-test-plan file, each sampler over every row,
# and the two reports to each other (runId included). The same run saves the XML (N14) and no-header
# (N12) copies, from the plan's own writers.
# -----------------------------------------------------------------------------
echo "[N10] The default results file ..."
N10_DIR="$ROBUST/N10"
N10_STATUS="PASS"; N10_NOTE=""
if [[ $ROBUST_READY -ne 1 ]]; then
    N10_STATUS="FAIL"; N10_NOTE="needs Python 3 and javac for the referee (see $ROBUST)"
else
    robust_plan_run "$N10_DIR" "N10 save settings" \
        -Jxml_results_file="$N10_DIR/xml.jtl" -Jno_header_results_file="$N10_DIR/no-header.jtl"
    robust_g "$N10_DIR/results.jtl" "$N10_DIR/g" "N10 save settings"
    N10_ROWS="$(facts rows "$N10_DIR/results.jtl")"
    if ! file_exists "$N10_DIR/listener/report.json"; then
        N10_STATUS="FAIL"; N10_NOTE="the listener wrote no report"
    elif ! file_exists "$N10_DIR/g/report.json"; then
        N10_STATUS="FAIL"; N10_NOTE="-g wrote no report over the default file"
    elif ! robust_refer N10 "$N10_DIR/listener/report.json" "$N10_DIR/results.jtl" "$N10_DIR/in-test-plan.jtl" \
            "$N10_DIR/g/report.json"; then
        N10_STATUS="FAIL"; N10_NOTE="not JMeter's numbers: $ROBUST_REFERRED"
    else
        N10_NOTE="$(fact records "$N10_ROWS") records; $ROBUST_REFERRED"
    fi
fi
robust_check N10 default "$N10_STATUS" "$N10_NOTE"
record "N10" "Default results file: listener and -g equal JMeter's Aggregate Report" "$N10_STATUS" "$N10_NOTE"

# -----------------------------------------------------------------------------
# N11: another delimiter, ; and tab (jmeter.save.saveservice.default_delimiter, on the run and on -g).
# JMeter's own dashboard reads the file, and WIR gives the file's own numbers (F-293).
# -----------------------------------------------------------------------------
echo ""
echo "[N11] Another delimiter ..."
N11_STATUS="PASS"; N11_NOTE=""
for N11_CASE in semicolon tab; do
    if [[ "$N11_CASE" == semicolon ]]; then N11_DELIM=';'; else N11_DELIM='\t'; fi
    N11_DIR="$ROBUST/N11-$N11_CASE"
    N11_ONE="PASS"; N11_WHY=""
    if [[ $ROBUST_READY -ne 1 ]]; then
        N11_ONE="FAIL"; N11_WHY="needs Python 3 and javac"
    else
        robust_plan_run "$N11_DIR" "N11 $N11_CASE" "-Jjmeter.save.saveservice.default_delimiter=$N11_DELIM"
        robust_g "$N11_DIR/results.jtl" "$N11_DIR/g" "N11 $N11_CASE" "-Jjmeter.save.saveservice.default_delimiter=$N11_DELIM"
        N11_RC=$?
        N11_ROWS="$(facts rows "$N11_DIR/results.jtl" --delimiter "$N11_DELIM")"
        if ! file_exists "$N11_DIR/g/statistics.json"; then
            N11_ONE="FAIL"; N11_WHY="JMeter's own dashboard did not read the file, so it is not the save setting under test"
        elif [[ $N11_RC -ne 0 ]]; then
            N11_ONE="FAIL"; N11_WHY="-g exited $N11_RC over a file JMeter's own dashboard read"
        elif [[ "$(facts total "$N11_DIR/g/report.json")" != "samples=$(fact records "$N11_ROWS") errors=$(fact failures "$N11_ROWS")" ]]; then
            N11_ONE="FAIL"; N11_WHY="-g read $(facts total "$N11_DIR/g/report.json"), the file holds $N11_ROWS"
        elif [[ "$(facts labels "$N11_DIR/g/report.json" "$N11_DIR/g/statistics.json" | head -1)" != differ=0 ]]; then
            N11_ONE="FAIL"; N11_WHY="labels differ from JMeter's reading of the same file"
        else
            N11_WHY="read: $(facts total "$N11_DIR/g/report.json")"
        fi
    fi
    robust_check N11 "$N11_CASE" "$N11_ONE" "$N11_WHY"
    [[ "$N11_ONE" == FAIL ]] && N11_STATUS="FAIL"
    N11_NOTE="$(append_note "$N11_NOTE" "$N11_CASE: $N11_WHY")"
done
record "N11" "Another delimiter (; and tab)" "$N11_STATUS" "$N11_NOTE"

# -----------------------------------------------------------------------------
# N12: no header row (the plan's writer with Save Field Names off, from N10's run). JMeter's own
# dashboard reads it by its save settings, less the first record; WIR gives every record (F-295).
# -----------------------------------------------------------------------------
echo ""
echo "[N12] No header row ..."
N12_DIR="$ROBUST/N12"
N12_STATUS="PASS"; N12_NOTE=""
fresh_dir "$N12_DIR"
if [[ $ROBUST_READY -ne 1 || ! -f "$N10_DIR/no-header.jtl" ]]; then
    N12_STATUS="FAIL"; N12_NOTE="needs N10's no-header.jtl, Python 3 and javac"
else
    robust_g "$N10_DIR/no-header.jtl" "$N12_DIR/g" "N12 no header"
    N12_RC=$?
    N12_ROWS="$(facts rows "$N10_DIR/no-header.jtl" --no-header)"
    if [[ "$(fact headers "$N12_ROWS")" != 0 ]]; then
        N12_STATUS="FAIL"; N12_NOTE="the plan's writer wrote a header row, so this is not the case under test"
    elif ! file_exists "$N12_DIR/g/statistics.json"; then
        N12_STATUS="FAIL"; N12_NOTE="JMeter's own dashboard did not read the file"
    elif [[ $N12_RC -ne 0 ]]; then
        N12_STATUS="FAIL"; N12_NOTE="-g exited $N12_RC over a file JMeter's own dashboard read"
    elif [[ "$(facts total "$N12_DIR/g/report.json")" != "samples=$(fact records "$N12_ROWS") errors=$(fact failures "$N12_ROWS")" ]]; then
        N12_STATUS="FAIL"; N12_NOTE="-g read $(facts total "$N12_DIR/g/report.json"), the file holds $N12_ROWS"
    else
        N12_NOTE="read: $(facts total "$N12_DIR/g/report.json")"
    fi
fi
robust_check N12 no-header "$N12_STATUS" "$N12_NOTE"
record "N12" "No header row" "$N12_STATUS" "$N12_NOTE"

# -----------------------------------------------------------------------------
# N13: formatted times (jmeter.save.saveservice.timestamp_format, on the run and on -g). JMeter's own
# dashboard reads them; WIR refuses, naming timestamp_format=ms, as JtlParser documents.
# -----------------------------------------------------------------------------
echo ""
echo "[N13] Formatted times ..."
N13_DIR="$ROBUST/N13"
N13_STATUS="PASS"; N13_NOTE=""
N13_FORMAT='yyyy/MM/dd HH:mm:ss.SSS'
if [[ $ROBUST_READY -ne 1 ]]; then
    N13_STATUS="FAIL"; N13_NOTE="needs Python 3 and javac"
else
    robust_plan_run "$N13_DIR" "N13 formatted times" "-Jjmeter.save.saveservice.timestamp_format=$N13_FORMAT"
    robust_g "$N13_DIR/results.jtl" "$N13_DIR/g" "N13 formatted times" "-Jjmeter.save.saveservice.timestamp_format=$N13_FORMAT"
    N13_RC=$?
    if ! head -2 "$N13_DIR/results.jtl" | tail -1 | grep -qE '^[0-9]{4}/[0-9]{2}/[0-9]{2} '; then
        N13_STATUS="FAIL"; N13_NOTE="the file's times are not formatted, so this is not the case under test"
    elif ! file_exists "$N13_DIR/g/statistics.json"; then
        N13_STATUS="FAIL"; N13_NOTE="JMeter's own dashboard did not read the file"
    elif [[ $N13_RC -eq 0 ]]; then
        N13_STATUS="FAIL"; N13_NOTE="-g exited 0 over formatted times: $(facts total "$N13_DIR/g/report.json" 2>/dev/null)"
    elif ! robust_console "$N13_DIR/g" | grep -q 'WEB-INSIGHT-REPORT: FAILED.*timestamp_format=ms'; then
        N13_STATUS="FAIL"; N13_NOTE="the refusal does not name jmeter.save.saveservice.timestamp_format=ms"
    else
        N13_NOTE="refused, naming jmeter.save.saveservice.timestamp_format=ms"
    fi
fi
robust_check N13 formatted-times "$N13_STATUS" "$N13_NOTE"
record "N13" "Formatted times: refused naming timestamp_format" "$N13_STATUS" "$N13_NOTE"

# -----------------------------------------------------------------------------
# N14: XML (the plan's writer with Save As XML, from N10's run). JMeter's own reader refuses it before
# WIR's exporter runs (FEATURES: an XML-format JTL is refused); no WIR report, a non-zero exit, and the
# console says why. WIR's own refusal, naming output_format=csv, is N20's XML baseline.
# -----------------------------------------------------------------------------
echo ""
echo "[N14] XML ..."
N14_DIR="$ROBUST/N14"
N14_STATUS="PASS"; N14_NOTE=""
fresh_dir "$N14_DIR"
if [[ $ROBUST_READY -ne 1 || ! -f "$N10_DIR/xml.jtl" ]]; then
    N14_STATUS="FAIL"; N14_NOTE="needs N10's xml.jtl, Python 3 and javac"
else
    robust_g "$N10_DIR/xml.jtl" "$N14_DIR/g" "N14 xml"
    N14_RC=$?
    if ! head -1 "$N10_DIR/xml.jtl" | grep -q '^<?xml'; then
        N14_STATUS="FAIL"; N14_NOTE="the plan's writer did not write XML"
    elif [[ $N14_RC -eq 0 ]] || file_exists "$N14_DIR/g/report.html"; then
        N14_STATUS="FAIL"; N14_NOTE="an XML file was read (exit $N14_RC)"
    elif ! robust_console "$N14_DIR/g" | grep -q 'field names header'; then
        N14_STATUS="FAIL"; N14_NOTE="refused, but the console does not say the file has no CSV header"
    else
        N14_NOTE="refused by JMeter's reader: $(robust_console "$N14_DIR/g" | grep -m1 'An error occurred' | cut -c1-120)"
    fi
fi
robust_check N14 xml "$N14_STATUS" "$N14_NOTE"
record "N14" "XML: refused, saying why" "$N14_STATUS" "$N14_NOTE"

# -----------------------------------------------------------------------------
# N15: another file encoding (_file_encoding=ISO-8859-1 in a copy of JMeter's saveservice.properties,
# named by saveservice_properties on the run and on -g; the plan file is ASCII, so JMeter reads it the
# same). JMeter's own dashboard reads the labels in the file's encoding, and WIR gives the same labels
# and the file's counts (F-279). The baseline is the same run's In-test-plan file: every request finds itself in it.
# -----------------------------------------------------------------------------
echo ""
echo "[N15] Another file encoding ..."
N15_DIR="$ROBUST/N15"
N15_STATUS="PASS"; N15_NOTE=""
if [[ $ROBUST_READY -ne 1 ]]; then
    N15_STATUS="FAIL"; N15_NOTE="needs Python 3 and javac"
else
    fresh_dir "$N15_DIR"
    N15_PROPS="$ROBUST/saveservice-latin1.properties"
    sed 's/^_file_encoding=.*/_file_encoding=ISO-8859-1/' "$JMETER_HOME/bin/saveservice.properties" > "$N15_PROPS"
    robust_plan_run "$N15_DIR" "N15 latin1" "-Jsaveservice_properties=$N15_PROPS"
    robust_g "$N15_DIR/results.jtl" "$N15_DIR/g" "N15 latin1" "-Jsaveservice_properties=$N15_PROPS" \
        "-Jwebinsight.report.baseline=$N15_DIR/in-test-plan.jtl"
    N15_ROWS="$(facts rows "$N15_DIR/results.jtl" --encoding iso-8859-1)"
    if [[ "$(fact utf8 "$N15_ROWS")" != invalid ]]; then
        N15_STATUS="FAIL"; N15_NOTE="the file is UTF-8, so the setting did not reach JMeter"
    elif ! file_exists "$N15_DIR/g/statistics.json" || ! file_exists "$N15_DIR/g/report.json"; then
        N15_STATUS="FAIL"; N15_NOTE="no JMeter dashboard or no WIR report over the file"
    elif [[ "$(facts total "$N15_DIR/g/report.json")" != "samples=$(fact records "$N15_ROWS") errors=$(fact failures "$N15_ROWS")" ]]; then
        N15_STATUS="FAIL"; N15_NOTE="-g read $(facts total "$N15_DIR/g/report.json"), the file holds $N15_ROWS"
    else
        N15_LABELS="$(facts labels "$N15_DIR/g/report.json" "$N15_DIR/g/statistics.json" | head -1)"
        N15_PAGE="$(facts page "$N15_DIR/g/report.html")"
        N15_BASE="$(facts rows "$N15_DIR/in-test-plan.jtl" --encoding iso-8859-1)"
        if [[ "$N15_LABELS" != differ=0 ]]; then
            N15_STATUS="FAIL"; N15_NOTE="$N15_LABELS: labels that are not JMeter's reading of the same file"
        elif [[ "$(fact baselineSamples "$N15_PAGE")" != "$(fact records "$N15_BASE")" || "$(fact newRequests "$N15_PAGE")" != 0 ]]; then
            N15_STATUS="FAIL"; N15_NOTE="not the same run as its baseline of $(fact records "$N15_BASE") records: $N15_PAGE"
        else
            N15_NOTE="the labels and counts JMeter reads, and the baseline's are the same"
        fi
    fi
fi
robust_check N15 latin1 "$N15_STATUS" "$N15_NOTE"
record "N15" "Another file encoding (ISO-8859-1)" "$N15_STATUS" "$N15_NOTE"

# -----------------------------------------------------------------------------
# N16: N10's results.jtl cut at a chosen byte. At a record's end, and inside the last field of a record
# (its Connect 12 cut to 1, which no reader can tell), the -g report equals JMeter's Aggregate Report
# over the same bytes. In the middle of a record, and after the first line of a two-line quoted
# message (where a file still being written stops), JMeter's own reader refuses the file before WIR's
# exporter runs, naming the line or the sample.
# -----------------------------------------------------------------------------
echo ""
echo "[N16] A file cut at a chosen byte ..."
N16_STATUS="PASS"; N16_NOTE=""
for N16_CASE in row-boundary in-last-field mid-row in-quoted-message; do
    N16_DIR="$ROBUST/N16-$N16_CASE"
    N16_ONE="PASS"; N16_WHY=""
    fresh_dir "$N16_DIR"
    if [[ $ROBUST_READY -ne 1 || ! -f "$N10_DIR/results.jtl" ]]; then
        N16_ONE="FAIL"; N16_WHY="needs N10's results.jtl, Python 3 and javac"
    elif ! facts cut "$N10_DIR/results.jtl" "$N16_DIR/cut.jtl" "$N16_CASE" > "$N16_DIR/cut.txt" 2>&1; then
        N16_ONE="FAIL"; N16_WHY="could not cut the file: $(cat "$N16_DIR/cut.txt")"
    else
        robust_g "$N16_DIR/cut.jtl" "$N16_DIR/g" "N16 $N16_CASE"
        N16_RC=$?
        case "$N16_CASE" in
            row-boundary|in-last-field)
                if ! file_exists "$N16_DIR/g/report.json"; then
                    N16_ONE="FAIL"; N16_WHY="no -g report (exit $N16_RC)"
                elif ! robust_refer "N16-$N16_CASE" "$N16_DIR/g/report.json" "$N16_DIR/cut.jtl" "$N16_DIR/cut.jtl"; then
                    N16_ONE="FAIL"; N16_WHY="not JMeter's numbers: $ROBUST_REFERRED"
                else
                    N16_WHY="$(fact records "$(facts rows "$N16_DIR/cut.jtl")") records; $ROBUST_REFERRED"
                fi ;;
            *)
                if [[ $N16_RC -eq 0 ]] || file_exists "$N16_DIR/g/report.html"; then
                    N16_ONE="FAIL"; N16_WHY="a file cut inside a record was read (exit $N16_RC)"
                elif ! robust_console "$N16_DIR/g" | grep -qE 'line [0-9]+|sample <[0-9]+>'; then
                    N16_ONE="FAIL"; N16_WHY="refused without naming the line or the sample"
                else
                    N16_WHY="refused by JMeter's reader: $(robust_console "$N16_DIR/g" | grep -m1 'An error occurred' | sed 's/.*Error while processing samples: //' | cut -c1-110)"
                fi ;;
        esac
    fi
    robust_check N16 "$N16_CASE" "$N16_ONE" "$N16_WHY"
    [[ "$N16_ONE" == FAIL ]] && N16_STATUS="FAIL"
    N16_NOTE="$(append_note "$N16_NOTE" "$N16_CASE: $N16_WHY")"
done
record "N16" "A file cut at a chosen byte" "$N16_STATUS" "$N16_NOTE"

# -----------------------------------------------------------------------------
# N17: two runs in one file. The plan run twice with the same -l and In-test-plan file, 3 s apart; JMeter
# appends the second run's records with no second header. The -g report equals JMeter's Aggregate
# Report over the file (one run spanning the gap, as JMeter's report reads it), and the console and the page
# say that the file seems to hold more than one run (F-859). N10's -g report of one run does not.
# -----------------------------------------------------------------------------
echo ""
echo "[N17] Two runs in one file ..."
N17_DIR="$ROBUST/N17"
N17_STATUS="PASS"; N17_NOTE=""
if [[ $ROBUST_READY -ne 1 ]]; then
    N17_STATUS="FAIL"; N17_NOTE="needs Python 3 and javac"
else
    robust_plan_run "$N17_DIR" "N17 two runs"
    sleep 3
    # Not run_jmeter: it removes the -l file first, and appending to it is the case
    "$JMETER" -j "$N17_DIR/jmeter-2.log" -n -t "$SAVE_PLAN" -l "$N17_DIR/results.jtl" \
        -Jjmeterengine.nongui.port=$ROBUST_PORTS_FROM -Jjmeterengine.nongui.maxport=$ROBUST_PORTS_TO \
        -Jin_test_plan_results_file="$N17_DIR/in-test-plan.jtl" \
        -Jwebinsight.report.output="$N17_DIR/listener-2" -Jwebinsight.report.filename=report.html \
        -Jwebinsight.report.title="N17 two runs" > "$N17_DIR/console-2.log" 2>&1
    robust_g "$N17_DIR/results.jtl" "$N17_DIR/g" "N17 two runs"
    N17_ROWS="$(facts rows "$N17_DIR/results.jtl")"
    if [[ "$(fact headers "$N17_ROWS")" != 1 ]]; then
        N17_STATUS="FAIL"; N17_NOTE="the file holds $(fact headers "$N17_ROWS") header rows, not 1"
    elif ! file_exists "$N17_DIR/g/report.json"; then
        N17_STATUS="FAIL"; N17_NOTE="-g wrote no report over the file"
    elif ! robust_refer N17 "$N17_DIR/g/report.json" "$N17_DIR/results.jtl" "$N17_DIR/in-test-plan.jtl"; then
        N17_STATUS="FAIL"; N17_NOTE="not JMeter's numbers: $ROBUST_REFERRED"
    elif ! grep -q 'WARNING - The results file seems to hold more than one run' "$N17_DIR/g.console"; then
        N17_STATUS="FAIL"; N17_NOTE="the console does not say that the file seems to hold more than one run"
    elif ! grep -q 'id="secondRunNote"' "$N17_DIR/g/report.html"; then
        N17_STATUS="FAIL"; N17_NOTE="the page does not say that the file seems to hold more than one run"
    elif grep -q 'seems to hold more than one run' "$N10_DIR/g.console"; then
        N17_STATUS="FAIL"; N17_NOTE="the console says it of N10's file too, which holds one run"
    else
        N17_NOTE="$(fact records "$N17_ROWS") records in one file, and the report says so; $ROBUST_REFERRED"
    fi
fi
robust_check N17 two-runs "$N17_STATUS" "$N17_NOTE"
record "N17" "Two runs in one file" "$N17_STATUS" "$N17_NOTE"

# -----------------------------------------------------------------------------
# N18 and N19: a JMeter stopped (StopTestNow) and shut down (Shutdown) through its stop port by its own
# stoptest.sh and shutdown.sh. The listener's report equals JMeter's Aggregate Report over the files
# the run wrote, and the -g report of the file equals the listener's. StopTestNow can end JMeter
# itself before the listener writes ("One or more test threads won't exit", then System.exit, a JMeter
# setting: jmeterengine.stopfail.system.exit); then no listener report is expected, the file must be
# whole, and the -g report of it is held to JMeter.
# -----------------------------------------------------------------------------
# robust_stop_case <id> <stoptest.sh|shutdown.sh> <StopTestNow|Shutdown>: one of the two, judged into
# ROBUST_STATUS and ROBUST_NOTE
robust_stop_case() {
    local id="$1" script="$2" word="$3" dir="$ROBUST/$1" rows
    ROBUST_STATUS="PASS"; ROBUST_NOTE=""
    if [[ $ROBUST_READY -ne 1 ]]; then
        ROBUST_STATUS="FAIL"; ROBUST_NOTE="needs Python 3 and javac"
        return
    fi
    robust_stop "$dir" "$id $word" "$script"
    robust_g "$dir/results.jtl" "$dir/g" "$id $word"
    rows="$(facts rows "$dir/results.jtl")"
    if ! grep -q "$word" "$dir/jmeter.log" 2>/dev/null; then
        ROBUST_STATUS="FAIL"; ROBUST_NOTE="JMeter never received $word ($(head -1 "$dir/stop-client.log" 2>/dev/null))"
    elif ! file_exists "$dir/g/report.json"; then
        ROBUST_STATUS="FAIL"; ROBUST_NOTE="-g wrote no report over the file the run left"
    elif grep -q 'could not stop test' "$dir/console.log"; then
        if [[ "$word" == Shutdown ]]; then
            ROBUST_STATUS="FAIL"; ROBUST_NOTE="Shutdown ended in JMeter's could-not-stop exit"
        elif file_exists "$dir/listener/report.json"; then
            ROBUST_STATUS="FAIL"; ROBUST_NOTE="JMeter exited without ending the test, yet a listener report is there"
        elif ! robust_refer "$id" "$dir/g/report.json" "$dir/results.jtl" "$dir/in-test-plan.jtl"; then
            ROBUST_STATUS="FAIL"; ROBUST_NOTE="not JMeter's numbers: $ROBUST_REFERRED"
        else
            ROBUST_NOTE="JMeter ended itself (could not stop test), so no listener report; -g of the file: $ROBUST_REFERRED"
        fi
    elif ! file_exists "$dir/listener/report.json"; then
        ROBUST_STATUS="FAIL"; ROBUST_NOTE="the listener wrote no report after $word"
    elif ! robust_refer "$id" "$dir/listener/report.json" "$dir/results.jtl" "$dir/in-test-plan.jtl" "$dir/g/report.json"; then
        ROBUST_STATUS="FAIL"; ROBUST_NOTE="not JMeter's numbers: $ROBUST_REFERRED"
    else
        ROBUST_NOTE="$(fact records "$rows") records; $ROBUST_REFERRED"
    fi
}

echo ""
echo "[N18] A JMeter stopped (StopTestNow) ..."
robust_stop_case N18 stoptest.sh StopTestNow
robust_check N18 stoptestnow "$ROBUST_STATUS" "$ROBUST_NOTE"
record "N18" "A JMeter stopped (StopTestNow)" "$ROBUST_STATUS" "$ROBUST_NOTE"

echo ""
echo "[N19] A JMeter shut down (Shutdown) ..."
robust_stop_case N19 shutdown.sh Shutdown
robust_check N19 shutdown "$ROBUST_STATUS" "$ROBUST_NOTE"
record "N19" "A JMeter shut down (Shutdown)" "$ROBUST_STATUS" "$ROBUST_NOTE"

# -----------------------------------------------------------------------------
# N20: each of those files given as a baseline (-Jwebinsight.report.baseline) to a -g over N10's
# results.jtl, where WIR's reader alone reads it. The default file, and one saved with ; or a tab (-g keeps the
# comma: the header row says which it is): a comparison with the file's own counts. A file WIR cannot read (no
# header, formatted times, XML) gives no comparison, and the console says why (F-180). One cut inside a record is
# compared with one record fewer, which only jmeter.log says (KNOWN_BASELINE_LOG).
# -----------------------------------------------------------------------------
echo ""
echo "[N20] Each file as a baseline ..."
N20_STATUS="PASS"; N20_NOTE=""
for N20_CASE in default:N10/in-test-plan.jtl semicolon:N11-semicolon/in-test-plan.jtl tab:N11-tab/in-test-plan.jtl \
        no-header:N10/no-header.jtl formatted-times:N13/results.jtl xml:N10/xml.jtl mid-row:N16-mid-row/cut.jtl; do
    N20_NAME="${N20_CASE%%:*}"; N20_FILE="$ROBUST/${N20_CASE#*:}"
    N20_DIR="$ROBUST/N20-$N20_NAME"
    N20_ONE="PASS"; N20_WHY=""
    fresh_dir "$N20_DIR"
    if [[ $ROBUST_READY -ne 1 || ! -f "$N20_FILE" || ! -f "$N10_DIR/results.jtl" ]]; then
        N20_ONE="FAIL"; N20_WHY="needs ${N20_CASE#*:}, N10's results.jtl, Python 3 and javac"
    else
        robust_g "$N10_DIR/results.jtl" "$N20_DIR/g" "N20 $N20_NAME" "-Jwebinsight.report.baseline=$N20_FILE"
        N20_RC=$?
        if ! file_exists "$N20_DIR/g/report.html"; then
            N20_ONE="FAIL"; N20_WHY="no -g report (exit $N20_RC)"
        else
            N20_PAGE="$(facts page "$N20_DIR/g/report.html")"
            N20_SAID=0
            robust_console "$N20_DIR/g" | grep -qi 'baseline' && N20_SAID=1
            case "$N20_NAME" in
                default|semicolon|tab)
                    case "$N20_NAME" in semicolon) N20_DELIM=';' ;; tab) N20_DELIM='\t' ;; *) N20_DELIM=',' ;; esac
                    N20_ROWS="$(facts rows "$N20_FILE" --delimiter "$N20_DELIM")"
                    if [[ "$(fact hasComparison "$N20_PAGE")" != true || "$(fact baselineSamples "$N20_PAGE")" != "$(fact records "$N20_ROWS")" ]]; then
                        N20_ONE="FAIL"; N20_WHY="the comparison is not of the file's $(fact records "$N20_ROWS") records: $N20_PAGE"
                    else
                        N20_WHY="compared with the baseline's $(fact records "$N20_ROWS") records"
                    fi ;;
                mid-row)
                    N20_ROWS="$(facts rows "$N20_FILE")"
                    N20_LOGGED=0
                    grep -q 'Skipped 1 of' "$N20_DIR/g.log" 2>/dev/null && N20_LOGGED=1
                    N20_KNOWN="$(robust_known "$KNOWN_BASELINE_LOG" "$(( N20_LOGGED == 1 && N20_SAID == 0 ? 1 : 0 ))")"
                    if [[ "$(fact hasComparison "$N20_PAGE")" != true ]]; then
                        N20_ONE="FAIL"; N20_WHY="no comparison with a baseline cut inside its last record"
                    elif [[ "$N20_KNOWN" == KNOWN ]]; then
                        N20_ONE="KNOWN"; N20_WHY="known: $KNOWN_BASELINE_LOG, compared with $(fact baselineSamples "$N20_PAGE") of the file's $(fact records "$N20_ROWS") records, the cut one dropped, said only in jmeter.log"
                    elif [[ "$N20_KNOWN" == GONE ]]; then
                        N20_ONE="FAIL"; N20_WHY="the dropped row is said now, or not logged: empty KNOWN_BASELINE_LOG and expect it on the console"
                    elif [[ $N20_SAID -ne 1 ]]; then
                        N20_ONE="FAIL"; N20_WHY="a dropped baseline row is not said on the console"
                    else
                        N20_WHY="the dropped row is said on the console"
                    fi ;;
                *)
                    N20_LOGGED=0
                    grep -q 'Failed to load baseline' "$N20_DIR/g.log" 2>/dev/null && N20_LOGGED=1
                    if [[ "$(fact hasComparison "$N20_PAGE")" == true ]]; then
                        N20_WHY="compared with $(fact baselineSamples "$N20_PAGE") records"
                        [[ $N20_LOGGED -eq 1 ]] && { N20_ONE="FAIL"; N20_WHY="$N20_WHY, yet jmeter.log says it failed to load"; }
                    elif [[ $N20_SAID -ne 1 ]]; then
                        N20_ONE="FAIL"; N20_WHY="no comparison, and the console does not say why"
                    else
                        N20_WHY="no comparison, said on the console"
                    fi ;;
            esac
        fi
    fi
    robust_check N20 "$N20_NAME" "$N20_ONE" "$N20_WHY"
    [[ "$N20_ONE" == FAIL ]] && N20_STATUS="FAIL"
    N20_NOTE="$(append_note "$N20_NOTE" "$N20_NAME: $N20_WHY")"
done
record "N20" "Each file as a baseline" "$N20_STATUS" "$N20_NOTE"

# =============================================================================
# N21-N25: many and odd (M-WIR-ROBUSTNESS-02, check family W26)
#
# One run of test-plans/many-and-odd-test.jmx over what many-and-odd.py generates: 500 sampler names
# (non-ASCII, markup-like, 300 characters long, lookalike pairs, names like WIR's own "Σ Total" and
# "Whole run"), two samples each and 700 errors among them, nine HTTP 500 answers from the plan's own
# server on 127.0.0.1 whose bodies sit around the 16,384-character limit (one a binary body), and two
# rules: errorRate over every sampler (509 matched) and p95 over a list of 201. The listener's report
# and the -g report of results.jtl are each held to JMeter's Aggregate Report (R07's referee) and to
# the generator's own list, read off the JSON and off each page as a reader is shown it
# (many-and-odd-page.js, Chromium over file://, Light, UTC); the bodies to JMeter's own reading of
# each (the plan writes SampleResult.getResponseDataAsString as UTF-16 code units). WIR's output is
# never the expected value. Known differences are held as KNOWN by the checker, its KNOWN markers.
#
# N21 the names, N22 more than 500 errors, N23 the bodies at the limit, N24 the binary body, N25 the
# rules over more than 200 samplers. WIR_ROBUSTNESS_PLANT=<fault> plants a fault on the side read from
# WIR, to show the checks red (many-and-odd.py names them): trim-names, lose-error, cut-bytes,
# drop-bodies, capped-badges and known-gone.
# =============================================================================
echo ""
echo "[N21-N25] Many and odd ..."
MANY="$RESULTS_BASE/many-and-odd"
fresh_dir "$MANY"
MANY_PLAN="$TEST_PLANS/many-and-odd-test.jmx"
MANY_TOOL="$TEST_PLANS/scripts/many-and-odd.py"
MANY_PAGE="$TEST_PLANS/scripts/many-and-odd-page.js"
MANY_PW="$TEST_PLANS/playwright"
# JMeter's stop port, and the plan's body server: each the first free port of its range
MANY_PORTS_FROM=45500
MANY_PORTS_TO=45599
MANY_BODY_FROM=45600
MANY_BODY_TO=45699
MANY_READY=$ROBUST_READY
MANY_WHY="needs Python 3 and javac"
if [[ $MANY_READY -eq 1 ]] && { ! command -v node > /dev/null 2>&1 || [[ ! -d "$MANY_PW/node_modules/playwright" ]]; }; then
    MANY_READY=0; MANY_WHY="needs node and test-plans/playwright's npm ci"
fi
if [[ $MANY_READY -eq 1 ]]; then
    PYTHONIOENCODING=utf-8 "$PYTHON" "$MANY_TOOL" generate "$MANY/gen" > "$MANY/generate.log" 2>&1 \
        || { MANY_READY=0; MANY_WHY="the generator failed (see $MANY/generate.log)"; }
fi
if [[ $MANY_READY -eq 1 ]]; then
    (
      export WIR_RUNTIME_LOG="$MANY/jmeter.log"
      run_jmeter -n -t "$MANY_PLAN" -l "$MANY/results.jtl" \
          -Jjmeterengine.nongui.port=$MANY_PORTS_FROM -Jjmeterengine.nongui.maxport=$MANY_PORTS_TO \
          -Jmany_dir="$MANY/gen" -Jbody_port_from=$MANY_BODY_FROM -Jbody_port_to=$MANY_BODY_TO \
          -Jin_test_plan_results_file="$MANY/in-test-plan.jtl" \
          -Jwebinsight.report.annotations="$MANY/gen/annotations.json" \
          -Jwebinsight.report.output="$MANY/listener" -Jwebinsight.report.filename=report.html \
          -Jwebinsight.report.title="N21-N25 many and odd" > "$MANY/console.log" 2>&1
    )
    robust_g "$MANY/results.jtl" "$MANY/g" "N21-N25 many and odd" \
        -Jwebinsight.report.annotations="$MANY/gen/annotations.json"
    if ! file_exists "$MANY/listener/report.json" || ! file_exists "$MANY/g/report.json"; then
        MANY_READY=0; MANY_WHY="no listener or -g report (see $MANY/console.log and $MANY/g.console)"
    fi
fi
MANY_REFERRED=""
if [[ $MANY_READY -eq 1 ]]; then
    for MANY_SIDE in listener g; do
        node "$MANY_PAGE" "$MANY_PW" "$MANY/$MANY_SIDE/report.html" "$MANY/page-$MANY_SIDE.json" \
            > "$MANY/page-$MANY_SIDE.log" 2>&1 || { MANY_READY=0; MANY_WHY="the page reader failed (see $MANY/page-$MANY_SIDE.log)"; }
    done
    MANY_REF_STATUS=PASS
    if robust_refer N21-listener "$MANY/listener/report.json" "$MANY/results.jtl" "$MANY/in-test-plan.jtl" \
            "$MANY/g/report.json"; then
        MANY_REFERRED="listener $ROBUST_REFERRED"
    else
        MANY_REF_STATUS=FAIL; MANY_REFERRED="listener, not JMeter's numbers: $ROBUST_REFERRED"
    fi
    if robust_refer N21-g "$MANY/g/report.json" "$MANY/results.jtl" "$MANY/in-test-plan.jtl"; then
        MANY_REFERRED="$MANY_REFERRED; -g $ROBUST_REFERRED"
    else
        MANY_REF_STATUS=FAIL; MANY_REFERRED="$MANY_REFERRED; -g, not JMeter's numbers: $ROBUST_REFERRED"
    fi
fi

# many_case <id> <title>: one case, its checker lines into checks.tsv, its verdict recorded
many_case() {
    local id="$1" title="$2" status="PASS" note="" lines
    if [[ $MANY_READY -ne 1 ]]; then
        robust_check "$id" setup FAIL "$MANY_WHY"
        record "$id" "$title" FAIL "$MANY_WHY"
        return
    fi
    lines="$(WIR_ROBUSTNESS_PLANT="$ROBUST_PLANT" PYTHONIOENCODING=utf-8 "$PYTHON" "$MANY_TOOL" check "$id" "$MANY/gen" "$MANY")"
    [[ -n "$lines" ]] || lines="$(printf '%s\tchecker\tFAIL\tthe checker printed nothing' "$id")"
    if [[ "$id" == N21 ]]; then
        lines="$(printf '%s\n%s\treferee\t%s\t%s' "$lines" "$id" "$MANY_REF_STATUS" "$MANY_REFERRED")"
    fi
    printf '%s\n' "$lines" >> "$ROBUST_CHECKS"
    printf '%s\n' "$lines" | awk -F'\t' '$3 == "FAIL"' | grep -q . && status=FAIL
    note="$(printf '%s\n' "$lines" | awk -F'\t' '{n[$3]++} END {printf "%d checks: %d pass, %d known, %d fail", NR, n["PASS"], n["KNOWN"], n["FAIL"]}')"
    [[ $status == FAIL ]] && note="$note; first: $(printf '%s\n' "$lines" | awk -F'\t' '$3 == "FAIL" {print $2 ": " $4; exit}')"
    record "$id" "$title" "$status" "$note"
}

many_case N21 "500 odd sampler names, as the list wrote them"
many_case N22 "More than 500 errors (709)"
many_case N23 "Response bodies around the 16,384-character limit"
many_case N24 "A binary response body"
many_case N25 "Rules over more than 200 samplers (509 and 201)"

# =============================================================================
# N26-N27: distributed runs (M-WIR-ROBUSTNESS-03, check family W28)
#
# Two jmeter-server engines on 127.0.0.1 and a controller with -R, all on this machine, run
# test-plans/distributed-runs-test.jmx: 2 threads on each engine, engine a one sampler more. Each engine
# writes every sample it made to its own file before anything crosses RMI (the plan's JSR223 Listener,
# which JMeter leaves on the engine), and JMeter's Aggregate Report over each (R07's referee) is that
# engine's own report: the oracle. N26 (30 loops) holds the controller's file to both engines' rows, its
# Aggregate Report to the sum of theirs, the listener's one report and the -g report to JMeter's over both
# engines' rows (one runId, and every row in the recorded run data), and the Max Threads tile to every
# engine's threads together. N27 (60 loops) kills engine
# b's JVM, by the pid the plan wrote, once it made 150 rows of its own; it holds the listener to
# FEATURES.md ("Distributed Testing": no report, and a WARN naming the host it waits on) and -g to JMeter
# over the rows the controller wrote whole. JMeter's controller does not end once an engine is gone: the
# case waits, sends JMeter's Shutdown, waits again, then ends the controller by its pid (jps) and says
# which.
#
# Every JVM in UTC with a small heap, every port in 45700-45799. WIR_ROBUSTNESS_PLANT=<fault>: drop-row
# and refusal-silent as above, lose-row (each engine's own file read less its first row:
# every count held to the engines must fail) and no-kill (N27 leaves engine b running: its kill check
# must fail).
# =============================================================================
echo ""
echo "[N26-N27] Distributed runs ..."
DIST="$RESULTS_BASE/distributed"
fresh_dir "$DIST"
DIST_PLAN="$TEST_PLANS/distributed-runs-test.jmx"
DIST_TOOL="$TEST_PLANS/scripts/distributed-runs.py"
DIST_THREADS=2
DIST_HEAP="-Xms128m -Xmx512m -XX:MaxMetaspaceSize=256m"
DIST_JVM_ARGS="-Duser.timezone=UTC -Djava.rmi.server.hostname=127.0.0.1"
DIST_READY=$ROBUST_READY
DIST_WHY="needs Python 3 and javac"
if [[ $DIST_READY -eq 1 ]] && ! command -v jps > /dev/null 2>&1; then
    DIST_READY=0; DIST_WHY="needs jps (a JDK on PATH) to find and end the case's JVMs"
fi

# dist_engine <dir> <a|b> <server_port> <server.rmi.localport>: one jmeter-server, in the background
dist_engine() {
    local dir="$1" name="$2"
    (
      cd "$dir" || exit 1
      export JVM_ARGS="$DIST_JVM_ARGS" HEAP="$DIST_HEAP"
      "$JMETER" -s -j "$dir/engine-$name.log" -Jserver_port="$3" -Jserver.rmi.localport="$4" \
          -Jserver.rmi.ssl.disable=true -Jserver.exitaftertest=true -Jengine_name="$name" \
          -Jengine_results_file="$dir/engine-$name.csv" -Jengine_pid_file="$dir/engine-$name.pid" \
          > "$dir/engine-$name.console" 2>&1
    ) &
    DIST_JOBS="$DIST_JOBS $!"
}

# dist_ready <dir>: both engines listen (each printed "Created remote object") within 60 s
dist_ready() {
    local i
    for ((i = 0; i < 120; i++)); do
        grep -q 'Created remote object' "$1/engine-a.console" 2>/dev/null \
            && grep -q 'Created remote object' "$1/engine-b.console" 2>/dev/null && return 0
        sleep 0.5
    done
    return 1
}

# dist_controller <dir> <port a> <port b> <client.rmi.localport> <stop port from> <stop port to> <loops> <title>:
# the controller with -R, in the background; DIST_CTL is its job
dist_controller() {
    local dir="$1"
    (
      cd "$dir" || exit 1
      export JVM_ARGS="$DIST_JVM_ARGS" HEAP="$DIST_HEAP" WIR_RUNTIME_LOG="$dir/jmeter.log"
      run_jmeter -n -t "$DIST_PLAN" -R "127.0.0.1:$2,127.0.0.1:$3" -Gthreads=$DIST_THREADS -Gloops="$7" \
          -l "$dir/results.jtl" -Jserver.rmi.ssl.disable=true -Jclient.rmi.localport="$4" \
          -Jjmeterengine.nongui.port="$5" -Jjmeterengine.nongui.maxport="$6" \
          -Jin_test_plan_results_file="$dir/in-test-plan.jtl" \
          -Jwebinsight.report.output="$dir/listener" -Jwebinsight.report.filename=report.html \
          -Jwebinsight.report.title="$8" -Jwebinsight.report.rundata=true > "$dir/console.log" 2>&1
    ) &
    DIST_CTL=$!
    DIST_JOBS="$DIST_JOBS $!"
}

# dist_jvms <dir>: the pids of the JVMs the case started (their arguments name its folder), one a line
dist_jvms() {
    local mark
    mark="$(_count_check_path "$1")"
    jps -m 2>/dev/null | awk -v m="$mark" 'index($0, m) {print $1}'
}

# dist_kill <pid>: end a JVM at once, as a crash would
dist_kill() {
    case "$(uname -s 2>/dev/null)" in
        MINGW*|MSYS*|CYGWIN*) taskkill //F //PID "$1" > /dev/null 2>&1 ;;
        *) kill -9 "$1" 2> /dev/null ;;
    esac
}

# dist_end <dir>: the case's JVMs end on their own within 30 s, or are ended by their pids; then its jobs
# are waited for. Status 1 when a JVM of the case is still there after that.
dist_end() {
    local dir="$1" i left pid
    for ((i = 0; i < 60; i++)); do
        [[ -z "$(dist_jvms "$dir")" ]] && break
        sleep 0.5
    done
    left="$(dist_jvms "$dir")"
    for pid in $left; do
        echo "ended by its pid at the case's end: $pid" >> "$dir/ended.txt"
        dist_kill "$pid"
    done
    for pid in $DIST_JOBS; do wait "$pid" 2> /dev/null; done
    DIST_JOBS=""
    sleep 1
    [[ -z "$(dist_jvms "$dir")" ]]
}

# dist_refer <dir> <name> <report.json> <every row file> <in-test-plan file>: referee_check into <dir>/<name>.referee.txt
dist_refer() {
    local dir="$1" name="$2"
    shift 2
    referee_check "$(basename "$dir")-$name" "$@" > "$dir/$name.referee.txt" 2>&1
}

# dist_record <id> <title> <dir>: the checker's lines into checks.tsv, the case's verdict recorded
dist_record() {
    local id="$1" title="$2" dir="$3" status="PASS" note="" lines
    lines="$(WIR_ROBUSTNESS_PLANT="$ROBUST_PLANT" PYTHONIOENCODING=utf-8 "$PYTHON" "$DIST_TOOL" check "$id" "$dir" \
        "$DIST_THREADS" "$4")"
    [[ -n "$lines" ]] || lines="$(printf '%s\tchecker\tFAIL\tthe checker printed nothing' "$id")"
    if [[ -n "${DIST_SETUP_FAIL:-}" ]]; then
        lines="$(printf '%s\n%s\tsetup\tFAIL\t%s' "$lines" "$id" "$DIST_SETUP_FAIL")"
    fi
    printf '%s\n' "$lines" >> "$ROBUST_CHECKS"
    printf '%s\n' "$lines" | awk -F'\t' '$3 == "FAIL"' | grep -q . && status=FAIL
    note="$(printf '%s\n' "$lines" | awk -F'\t' '{n[$3]++} END {printf "%d checks: %d pass, %d known, %d fail", NR, n["PASS"], n["KNOWN"], n["FAIL"]}')"
    [[ $status == FAIL ]] && note="$note; first: $(printf '%s\n' "$lines" | awk -F'\t' '$3 == "FAIL" {print $2 ": " $4; exit}')"
    record "$id" "$title" "$status" "$note"
}

DIST_JOBS=""

# -----------------------------------------------------------------------------
# N26: two healthy engines, 2 threads x 30 loops each. Engine a: ports 45701/45702, engine b: 45711/45712,
# the controller's listeners from 45720, its stop port in 45730-45739.
# -----------------------------------------------------------------------------
echo "[N26] Two engines and a controller ..."
N26_DIR="$DIST/N26"
N26_LOOPS=30
N26_TITLE="N26 distributed runs"
DIST_SETUP_FAIL=""
if [[ $DIST_READY -ne 1 ]]; then
    robust_check N26 setup FAIL "$DIST_WHY"
    record N26 "Two engines: the totals against both engines' own Aggregate Reports" FAIL "$DIST_WHY"
else
    fresh_dir "$N26_DIR"
    dist_engine "$N26_DIR" a 45701 45702
    dist_engine "$N26_DIR" b 45711 45712
    if dist_ready "$N26_DIR"; then
        dist_controller "$N26_DIR" 45701 45711 45720 45730 45739 "$N26_LOOPS" "$N26_TITLE"
        wait "$DIST_CTL"
    else
        DIST_SETUP_FAIL="an engine did not start listening within 60 s (see $N26_DIR/engine-*.console)"
    fi
    dist_end "$N26_DIR" || DIST_SETUP_FAIL="${DIST_SETUP_FAIL:+$DIST_SETUP_FAIL; }a JVM of the case was still running at its end"
    if PYTHONIOENCODING=utf-8 WIR_ROBUSTNESS_PLANT="$ROBUST_PLANT" "$PYTHON" "$DIST_TOOL" prepare "$N26_DIR" \
            > "$N26_DIR/prepare.log" 2>&1; then
        referee_run "$N26_DIR/engine-a.read.csv" "$N26_DIR/ref-a.csv"
        referee_run "$N26_DIR/engine-b.read.csv" "$N26_DIR/ref-b.csv"
        referee_run "$N26_DIR/results.jtl" "$N26_DIR/ref-controller.csv"
        robust_g "$N26_DIR/results.jtl" "$N26_DIR/g" "$N26_TITLE"
        dist_refer "$N26_DIR" g-vs-engines "$N26_DIR/g/report.json" "$N26_DIR/engines-union.csv" "$N26_DIR/engines-union.csv"
        dist_refer "$N26_DIR" listener-vs-engines "$N26_DIR/listener/report.json" "$N26_DIR/engines-union.csv" "$N26_DIR/engines-union.csv"
        dist_refer "$N26_DIR" listener-vs-a "$N26_DIR/listener/report.json" "$N26_DIR/engine-a.read.csv" "$N26_DIR/engine-a.read.csv"
        dist_refer "$N26_DIR" listener-vs-b "$N26_DIR/listener/report.json" "$N26_DIR/engine-b.read.csv" "$N26_DIR/engine-b.read.csv"
    else
        DIST_SETUP_FAIL="${DIST_SETUP_FAIL:+$DIST_SETUP_FAIL; }the engines' files could not be read (see $N26_DIR/prepare.log)"
    fi
    dist_record N26 "Two engines: the totals against both engines' own Aggregate Reports" "$N26_DIR" "$N26_LOOPS"
fi

# -----------------------------------------------------------------------------
# N27: engine b killed. 2 threads x 60 loops; engine a: ports 45741/45742, engine b: 45751/45752, the
# controller's listeners from 45760, its stop port in 45770-45779.
# -----------------------------------------------------------------------------
echo "[N27] One of two engines killed ..."
N27_DIR="$DIST/N27"
N27_LOOPS=60
N27_TITLE="N27 distributed runs, an engine killed"
DIST_SETUP_FAIL=""
if [[ $DIST_READY -ne 1 ]]; then
    robust_check N27 setup FAIL "$DIST_WHY"
    record N27 "One of two engines killed mid-run" FAIL "$DIST_WHY"
else
    fresh_dir "$N27_DIR"
    dist_engine "$N27_DIR" a 45741 45742
    dist_engine "$N27_DIR" b 45751 45752
    if dist_ready "$N27_DIR"; then
        dist_controller "$N27_DIR" 45741 45751 45760 45770 45779 "$N27_LOOPS" "$N27_TITLE"
        # engine b's JVM, killed once it made 150 rows of its own
        N27_ROWS=0
        for ((N27_I = 0; N27_I < 600; N27_I++)); do
            N27_ROWS=$(( $( { wc -l < "$N27_DIR/engine-b.csv"; } 2> /dev/null || echo 1) - 1 ))
            [[ $N27_ROWS -ge 150 ]] && break
            sleep 0.1
        done
        N27_PID="$(tr -d '\r\n' < "$N27_DIR/engine-b.pid" 2> /dev/null)"
        if [[ "$ROBUST_PLANT" == no-kill ]]; then
            echo "not killed: the no-kill plant" > "$N27_DIR/kill.txt"
        elif [[ $N27_ROWS -ge 150 && -n "$N27_PID" ]]; then
            dist_kill "$N27_PID"
            echo "killed at $N27_ROWS own rows (pid $N27_PID)" > "$N27_DIR/kill.txt"
        else
            echo "not killed: $N27_ROWS own rows in 60 s, pid '${N27_PID}'" > "$N27_DIR/kill.txt"
        fi
        # engine a's own end, then the controller: on its own, after JMeter's Shutdown, or by its pid
        for ((N27_I = 0; N27_I < 240; N27_I++)); do
            grep -q 'Finished remote host: 127.0.0.1:45741' "$N27_DIR/jmeter.log" 2> /dev/null && break
            kill -0 "$DIST_CTL" 2> /dev/null || break
            sleep 0.5
        done
        for ((N27_I = 0; N27_I < 30; N27_I++)); do kill -0 "$DIST_CTL" 2> /dev/null || break; sleep 0.5; done
        if ! kill -0 "$DIST_CTL" 2> /dev/null; then
            echo "ended on its own" > "$N27_DIR/controller.txt"
        else
            N27_PORT="$(sed -n 's/.*message on port \([0-9][0-9]*\).*/\1/p' "$N27_DIR/console.log" | head -1)"
            bash "$JMETER_HOME/bin/shutdown.sh" "${N27_PORT:-45770}" > "$N27_DIR/stop-client.log" 2>&1
            for ((N27_I = 0; N27_I < 60; N27_I++)); do kill -0 "$DIST_CTL" 2> /dev/null || break; sleep 0.5; done
            if ! kill -0 "$DIST_CTL" 2> /dev/null; then
                echo "running 15 s after engine a ended; ended by JMeter's Shutdown" > "$N27_DIR/controller.txt"
            else
                for N27_P in $(dist_jvms "$N27_DIR"); do dist_kill "$N27_P"; done
                echo "running 15 s after engine a ended and 30 s after JMeter's Shutdown (port ${N27_PORT:-45770}); ended by its pid" \
                    > "$N27_DIR/controller.txt"
            fi
        fi
    else
        DIST_SETUP_FAIL="an engine did not start listening within 60 s (see $N27_DIR/engine-*.console)"
    fi
    dist_end "$N27_DIR" || DIST_SETUP_FAIL="${DIST_SETUP_FAIL:+$DIST_SETUP_FAIL; }a JVM of the case was still running at its end"
    if PYTHONIOENCODING=utf-8 WIR_ROBUSTNESS_PLANT="$ROBUST_PLANT" "$PYTHON" "$DIST_TOOL" prepare "$N27_DIR" \
            > "$N27_DIR/prepare.log" 2>&1; then
        if [[ -s "$N27_DIR/results.jtl" && -n "$(tail -c 1 "$N27_DIR/results.jtl")" ]]; then
            robust_g "$N27_DIR/results.jtl" "$N27_DIR/g-cut" "$N27_TITLE"
            robust_console "$N27_DIR/g-cut" > "$N27_DIR/g-cut.said.txt"
        fi
        robust_g "$N27_DIR/results-whole-rows.jtl" "$N27_DIR/g" "$N27_TITLE"
        dist_refer "$N27_DIR" g-vs-whole-rows "$N27_DIR/g/report.json" "$N27_DIR/results-whole-rows.jtl" "$N27_DIR/results-whole-rows.jtl"
    else
        DIST_SETUP_FAIL="${DIST_SETUP_FAIL:+$DIST_SETUP_FAIL; }the engines' files could not be read (see $N27_DIR/prepare.log)"
    fi
    dist_record N27 "One of two engines killed mid-run" "$N27_DIR" "$N27_LOOPS"
fi

# =============================================================================
# N28-N32: hostile text (M-WIR-SECURITY-01, check family W30)
#
# Text a tester does not control, through real runs on this machine: test-plans/scripts/hostile-text.py generate
# writes a marker into every field a run carries, and its list is the oracle. A marker written into the page as
# markup makes an element (an img with a data: address, a b, an svg) or calls ws1Mark, which only
# hostile-text-page.js defines and which only writes to the console; nothing in a marker reaches the network.
# test-plans/hostile-text-test.jmx runs it against a small HTTP server of its own on 127.0.0.1 (45800-45819): the
# report title (a -q file, so no shell quotes it), a sampler label, a response code and message, an HTML and a JSON
# response body, the address, a request and a response header, an assertion's failure message and the thread
# group's name; the annotations add the notes, timeline markers, a client rule, a sampler note and the server side
# (a component, a server assert's id, description, query and unit), whose points hostile-text.py csv writes over the
# run's window with an instance label, collected by wir-collect --csv. N28 reads the listener's report, N29 the -g
# report with the server side and a second -g report compared with the run itself as its baseline, beside a client
# rule that cannot run (its id, description and unknown metric markers: the broken-rule banner and the findings),
# N30 the run's own -g report with its chart data in a sidecar (externaldata=true), then that report beside a
# payload of another run whose id and name are markers (the banner names both as text, no chart is drawn),
# N32 a k6 run whose request name, group and check are markers (committed under test-plans/hostile-text/k6, recorded
# by its record.sh in perf hub's k6 image with no network), built by build-report --from k6. Each page is opened in
# Chromium over file:// (a new context, Light, UTC, every other request blocked), every tab, tooltip, legend, row,
# search box, editor and wizard (fields typed into, some with the reader's own marker R01) and dialog in turn:
# nothing may run, no element be made, no markup write carry a marker as markup, no expression be evaluated, and
# each field the report keeps must be shown as text; the JSON and JUnit hold it
# unchanged. N31 is the collector's bearer token, a dummy one made by the generator: wir-collect against a
# stand-in Prometheus (hostile-text.py serve, 127.0.0.1 45880-45899) that ends well, answers 401 with a page that
# echoes the Authorization header, a JSON error naming it, and a JSON error naming the address its ${secret.NAME}
# filled; the token must reach the stand-in whole and be in no file the case wrote, and an address with
# user:password@ or a literal token= must be refused naming the parameter and not its value.
#
# WIR_SECURITY_PLANT=<fault> plants a fault, to show the checks red: escape-off (a copy of each page whose escapeHtml
# returns its input: N28, N29, N30's own sidecar and N32 must fail), banner-markup (a copy whose sidecar banner
# writes its lines as markup: N30's foreign sidecar must fail) and token-printed (every collector console read with
# the token once more: N31 must fail).
# =============================================================================
echo ""
echo "[N28-N32] Hostile text ..."
HOSTILE="$RESULTS_BASE/hostile-text"
fresh_dir "$HOSTILE"
HOSTILE_PLAN="$TEST_PLANS/hostile-text-test.jmx"
HOSTILE_TOOL="$TEST_PLANS/scripts/hostile-text.py"
HOSTILE_PAGE="$TEST_PLANS/scripts/hostile-text-page.js"
HOSTILE_K6="$TEST_PLANS/hostile-text/k6"
HOSTILE_PW="$TEST_PLANS/playwright"
HOSTILE_PLANT="${WIR_SECURITY_PLANT:-}"
HOSTILE_GEN="$HOSTILE/gen"
HOSTILE_READY=$ROBUST_READY
HOSTILE_WHY="needs Python 3 and javac"
if [[ $HOSTILE_READY -eq 1 ]] && { ! command -v node > /dev/null 2>&1 || [[ ! -d "$HOSTILE_PW/node_modules/playwright" ]]; }; then
    HOSTILE_READY=0; HOSTILE_WHY="needs node and test-plans/playwright's npm ci"
fi
hostile_tool() { PYTHONIOENCODING=utf-8 WIR_SECURITY_PLANT="$HOSTILE_PLANT" "$PYTHON" "$HOSTILE_TOOL" "$@"; }
if [[ $HOSTILE_READY -eq 1 ]]; then
    hostile_tool generate "$HOSTILE_GEN" > "$HOSTILE/generate.log" 2>&1 \
        || { HOSTILE_READY=0; HOSTILE_WHY="the generator failed (see $HOSTILE/generate.log)"; }
fi
# hostile_g <out dir> [-J...]: jmeter -g over the run's file, the title from the generator's -q file
hostile_g() {
    local out="$1"
    shift
    rm -rf "$out"
    (
      export WIR_RUNTIME_LOG="$out.log" JVM_ARGS="-Duser.timezone=UTC"
      run_jmeter -g "$HOSTILE/results.jtl" -o "$out" -q "$HOSTILE_GEN/hostile.properties" \
          -Jwebinsight.report.filename=report.html "$@" > "$out.console" 2>&1
    )
}
# hostile_collect <mode> <prometheus url>: wir-collect against the stand-in, the token in its environment only
hostile_collect() {
    local mode="$1" url="$2" rc
    WS1_PROM_TOKEN="$HOSTILE_TOKEN" "$PROJECT_DIR/scripts/wir-collect.sh" --jtl "$HOSTILE/results.jtl" \
        --annotations "$HOSTILE_GEN/annotations.json" --out "$HOSTILE/prom-$mode.json" --prometheus-url "$url" \
        --prometheus-token-env WS1_PROM_TOKEN --test-name "$HOSTILE_TITLE" > "$HOSTILE/collect-$mode.console" 2>&1
    rc=$?
    echo "$rc" > "$HOSTILE/collect-$mode.rc"
}
if [[ $HOSTILE_READY -eq 1 ]]; then
    (
      export WIR_RUNTIME_LOG="$HOSTILE/jmeter.log" JVM_ARGS="-Duser.timezone=UTC"
      run_jmeter -n -t "$HOSTILE_PLAN" -l "$HOSTILE/results.jtl" -q "$HOSTILE_GEN/hostile.properties" \
          -Jjmeterengine.nongui.port=45850 -Jjmeterengine.nongui.maxport=45869 \
          -Jhostile_dir="$HOSTILE_GEN" -Jhostile_port_from=45800 -Jhostile_port_to=45819 \
          -Jwebinsight.report.annotations="$HOSTILE_GEN/annotations.json" -Jwebinsight.report.junit=true \
          -Jwebinsight.report.output="$HOSTILE/listener" -Jwebinsight.report.filename=report.html > "$HOSTILE/console.log" 2>&1
    )
    HOSTILE_TITLE="$(sed -n 's/^webinsight.report.title=//p' "$HOSTILE_GEN/hostile.properties")"
    if ! file_exists "$HOSTILE/listener/report.html" || ! file_exists "$HOSTILE/results.jtl"; then
        HOSTILE_READY=0; HOSTILE_WHY="no listener report (see $HOSTILE/console.log)"
    elif ! hostile_tool csv "$HOSTILE_GEN" "$HOSTILE/results.jtl" > "$HOSTILE/csv.log" 2>&1 \
            || ! "$PROJECT_DIR/scripts/wir-collect.sh" --jtl "$HOSTILE/results.jtl" --annotations "$HOSTILE_GEN/annotations.json" \
                --out "$HOSTILE/server-metrics.json" --csv "$HOSTILE_GEN/metrics.csv" --test-name "$HOSTILE_TITLE" \
                > "$HOSTILE/collect-csv.console" 2>&1; then
        HOSTILE_READY=0; HOSTILE_WHY="the server side was not collected (see $HOSTILE/csv.log and collect-csv.console)"
    fi
fi
if [[ $HOSTILE_READY -eq 1 ]]; then
    hostile_g "$HOSTILE/g" -Jwebinsight.report.annotations="$HOSTILE_GEN/annotations.json" \
        -Jwebinsight.report.servermetrics="$HOSTILE/server-metrics.json" -Jwebinsight.report.junit=true
    hostile_g "$HOSTILE/compare" -Jwebinsight.report.annotations="$HOSTILE_GEN/annotations-compare.json" \
        -Jwebinsight.report.baseline="$HOSTILE/results.jtl" -Jwebinsight.report.failonerror=false
    hostile_g "$HOSTILE/ext" -Jwebinsight.report.annotations="$HOSTILE_GEN/annotations.json" \
        -Jwebinsight.report.externaldata=true
    hostile_tool sidecars "$HOSTILE_GEN" "$HOSTILE/ext" "$HOSTILE/sidecars" > "$HOSTILE/sidecars.log" 2>&1
    HOSTILE_JAR="$(ls "$JMETER_EXT"/jmeter-web-insight-report-*.jar 2> /dev/null | head -1)"
    java -jar "$HOSTILE_JAR" build-report --from k6 --k6-results "$HOSTILE_K6/results.csv.gz" \
        --k6-summary "$HOSTILE_K6/summary.json" --out "$HOSTILE/k6" --property "webinsight.report.title=$HOSTILE_TITLE" \
        --property webinsight.report.filename=report.html > "$HOSTILE/k6.console" 2>&1
    # The stand-in Prometheus, in the background until its stop file appears
    HOSTILE_TOKEN="$(cat "$HOSTILE_GEN/token.txt")"
    hostile_tool serve "$HOSTILE_GEN" 45880 45899 > "$HOSTILE/prometheus.log" 2>&1 &
    HOSTILE_PROM_PID=$!
    for ((HOSTILE_I = 0; HOSTILE_I < 40; HOSTILE_I++)); do
        [[ -s "$HOSTILE_GEN/prometheus.port" ]] && break
        sleep 0.25
    done
    HOSTILE_PORT="$(cat "$HOSTILE_GEN/prometheus.port" 2> /dev/null)"
    if [[ -n "$HOSTILE_PORT" ]]; then
        hostile_collect ok "http://127.0.0.1:$HOSTILE_PORT/ok/api/v1"
        hostile_collect unauthorized "http://127.0.0.1:$HOSTILE_PORT/unauthorized/api/v1"
        hostile_collect echo "http://127.0.0.1:$HOSTILE_PORT/echo/api/v1"
        hostile_collect echo-url "http://127.0.0.1:$HOSTILE_PORT/echo-url/api/v1?api_key=\${secret.WS1_PROM_TOKEN}"
        hostile_collect userinfo "http://ws1user:$HOSTILE_TOKEN@127.0.0.1:$HOSTILE_PORT/ok/api/v1"
        hostile_collect literal "http://127.0.0.1:$HOSTILE_PORT/ok/api/v1?token=$HOSTILE_TOKEN"
        hostile_g "$HOSTILE/prom-g" -Jwebinsight.report.annotations="$HOSTILE_GEN/annotations.json" \
            -Jwebinsight.report.servermetrics="$HOSTILE/prom-ok.json" -Jwebinsight.report.junit=true
    fi
    : > "$HOSTILE_GEN/prometheus.stop"
    wait "$HOSTILE_PROM_PID" 2> /dev/null
    HOSTILE_TOKEN=""
    for HOSTILE_SIDE in listener g compare ext k6; do
        WIR_SECURITY_PLANT="$HOSTILE_PLANT" node "$HOSTILE_PAGE" "$HOSTILE_PW" "$HOSTILE/$HOSTILE_SIDE/report.html" \
            "$HOSTILE/page-$HOSTILE_SIDE.json" > "$HOSTILE/page-$HOSTILE_SIDE.log" 2>&1
    done
    WIR_SECURITY_PLANT="$HOSTILE_PLANT" node "$HOSTILE_PAGE" "$HOSTILE_PW" "$HOSTILE/sidecars/foreign/report.html" \
        "$HOSTILE/page-foreign.json" > "$HOSTILE/page-foreign.log" 2>&1
fi

# hostile_case <id> <title>: one case, its checker lines into checks.tsv, its verdict recorded
hostile_case() {
    local id="$1" title="$2" status="PASS" note="" lines
    if [[ $HOSTILE_READY -ne 1 ]]; then
        robust_check "$id" setup FAIL "$HOSTILE_WHY"
        record "$id" "$title" FAIL "$HOSTILE_WHY"
        return
    fi
    lines="$(hostile_tool check "$id" "$HOSTILE_GEN" "$HOSTILE")"
    [[ -n "$lines" ]] || lines="$(printf '%s\tchecker\tFAIL\tthe checker printed nothing' "$id")"
    printf '%s\n' "$lines" >> "$ROBUST_CHECKS"
    printf '%s\n' "$lines" | awk -F'\t' '$3 == "FAIL"' | grep -q . && status=FAIL
    note="$(printf '%s\n' "$lines" | awk -F'\t' '{n[$3]++} END {printf "%d checks: %d pass, %d fail", NR, n["PASS"], n["FAIL"]}')"
    [[ $status == FAIL ]] && note="$note; first: $(printf '%s\n' "$lines" | awk -F'\t' '$3 == "FAIL" {print $2 ": " $4; exit}')"
    record "$id" "$title" "$status" "$note"
}

hostile_case N28 "Hostile text in a JMeter run, the listener's report"
hostile_case N29 "Hostile text in a JMeter run, the -g reports with a server side and a baseline"
hostile_case N30 "A report's chart data in a sidecar, its own and another run's, the text hostile"
hostile_case N31 "The collector's bearer token, never printed or written"
hostile_case N32 "Hostile text in a k6 run's names, built by build-report"

# =============================================================================
# N33: the heap is full when the listener builds its report
#
# test-plans/heap-full-test.jmx, one user and three samples in a 128 MB heap: its first sample keeps memory until
# 15 MB is left, so the samples run and the report at the end does not fit. JMeter's engine keeps an Error thrown at
# the test's end without a word and exits 0, so the listener has to say it, in what heap there is: one FAILED line
# that names the memory, the exit line, exit 1, no OK line and no report. JMeter's own summary line, which another
# listener prints after this one, must still come.
# =============================================================================
echo ""
echo "[N33] The heap is full when the report is built ..."
N33_DIR="$RESULTS_BASE/N33"
fresh_dir "$N33_DIR"
(
  # JMeter asks for a heap dump on every out of memory: 128 MB in the working folder, of no use here
  export HEAP="-Xms128m -Xmx128m -XX:MaxMetaspaceSize=256m" JVM_ARGS="-XX:-HeapDumpOnOutOfMemoryError"
  export WIR_RUNTIME_LOG="$N33_DIR/jmeter.log"
  run_jmeter -n -t "$TEST_PLANS/heap-full-test.jmx" -l "$N33_DIR/results.jtl" \
      -Jwebinsight.report.output="$N33_DIR/report" > "$N33_DIR/console.log" 2>&1
)
N33_RC=$?
N33_STATUS="PASS"
N33_NOTE=""
n33_expect() {
    local want="$1" what="$2" text="$3" n
    n="$(grep -c -- "$text" "$N33_DIR/console.log")"
    if [[ "$n" -ne "$want" ]]; then
        N33_STATUS="FAIL"; N33_NOTE="$(append_note "$N33_NOTE" "$what: $n, not $want")"
    fi
}
# JMeter also writes a summary line at every half minute of the clock, so only one after the failure is the last one
n33_summaries="$(awk '/^WEB-INSIGHT-REPORT: FAILED/ {failed = 1} failed && /^summary =/ {n++} END {print n + 0}' "$N33_DIR/console.log")"
[[ $N33_RC -eq 1 ]] || { N33_STATUS="FAIL"; N33_NOTE="exit $N33_RC, not 1"; }
n33_expect 1 "FAILED lines that name the memory" "^WEB-INSIGHT-REPORT: FAILED JMeter ran out of memory"
n33_expect 1 "exit lines" "^WEB-INSIGHT-REPORT: exiting 1 because webinsight.report.failonerror=true"
n33_expect 0 "OK lines" "^WEB-INSIGHT-REPORT: OK"
[[ "$n33_summaries" -ge 1 ]] || { N33_STATUS="FAIL"; N33_NOTE="$(append_note "$N33_NOTE" "no summary line of JMeter's own after the failure")"; }
if file_exists "$N33_DIR/report/web-insight-report.html"; then
    N33_STATUS="FAIL"; N33_NOTE="$(append_note "$N33_NOTE" "a report was written, so the heap was not full")"
fi
record "N33" "The heap is full when the report is built" "$N33_STATUS" "$N33_NOTE"

# =============================================================================
# N34: two copies of the plugin in one JMeter (F-712)
#
# JMeter uses the first copy and says nothing, so an older JAR left behind is the one that runs. The second copy here
# is the deployed JAR under another name, in a folder JMeter searches too (search_paths): lib/ext stays as it is for
# the lanes that run beside this one. The listener and jmeter -g each name both, once, and write their report. N01, a
# run with one copy, must not say it.
# =============================================================================
echo ""
echo "[N34] Two copies of the plugin ..."
N34_DIR="$RESULTS_BASE/N34"
fresh_dir "$N34_DIR/another"
N34_JAR="$(ls "$JMETER_HOME"/lib/ext/jmeter-web-insight-report-*.jar 2>/dev/null | head -1)"
cp "$N34_JAR" "$N34_DIR/another/jmeter-web-insight-report-99.0.0.jar" 2> "$N34_DIR/copy.log"
N34_STATUS="PASS"
N34_NOTE=""
# n34_judge <listener|g> <exit code>: one route's console and report
n34_judge() {
    local n
    n="$(grep -c "^WEB-INSIGHT-REPORT: WARNING - more than one copy of this plugin is in JMeter. This run uses .*$(basename "$N34_JAR") (version .*jmeter-web-insight-report-99.0.0.jar" "$N34_DIR/$1.console")"
    [[ "$n" -eq 1 ]] || { N34_STATUS="FAIL"; N34_NOTE="$(append_note "$N34_NOTE" "$1: $n lines that name both copies, not 1")"; }
    [[ "$2" -eq 0 ]] || { N34_STATUS="FAIL"; N34_NOTE="$(append_note "$N34_NOTE" "$1: exit $2, not 0")"; }
    file_exists "$N34_DIR/$1/web-insight-report.html" || { N34_STATUS="FAIL"; N34_NOTE="$(append_note "$N34_NOTE" "$1: no report")"; }
}
run_jmeter -n -t "$SINGLE" -l "$N34_DIR/results.jtl" -Jthreads=1 -Jduration=1 -Jrampup=0 \
    -Jsearch_paths="$N34_DIR/another" -Jwebinsight.report.output="$N34_DIR/listener" > "$N34_DIR/listener.console" 2>&1
n34_judge listener $?
run_jmeter -g "$N34_DIR/results.jtl" -o "$N34_DIR/g" -Jsearch_paths="$N34_DIR/another" > "$N34_DIR/g.console" 2>&1
n34_judge g $?
if grep -q "more than one copy" "$N01_DIR/jmeter-stdout.log"; then
    N34_STATUS="FAIL"; N34_NOTE="$(append_note "$N34_NOTE" "N01, with one copy, says it too")"
fi
rm -rf "$N34_DIR/another"
record "N34" "Two copies of the plugin" "$N34_STATUS" "$N34_NOTE"

# =============================================================================
# N35: a test that JMeter breaks off (F-715)
#
# test-plans/broken-off-test.jmx: one user makes 10 samples in two seconds, and an Open Model Thread Group has a
# schedule JMeter cannot read. JMeter's engine ends on that error, tells no listener that the test ended, says nothing
# and exits 0. The listener has to say it: one FAILED line, the exit line, exit 1, no OK line and no report. The user
# that runs is not cut off, and the results file JMeter saves in its own shutdown hook is whole. With failonerror=false
# only the exit code changes. And no run before it is called broken off: the consoles of N01 to N34, those of the stopped
# and the shut down JMeter (N18, N19) among them, hold no such line.
# =============================================================================
echo ""
echo "[N35] A test that JMeter breaks off ..."
N35_DIR="$RESULTS_BASE/N35"
fresh_dir "$N35_DIR"
N35_STATUS="PASS"
N35_NOTE=""
# n35_run <default|not-fatal> <exit code> <exit lines> [-J...]
n35_run() {
    local name="$1" want="$2" lines="$3" rc n rows
    shift 3
    run_jmeter -n -t "$TEST_PLANS/broken-off-test.jmx" -l "$N35_DIR/$name.jtl" \
        -Jwebinsight.report.output="$N35_DIR/$name" "$@" > "$N35_DIR/$name.console" 2>&1
    rc=$?
    [[ $rc -eq $want ]] || { N35_STATUS="FAIL"; N35_NOTE="$(append_note "$N35_NOTE" "$name: exit $rc, not $want")"; }
    n="$(grep -c '^WEB-INSIGHT-REPORT: FAILED JMeter broke this test off' "$N35_DIR/$name.console")"
    [[ $n -eq 1 ]] || { N35_STATUS="FAIL"; N35_NOTE="$(append_note "$N35_NOTE" "$name: $n FAILED lines, not 1")"; }
    n="$(grep -c '^WEB-INSIGHT-REPORT: exiting 1 because webinsight.report.failonerror=true' "$N35_DIR/$name.console")"
    [[ $n -eq $lines ]] || { N35_STATUS="FAIL"; N35_NOTE="$(append_note "$N35_NOTE" "$name: $n exit lines, not $lines")"; }
    if grep -q '^WEB-INSIGHT-REPORT: OK' "$N35_DIR/$name.console" || file_exists "$N35_DIR/$name/web-insight-report.html"; then
        N35_STATUS="FAIL"; N35_NOTE="$(append_note "$N35_NOTE" "$name: a report after all")"
    fi
    rows="$(grep -c ',GET /steady,200,OK,.*,true,' "$N35_DIR/$name.jtl")"
    [[ $rows -eq 10 ]] || { N35_STATUS="FAIL"; N35_NOTE="$(append_note "$N35_NOTE" "$name: $rows whole rows in the results file, not 10")"; }
}
n35_run default 1 1
n35_run not-fatal 0 0 -Jwebinsight.report.failonerror=false
# n35_consoles <command...>: over every console of this suite but N35's own
n35_consoles() {
    find "$RESULTS_BASE" -type f \( -name '*.console' -o -name 'console*.log' -o -name 'jmeter-stdout*.log' \) \
        ! -path "$N35_DIR/*" -exec "$@" {} +
}
for n35_stopped in N18 N19; do
    file_exists "$ROBUST/$n35_stopped/console.log" \
        || { N35_STATUS="FAIL"; N35_NOTE="$(append_note "$N35_NOTE" "$n35_stopped left no console to look at")"; }
done
n35_false="$(n35_consoles grep -l 'JMeter broke this test off' | sed "s|^$RESULTS_BASE/||" | tr '\n' ' ')"
if [[ -n "$n35_false" ]]; then
    N35_STATUS="FAIL"; N35_NOTE="$(append_note "$N35_NOTE" "runs that were not broken off say so: $n35_false")"
elif [[ "$N35_STATUS" == PASS ]]; then
    N35_NOTE="$(n35_consoles ls | wc -l | tr -d ' ') other consoles do not say it"
fi
record "N35" "A test that JMeter breaks off" "$N35_STATUS" "$N35_NOTE"

print_summary "ERROR HANDLING TEST SUMMARY"

exit $FAIL
