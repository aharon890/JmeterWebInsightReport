#!/usr/bin/env bash
# =============================================================================
#  What scenarios does this project actually run?
#
#  Read from the runners themselves, every time. There is no stored list.
#
#  There used to be one — a spreadsheet of 127 rows kept outside version control,
#  with Expected and Verdict columns filled in by hand. It drifted, silently and
#  badly: 43 rows claimed scenarios no runner executed, and 24 scenarios the
#  runners execute appeared nowhere in it. That is the same failure the fixture
#  lists have a verifier for, and the same reason this repo refuses to write test
#  counts into its documentation — a hand-maintained copy of something executable
#  is wrong within a month and looks authoritative the whole time.
#
#  So this generates rather than stores. It cannot drift, because there is
#  nothing for it to drift from.
#
#  The scenarios that were designed before any runner recorded them could not be
#  derived this way; they were kept in docs/TEST-COVERAGE-GAPS.md § 13, and every
#  one of them is recorded by a runner now (pull request #84). A scenario designed
#  from now on goes to the maintainer's test-coverage map, not to a list here.
#
#  Usage:
#    ./scripts/list-scenarios.sh            # grouped by runner, for reading
#    ./scripts/list-scenarios.sh --csv      # ID,Runner,Description, for a spreadsheet
#    ./scripts/list-scenarios.sh --count    # just the number
# =============================================================================
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RUNNERS="$ROOT/test-plans/scripts"

MODE="${1:---text}"

# One row per `record <ID> "<name>" ...` call, and per call of a runner's own helper that
# records on the id and name it is handed — `assert_title T01 "Default title" ...`,
# `run_test E01 "Happy Path Smoke" ...`, `run_docker_test E16 "Docker Basic Test" ...`. The
# ID and the human name are both arguments there too, so the runner is already carrying
# everything this needs — which is the whole argument for reading them instead of keeping a
# second list. Reading `record` alone missed every row a helper records: the title runner's
# T01-T14, T17, T18, T20 and T24 ran in every release and were listed as never automated.
#
# A helper call is any command word followed by an id and a LITERAL quoted name, in either
# quotes; an argument in double quotes that starts with $ (`run_case T01 "$BLANK_JMX"`) is a
# path or a variable, not a name, and is not read as one. The call may follow a condition on
# its line (`wanted E16 && run_docker_test E16 "Docker Basic Test" ...`), and a line that ends
# in a backslash is read with the next. An id or a name that stands in a variable cannot be read
# here: js-unit/list-scenarios.test.js fails on such a call and names its line.
emit_rows() {
    local file base tab=$'\t'   # sed on macOS writes a \t of its replacement as the letter t
    local id="[\"']?[A-Z]+[0-9]+[a-z]?[\"']?" name="(\"([^\"\\$]|\\\\.)([^\"\\]|\\\\.)*\"|'[^']+')"
    for file in "$RUNNERS"/run-*.sh; do
        [[ -f "$file" ]] || continue
        base="$(basename "$file")"
        # record E24 "Minimal Data" PASS   |   record "C19" "Output dir is a file" ...
        # assert_title T01 "Default title" "$D" ...   |   run_test E01 "Happy Path Smoke" ...
        awk '/^[[:space:]]*#/ { next }
             { while (/\\$/ && (getline more) > 0 && more !~ /^[[:space:]]*#/) { sub(/\\$/, ""); $0 = $0 more } print }' "$file" \
            | grep -oE "(^|&&|;)[[:space:]]*[a-z_][a-z0-9_]*[[:space:]]+$id[[:space:]]+$name" \
            | sed -E 's/^(&&|;)?[[:space:]]*//' \
            | grep -vE '^(echo|printf)[[:space:]]' \
            | sed -E -e '/"$/s/\\(["\\$`])/\1/g' \
                -e "s/^[a-z_][a-z0-9_]*[[:space:]]+[\"']?([A-Z]+[0-9]+[a-z]?)[\"']?[[:space:]]+[\"'](.*)[\"']\$/\\1$tab\\2/" \
            | while IFS=$'\t' read -r scenario title; do
                  printf '%s\t%s\t%s\n' "$scenario" "$base" "$title"
              done
    done
}

# One row per runner and ID: a scenario recorded twice in one runner (a second assertion on
# the same ID) is one scenario, not two, under the name it is recorded by first. An ID two
# runners use is two scenarios, one of each (the family runners' C01-C08 and E01-E07).
ROWS="$(emit_rows | awk -F'\t' '!seen[$1 FS $2]++' | sort -t$'\t' -k1,1 -k2,2)"

case "$MODE" in
    --count)
        printf '%s\n' "$ROWS" | grep -c . || true
        ;;
    --csv)
        echo 'ID,Runner,Description'
        printf '%s\n' "$ROWS" | while IFS=$'\t' read -r id runner name; do
            [[ -z "$id" ]] && continue
            printf '"%s","%s","%s"\n' "$id" "$runner" "${name//\"/\"\"}"
        done
        ;;
    *)
        printf '%s\n' "$ROWS" | sort -t$'\t' -k2,2 -k1,1 | awk -F'\t' '
            $2 != last { if (last != "") print ""; print "  " $2; last = $2 }
            { printf "    %-6s %s\n", $1, $3 }
        '
        echo ""
        echo "  $(printf '%s\n' "$ROWS" | grep -c .) scenarios across $(printf '%s\n' "$ROWS" | awk -F'\t' '{print $2}' | sort -u | grep -c .) runners"
        echo ""
        echo "  Every scenario docs/TEST-COVERAGE-GAPS.md § 13 designed is among these (§ 13 names each one's id)."
        ;;
esac
