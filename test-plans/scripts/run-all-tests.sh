#!/usr/bin/env bash
# =============================================================================
#  Web Insight Report — Test Execution Suite
#  Runs E2E scenarios and writes test-results/test-execution-report.csv
#
#  --suite selects how much to run:
#
#    --suite fixtures   the scenarios Playwright opens (FIXTURE_IDS in scripts/lib/common.sh)
#    --suite smoke      one 5s scenario, just proves JMeter loads (~20 s)
#    --suite full       every scenario here, incl. E20 external-data  [default]
#    --suite release    full minus what run-regression.sh produces: no fixture and no live
#                       smoke (E24, E30). run-release.sh runs it beside the regression, so
#                       the two never write one scenario's directory at once.
#
#  fixtures is FIXTURE_IDS minus CMP, CMP31, CMPK, CMPX and CMPH, which no scenario here
#  produces — generate-cmp-fixture.sh owns them. Do not "fix" the count by adding them.
#
#  --only E26,E27 narrows the suite to the ids listed, to regenerate just the
#  fixtures a targeted spec opens while developing. The others stay stale, so
#  global-setup refuses until WIR_SKIP_FIXTURE_CHECK=1 is set or they are
#  regenerated: the whole set is the gate's job (run-regression.sh). An id the
#  suite never ran fails the run.
#
#  The full set was ~15.5 minutes. Running scenarios concurrently (see below) and
#  dropping two stress scenarios that asserted only "a file appeared" took it to
#  ~4.5, with the 19 scenarios of the time, without removing a single assertion.
#
#  Scenario durations are NOT shortened per suite. Several specs assert on
#  chart granularity and bucket counts, which are derived from test duration —
#  a "fast profile" that shortened E02 would change what the fixtures mean and
#  break those specs for reasons unrelated to the code under test.
#
#  Scenarios run CONCURRENTLY instead (WIR_JOBS, default 4), which shortens the
#  wall clock without touching a single duration. The fixture set is ~470s of
#  scenario time serial; run 4-up the critical path is E02 alone (120s + 20s
#  rampup), so the stage drops from ~8.6 min to ~3.
#
#  This is safe because of what these plans are: NO test plan contains an HTTP
#  sampler. They are timer-driven simulations, so there is no shared target to
#  contend for, each scenario owns its own test-results/<ID>/ directory, and the
#  JVMs spend most of their life asleep. The assert scenarios have ~100x headroom
#  either side of their thresholds (E10 passes at mean <= 3000ms, E11 fails at
#  mean <= 30ms), so CPU contention cannot flip a verdict.
#
#  WIR_JOBS=1 restores strict serial execution for when a result looks wrong and
#  you want concurrency off the table.
# =============================================================================
set -uo pipefail

. "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/../../scripts/lib/common.sh"

SUITE="${SUITE:-full}"
ONLY_IDS=""
ONLY_GIVEN=0
# A flag that takes a value refuses to be the last argument: `shift 2` with one positional left
# fails WITHOUT shifting, so a trailing --only (or --suite) spun this loop forever.
needs_value() {
    [[ $2 -ge 2 ]] || { echo "ERROR: $1 needs a value" >&2; exit 2; }
}
while [[ $# -gt 0 ]]; do
    case "$1" in
        --suite) needs_value "$1" $#; SUITE="$2"; shift 2 ;;
        --suite=*) SUITE="${1#*=}"; shift ;;
        --only) needs_value "$1" $#; ONLY_IDS="$2"; ONLY_GIVEN=1; shift 2 ;;
        --only=*) ONLY_IDS="${1#*=}"; ONLY_GIVEN=1; shift ;;
        -h|--help) sed -n '2,22p' "$0"; exit 0 ;;
        *) echo "Unknown argument: $1" >&2; exit 2 ;;
    esac
done
# --only "" would read as no filter at all and run the whole suite: say so instead.
if [[ $ONLY_GIVEN -eq 1 && -z "${ONLY_IDS//[ ,]/}" ]]; then
    echo "ERROR: --only needs at least one scenario id (e.g. --only E26,E27)" >&2
    exit 2
fi

case "$SUITE" in
    fixtures|smoke|full|release) ;;
    *) echo "ERROR: --suite must be one of: fixtures, smoke, full, release (got '$SUITE')" >&2; exit 2 ;;
esac

# Which scenario IDs each suite runs. FIXTURE_IDS comes from common.sh and also
# contains the four CMP fixtures, which this script does not produce — generate-cmp-fixture.sh does.
SMOKE_IDS="E24 E30"

in_suite() {
    case "$SUITE" in
        full)     return 0 ;;
        fixtures) [[ " $FIXTURE_IDS " == *" $1 "* ]] ;;
        smoke)    [[ " $SMOKE_IDS "   == *" $1 "* ]] ;;
        release)  [[ " $FIXTURE_IDS $SMOKE_IDS " != *" $1 "* ]] ;;
    esac
}

ONLY_IDS="${ONLY_IDS//,/ }"
if [[ " $ONLY_IDS " == *" CMP "* || " $ONLY_IDS " == *" CMP31 "* || " $ONLY_IDS " == *" CMPK "* \
        || " $ONLY_IDS " == *" CMPX "* || " $ONLY_IDS " == *" CMPH "* ]]; then
    echo "ERROR: --only CMP / CMP31 / CMPK / CMPX / CMPH — no scenario here produces them; run generate-cmp-fixture.sh (CMP_ID=CMP31, CMPK, CMPX or CMPH for the others)" >&2
    exit 2
fi
ONLY_RAN=""

should_run() {
    in_suite "$1" || return 1
    [[ -z "${ONLY_IDS// /}" ]] && return 0
    [[ " $ONLY_IDS " == *" $1 "* ]] || return 1
    ONLY_RAN="$ONLY_RAN $1"
}

require_jmeter

WIR_JOBS="${WIR_JOBS:-4}"
if ! [[ "$WIR_JOBS" =~ ^[1-9][0-9]*$ ]]; then
    echo "ERROR: WIR_JOBS must be a positive integer (got '$WIR_JOBS')" >&2
    exit 2
fi

CSV_REPORT="$RESULTS_DIR/test-execution-report.csv"
# The release suite runs while the regression may regenerate the fixtures through this same
# script, and the regression runs the smoke suite beside its fixture regeneration, so each of
# the two keeps its own CSV and markers: no run empties another's.
[[ "$SUITE" == "release" || "$SUITE" == "smoke" ]] && CSV_REPORT="$RESULTS_DIR/test-execution-report-$SUITE.csv"

# One marker file per finished scenario (<id>.done). Used only to throttle launches — the
# results themselves are re-derived from disk by validate_results in the parent. Deriving
# them from disk is honest only because each scenario empties its directory before it runs
# (_execute_scenario): a report on disk afterwards is one this run wrote, never the previous
# cycle's. The one exception is a directory rm could not empty, and run_test_jmeter refuses
# to run over that; it leaves <id>.failed here, the only marker a verdict reads.
#
# Marker files rather than `kill -0` on tracked PIDs: a background child that has exited
# but not been reaped still answers `kill -0`, and `wait -n` (which would avoid the whole
# problem) is bash 4.3+, while this project still uses bash-3.2-safe idioms elsewhere —
# see the ${RESULTS[@]+"${RESULTS[@]}"} expansion in common.sh.
STATUS_DIR="$RESULTS_DIR/.scenario-status"
[[ "$SUITE" == "release" || "$SUITE" == "smoke" ]] && STATUS_DIR="$RESULTS_DIR/.scenario-status-$SUITE"

print_banner "Web Insight Report — Test Execution Suite (--suite $SUITE)"

# --- Build & deploy ---
# SKIP_BUILD lets an orchestrator that has already built and deployed (run-sanity.sh,
# run-regression.sh) avoid paying for it twice. Unset by default, so a direct run of
# this script still builds what it is about to test.
if [[ "${SKIP_BUILD:-0}" == "1" ]]; then
    echo "[BUILD] SKIP_BUILD=1 — using the already-deployed plugin ${PLUGIN_VERSION}"
    require_deployed_plugin
else
    build_plugin || exit 1
    deploy_plugin || exit 1
fi

mkdir -p "$RESULTS_DIR"
rm -rf "$STATUS_DIR"
mkdir -p "$STATUS_DIR"
echo "test_id,test_name,category,environment,jmx_file,status,report_generated,json_generated,notes,timestamp" > "$CSV_REPORT"

echo ""
echo "==============================================================="
echo "  RUNNING TESTS"
echo "==============================================================="
echo ""

# -----------------------------------------------------------------------------
#  validate_results <id> <name> <category> <jmx>
#  PASS requires both the HTML and JSON report to exist, and run_test_jmeter to
#  have called the HTML this run's.
# -----------------------------------------------------------------------------
validate_results() {
    local id="$1" name="$2" category="$3" jmx="$4"
    local dir="$RESULTS_DIR/$id"
    local status="PASS" notes="" html=false json=false

    if file_exists "$dir/$id-report.html"; then
        html=true
        # A report on disk that run_test_jmeter did not stamp is not this run's: rm could not
        # remove the previous cycle's (a Windows lock), and it refused to run over it, with the
        # reason in jmeter.log. Without this the files alone would read PASS on last cycle's.
        if [[ -e "$STATUS_DIR/$id.failed" ]]; then
            status="FAIL"; notes="the report on disk is not this run's — see $id/jmeter.log"
        fi
    else
        status="FAIL"; notes="HTML report not generated"
    fi

    if file_exists "$dir/$id-report.json"; then
        json=true
    else
        status="FAIL"; notes="$(append_note "$notes" "JSON not generated")"
    fi

    record "$id" "$name" "$status" "$notes"
    echo "$id,$name,$category,local,$jmx,$status,$html,$json,$notes,$(iso_timestamp)" >> "$CSV_REPORT"
}

# -----------------------------------------------------------------------------
#  _report_survived_rm <report> <log>
#  For E20, E26 and E27, which rm -rf their own directory rather than going through
#  run_test_jmeter: 0, with an ERROR in <log> and on stderr, when <report> is still
#  there after it. rm fails without a word under a Windows lock, `-g -o` then refuses
#  the non-empty directory, and the checks below would pass on the previous cycle's
#  report and stamp it as this JAR's (F3). Believe the directory, not rm: such a
#  scenario neither runs nor stamps, and records FAIL.
# -----------------------------------------------------------------------------
_report_survived_rm() {
    local report="$1" log="$2"
    [[ -e "$report" ]] || return 1
    echo "ERROR: could not remove the previous $report; not running over it" | tee "$log" >&2
    return 0
}

# -----------------------------------------------------------------------------
#  _execute_scenario — the JMeter half, run in a background subshell.
#
#  Deliberately does NOT call record or touch the CSV: both live in parent-shell
#  state (PASS/FAIL/RESULTS arrays) that a subshell cannot write back to, and
#  concurrent appends to one CSV would interleave. The parent re-derives every
#  verdict from disk afterwards via validate_results, which already worked that
#  way, so the summary and CSV come out byte-identical to the serial version.
# -----------------------------------------------------------------------------
_execute_scenario() {
    local id="$1" name="$2" jmx="$3" extra="$4" anno="$5"
    local dir="$RESULTS_DIR/$id"

    # Every scenario starts from an EMPTY directory, as E20, E26, E27 and the family runners
    # already did. It used to remove results.jtl alone, so a scenario whose JMeter rendered
    # nothing left the previous cycle's <id>-report.html and .json in place, validate_results
    # (which only asks whether the files exist) recorded PASS on them, and run_test_jmeter
    # stamped them as rendered by the JAR now in lib/ext (F3). It also clears the inputs the
    # listener auto-detects in its output directory (report-annotations.json, baseline.jtl),
    # so a scenario never runs with an annotations file a previous one copied in.
    #
    # The JTL history stays true and is why results.jtl went first: JMeter APPENDS to an
    # existing -l file, so a rerun grew it with both runs' samples, `jmeter -g` and
    # verify-data-integrity.py disagreed with the HTML report (built from live samples,
    # not the JTL), and a data bug that was not there was reported. run_jmeter in common.sh
    # clears the -l file centrally too.
    #
    # rm can fail on Windows without a word. run_test_jmeter believes the directory over it
    # and refuses to run over a report still there; its non-zero status is left as a marker
    # for validate_results, which judges from disk and would otherwise see last cycle's files.
    rm -rf "$dir"
    mkdir -p "$dir"

    [[ -n "$anno" ]] && cp -f "$ANNOTATIONS_DIR/$anno" "$dir/report-annotations.json"

    # shellcheck disable=SC2086
    run_test_jmeter "$dir" "$jmx" "$id-report" "$name" $extra \
        || : > "$STATUS_DIR/$id.failed"
}

# Block until fewer than WIR_JOBS scenarios are in flight.
_await_slot() {
    if [[ $WIR_JOBS -le 1 ]]; then
        wait                     # serial: let the previous scenario finish entirely
        return 0
    fi
    local finished
    while :; do
        finished="$(find "$STATUS_DIR" -name '*.done' 2>/dev/null | wc -l)"
        [[ $(( LAUNCHED - finished )) -lt $WIR_JOBS ]] && return 0
        sleep 0.5
    done
}

# -----------------------------------------------------------------------------
#  run_test <id> <name> <category> <jmx> <extra_props> [annotations_file]
#  Registers the scenario and launches it; results are collected after the wait.
# -----------------------------------------------------------------------------
LAUNCHED=0
SPEC_IDS=(); SPEC_NAMES=(); SPEC_CATS=(); SPEC_JMX=()

run_test() {
    local id="$1" name="$2" category="$3" jmx="$4" extra="$5" anno="${6:-}"

    if ! should_run "$id"; then
        echo "[$id] $name — skipped (not in --suite $SUITE)"
        return 0
    fi

    SPEC_IDS+=("$id"); SPEC_NAMES+=("$name")
    SPEC_CATS+=("$category"); SPEC_JMX+=("$jmx")

    if [[ -n "$anno" ]]; then
        echo "[$id] $name (annotations: $anno) — started"
    else
        echo "[$id] $name — started"
    fi

    _await_slot
    # The marker is written on EVERY exit path, not just the happy one. _await_slot
    # counts markers to decide when a slot frees up, so a scenario killed by a signal
    # or an OOM would otherwise never free its slot and the launcher would spin
    # forever — a runner that hangs is worse than one that fails, because a failure
    # at least tells you something. The parent judges pass/fail from the report files
    # on disk, and the directory is emptied before the run, so a marker from a
    # dead scenario still produces an honest FAIL: its report is absent, not last
    # cycle's.
    #
    # The trap stands in this subshell, not in _execute_scenario: bash 3.2 (macOS's /bin/bash) never
    # runs an EXIT trap set by a function that is itself the background job, so no slot ever came
    # back there and the suite hung at its fifth scenario. The id is written into the trap, which
    # runs once the function's locals are gone (selftest_failed_regeneration, case 4).
    ( trap ': > "$STATUS_DIR/'"$id"'.done"' EXIT
      _execute_scenario "$id" "$name" "$jmx" "$extra" "$anno" ) &
    LAUNCHED=$((LAUNCHED + 1))
}

# Called once, after every scenario has finished, in registration order — so the
# summary table and CSV read exactly as they did when this ran serially.
collect_results() {
    local i
    for (( i = 0; i < ${#SPEC_IDS[@]}; i++ )); do
        validate_results "${SPEC_IDS[$i]}" "${SPEC_NAMES[$i]}" \
                         "${SPEC_CATS[$i]}" "${SPEC_JMX[$i]}"
    done
}

run_test E01 "Happy Path Smoke"       functional    quick-smoke-test.jmx          "-Jthreads_browse=5 -Jthreads_purchase=5 -Jduration=30 -Jrampup=5"
run_test E02 "Full Load Test"         functional    full-load-test.jmx            "-Jthreads_browse=20 -Jthreads_shop=15 -Jthreads_api=10 -Jthreads_admin=5 -Jduration=120 -Jrampup=20"
run_test E03 "Error Grouping"         functional    error-grouping-test.jmx       "-Jthreads=20 -Jduration=30 -Jrampup=5"
run_test E04 "Single Sampler"         edge_case     single-sampler-test.jmx       "-Jthreads=5 -Jduration=30 -Jrampup=3"
run_test E05 "Many Samplers (20)"     edge_case     many-samplers-test.jmx        "-Jthreads=5 -Jduration=30 -Jrampup=5"
run_test E06 "Zero Errors"            edge_case     zero-errors-test.jmx          "-Jthreads=5 -Jduration=30 -Jrampup=3"
run_test E07 "100% Error Rate"        edge_case     all-errors-test.jmx           "-Jthreads=5 -Jduration=30 -Jrampup=3"
run_test E08 "Long Sampler Names"     edge_case     long-names-test.jmx           "-Jthreads=5 -Jduration=20 -Jrampup=3"
run_test E09 "CLI Properties"         configuration quick-smoke-test.jmx          "-Jthreads_browse=5 -Jthreads_purchase=5 -Jduration=30 -Jrampup=5 -Jwebinsight.report.title=CLI_Props_Test"
run_test E10 "Asserts Pass (Lenient)" configuration asserts-scenario-test.jmx         "-Jthreads=5 -Jduration=30 -Jrampup=3" asserts-pass.json
run_test E11 "Asserts Fail (Strict)"  configuration asserts-scenario-test.jmx         "-Jthreads=5 -Jduration=30 -Jrampup=3" asserts-strict.json
run_test E12 "Full Annotations"       configuration quick-smoke-test.jmx          "-Jthreads_browse=5 -Jthreads_purchase=5 -Jduration=30 -Jrampup=5" full-annotations.json
run_test E13 "Markers Only"           configuration quick-smoke-test.jmx          "-Jthreads_browse=5 -Jthreads_purchase=5 -Jduration=30 -Jrampup=5" markers-only.json
run_test E15 "Response Code Grouping" configuration response-code-grouping-test.jmx "-Jthreads=5 -Jduration=20 -Jrampup=2"
# E19 is the only Playwright fixture in external-data mode, and it exists so a browser can
# check the two things greppping the HTML cannot: that the report actually LOADS its payload
# and renders charts from it, and that the run-identity guard fires when the payload belongs
# to a different run. E20 below covers the same writer through the -g -o exporter but writes
# into report/, which is not the <ID>/<ID>-report.html shape the specs resolve.
run_test E19 "External Data (listener)" configuration single-sampler-test.jmx "-Jthreads=5 -Jduration=20 -Jrampup=2 -Jwebinsight.report.externaldata=true"
# E18 (100 threads / 120s) and E19 (20 threads / 60s) were removed. They cost ~3½
# minutes between them and asserted "an HTML and a JSON file appeared" — no Playwright
# spec opened either one. The thread counts bought nothing real: with no HTTP sampler
# in any test plan there is no load being generated, only more rows, and neither run
# came within reach of the 10 MB external-data threshold that would have made the volume
# meaningful. E20 below covers that path properly. E22 stays as the one scenario
# larger than a fixture.
run_test E22 "Report Stress"          regression    report-stress-test.jmx        "-Jthreads=8 -Jduration=60 -Jrampup=10"
run_test E24 "Minimal Data"           regression    single-sampler-test.jmx       "-Jthreads=1 -Jduration=5 -Jrampup=1"
# The only scenario carrying an "assertions" array. Its thresholds are extreme on purpose so
# that every rule state — PASS, WARN, FAIL, UNMATCHED, OBSERVED, DISABLED — renders the same
# way on any machine; the scenarios run 4-up, and a realistic limit would make a browser
# assertion depend on how loaded the runner was.
# E25 declares `unknown-metric` ON PURPOSE, so that one of every rule state renders in one run
# and the browser specs have something to assert against. Since a rule the file got wrong now
# fails the run under failonerror, this scenario would exit non-zero every time -- on a fixture
# that is correct. The opt-out is the fixture saying "the broken rule is the point", not a
# workaround: C33 is where the flag's real behaviour is proven, in both directions.
run_test E25 "Assertion Rules"         configuration asserts-scenario-test.jmx         "-Jthreads=5 -Jduration=30 -Jrampup=3 -Jwebinsight.report.failonerror=false" asserts.json
# A parent-on transaction run both on its own and inside another one, as tails-conversation-flows
# runs it, plus transactions a timed thread group leaves open at the end. R07 holds its counts to
# JMeter's own; the Samplers-table specs read its transaction hierarchy.
run_test E31 "Nested Transactions"     functional    transaction-alone-and-nested-test.jmx ""
# Real HTTP samples (M-WIR-CALCULATIONS-01): the one plan with HTTP samplers, against JMeter's own HTTP Mirror
# Server, which its setUp thread group starts inside this JMeter on the first free port from 45000 and its
# tearDown group stops (no other process and no shared target; the mirror listens on every interface for the
# seconds the run lasts, as JMeter's mirror does, and every request goes to 127.0.0.1). Real connect times, a
# followed redirect, embedded resources (sub-results), a transaction with a parent sample and one without. R07
# holds it, its sub-results' nesting and its -g rebuilds; the goldens' G35 is its committed results file.
run_test E36 "Real HTTP samples"       functional    http-mirror-test.jmx ""

echo ""
echo "  Waiting for in-flight scenarios (WIR_JOBS=$WIR_JOBS) ..."
wait
collect_results
rm -rf "$STATUS_DIR"

# -----------------------------------------------------------------------------
#  E20: External data mode, via the -g -o exporter and a generated JTL.
#
#  This is what E18's 100 threads were gesturing at and never reached. In external
#  data mode the chart payload is written to web-insight-data.js and loaded with
#  <script src> instead of being inlined — a distinct code path, and one where a
#  failure is invisible, because a report that has silently lost its data still looks
#  like a report.
#
#  Uses FORCED mode (-Jwebinsight.report.externaldata=true) rather than trying to
#  exceed the external-data threshold. Measured: 210,000 samples (a 26 MB JTL) produce only
#  a 2.5 MB payload, so tripping the 10 MB default naturally would need roughly ten
#  times this input — a ~100 MB file to assert a branch. Forced mode reaches the same
#  writer deterministically in seconds. It is also the path with the interesting
#  behaviour: it streams to disk instead of materialising the payload as a String
#  inside the JMeter JVM.
#
#  NOT covered by this: the threshold comparison itself, which has no unit test
#  either. It is a numeric branch, so the exposure is small, but it is untested.
#
#  Also exercises the other ingestion path — the -g -o exporter re-parses the JTL
#  rather than working from live samples. generate-large-jtl.py seeds its RNG, so the
#  input is byte-identical every run.
#
#  Runs after the parallel block because it is not a `jmeter -n -t` scenario and does
#  not fit the launcher's shape.
# -----------------------------------------------------------------------------
if should_run E20; then
    E20_DIR="$RESULTS_DIR/E20"
    if ! require_python; then
        record E20 "External data mode (-g -o, generated JTL)" FAIL "no working Python 3"
        echo "E20,External data mode,external_data,local,generated.jtl,FAIL,false,false,no Python 3,$(iso_timestamp)" >> "$CSV_REPORT"
    else
        e20_status="PASS"; e20_note=""; e20_html=false; e20_json=false
        e20_report="$E20_DIR/report/web-insight-report.html"

        rm -rf "$E20_DIR"
        if _report_survived_rm "$e20_report" "$E20_DIR/jmeter.log"; then
            e20_status="FAIL"; e20_note="could not remove the previous report; not running over it"
        else
            mkdir -p "$E20_DIR"
            echo "[E20] External data mode — generating JTL ..."
            "$PYTHON" "$TEST_PLANS/scripts/generate-large-jtl.py" "$E20_DIR/large.jtl" \
                > "$E20_DIR/generate.log" 2>&1

            # -o demands a directory that does not already exist or is empty.
            echo "[E20] Running the -g -o exporter over it ..."
            run_jmeter -g "$E20_DIR/large.jtl" -o "$E20_DIR/report" \
                -Jwebinsight.report.title=E20-ExternalData \
                -Jwebinsight.report.externaldata=true \
                > "$E20_DIR/jmeter.log" 2>&1
        fi

        if file_exists "$e20_report"; then
            e20_html=true
        else
            e20_status="FAIL"; e20_note="HTML not generated by the -g -o exporter"
        fi
        if file_exists "$E20_DIR/report/web-insight-report.json"; then
            e20_json=true
        else
            e20_status="FAIL"; e20_note="$(append_note "$e20_note" "JSON not generated")"
        fi

        # The point of the scenario. Without this the run only proves the exporter
        # works on a big file, not that the external-data path was taken at all.
        if ! file_exists "$E20_DIR/report/web-insight-data.js"; then
            e20_status="FAIL"
            e20_note="$(append_note "$e20_note" "web-insight-data.js absent — forced external mode did nothing")"
        elif ! assert_contains "$e20_report" "web-insight-data.js"; then
            e20_status="FAIL"
            e20_note="$(append_note "$e20_note" "payload written but the report does not reference it")"
        fi

        if log_has_stacktrace "$E20_DIR/jmeter.log"; then
            e20_status="FAIL"; e20_note="$(append_note "$e20_note" "Stack trace in log")"
        fi

        record E20 "External data mode (-g -o, generated JTL)" "$e20_status" "$e20_note"
        echo "E20,External data mode,external_data,local,generated.jtl,$e20_status,$e20_html,$e20_json,$e20_note,$(iso_timestamp)" >> "$CSV_REPORT"
    fi
fi

# -----------------------------------------------------------------------------
#  E26 — Server metrics
#
#  The Server tab's fixture, and the only scenario built from wholly committed
#  inputs. That is forced, not a shortcut:
#
#    - a live run's runId is a fingerprint of testName|startTime|duration|counts,
#      so it is new on every execution, and ServerMetricsPayloadLoader REFUSES a
#      payload collected against a different one. A committed payload can never
#      be paired with a timer-driven run.
#    - collecting at run time does not rescue it either: a committed `file`
#      recording carries fixed epoch timestamps that share no milliseconds with a
#      live window, so coverage would be 0 and every KPI would land EMPTY.
#
#  So E26 is `-g -o` over the same committed JTL the goldens use, with its own
#  annotations, recording and payload under test-plans/server-metrics/. Every
#  number on the tab is therefore a constant a browser spec can assert on.
#
#  It does NOT pass -Jwebinsight.report.title: the report title IS the run's test
#  name on this path and is hashed into runId, so setting it would silently
#  withhold the server block from the report the spec then opens.
# -----------------------------------------------------------------------------
if should_run E26; then
    E26_DIR="$RESULTS_DIR/E26"
    E26_INPUTS="$TEST_PLANS/server-metrics"

    e26_status="PASS"; e26_note=""
    e26_report="$E26_DIR/E26-report.html"

    # The whole directory, not dir/* — the publish lock is a dotfile and `-g -o`
    # refuses a directory that is not empty.
    rm -rf "$E26_DIR"
    if _report_survived_rm "$e26_report" "$RESULTS_DIR/E26-jmeter.log"; then
        e26_status="FAIL"; e26_note="could not remove the previous report; not running over it"
    else
        echo "[E26] Server metrics — -g -o over the committed JTL and payload ..."
        run_jmeter -g "$TEST_PLANS/goldens/plain.jtl" -o "$E26_DIR" \
            -Jwebinsight.report.filename=E26-report.html \
            -Jwebinsight.report.annotations="$E26_INPUTS/e26-server.json" \
            -Jwebinsight.report.servermetrics="$E26_INPUTS/server-metrics.json" \
            -Jwebinsight.report.failonerror=false \
            > "$RESULTS_DIR/E26-jmeter.log" 2>&1
        # Spec 005 (1b): the same inputs as two files, the client file and the server asserts file —
        # the page a run that read webinsight.report.serverasserts renders, where each tab saves its own.
        mkdir -p "$E26_DIR/two-files-input"
        if node "$TEST_PLANS/scripts/split-annotations.js" "$E26_INPUTS/e26-server.json" \
                "$E26_DIR/two-files-input/e26-client.json" "$E26_DIR/two-files-input/e26-server-asserts.json" \
                >> "$RESULTS_DIR/E26-jmeter.log" 2>&1; then
            run_jmeter -g "$TEST_PLANS/goldens/plain.jtl" -o "$E26_DIR/two-files" \
                -Jwebinsight.report.filename=E26-two-files.html \
                -Jwebinsight.report.annotations="$E26_DIR/two-files-input/e26-client.json" \
                -Jwebinsight.report.serverasserts="$E26_DIR/two-files-input/e26-server-asserts.json" \
                -Jwebinsight.report.servermetrics="$E26_INPUTS/server-metrics.json" \
                -Jwebinsight.report.failonerror=false \
                >> "$RESULTS_DIR/E26-jmeter.log" 2>&1
        fi
    fi

    if ! file_exists "$e26_report"; then
        e26_status="FAIL"; e26_note="HTML not generated"
    else
        # The payload reached the page. Without this the scenario would pass on a
        # report whose Server tab says "declared, never collected" — which is a
        # legitimate state, just not the one this fixture exists to render.
        assert_contains "$e26_report" 'serverGates' \
            || { e26_status="FAIL"; e26_note="$(append_note "$e26_note" "no serverGates in the payload — the collected file was refused")"; }
        assert_contains "$e26_report" 'id="tab-server"' \
            || { e26_status="FAIL"; e26_note="$(append_note "$e26_note" "no server tab pane in the report")"; }
    fi
    if ! file_exists "$E26_DIR/E26-report.json"; then
        e26_status="FAIL"; e26_note="$(append_note "$e26_note" "JSON not generated")"
    fi
    if ! file_exists "$E26_DIR/two-files/E26-two-files.html"; then
        e26_status="FAIL"; e26_note="$(append_note "$e26_note" "the two-file page not generated")"
    else
        # Java told the page it read two files: without it each tab would save the one combined file.
        assert_contains "$E26_DIR/two-files/E26-two-files.html" 'assertsFiles' \
            || { e26_status="FAIL"; e26_note="$(append_note "$e26_note" "the two-file page was not told it read two files")"; }
    fi
    if log_has_stacktrace "$RESULTS_DIR/E26-jmeter.log"; then
        e26_status="FAIL"; e26_note="$(append_note "$e26_note" "Stack trace in log")"
    fi

    [[ "$e26_status" == "PASS" ]] && write_fixture_stamp "$E26_DIR"

    record E26 "Server metrics" "$e26_status" "$e26_note"
    echo "E26,Server metrics,server_metrics,local,plain.jtl,$e26_status,true,true,$e26_note,$(iso_timestamp)" >> "$CSV_REPORT"
fi

# -----------------------------------------------------------------------------
#  E27 — Server metrics: the catalogue
#
#  E26's twin for CATALOGUE components (postgres, kafka): two components, one
#  assert each, and every other catalogue metric the committed CSV carries
#  collected beside them (D1) — what the metric picker, the thresholds step and
#  Generate read. Built from committed inputs for E26's reasons, under
#  test-plans/server-catalogue/; the same rule about -Jwebinsight.report.title.
# -----------------------------------------------------------------------------
if should_run E27; then
    E27_DIR="$RESULTS_DIR/E27"
    E27_INPUTS="$TEST_PLANS/server-catalogue"
    e27_status="PASS"; e27_note=""
    e27_report="$E27_DIR/E27-report.html"

    rm -rf "$E27_DIR"
    if _report_survived_rm "$e27_report" "$RESULTS_DIR/E27-jmeter.log"; then
        e27_status="FAIL"; e27_note="could not remove the previous report; not running over it"
    else
        echo "[E27] Server metrics, catalogue — -g -o over the committed JTL and payload ..."
        run_jmeter -g "$TEST_PLANS/goldens/plain.jtl" -o "$E27_DIR" \
            -Jwebinsight.report.filename=E27-report.html \
            -Jwebinsight.report.annotations="$E27_INPUTS/e27-server.json" \
            -Jwebinsight.report.servermetrics="$E27_INPUTS/server-metrics.json" \
            -Jwebinsight.report.failonerror=false \
            > "$RESULTS_DIR/E27-jmeter.log" 2>&1
    fi

    if ! file_exists "$e27_report"; then
        e27_status="FAIL"; e27_note="HTML not generated"
    else
        assert_contains "$e27_report" 'serverCatalogue' \
            || { e27_status="FAIL"; e27_note="$(append_note "$e27_note" "no serverCatalogue in the page")"; }
        assert_contains "$e27_report" 'cache.hit.pct' \
            || { e27_status="FAIL"; e27_note="$(append_note "$e27_note" "the unasserted catalogue metrics (D1) did not reach the page")"; }
    fi
    if log_has_stacktrace "$RESULTS_DIR/E27-jmeter.log"; then
        e27_status="FAIL"; e27_note="$(append_note "$e27_note" "Stack trace in log")"
    fi

    [[ "$e27_status" == "PASS" ]] && write_fixture_stamp "$E27_DIR"

    record E27 "Server metrics, catalogue" "$e27_status" "$e27_note"
    echo "E27,Server metrics catalogue,server_metrics,local,plain.jtl,$e27_status,true,true,$e27_note,$(iso_timestamp)" >> "$CSV_REPORT"
fi

# -----------------------------------------------------------------------------
#  E28 — Server data that does not line up with the run
#
#  `jmeter -g` reading a committed CSV itself (P4), over the goldens' plain.jtl:
#  one assert per way a real export goes wrong (a 3 h shift, a near-miss name,
#  blank values, 4 s rows under sustainedFor 30s collected at an explicit 15 s
#  step - measured, this file's step would be 1 s - an
#  unquoted "90,9") beside one that lines up (test-plans/server-fixtures/,
#  gen-e28.js says which is which). Beside it, under interim/ and refused/, the
#  two pages a reader meets before the data is right: the step-1 report of the
#  same file (NOT COLLECTED, "Add the server data") and a payload of another
#  run (REFUSED, FOREIGN_RUN - the title is set, so the runId differs).
# -----------------------------------------------------------------------------
if should_run E28; then
    E28_DIR="$RESULTS_DIR/E28"
    E28_INPUTS="$TEST_PLANS/server-fixtures"
    e28_status="PASS"; e28_note=""
    e28_report="$E28_DIR/E28-report.html"

    rm -rf "$E28_DIR"
    if _report_survived_rm "$e28_report" "$RESULTS_DIR/E28-jmeter.log"; then
        e28_status="FAIL"; e28_note="could not remove the previous report; not running over it"
    else
        echo "[E28] Server data that does not line up — -g -o reading the CSV itself ..."
        run_jmeter -g "$TEST_PLANS/goldens/plain.jtl" -o "$E28_DIR" \
            -Jwebinsight.report.filename=E28-report.html \
            -Jwebinsight.report.annotations="$E28_INPUTS/e28-server.json" \
            -Jwebinsight.report.servermetrics="$E28_INPUTS/e28-metrics.csv" \
            -Jwebinsight.report.servermetrics.step=15s \
            > "$RESULTS_DIR/E28-jmeter.log" 2>&1
        run_jmeter -g "$TEST_PLANS/goldens/plain.jtl" -o "$E28_DIR/interim" \
            -Jwebinsight.report.filename=E28-interim.html \
            -Jwebinsight.report.annotations="$E28_INPUTS/e28-server.json" \
            >> "$RESULTS_DIR/E28-jmeter.log" 2>&1
        run_jmeter -g "$TEST_PLANS/goldens/plain.jtl" -o "$E28_DIR/refused" \
            -Jwebinsight.report.filename=E28-refused.html \
            -Jwebinsight.report.title=E28-another-run \
            -Jwebinsight.report.annotations="$E28_INPUTS/e28-server.json" \
            -Jwebinsight.report.servermetrics="$TEST_PLANS/server-metrics/server-metrics.json" \
            >> "$RESULTS_DIR/E28-jmeter.log" 2>&1
    fi

    for _f in "$e28_report" "$E28_DIR/interim/E28-interim.html" "$E28_DIR/refused/E28-refused.html"; do
        file_exists "$_f" || { e28_status="FAIL"; e28_note="$(append_note "$e28_note" "$(basename "$_f") not generated")"; }
    done
    if file_exists "$E28_DIR/E28-report.json"; then
        assert_contains "$E28_DIR/E28-report.json" 'measured 4s spacing' \
            || { e28_status="FAIL"; e28_note="$(append_note "$e28_note" "the spaced assert was not refused for its spacing")"; }
    else
        e28_status="FAIL"; e28_note="$(append_note "$e28_note" "JSON not generated")"
    fi
    if log_has_stacktrace "$RESULTS_DIR/E28-jmeter.log"; then
        e28_status="FAIL"; e28_note="$(append_note "$e28_note" "Stack trace in log")"
    fi

    [[ "$e28_status" == "PASS" ]] && write_fixture_stamp "$E28_DIR"

    record E28 "Server data that does not line up" "$e28_status" "$e28_note"
    echo "E28,Server data misaligned,server_metrics,local,plain.jtl,$e28_status,true,true,$e28_note,$(iso_timestamp)" >> "$CSV_REPORT"
fi

# -----------------------------------------------------------------------------
#  E29 — Server data: a four-hour soak
#
#  Generated, not committed (the CSV is ~25 MB): gen-soak.js writes a seeded
#  four-hour JTL and 24 instances of 1 s server data, so the runId and every
#  number are the same on every machine. It exercises what no committed fixture
#  can: the instance cap (20 of 24 drawn), thinning (14,401 points an instance),
#  an hours-long axis, a sidecar payload, a 3-second spike the build judged
#  that the thinned line must still reach, and a capped series with a half-hour
#  outage (judgedFigures on a real page; a thinned line that breaks there only).
# -----------------------------------------------------------------------------
if should_run E29; then
    E29_DIR="$RESULTS_DIR/E29"
    E29_INPUTS="$RESULTS_DIR/E29-inputs"
    e29_status="PASS"; e29_note=""
    e29_report="$E29_DIR/E29-report.html"

    rm -rf "$E29_DIR" "$E29_INPUTS"
    if _report_survived_rm "$e29_report" "$RESULTS_DIR/E29-jmeter.log"; then
        e29_status="FAIL"; e29_note="could not remove the previous report; not running over it"
    elif ! node "$TEST_PLANS/server-fixtures/gen-soak.js" "$E29_INPUTS" > "$RESULTS_DIR/E29-jmeter.log" 2>&1; then
        e29_status="FAIL"; e29_note="gen-soak.js failed"
    else
        echo "[E29] Server data, a four-hour soak — generated, then -g -o ..."
        run_jmeter -g "$E29_INPUTS/soak.jtl" -o "$E29_DIR" \
            -Jwebinsight.report.filename=E29-report.html \
            -Jwebinsight.report.annotations="$TEST_PLANS/server-fixtures/e29-server.json" \
            -Jwebinsight.report.servermetrics="$E29_INPUTS/soak.csv" \
            -Jwebinsight.report.servermetrics.step=1s \
            -Jwebinsight.report.externaldata=true \
            >> "$RESULTS_DIR/E29-jmeter.log" 2>&1
    fi

    if ! file_exists "$e29_report"; then
        e29_status="FAIL"; e29_note="$(append_note "$e29_note" "HTML not generated")"
    else
        file_exists "$E29_DIR/E29-report-data.js" \
            || { e29_status="FAIL"; e29_note="$(append_note "$e29_note" "no sidecar payload")"; }
        assert_contains "$E29_DIR/E29-report-data.js" 'serverKpis' \
            || { e29_status="FAIL"; e29_note="$(append_note "$e29_note" "the server data did not reach the sidecar")"; }
    fi
    if log_has_stacktrace "$RESULTS_DIR/E29-jmeter.log"; then
        e29_status="FAIL"; e29_note="$(append_note "$e29_note" "Stack trace in log")"
    fi

    [[ "$e29_status" == "PASS" ]] && write_fixture_stamp "$E29_DIR"

    record E29 "Server data, a four-hour soak" "$e29_status" "$e29_note"
    echo "E29,Server data soak,server_metrics,local,soak.jtl,$e29_status,true,true,$e29_note,$(iso_timestamp)" >> "$CSV_REPORT"
fi

# -----------------------------------------------------------------------------
#  E33 — Chart values: a designed run for chart-values.spec.ts
#
#  Generated, as E29 is: gen-chart-values.js writes a seeded JTL, so the runId
#  and every number are the same on every machine, and `-g -o` builds the
#  report. It carries what no timer-driven fixture can: more than 500 errors
#  (the Error Timeline keeps the first 500 and says so), every heatmap bin edge
#  and one ms either side, seven samplers whose P95s tie twice (inside the
#  Top 5 and across its fifth row), requests that start in one second and end
#  in a later one, and three seconds with no request. No row nests, so R07
#  holds it to JMeter's Aggregate Report over the generated file. The spec reads
#  each chart's drawn series and compares it with chart-oracle.js's values,
#  worked out from that file alone (M-WIR-DISPLAY-01).
# -----------------------------------------------------------------------------
if should_run E33; then
    E33_DIR="$RESULTS_DIR/E33"
    E33_INPUTS="$RESULTS_DIR/E33-inputs"
    e33_status="PASS"; e33_note=""
    e33_report="$E33_DIR/E33-report.html"

    rm -rf "$E33_DIR" "$E33_INPUTS"
    if _report_survived_rm "$e33_report" "$RESULTS_DIR/E33-jmeter.log"; then
        e33_status="FAIL"; e33_note="could not remove the previous report; not running over it"
    elif ! node "$TEST_PLANS/scripts/gen-chart-values.js" "$E33_INPUTS" > "$RESULTS_DIR/E33-jmeter.log" 2>&1; then
        e33_status="FAIL"; e33_note="gen-chart-values.js failed"
    else
        echo "[E33] Chart values, a designed run — generated, then -g -o ..."
        run_jmeter -g "$E33_INPUTS/chart-values.jtl" -o "$E33_DIR" \
            -Jwebinsight.report.filename=E33-report.html \
            >> "$RESULTS_DIR/E33-jmeter.log" 2>&1
    fi

    if ! file_exists "$e33_report"; then
        e33_status="FAIL"; e33_note="$(append_note "$e33_note" "HTML not generated")"
    fi
    if log_has_stacktrace "$RESULTS_DIR/E33-jmeter.log"; then
        e33_status="FAIL"; e33_note="$(append_note "$e33_note" "Stack trace in log")"
    fi

    [[ "$e33_status" == "PASS" ]] && write_fixture_stamp "$E33_DIR"

    record E33 "Chart values, a designed run" "$e33_status" "$e33_note"
    echo "E33,Chart values,charts,local,chart-values.jtl,$e33_status,true,true,$e33_note,$(iso_timestamp)" >> "$CSV_REPORT"
fi

# -----------------------------------------------------------------------------
#  E34 — The decision table: a page for every verdict state (M-WIR-BEHAVIOUR-01)
#
#  The docs' decision table has 22 rows: what a run declared and what was judged,
#  and for each the header's badge and chip, the JSON's status and serverStatus,
#  the JUnit file and the exit code. verdict-states.spec.ts holds each row's page
#  to its words, and every page here is built from committed inputs, so each is
#  a constant: plain.jtl and the goldens' annotations and server data, under the
#  DEFAULT flags (no failonerror=false, as the goldens use), so the exit code is
#  the one a pipeline gets. The main page is row 1, plain.jtl with nothing
#  declared, which R07 holds to the Aggregate Report; each row's page is in
#  E34/<case>/ beside the console it printed (console.txt) and its exit code
#  (exit-code.txt). Three more cases add the flag that moves an exit code:
#  failonassert on a client FAIL and on a server FAIL, server.failonerror on a
#  missing payload. Row 5's no-value case reads plain.jtl saved without its
#  Connect column; row 21 is a listener run of zero threads (`jmeter -g` cannot
#  read a results file with no row: JMeter's own dashboard fails first); row 22
#  is another tool's run (G13's k6 run data), built by build-report. The cases
#  run WIR_JOBS at a time, each with its own logs, after the main page.
# -----------------------------------------------------------------------------
_e34_done() {
    # _e34_done <case>: beside the case's page, the console it printed and its exit code, and a
    # marker when that console holds a stack trace. Run in the case's own background job: the
    # parent's loop afterwards forks nothing (three forks a case cost 3 s each in this shell).
    local case="$1" log="$E34_LOGS/$1"
    [[ -f "$E34_DIR/$case/E34-$case.html" ]] || return 0
    cp "$log.console.txt" "$E34_DIR/$case/console.txt"
    cp "$log.exit-code.txt" "$E34_DIR/$case/exit-code.txt"
    if log_has_stacktrace "$log.console.txt"; then : > "$log.stacktrace"; fi
}
_e34_g() {
    # _e34_g <case> <annotations or -> <server data or -> [-J...]: jmeter -g over plain.jtl
    local case="$1" ann="$2" data="$3"; shift 3
    local jtl="$TEST_PLANS/goldens/plain.jtl" log="$E34_LOGS/$case"
    [[ "$case" == r05v ]] && jtl="$E34_INPUTS/plain-no-connect.jtl"
    set -- "$@" -Jwebinsight.report.junit=true -Jwebinsight.report.filename="E34-$case.html"
    if [[ "$ann" != - ]]; then set -- "$@" -Jwebinsight.report.annotations="$TEST_PLANS/goldens/$ann"; fi
    if [[ "$data" != - ]]; then set -- "$@" -Jwebinsight.report.servermetrics="$TEST_PLANS/goldens/$data"; fi
    WIR_RUNTIME_LOG="$log.runtime.log" run_jmeter -g "$jtl" -o "$E34_DIR/$case" "$@" > "$log.console.txt" 2>&1
    echo "$?" > "$log.exit-code.txt"
    _e34_done "$case"
}
_e34_zero_samples() {
    # Row 21: client rules over a run with no sample, the listener's report of a zero-thread run (J32's way)
    local log="$E34_LOGS/r21"
    mkdir -p "$E34_DIR/r21"
    WIR_RUNTIME_LOG="$log.runtime.log" run_jmeter -n -t "$TEST_PLANS/single-sampler-test.jmx" \
        -l "$E34_INPUTS/r21-results.jtl" -Jthreads=0 -Jduration=4 -Jrampup=1 \
        -Jwebinsight.report.output="$E34_DIR/r21" -Jwebinsight.report.filename=E34-r21.html \
        -Jwebinsight.report.junit=true \
        -Jwebinsight.report.annotations="$TEST_PLANS/goldens/verdict-client-pass.json" \
        > "$log.console.txt" 2>&1
    echo "$?" > "$log.exit-code.txt"
    _e34_done r21
}
_e34_other_tool() {
    # Row 22: another tool's run (spec 001), G13's inputs, built by build-report with no JMeter run
    local log="$E34_LOGS/r22" jar
    jar="$(ls "$JMETER_EXT"/jmeter-web-insight-report-*.jar 2>/dev/null | head -1)"
    java -jar "$jar" build-report --run-data "$TEST_PLANS/run-data/S1/k6-run-data.jsonl" --out "$E34_DIR/r22" \
        --annotations "$TEST_PLANS/goldens/gate-server.json" \
        --servermetrics "$TEST_PLANS/goldens/server-metrics.csv" \
        --property webinsight.report.servermetrics.step=1s --property webinsight.report.junit=true \
        --property webinsight.report.filename=E34-r22.html > "$log.console.txt" 2>&1
    echo "$?" > "$log.exit-code.txt"
    _e34_done r22
}
# One case a line: <case> <how> <annotations or -> <server data or -> [the flag the case adds]
E34_CASES="r02 g verdict-client-pass.json -
r03 g verdict-client-warn.json -
r04 g verdict-client-fail.json -
r04-failonassert g verdict-client-fail.json - -Jwebinsight.report.failonassert=true
r05 g gate-judged-nothing.json -
r05v g verdict-client-no-value.json -
r05s g verdict-client-none-judged-server-judged.json server-metrics.json
r06 g gate-broken.json -
r07 g verdict-client-all-invalid.json -
r08 g verdict-not-json.json -
r09 g gate-server-fail.json -
r10 g gate-server-fail.json server-metrics-that-does-not-exist.json
r10-server-failonerror g gate-server-fail.json server-metrics-that-does-not-exist.json -Jwebinsight.report.server.failonerror=true
r11 g verdict-server-pass.json server-metrics.json
r12 g verdict-server-warn.json server-metrics.json
r13 g gate-server-fail.json server-metrics.json
r14 g gate-server-fail.json server-metrics.json -Jwebinsight.report.server.minimumpoints=49
r15 g verdict-server-pass-beside-invalid.json server-metrics.json
r16 g gate-server-coverage.json server-metrics.json
r17 g gate-server-when-no-data.json server-metrics.json
r18 g verdict-server-load-not-met.json server-metrics.json
r19 g verdict-client-pass-server-fail.json server-metrics.json
r19-failonassert g verdict-client-pass-server-fail.json server-metrics.json -Jwebinsight.report.failonassert=true
r20 g verdict-no-gate.json server-metrics.json
r21 zero - -
r22 other - -"

if should_run E34; then
    E34_DIR="$RESULTS_DIR/E34"
    E34_INPUTS="$RESULTS_DIR/E34-inputs"
    E34_LOGS="$RESULTS_DIR/E34-logs"
    e34_status="PASS"; e34_note=""
    e34_report="$E34_DIR/E34-report.html"

    rm -rf "$E34_DIR" "$E34_INPUTS" "$E34_LOGS"
    mkdir -p "$E34_INPUTS" "$E34_LOGS"
    if _report_survived_rm "$e34_report" "$RESULTS_DIR/E34-jmeter.log"; then
        e34_status="FAIL"; e34_note="could not remove the previous report; not running over it"
    else
        echo "[E34] The decision table — row 1, then each row's page, $WIR_JOBS at a time ..."
        # Connect is plain.jtl's last column and a number, so the last comma ends the row's other columns
        sed 's/,[^,]*$//' "$TEST_PLANS/goldens/plain.jtl" > "$E34_INPUTS/plain-no-connect.jtl"
        WIR_RUNTIME_LOG="$E34_LOGS/r01.runtime.log" run_jmeter -g "$TEST_PLANS/goldens/plain.jtl" -o "$E34_DIR" \
            -Jwebinsight.report.filename=E34-report.html -Jwebinsight.report.junit=true \
            > "$RESULTS_DIR/E34-jmeter.log" 2>&1
        echo "$?" > "$E34_LOGS/r01.exit-code.txt"
        cp "$RESULTS_DIR/E34-jmeter.log" "$E34_LOGS/r01.console.txt"
        e34_pids=""; e34_running=0
        while read -r e34_case e34_how e34_ann e34_data e34_flag; do
            [[ -n "$e34_case" ]] || continue
            case "$e34_how" in
                g)
                    if [[ -n "$e34_flag" ]]; then _e34_g "$e34_case" "$e34_ann" "$e34_data" "$e34_flag" &
                    else _e34_g "$e34_case" "$e34_ann" "$e34_data" &
                    fi ;;
                zero)  _e34_zero_samples & ;;
                other) _e34_other_tool & ;;
            esac
            e34_pids="$e34_pids $!"; e34_running=$((e34_running + 1))
            if [[ $e34_running -ge $WIR_JOBS ]]; then
                for _p in $e34_pids; do wait "$_p"; done
                e34_pids=""; e34_running=0
            fi
        done <<< "$E34_CASES"
        for _p in $e34_pids; do wait "$_p"; done
    fi

    if ! file_exists "$e34_report"; then
        e34_status="FAIL"; e34_note="$(append_note "$e34_note" "HTML not generated")"
    fi
    while read -r e34_case _rest; do
        [[ -n "$e34_case" ]] || continue
        if [[ ! -f "$E34_DIR/$e34_case/E34-$e34_case.html" ]]; then
            e34_status="FAIL"; e34_note="${e34_note:+$e34_note; }$e34_case: no page"
        elif [[ ! -f "$E34_DIR/$e34_case/exit-code.txt" ]]; then
            e34_status="FAIL"; e34_note="${e34_note:+$e34_note; }$e34_case: no exit code beside its page"
        elif [[ -f "$E34_LOGS/$e34_case.stacktrace" ]]; then
            e34_status="FAIL"; e34_note="${e34_note:+$e34_note; }$e34_case: stack trace in its console"
        fi
    done <<< "$E34_CASES"
    if log_has_stacktrace "$RESULTS_DIR/E34-jmeter.log"; then
        e34_status="FAIL"; e34_note="$(append_note "$e34_note" "Stack trace in log")"
    fi
    if file_exists "$e34_report"; then
        cp "$E34_LOGS/r01.exit-code.txt" "$E34_DIR/exit-code.txt"
        cp "$E34_LOGS/r01.console.txt" "$E34_DIR/console.txt"
    fi

    [[ "$e34_status" == "PASS" ]] && write_fixture_stamp "$E34_DIR"

    record E34 "The decision table, a page for every verdict state" "$e34_status" "$e34_note"
    echo "E34,Decision table,asserts,local,plain.jtl,$e34_status,true,true,$e34_note,$(iso_timestamp)" >> "$CSV_REPORT"
fi

# -----------------------------------------------------------------------------
#  E35 — The controls: a ramp-up and one timeline marker of each type (M-WIR-DISPLAY-03)
#
#  `-g -o` over the goldens' committed plain.jtl (1200 rows, 3 samplers, 48 s), as
#  E26 and E34 are, with a report ramp-up of 10 s and an annotations file whose
#  markers fall inside that file's window: info, warning, error, incident,
#  deployment, custom, one with no type and one with its own colour. No fixture
#  had either: E12's and E13's markers are at fixed 2023 times outside their live
#  runs, and no fixture set webinsight.report.rampup. controls.spec.ts holds the
#  overlay, the marker lines and the Notes list to that file and to the docs, and
#  reads the time range, presets, line thickness, pan, chart order and the copy
#  buttons on it. No row nests, so R07 holds it to JMeter's Aggregate Report over
#  plain.jtl.
# -----------------------------------------------------------------------------
if should_run E35; then
    E35_DIR="$RESULTS_DIR/E35"
    e35_status="PASS"; e35_note=""
    e35_report="$E35_DIR/E35-report.html"

    rm -rf "$E35_DIR"
    if _report_survived_rm "$e35_report" "$RESULTS_DIR/E35-jmeter.log"; then
        e35_status="FAIL"; e35_note="could not remove the previous report; not running over it"
    else
        echo "[E35] The controls — -g -o over plain.jtl with a ramp-up and timeline markers ..."
        run_jmeter -g "$TEST_PLANS/goldens/plain.jtl" -o "$E35_DIR" \
            -Jwebinsight.report.filename=E35-report.html \
            -Jwebinsight.report.annotations="$TEST_PLANS/annotations/e35-controls.json" \
            -Jwebinsight.report.rampup=10000 \
            > "$RESULTS_DIR/E35-jmeter.log" 2>&1
    fi

    if ! file_exists "$e35_report"; then
        e35_status="FAIL"; e35_note="$(append_note "$e35_note" "HTML not generated")"
    fi
    if log_has_stacktrace "$RESULTS_DIR/E35-jmeter.log"; then
        e35_status="FAIL"; e35_note="$(append_note "$e35_note" "Stack trace in log")"
    fi

    [[ "$e35_status" == "PASS" ]] && write_fixture_stamp "$E35_DIR"

    record E35 "The controls, a ramp-up and timeline markers" "$e35_status" "$e35_note"
    echo "E35,Controls,display,local,plain.jtl,$e35_status,true,true,$e35_note,$(iso_timestamp)" >> "$CSV_REPORT"
fi

# -----------------------------------------------------------------------------
#  E37 — A run across a daylight-saving change (M-WIR-COMPATIBILITY-01)
#
#  `-g -o` by a JVM in New York over a four-minute run in whose middle the clocks go
#  back (2026-11-01 06:00 UTC: 01:59:59 EDT, then 01:00:00 EST), written by
#  builder-machine.js as C53's is: requests every second, failures and markers on
#  each side of the change, and server data. Every
#  other fixture is built in the zone of the machine that runs this, and none crosses
#  a change, so a page clock that keeps the offset of the run's start passed them
#  all. clock-change.spec.ts reads the page against wall-clock times written by hand.
#  No row nests, so R07 holds it to JMeter's Aggregate Report over the file.
# -----------------------------------------------------------------------------
if should_run E37; then
    E37_DIR="$RESULTS_DIR/E37"
    E37_INPUTS="$RESULTS_DIR/E37-inputs"
    e37_status="PASS"; e37_note=""
    e37_report="$E37_DIR/E37-report.html"

    rm -rf "$E37_DIR" "$E37_INPUTS"
    if _report_survived_rm "$e37_report" "$RESULTS_DIR/E37-jmeter.log"; then
        e37_status="FAIL"; e37_note="could not remove the previous report; not running over it"
    elif ! node "$TEST_PLANS/scripts/builder-machine.js" inputs "$E37_INPUTS" clocks-back > "$RESULTS_DIR/E37-jmeter.log" 2>&1; then
        e37_status="FAIL"; e37_note="builder-machine.js wrote no inputs"
    else
        echo "[E37] A run across a daylight-saving change — -g -o in New York's zone ..."
        JVM_ARGS="${JVM_ARGS:-} -Duser.timezone=America/New_York" \
        run_jmeter -g "$E37_INPUTS/run.jtl" -o "$E37_DIR" \
            -Jwebinsight.report.filename=E37-report.html \
            -Jwebinsight.report.annotations="$E37_INPUTS/annotations.json" \
            -Jwebinsight.report.serverasserts="$E37_INPUTS/server.json" \
            -Jwebinsight.report.servermetrics="$E37_INPUTS/server.csv" \
            >> "$RESULTS_DIR/E37-jmeter.log" 2>&1
    fi

    if ! file_exists "$e37_report"; then
        e37_status="FAIL"; e37_note="$(append_note "$e37_note" "HTML not generated")"
    fi
    if log_has_stacktrace "$RESULTS_DIR/E37-jmeter.log"; then
        e37_status="FAIL"; e37_note="$(append_note "$e37_note" "Stack trace in log")"
    fi

    [[ "$e37_status" == "PASS" ]] && write_fixture_stamp "$E37_DIR"

    record E37 "A run across a daylight-saving change" "$e37_status" "$e37_note"
    echo "E37,Daylight-saving change,display,local,run.jtl,$e37_status,true,true,$e37_note,$(iso_timestamp)" >> "$CSV_REPORT"
fi

# -----------------------------------------------------------------------------
#  K1, K2 — a k6 run's report (spec 001, US3; spec 002)
#
#  The report of a k6 run, built by the report's own k6 adapter with no JMeter
#  run: `build-report --from k6` over a committed k6 run (test-plans/run-data/<id>).
#  K1 is the k6 shapes run, with a small annotations file so the Asserts tab is
#  judged in k6's words too; K2 is petstore's checkout smoke, with 50 thresholds
#  (one failed) and the HTTP timing parts per request (spec 002's k6 tab). Every
#  number is a constant. The JAR is lib/ext's, the one the fixture stamp records.
#  R07 holds each to the Aggregate Report over its JMeter-format copy, and the run
#  data it writes beside the report tells R07 which columns k6 does not measure.
# -----------------------------------------------------------------------------
k6_fixture() {
    local id="$1" description="$2" annotations="$3"
    local dir="$RESULTS_DIR/$id" inputs="$TEST_PLANS/run-data/$id"
    local status="PASS" note="" report="$RESULTS_DIR/$id/$id-report.html" log="$RESULTS_DIR/$id-build-report.log"
    local jar
    jar="$(ls "$JMETER_EXT"/jmeter-web-insight-report-*.jar 2>/dev/null | head -1)"

    rm -rf "$dir"
    if _report_survived_rm "$report" "$log"; then
        status="FAIL"; note="could not remove the previous report; not running over it"
    elif [[ -z "$jar" ]]; then
        status="FAIL"; note="no plugin JAR in $JMETER_EXT"
    else
        echo "[$id] $description — build-report --from k6 over the committed run ..."
        # bash 3.2: no empty-array expansion under set -u, so the annotations option is its own branch
        if [[ -n "$annotations" ]]; then
            java -jar "$jar" build-report --from k6 --k6-results "$inputs/results.csv.gz" \
                --k6-summary "$inputs/summary.json" --annotations "$inputs/$annotations" \
                --out "$dir" --write-run-data \
                --property "webinsight.report.title=$id" --property "webinsight.report.filename=$id-report.html" \
                > "$log" 2>&1
        else
            java -jar "$jar" build-report --from k6 --k6-results "$inputs/results.csv.gz" \
                --k6-summary "$inputs/summary.json" --out "$dir" --write-run-data \
                --property "webinsight.report.title=$id" --property "webinsight.report.filename=$id-report.html" \
                > "$log" 2>&1
        fi
    fi

    if ! file_exists "$report"; then
        status="FAIL"; note="$(append_note "$note" "HTML not generated")"
    fi
    if ! file_exists "$dir/$id-report.json"; then
        status="FAIL"; note="$(append_note "$note" "JSON not generated")"
    fi
    if ! file_exists "$dir/$id-report-run-data.jsonl.gz"; then
        status="FAIL"; note="$(append_note "$note" "no run data beside the report")"
    fi
    if log_has_stacktrace "$log"; then
        status="FAIL"; note="$(append_note "$note" "Stack trace in log")"
    fi

    [[ "$status" == "PASS" ]] && write_fixture_stamp "$dir"

    record "$id" "$description" "$status" "$note"
    echo "$id,k6 run,run_data,local,results.csv.gz,$status,true,true,$note,$(iso_timestamp)" >> "$CSV_REPORT"
}

if should_run K1; then
    k6_fixture K1 "A k6 run's report" k1-annotations.json
fi
if should_run K2; then
    k6_fixture K2 "A k6 run's report: thresholds and timings" ""
fi

# -----------------------------------------------------------------------------
#  E30 — Server data, live, end to end
#
#  The operator's two commands on a live run, which no committed fixture can be: a
#  real `jmeter -n` with the listener (its interim report must say NOT COLLECTED
#  and print the NEXT line), demo server data written for that run's own window
#  by scripts/lib/example-server-metrics.js (the reportExample/ generator), and
#  `jmeter -g` reading that CSV itself. Every declared component must be judged,
#  from data whose times exist only for this run. In the smoke suite, so the
#  regression runs it even when the fixtures are current.
# -----------------------------------------------------------------------------
if should_run E30; then
    E30_DIR="$RESULTS_DIR/E30"
    e30_status="PASS"; e30_note=""
    e30_title="E30 live server data"
    rm -rf "$E30_DIR"
    if [[ -e "$E30_DIR" ]]; then
        e30_status="FAIL"; e30_note="could not remove the previous run; not running over it"
    elif ! run_test_jmeter "$E30_DIR" many-samplers-test.jmx E30-report "$e30_title" \
            -Jthreads=2 -Jduration=12 -Jrampup=1 \
            -Jwebinsight.report.annotations="$TEST_PLANS/annotations/example.json"; then
        e30_status="FAIL"; e30_note="the live run wrote no report"
    else
        grep -a -q "WEB-INSIGHT-REPORT: NEXT" "$E30_DIR/jmeter.log" \
            || e30_note="$(append_note "$e30_note" "the live run printed no NEXT line")"
        grep -a -q '"state" : "NOT_COLLECTED"' "$E30_DIR/E30-report.json" \
            || e30_note="$(append_note "$e30_note" "the interim report's serverData is not NOT_COLLECTED")"
        if ! node "$PROJECT_DIR/scripts/lib/example-server-metrics.js" \
                "$E30_DIR/results.jtl" "$E30_DIR/server.csv" 5 > "$E30_DIR/server-data.log" 2>&1; then
            e30_note="$(append_note "$e30_note" "example-server-metrics.js failed")"
        else
            WIR_RUNTIME_LOG="$E30_DIR/judged-runtime.log" \
            run_jmeter -g "$E30_DIR/results.jtl" -o "$E30_DIR/judged" \
                -Jwebinsight.report.filename=E30-report.html \
                -Jwebinsight.report.title="$e30_title" \
                -Jwebinsight.report.annotations="$TEST_PLANS/annotations/example.json" \
                -Jwebinsight.report.servermetrics="$E30_DIR/server.csv" \
                -Jwebinsight.report.servermetrics.step=5s \
                > "$E30_DIR/judged.log" 2>&1
            e30_rc=$?
            [[ $e30_rc -eq 0 ]] || e30_note="$(append_note "$e30_note" "jmeter -g exited $e30_rc")"
            e30_json="$E30_DIR/judged/E30-report.json"
            command -v cygpath >/dev/null 2>&1 && e30_json="$(cygpath -w "$e30_json")"
            e30_judged=$(node -e "
                const j = require(process.argv[1]);
                const c = j.serverComponents || [];
                const bad = c.filter(x => !['PASS', 'WARN', 'FAIL'].includes(x.status)).map(x => x.id + '=' + x.status);
                console.log(c.length && !bad.length && j.serverData && j.serverData.state === 'COLLECTED'
                    ? 'ok ' + c.map(x => x.id + '=' + x.status).join(' ') : 'no ' + bad.join(' '));" "$e30_json" 2>&1)
            echo "[E30] $e30_judged"
            [[ "$e30_judged" == ok* ]] \
                || e30_note="$(append_note "$e30_note" "not every component was judged from the live CSV: $e30_judged")"
        fi
        [[ -z "$e30_note" ]] || e30_status="FAIL"
    fi
    if log_has_stacktrace "$E30_DIR/judged.log" 2>/dev/null; then
        e30_status="FAIL"; e30_note="$(append_note "$e30_note" "Stack trace in log")"
    fi
    record E30 "Server data, live, end to end" "$e30_status" "$e30_note"
    echo "E30,Server data live,server_metrics,live,many-samplers-test.jmx,$e30_status,true,true,$e30_note,$(iso_timestamp)" >> "$CSV_REPORT"
fi

for _id in $ONLY_IDS; do
    if [[ " $ONLY_RAN " != *" $_id "* ]]; then
        echo "ERROR: --only $_id was not run: it is not a scenario of --suite $SUITE" >&2
        FAIL=$((FAIL + 1))
    fi
done

print_summary "TEST EXECUTION SUMMARY"
echo ""
echo "  Results: $CSV_REPORT"

exit $FAIL
