#!/usr/bin/env bash
#
# Golden artifacts: the same fixed input must keep producing the same .json and .xml.
#
# WHAT THIS EXISTS FOR. Snapshot fixtures were deleted, and CLAUDE.md has said ever since that
# nothing replaced them: "a change that silently moves a verdict on an unedited annotations file
# now has nothing standing in its way." The documented substitute -- regenerate every fixture and
# diff the .json with runId stripped -- CANNOT WORK, and that is why it was never run: the
# fixtures are live, timer-driven JMeter runs, so duration, totalSamples and every measured
# number move on every execution. The diff is never empty and nobody reads it twice.
#
# The contract "same JTL and same title => same runId" names the fix. Build the goldens from a COMMITTED, fixed
# JTL through the `-g -o` exporter, never from a live listener run. Then every number is a
# constant, and a diff means something changed in the code.
#
# WHAT IT CATCHES: any change that moves a status, a count, an attainment number, a finding
# message, a JUnit failure message, a wire name or a key order on an unedited input.
# WHAT IT DOES NOT: anything that only manifests through the live listener, because that path is
# not reproducible. That gap is real and is written down rather than papered over.
#
# ACCEPTING A CHANGE: ./run-goldens.sh --accept regenerates the baselines. The diff then appears
# in the pull request that caused it, which is the review mechanism the old fixtures had.
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=../../scripts/lib/common.sh
source "$SCRIPT_DIR/../../scripts/lib/common.sh"

GOLDEN_DIR="$PROJECT_DIR/test-plans/goldens"
EXPECTED_DIR="$GOLDEN_DIR/expected"
# GOLDENS_WORK_DIR: selftest_goldens_accept's own folder. The regression runs that self-test beside
# R06, and this script empties its work folder first, so the two must not share one.
WORK_DIR="${GOLDENS_WORK_DIR:-$PROJECT_DIR/test-results/_goldens}"
CANON="$SCRIPT_DIR/canonicalise-artifact.py"

ACCEPT=0
[[ "${1:-}" == "--accept" ]] && ACCEPT=1

require_jmeter
require_deployed_plugin

# require_python, not `command -v python3`: on Windows that name is the Microsoft Store stub,
# which IS on PATH and runs nothing, so the naive lookup finds a python that cannot execute.
# Loud either way, never a silent skip -- a golden check that cannot run is indistinguishable
# from one that passes, which is the failure mode this whole stage exists to remove.
require_python || { echo "[GOLDEN] FAIL: the goldens could not be compared" >&2; exit 1; }
PY="$PYTHON"

# id | annotations file (or -) | baseline jtl (or -) | server-metrics payload or CSV (or -) | extra -J (or none)
#    | the run, when it is run data rather than plain.jtl (built by build-report, with no jmeter -g) (or -)
#    | the server asserts file, webinsight.report.serverasserts (or none)
#    | the results file in place of plain.jtl (or none): no-connect is plain.jtl with its Connect column not saved,
#      a file name ending .jtl is that committed file under test-plans/goldens
CASES=(
    "G1|-|-|-"
    "G2|gate-mixed.json|-|-"
    "G3|gate-broken.json|-|-"
    "G4|gate-server.json|-|server-metrics.json"
    "G5|gate-server-fail.json|-|server-metrics.json"
    "G7|gate-server-coverage.json|-|server-metrics.json"
    "G8|gate-server-fail.json|-|server-metrics-that-does-not-exist.json"
    "G9|gate-digits.json|-|-"
    "G10|gate-server.json|-|server-metrics.csv|-Jwebinsight.report.servermetrics.step=1s"
    "G11|gate-catalogue.json|-|../server-catalogue/server-metrics.json"
    "G12|../server-metrics/e26-server.json|-|../server-metrics/server-metrics.json"
    "G13|gate-server.json|-|server-metrics.csv|-Jwebinsight.report.servermetrics.step=1s|../run-data/S1/k6-run-data.jsonl"
    "G14|gate-server.client.json|-|server-metrics.json||-|gate-server.server.json"
    "G15|gate-server-fail.json|-|server-metrics.json|-Jwebinsight.report.server.minimumpoints=49"
    "G16|gate-server.old-block.json|-|server-metrics.json||-|gate-server.server.json"
    "G17|gate-server-coverage-no-floor.json|-|server-metrics.json"
    "G18|gate-server-when-no-data.json|-|server-metrics.json"
    "G19|gate-judged-nothing.json|-|-"
    "G20|verdict-client-pass.json|-|-"
    "G21|verdict-client-warn.json|-|-"
    "G22|verdict-client-fail.json|-|-"
    "G23|verdict-client-no-value.json|-|-||-||no-connect"
    "G24|verdict-client-none-judged-server-judged.json|-|server-metrics.json"
    "G25|verdict-client-all-invalid.json|-|-"
    "G26|verdict-not-json.json|-|-"
    "G27|gate-server-fail.json|-|-"
    "G28|verdict-server-pass.json|-|server-metrics.json"
    "G29|verdict-server-warn.json|-|server-metrics.json"
    "G30|verdict-server-pass-beside-invalid.json|-|server-metrics.json"
    "G31|verdict-server-load-not-met.json|-|server-metrics.json"
    "G32|verdict-client-pass-server-fail.json|-|server-metrics.json"
    "G33|verdict-no-gate.json|-|server-metrics.json"
    "G34|gate-thin-metrics.json|-|-"
    "G35|gate-http-samples.json|-|-||-||http-mirror.jtl"
    "G36|gate-http-samples.json|-|-||-||http-mirror-in-test-plan.jtl"
    "G37|gate-distributed.json|-|-||-||distributed.jtl"
    "G38|gate-server-one-id-twice.json|-|server-metrics.json"
)
# G38 is an id written on two server asserts: both are judged, and the ERROR finding is what the STRICT line refuses.
# G37 is F-290: a real run on two engines, of 3 and 4 threads. A row's allThreads is its own engine's count, 4 at most,
# and the rules sit on the 7 threads the run applied: the busiest engine's count alone turns two of the three round.
# G35 and G36 are M-WIR-CALCULATIONS-01: real HTTP samples, a run of E36's plan (http-mirror-test.jmx) against JMeter's
# HTTP Mirror Server. G35 reads its results.jtl, saved with sub-results (a followed redirect's hops, a page's embedded
# resources, one level outside a transaction and two inside one); G36 the same run's In-test-plan results file, saved
# without them. The rules sit a hair from what the second judge works out from the file's own columns (latency,
# connect time, both KB/s, the counts), so a change in how -g reads a sub-result row, a container or a transaction
# flips a verdict, and the canonical JSON pins what each sub-result row becomes: nested under its request, inside a
# transaction or outside one. The whole run's rules hold both to the 240 samples and 18 errors the listener of that
# run received: G35 counted 432 while the sub-results outside a transaction were samples of their own.
# G34 is M-WIR-CALCULATIONS-02: the metrics no other golden judges near a limit (latency, connect time, both KB/s,
# the standard deviation, Apdex, the counts, min, max, threads and duration), each by a rule just over its limit and
# one on or just under it, over plain.jtl. The limits come from the file by JMeter's definitions (the second judge's
# reader, and JMeter 5.6.3's own StatCalculatorLong for the standard deviation), never from WIR, so a change of
# formula flips a verdict: the population standard deviation passes `fail gt 40.4` where the n - 1 one fails it.
# G20-G33 are M-WIR-BEHAVIOUR-01: the rows of the decision table (WIR's docs; the list is in
# test-plans/playwright/tests/verdict-states.spec.ts) that no golden reached, each over plain.jtl
# with limits set by hand around its figures (worked out from the file, not by WIR). The words each
# must produce come from the docs, never from these baselines: verdict-states.spec.ts holds every
# expected/G*.json's two statuses and its JUnit to the table, and jq-gate.txt both jq lines.
#   G20 client rules, all PASS                    G27 server asserts and no payload (the interim)
#   G21 client rules, the worst a WARN            G28 server asserts only, all PASS
#   G22 a client FAIL, nothing broken             G29 server asserts only, the worst a WARN
#   G23 a client rule the run cannot answer        G30 a server PASS beside an INVALID_RULE
#   G24 client rules judged nothing, server PASS  G31 a server assert whose load was not reached
#   G25 every client rule broken (INVALID_RULE)   G32 client PASS beside a server FAIL
#   G26 an annotations file that is not JSON      G33 a server assert naming no component, (no gate)
# Row 21, client rules over a run with no sample, has no golden: `jmeter -g` over a results file
# with no row fails in JMeter's own dashboard (JsonExporter) before the exporter runs, and
# build-report refuses run data with no sample. E34/r21 is a listener run of zero threads instead.
# G23's rule asks for connect time of a results file saved without the Connect column, the docs' own case of NO_VALUE
# ("a JTL column the test did not write", Tutorial 10): the run is plain.jtl's, made at run time by dropping its last
# column, so no second copy of the samples is committed.
# G19 is spec 011: client rules declared and none judged (one names a sampler plain.jtl lacks, one is switched off).
# The top-level status reads NOT_EVALUATED, as gate.status does; it read UNKNOWN, the word for no client rule, before.
# G18 is spec 009: whenNoData over G5's payload, whose db series 'nothing' came back EMPTY. pass and fail make that NO DATA
# a verdict with no number (serverStatus FAIL, from the fail), the default keeps it NO DATA, and an assert with data is
# judged on its number whatever its whenNoData says.
# G17 is spec 007: G7's file with no coverage floor, which no longer has a default. The same data is judged on the
# points it has - sparse-low-coverage FAILs at 3, on 2 points - with the longest hole named, and no configuration error.
# G16 is A29 (perf hub's owner, 2026-12-09): G14's pair with an old serverMetrics block left in the annotations file,
# G5's, where kafka FAILs. The server file wins, so the block is not read (a warning in jmeter.log names it; C45 reads
# it there): below the loop G16 is held to G14 in all three artifacts. Were the old block read, kafka would FAIL.
# G15 is spec 006's C7: G5's file and payload under webinsight.report.server.minimumpoints=49, one more than the 48
# step slots each of its asserts is judged on in G5. Every assert is NOT_JUDGED / TOO_FEW_POINTS ("48 points;
# webinsight.report.server.minimumpoints asks for 49"), a JUnit <skipped>, so kafka's FAIL decides nothing: the
# serverStatus is NOT_EVALUATED, and DEFAULT and STRICT in jq-gate.txt both pass it - a run too short for the
# minimum it was given never fails a build. The property reaches the run as any -J does, through a real jmeter -g.
# G14 is spec 005: G4's file as two, gate-server.client.json (its assertions) and gate-server.server.json (its
# serverMetrics block) given as webinsight.report.serverasserts. The run reads the pair as the one file, so below
# the loop G14 is held to G4 in all three artifacts. (Until spec 006 its requiresLoad and divideBy named client rules
# of the other file; a requiresLoad now states its own load, judged over the run.)
# G13 is spec 001's US1: the same Server tab whatever tool drove the load. Its run is plain.jtl's samples as run
# data under a k6 run record (test-plans/run-data/S1), built by build-report with no jmeter -g, over G10's inputs:
# G4's client and server asserts and the goldens' CSV collected in-process. Below the loop it is held to G10: the
# same components, server asserts, states and verdicts, and the same JUnit, but for the run's tool.
# G11 is the only golden with CATALOGUE components: a postgres and a kafka component over E27's
# committed payload, each assert naming a catalogue metric, one overriding the catalogue's reducer.
# Every other server golden is custom, so how a catalogue assert reaches the wire - serverAsserts[]
# .metric, the catalogue's query, unit, reduce and across, the derived id that names its JUnit
# testcase, and the failure body's `metric:` line (events FAILs for it) - was pinned by nothing
# (Stage 6, the audit).
#
# G12 is E26's committed inputs: every state the Server tab has, and its 21-instance `many` series,
# capped to the 20 the page draws. With G4-G11 it feeds the third artifact below.
#
# Every case whose page carries server series also gets <id>.server.json: the page's chart data,
# summarised by canonicalise-artifact.py (each series' status, coverage, caps and judged numbers;
# each drawn instance's counts, first and last point, range and a hash of every shipped point).
# The .json and .xml are the verdicts; this is what the Server tab DRAWS, which only petstore's
# gitignored cmp.cjs compared before (6.10b). A case with no server series has no such file, and
# a baseline beside a page that lost its series is a FAIL.
# G10 is G4 with the CSV given straight to -g (P4): the exporter collects it in-process with the
# collector's own code, at the step G4's payload was collected at. Its server results must read as
# G4's - only the collection's identity (collectionId, collectedAt) may differ.
# The first G4 -- gate-mixed against a baseline JTL -- was removed after its first generation,
# because its artifacts differed from G2's only by the output path. The CI/CD JSON and the JUnit
# XML carry no comparison block at all; the comparison lives in the HTML, which this stage
# deliberately does not compare. A case that cannot fail for the reason it was added is worse
# than no case, so test-plans/goldens/baseline.jtl stays for whoever adds an HTML-aware golden
# later.
#
# This G4 is the server gates. Its client half is three rules, not gate-mixed's set: two load
# rules -- one that PASSes and one deliberately unreachable, so the server asserts naming it through
# requiresLoad land on LOAD_NOT_ACHIEVED -- plus gate-mixed's own checkout-p95-fails for a real
# measured breach. Its server half is a serverMetrics block over a
# committed CSV (server-metrics.csv, the --csv backend) and a committed payload collected against
# plain.jtl under the default title. Both are constants -- the payload's runId is plain.jtl's,
# its collectionId is whatever wir-collect stamped the day it was committed -- so the .json's
# serverGates[]/serverAsserts[] and the .xml's per-gate suites are constants too, and a diff means
# the evaluator, a reducer, a reason word or a wire name moved on an unedited file.
#
# G5-G8 declare server asserts and NO client rule, over the same recording and payload, because
# in G4 the client gate already FAILs and so decides every jq idiom on its own: the server half
# of test-plans/goldens/jq-gate.txt was run over no document where it mattered, and a wrong key,
# a deleted clause or an inverted failsBuild test all passed verify_jq_idioms (review of
# 961f11b). Each is a shape a server-only pipeline meets, and each is where one clause decides:
#   G5  a building gate FAILs                      serverStatus FAIL, no gate block
#   G7  a building gate PASSes with LOW_COVERAGE    a config error under a PASS word (its file sets the floor 0.9)
#   G8  G5's file, payload absent                   refused where a gate builds: one ERROR finding
# G8's payload path does not exist ON PURPOSE: a missing file is the refusal with the least
# machinery, and its published sentence names only the file, so the baseline is a constant.
#
# G9 is client rules only, each band pinned within a hundredth (or less) of plain.jtl's measured
# value, on it or just across it. Every other golden's nearest client actual is 24 from its band,
# so none of them could see a number written ON the band it breached (`"actual": 119.36` beside
# `"threshold": 119.36`) or a PASS printed on its fail band -- the cases where two decimals mislead.

mkdir -p "$EXPECTED_DIR"
rm -rf "$WORK_DIR"
mkdir -p "$WORK_DIR"

fail=0
accepted=0

for case in "${CASES[@]}"; do
    IFS='|' read -r id ann base payload extra input serverasserts results <<< "$case"
    out="$WORK_DIR/$id"
    # NOT created here, and nothing is written into it before JMeter runs: `-g -o` refuses a
    # directory that is not empty, so even the log has to live outside it. CLAUDE.md documents
    # the same trap for the publish lock file, which is why `rm -rf dir` beats `rm -rf dir/*`.
    log="$WORK_DIR/$id.jmeter.log"

    jtl="$GOLDEN_DIR/plain.jtl"
    case "$results" in
        "") ;;
        *.jtl)
            jtl="$GOLDEN_DIR/$results"
            if [[ ! -f "$jtl" ]]; then
                echo "[GOLDEN] $id: the results file '$results' is not in test-plans/goldens" >&2
                fail=1; continue
            fi ;;
        no-connect)
            # Connect is plain.jtl's last column and a number, so the last comma ends the row's other columns
            jtl="$WORK_DIR/$id.plain-no-connect.jtl"
            sed 's/,[^,]*$//' "$GOLDEN_DIR/plain.jtl" > "$jtl"
            if [[ "$(head -1 "$jtl")" != *",Latency,IdleTime" ]]; then
                echo "[GOLDEN] $id: plain.jtl's last column is no longer Connect, so no-connect cannot be made" >&2
                fail=1; continue
            fi ;;
        *) echo "[GOLDEN] $id: unknown results file '$results'" >&2; fail=1; continue ;;
    esac
    args=(-g "$jtl" -o "$out"
          -Jwebinsight.report.junit=true
          -Jwebinsight.report.failonerror=false
          -Jwebinsight.report.filename="$id-report.html")
    [[ "$ann"  != "-" ]] && args+=(-Jwebinsight.report.annotations="$GOLDEN_DIR/$ann")
    [[ "$base" != "-" ]] && args+=(-Jwebinsight.report.baseline="$GOLDEN_DIR/$base")
    [[ "$payload" != "-" ]] && args+=(-Jwebinsight.report.servermetrics="$GOLDEN_DIR/$payload")
    [[ -n "$serverasserts" ]] && args+=(-Jwebinsight.report.serverasserts="$GOLDEN_DIR/$serverasserts")
    [[ -n "$extra" ]] && args+=("$extra")

    echo "[GOLDEN] $id ..."
    if [[ -n "$input" && "$input" != "-" ]]; then
        # Run data: the report built with no JMeter (spec 001), the same settings given as --property
        jar="$(ls "$JMETER_HOME"/lib/ext/jmeter-web-insight-report-*.jar 2>/dev/null | head -1)"
        bargs=(build-report --run-data "$GOLDEN_DIR/$input" --out "$out"
               --property webinsight.report.junit=true
               --property webinsight.report.failonerror=false
               --property webinsight.report.filename="$id-report.html")
        [[ "$ann"  != "-" ]] && bargs+=(--annotations "$GOLDEN_DIR/$ann")
        [[ "$base" != "-" ]] && bargs+=(--baseline "$GOLDEN_DIR/$base")
        [[ "$payload" != "-" ]] && bargs+=(--servermetrics "$GOLDEN_DIR/$payload")
        [[ -n "$serverasserts" ]] && bargs+=(--serverasserts "$GOLDEN_DIR/$serverasserts")
        [[ -n "$extra" ]] && bargs+=(--property "${extra#-J}")
        java -jar "$jar" "${bargs[@]}" > "$log" 2>&1
    else
        # run_jmeter: a report generator temp folder of its own, as the release lanes run -g side by side
        run_jmeter "${args[@]}" > "$log" 2>&1
    fi
    rc=$?

    for ext in json xml; do
        produced="$out/$id-report.$ext"
        if [[ ! -f "$produced" ]]; then
            echo "[GOLDEN] $id: no .$ext was written (jmeter rc=$rc) — see $log" >&2
            fail=1
            continue
        fi
        expected="$EXPECTED_DIR/$id.$ext"
        actual="$WORK_DIR/$id.canonical.$ext"
        volatile=()
        [[ "$payload" == *.csv ]] && volatile=(--volatile-collection)
        "$PY" "$CANON" "$produced" "$actual" ${volatile[@]+"${volatile[@]}"} || { echo "[GOLDEN] $id: canonicalise failed" >&2; fail=1; continue; }

        if [[ $ACCEPT -eq 1 ]]; then
            cp "$actual" "$expected"
            accepted=$((accepted + 1))
            continue
        fi
        if [[ ! -f "$expected" ]]; then
            echo "[GOLDEN] $id.$ext has no baseline. Run: $0 --accept" >&2
            fail=1
            continue
        fi
        if ! diff -u "$expected" "$actual" > "$WORK_DIR/$id.$ext.diff"; then
            echo "[GOLDEN] $id.$ext CHANGED:" >&2
            head -40 "$WORK_DIR/$id.$ext.diff" >&2
            echo "[GOLDEN] full diff: $WORK_DIR/$id.$ext.diff" >&2
            echo "[GOLDEN] if this change is intended: $0 --accept" >&2
            fail=1
        fi
    done

    expected="$EXPECTED_DIR/$id.server.json"
    actual="$WORK_DIR/$id.canonical.server.json"
    rm -f "$actual"
    if [[ ! -f "$out/$id-report.html" ]]; then
        echo "[GOLDEN] $id: no .html was written (jmeter rc=$rc) — see $log" >&2
        fail=1
        continue
    fi
    "$PY" "$CANON" "$out/$id-report.html" "$actual" || { echo "[GOLDEN] $id: the page's server data could not be read" >&2; fail=1; continue; }
    if [[ $ACCEPT -eq 1 ]]; then
        if [[ -f "$actual" ]]; then
            cp "$actual" "$expected"
            accepted=$((accepted + 1))
        else
            rm -f "$expected"
        fi
        continue
    fi
    if [[ -f "$actual" && ! -f "$expected" ]]; then
        echo "[GOLDEN] $id.server.json has no baseline. Run: $0 --accept" >&2
        fail=1
    elif [[ ! -f "$actual" && -f "$expected" ]]; then
        echo "[GOLDEN] $id: the page carries no server series, and $id.server.json says it did" >&2
        fail=1
    elif [[ -f "$actual" ]] && ! diff -u "$expected" "$actual" > "$WORK_DIR/$id.server.diff"; then
        echo "[GOLDEN] $id.server.json CHANGED:" >&2
        head -40 "$WORK_DIR/$id.server.diff" >&2
        echo "[GOLDEN] full diff: $WORK_DIR/$id.server.diff" >&2
        echo "[GOLDEN] if this change is intended: $0 --accept" >&2
        fail=1
    fi
done

# G13 against G10 (spec 001, SC-003): another tool's run data over the same server data and asserts gives the same
# server half. The CI/CD JSON differs only by the run's tool (decision 12); the JUnit and the page's server data
# not at all. Each artifact names its own case (G10-report.html), so the case ids are set aside first.
if [[ $ACCEPT -eq 0 && $fail -eq 0 ]]; then
    if ! "$PY" - "$WORK_DIR" <<'PYEOF'
import json, sys, os
work = sys.argv[1]
def load(name):
    with open(os.path.join(work, name), encoding="utf-8") as f:
        return json.load(f)
def strip(node):
    if isinstance(node, dict):
        return {k: strip(v) for k, v in node.items() if k != "tool"}
    if isinstance(node, list):
        return [strip(v) for v in node]
    return node
def text(case, ext):
    return open(os.path.join(work, case + ".canonical." + ext), encoding="utf-8").read().replace(case + "-report", "ID-report")
problems = []
g10, g13 = json.loads(text("G10", "json")), json.loads(text("G13", "json"))
if g13.get("tool", {}).get("name") != "k6":
    problems.append("G13's JSON does not name the tool k6")
if "tool" in g10:
    problems.append("G10's JSON names a tool: a JMeter run's JSON must not (decision 12)")
if strip(g10) != strip(g13):
    problems.append("G13's CI/CD JSON differs from G10's beyond the run's tool")
for ext in ("xml", "server.json"):
    if text("G10", ext) != text("G13", ext):
        problems.append("G13." + ext + " differs from G10." + ext)
for p in problems:
    print("[GOLDEN] G13 against G10: " + p, file=sys.stderr)
sys.exit(1 if problems else 0)
PYEOF
    then
        fail=1
    else
        echo "[GOLDEN] G13 equals G10 but for the run's tool: one Server tab whatever drove the load"
    fi
fi

# G14 against G4 (spec 005): the server asserts in a file of their own judge exactly as in the annotations file.
# All three artifacts, the case ids set aside; nothing else may differ.
if [[ $ACCEPT -eq 0 && $fail -eq 0 ]]; then
    g14_differs=""
    for ext in json xml server.json; do
        sed 's/G4-report/ID-report/g' "$WORK_DIR/G4.canonical.$ext" > "$WORK_DIR/G4.as-id.$ext"
        sed 's/G14-report/ID-report/g' "$WORK_DIR/G14.canonical.$ext" > "$WORK_DIR/G14.as-id.$ext"
        if ! diff -u "$WORK_DIR/G4.as-id.$ext" "$WORK_DIR/G14.as-id.$ext" > "$WORK_DIR/G14-vs-G4.$ext.diff"; then
            g14_differs="$g14_differs G14.$ext"
            head -40 "$WORK_DIR/G14-vs-G4.$ext.diff" >&2
        fi
    done
    if [[ -n "$g14_differs" ]]; then
        echo "[GOLDEN] G14 against G4: differs from G4 in$g14_differs - two files must judge as the one they split" >&2
        fail=1
    else
        echo "[GOLDEN] G14 equals G4: the server asserts file reads as the annotations file's own block"
    fi
fi

# G16 against G14 (A29): an old serverMetrics block left in the annotations file changes nothing the run judges.
if [[ $ACCEPT -eq 0 && $fail -eq 0 ]]; then
    g16_differs=""
    for ext in json xml server.json; do
        sed 's/G14-report/ID-report/g' "$WORK_DIR/G14.canonical.$ext" > "$WORK_DIR/G14.as-id16.$ext"
        sed 's/G16-report/ID-report/g' "$WORK_DIR/G16.canonical.$ext" > "$WORK_DIR/G16.as-id.$ext"
        if ! diff -u "$WORK_DIR/G14.as-id16.$ext" "$WORK_DIR/G16.as-id.$ext" > "$WORK_DIR/G16-vs-G14.$ext.diff"; then
            g16_differs="$g16_differs G16.$ext"
            head -40 "$WORK_DIR/G16-vs-G14.$ext.diff" >&2
        fi
    done
    if [[ -n "$g16_differs" ]]; then
        echo "[GOLDEN] G16 against G14: differs from G14 in$g16_differs - the old block was read; the server file must win" >&2
        fail=1
    else
        echo "[GOLDEN] G16 equals G14: a server block left in the annotations file is not read"
    fi
fi

if [[ $ACCEPT -eq 1 ]]; then
    echo "[GOLDEN] accepted $accepted baseline(s) into test-plans/goldens/expected/"
    echo "[GOLDEN] commit them WITH the change that caused them, and say which in the message."
    # exit $fail, not 0: a case that crashed above set fail=1 and contributed nothing to
    # $accepted, so an unconditional 0 here reported a PARTIAL baseline set as a clean
    # accept — the stderr said otherwise, but nothing reading $? could tell.
    [[ $fail -eq 0 ]] || echo "[GOLDEN] FAIL: some artifacts did not regenerate — the accepted set is partial." >&2
    exit $fail
fi

# Accepting must be a deliberate act, never a side effect of a green run. A dirty baseline
# beside a passing stage means someone regenerated and did not look.
# `git status --porcelain`, not `git diff`: diff cannot see an untracked file by definition, so
# a baseline accepted for a case that never had one passed green while uncommitted -- and a new
# case is exactly when a reviewer most needs to be told the baseline is unreviewed. M4's G4 was
# the first time that path was ever taken.
if git -C "$PROJECT_DIR" rev-parse --git-dir >/dev/null 2>&1; then
    if [[ $fail -eq 0 && -n "$(git -C "$PROJECT_DIR" status --porcelain -- test-plans/goldens/expected)" ]]; then
        echo "[GOLDEN] FAIL: the stage passes but expected/ is dirty in the working tree." >&2
        echo "         That means the baselines were regenerated rather than the code fixed." >&2
        git -C "$PROJECT_DIR" status --porcelain -- test-plans/goldens/expected >&2
        fail=1
    fi
fi

if [[ $fail -eq 0 ]]; then
    echo "[GOLDEN] PASS — ${#CASES[@]} artifact sets unchanged"
else
    echo "[GOLDEN] FAIL" >&2
fi
exit $fail
