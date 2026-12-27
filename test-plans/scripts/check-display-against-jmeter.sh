#!/usr/bin/env bash
# =============================================================================
#  R09: what the Timeline and Summary charts draw, held to JMeter's own HTML report over the same results file
#  (M-WIR-DISPLAY-02). The test beds' two campaign tools, run over the fixtures:
#
#  - web-insight-report-display-check.mjs (WIR's copy, test-plans/playwright/campaign/: the beds' file brought to WIR
#    5.x's documented rules, its header lists the change) opens each page in headless Chromium and holds every point
#    each of the seven charts draws, at 1 s and at 5 s, 10 s and 1 min, with and without Σ Total, to chartData's
#    per-second arrays, folded into each view as JMeter folds a window;
#  - jmeter-vs-web-insight-report.mjs (the beds' file, reading a page's names of 5.2.1 and the ones since) holds those
#    per-second arrays to JMeter's HTML report at 1 s, built here with jmeter -g, placed as JMeter ships it (by end
#    time) and by start time;
#  - judge-display-check.mjs holds both, and the arrays the comparison does not read, to display-expectations.json,
#    one result line a check (WIR-W20-001 to -029).
#
#  Cases: E33 (the designed results file), E26 (the goldens' plain.jtl) and E02 (a timer-driven run with a transaction
#  controller), from the fixtures R04 left current. Then four planted faults on E33 (plant.mjs), each of which must
#  fail exactly the checks the expectations name and no other: the Granularity selector with no effect, windows half
#  as wide, the Response Codes tooltip in whole numbers, and chartData one second late.
#
#  Writes $RESULTS_DIR/R09/: <case>/ (inputs/, display/, comparison/, judged.jsonl), planted/<fault>/, and
#  results.jsonl (every line, then a summary). Needs the plugin deployed, node and Playwright's Chromium
#  (npm ci in test-plans/playwright). Exit 0: every check as expected; 1: not; 2: could not run.
# =============================================================================
set -uo pipefail

. "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/../../scripts/lib/common.sh"

require_jmeter
command -v node >/dev/null 2>&1 || { echo "[R09] FAIL: node is not on PATH" >&2; exit 2; }
CAMPAIGN="$TEST_PLANS/playwright/campaign"
[[ -d "$TEST_PLANS/playwright/node_modules/playwright" ]] || {
    echo "[R09] FAIL: Playwright is not installed: cd test-plans/playwright && npm ci" >&2; exit 2; }
NATIVE_PROPS="$CAMPAIGN/native-jmeter-html-report.properties"
EXPECT="$CAMPAIGN/display-expectations.json"
OUT="$RESULTS_DIR/R09"
STARTED="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
rm -rf "${OUT:?}"
mkdir -p "$OUT"

# A path for node, which gets no MSYS conversion inside an --option=value argument
np() { if command -v cygpath >/dev/null 2>&1; then cygpath -m "$1"; else printf '%s' "$1"; fi; }

results_of() {   # results_of <case>: the results file the case's page was made from
    case "$1" in
        E33) printf '%s' "$RESULTS_DIR/E33-inputs/chart-values.jtl" ;;
        E26) printf '%s' "$TEST_PLANS/goldens/plain.jtl" ;;
        *)   printf '%s' "$RESULTS_DIR/$1/results.jtl" ;;
    esac
}

# jmeter_report <case dir> <folder> [-J...]: JMeter's own HTML report of the case's results.jtl, in inputs/<folder>
jmeter_report() {
    local dir="$1" folder="$2"
    shift 2
    run_jmeter -g "$dir/results.jtl" -o "$dir/inputs/$folder" -q "$NATIVE_PROPS" "$@" \
        -j "$dir/inputs/$folder.log" > "$dir/inputs/$folder.console.txt" 2>&1
    [[ -f "$dir/inputs/$folder/content/js/graph.js" ]] || { echo "  [$(basename "$dir")] JMeter wrote no $folder - see $dir/inputs/$folder.log"; return 1; }
}

# check_case <case dir> <page> <case id> [plant]: the display check, the comparison and the judge over one page
check_case() {
    local dir="$1" page="$2" id="$3" plant="${4:-}" judge_rc
    node "$(np "$CAMPAIGN/web-insight-report-display-check.mjs")" "$(np "$dir")" --report="$(np "$page")" \
        --out="$(np "$dir/display")" --granularities=5000,10000,60000 --no-screenshots > "$dir/display-check.console.txt" 2>&1
    node "$(np "$CAMPAIGN/jmeter-vs-web-insight-report.mjs")" "$(np "$dir")" --run-report="$(np "$(dirname "$page")")" \
        --rebuilt-report="$(np "$dir/inputs/jmeter-html-report")" --jmeter-report="$(np "$dir/inputs/jmeter-html-report")" \
        --jmeter-report-1s="$(np "$dir/inputs/jmeter-html-report-1s")" \
        --jmeter-report-1s-by-start="$(np "$dir/inputs/jmeter-html-report-1s-by-start")" \
        --out="$(np "$dir/comparison")" > "$dir/comparison.console.txt" 2>&1
    node "$(np "$CAMPAIGN/judge-display-check.mjs")" --case="$id" --dir="$(np "$dir")" --report="$(np "$page")" \
        --expect="$(np "$EXPECT")" ${plant:+--plant="$plant"} > "$dir/judge.console.txt" 2>&1
    judge_rc=$?
    cat "$dir/judge.console.txt"
    return $judge_rc
}

# one_case <case>: JMeter's three reports of the case's results file, then check_case over the fixture's page
one_case() {
    local id="$1" dir="$OUT/$1" page jtl
    jtl="$(results_of "$id")"
    mkdir -p "$dir/inputs" "$dir/run"
    [[ -f "$jtl" ]] || { echo "  [$id] FAIL: no results file $jtl (R04 makes it)"; return 2; }
    [[ -f "$RESULTS_DIR/$id/$id-report.html" ]] || { echo "  [$id] FAIL: no $id-report.html (R04 makes it)"; return 2; }
    cp "$jtl" "$dir/results.jtl"
    # The page alone in run/, which the comparison reads as the run's report
    page="$dir/run/$id-report.html"
    cp "$RESULTS_DIR/$id/$id-report.html" "$page"
    jmeter_report "$dir" jmeter-html-report || return 2
    jmeter_report "$dir" jmeter-html-report-1s -Jjmeter.reportgenerator.overall_granularity=1000 || return 2
    # Read as if every timeStamp were an end time, JMeter files each request under the second it started
    jmeter_report "$dir" jmeter-html-report-1s-by-start -Jjmeter.reportgenerator.overall_granularity=1000 \
        -Jsampleresult.timestamp.start=false || return 2
    check_case "$dir" "$page" "$id"
}

# one_plant <fault>: the planted page beside E33's inputs, which the plant does not change
one_plant() {
    local fault="$1" dir="$OUT/planted/$1" base="$OUT/E33"
    mkdir -p "$dir/run"
    cp "$base/results.jtl" "$dir/results.jtl"
    cp -R "$base/inputs" "$dir/inputs"
    node "$(np "$CAMPAIGN/plant.mjs")" "$fault" "$(np "$base/run/E33-report.html")" "$(np "$dir/run/E33-report.html")" \
        > "$dir/plant.console.txt" 2>&1 || { cat "$dir/plant.console.txt"; return 2; }
    check_case "$dir" "$dir/run/E33-report.html" E33 "$fault"
}

echo "[R09] Timeline and Summary charts against JMeter's HTML report: E33, E26, E02 side by side"
pids=""
for id in E33 E26 E02; do
    one_case "$id" > "$OUT/$id.log" 2>&1 &
    pids="$pids $!"
done
fail=0
for p in $pids; do wait "$p" || fail=1; done
for id in E33 E26 E02; do sed 's/^/  /' "$OUT/$id.log"; done

echo "[R09] Planted faults on E33: each must fail exactly the checks it reaches"
FAULTS="granularity-has-no-effect windows-half-as-wide codes-tooltip-whole-numbers seconds-a-second-late"
if [[ -f "$OUT/E33/inputs/jmeter-html-report-1s/content/js/graph.js" ]]; then
    pids=""
    for fault in $FAULTS; do
        one_plant "$fault" > "$OUT/planted-$fault.log" 2>&1 &
        pids="$pids $!"
    done
    for p in $pids; do wait "$p" || fail=1; done
    for fault in $FAULTS; do sed 's/^/  /' "$OUT/planted-$fault.log"; done
else
    echo "  FAIL: E33's JMeter reports are missing, so no plant could run"
    fail=1
fi

# Every case's lines and every plant's line, then the summary (F3)
cat "$OUT"/E33/judged.jsonl "$OUT"/E26/judged.jsonl "$OUT"/E02/judged.jsonl "$OUT"/planted/*/judged.jsonl > "$OUT/results.jsonl" 2>/dev/null
node -e '
const fs = require("fs");
const [file, started, version] = process.argv.slice(1);
const lines = fs.readFileSync(file, "utf8").split("\n").filter(Boolean).map(l => JSON.parse(l));
const n = s => lines.filter(l => l.status === s).length;
const summary = { type: "summary", suite: "wir", scope: "R09: Timeline and Summary charts against JMeter (E33, E26, E02, 4 planted faults)",
  mission: "M-WIR-DISPLAY-02", startedAt: started, endedAt: new Date().toISOString().replace(/\.\d+Z$/, "Z"), checks: lines.length,
  passed: n("pass"), failed: n("fail"), skipped: n("skip"), checkerErrors: n("checker-error"), version };
fs.appendFileSync(file, JSON.stringify(summary) + "\n");
console.log(`[R09] ${summary.checks} result lines: ${summary.passed} pass, ${summary.failed} fail, ${summary.skipped} not judged, ${summary.checkerErrors} checker errors`);
process.exit(summary.failed + summary.checkerErrors > 0 ? 1 : 0);
' "$(np "$OUT/results.jsonl")" "$STARTED" "$(git -C "$PROJECT_DIR" rev-parse --short HEAD 2>/dev/null || echo unknown)" || fail=1

if [[ $fail -eq 0 ]]; then echo "[R09] PASS"; else echo "[R09] FAIL - see $OUT"; fi
exit $fail
