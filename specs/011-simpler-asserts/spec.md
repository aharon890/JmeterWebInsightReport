# Feature Specification: Simpler asserts: one true status per assert

**Feature Branch**: `feat/011-simpler-asserts` (from `main` at 5.0.0, 13e1e57)

**Created**: 2026-12-12

**Status**: spec, plan and tasks written 2026-12-12; analyze applied the same day (the count line names disabled,
G19, and three behaviour changes listed below). The decisions are the owner's, taken on the workbook's before/after page
(`tmp/simpler-asserts/plan.md` in the jPlugins workbook, mock-ups at https://claude.ai/artifact/VUwPDgM1G8S7BpCxUMmXky,
boards 1, 6, 7 and 8). The owner said "yes" to building this spec the same day. perf hub's half is its spec 027, built
after this one and pinned to the release this spec makes.

**Input**: the owner, 2026-12-11: "the whole refactoring was meant to simplify the flow and present 1 source of truth,
but somehow it became overengeniered ... way too many statuses and errors which do not help to understand the
performance picture"; "status should be 1 true status per assert"; "i do not want component's verdict in WIR in
summary . leave this to detailed view , not summary". 2026-12-12: "i want the statuses to reflect real status".
Decision S1, 2026-12-12 (option 1): "Four words in both tools: a row that decided nothing reads NOT JUDGED, with WIR's
reason as a sentence under it."

## Why

A reader of the report meets, for one assert, PASS, WARN, FAIL, DISABLED and three words for "no verdict" (NO DATA,
ERROR, SKIPPED, spec 008), and in the header a component's name with counts ("SERVER · GATEWAY, ALL ROUTES (NO
ACTUATOR) WARN · 1 WARN · 9 PASS"). Across 77 judged runs on the owner's perf hub the results were PASS 3,156, WARN 34,
FAIL 7, NO DATA 5, DISABLED 6, ERROR 0, SKIPPED 0: three words carry the picture. Datadog's monitors and Grafana's
alert list show one state per check and put the reason in the detail; a JUnit report counts failed and skipped, not
why (constitution II: follow the standard tools).

And one status is wrong today: a run that declared client rules, none of which could be judged, writes the JSON's
top-level `status` as `UNKNOWN`, the word for a run with no client rule at all, so perf hub shows it as "No asserts".
`gate.status` in the same file already says `NOT_EVALUATED`.

## The four words

| The page and the console say | When |
|---|---|
| **PASS** | judged, inside its bands |
| **WARN** | judged, past its warn band and not its fail band ("passed, with warnings") |
| **FAIL** | judged, past its fail band |
| **NOT JUDGED** | decided nothing, for any of the eight reasons; the reason's sentence stays under the row |

DISABLED stays the word for an assert the file switched off: it is not a result of the run.

## User stories

### US1: the header says each side's verdict, and nothing else (P1)

A tester opens a report. The header reads `ASSERTS <verdict>` and `SERVER <verdict>`: PASS, WARN, FAIL or NOT JUDGED.
No component is named there and nothing is counted there.

**Acceptance**: on every fixture with server asserts (E26, E27, E28 and its interim and refused pages, E29, E30, the
goldens' pages), the server chip's text is `SERVER ` and one of the four words. The interim report (nothing collected
yet) and a refused payload read `SERVER NOT JUDGED`; the chip's tooltip and the Server tab say why.

### US2: the Summary's server card is one line and what needs looking at (P1)

The Summary tab's server card shows the server verdict, one line of counts ("34 server asserts: 32 passed, 2 warned"),
and the list of asserts that need looking at, as today. The per-component chips are not on the Summary; they stay on
the Server tab.

**Acceptance**: on E26 the card holds the verdict, one count line whose numbers equal `serverAsserts[]` in the JSON, and
the "Needs looking at" list; no component chip.

### US3: one word for "no verdict" on both tabs, with the reason under it (P1)

Each assert that decided nothing shows NOT JUDGED where a verdict would be, on the Asserts tab and the Server tab, with
the sentence that says exactly why under it. The status chips and filters read FAIL, WARN, NOT JUDGED, PASS, DISABLED.
The Server tab's box "N server asserts were not judged" counts every NOT JUDGED row. The console's count lines read
"2 not judged".

**Acceptance**: on E25 (every client state) and E26 (every server state) every row that decided nothing reads NOT
JUDGED with its sentence; no page shows NO DATA, ERROR or SKIPPED as an assert's or a side's word.

### US4: the JSON tells "rules declared, none judged" apart from "no rules" (P1)

A pipeline or perf hub reads `web-insight-report.json`. When the run declared client rules and none was judged, the
top-level `status` is `NOT_EVALUATED`, the word `gate.status` and `serverStatus` already use. `UNKNOWN` stays for a run
with no client rule.

**Acceptance**: a unit test with rules declared and none judged reads `NOT_EVALUATED` (red before the fix); every
golden keeps its `status`.

## Requirements

- **FR-001** The header's server chip reads `SERVER ` and the side's verdict word; the interim and refused states read
  `SERVER NOT JUDGED`, the state named in the chip's tooltip. The client badge reads `ASSERTS NOT JUDGED` where its gate
  judged nothing.
- **FR-002** The Summary's server card: the verdict, one count line ("N server asserts: a passed, b warned, c failed, d
  not judged, e disabled", zero parts left out, in the console's order), and "Needs looking at"; no component chips.
- **FR-003** On both tabs, a not-judged row's status word is NOT JUDGED and its reason's sentence stays under it; the
  status chips, filters and sort read FAIL, WARN, NOT JUDGED, PASS, DISABLED; one CSS look for NOT JUDGED (the muted
  grey of a skipped test).
- **FR-004** The console's count lines say "N not judged"; where reasons are listed, the reasons stay.
- **FR-005** The JSON's top-level `status` is `NOT_EVALUATED` when client rules were declared and none was judged.
- **FR-006** Unchanged: how either side is judged; every other key and value of the JSON, `notJudged` and
  `notJudgedGroup` included (released in 5.0.0; a pipeline may read them); JUnit; the exit codes; `failonerror`,
  `server.failonerror`, `strict`; the page's two editing states (NEEDS RE-COLLECTION, NOT RE-JUDGED).

## What behaves differently

- The header: one word per side, no component name, no counts.
- The Summary: the server card's component chips go; one count line comes.
- The page and the console: NOT JUDGED instead of NO DATA, ERROR and SKIPPED. Rows that matched nothing or were
  skipped now sort above PASS with the other NOT JUDGED rows (they sat below it). The Asserts toolbar drops its "(could
  not run)" hint; the row's reason says it.
- The client badge reads ASSERTS NOT JUDGED where client rules were declared and none was judged, also beside judged
  server asserts (it read SERVER ASSERTS ONLY there).
- The JSON: `status` reads `NOT_EVALUATED` instead of `UNKNOWN` for "rules declared, none judged". A pipeline that tested
  `.status == "UNKNOWN"` for that case reads the new word (release notes say so). Nothing else in the JSON.
- Nothing else: verdicts, exit codes, JUnit, strict, the jq gate lines.

## Success criteria

- **SC-001** Red-first tests for each change: the header chip's text, the card's line, the one word and its sort and
  count, the console's count line, the JSON's `status`.
- **SC-002** No existing JSON or JUnit golden moves (none has "rules declared, none judged"); a new golden, G19, pins
  `NOT_EVALUATED` on the `-g` path. The page summaries `<id>.server.json` move only where they hold a word this spec
  changes.
- **SC-003** Screenshots for the owner, Light theme: the header and Summary of E26, the Asserts tab of E25, the Server
  tab of E26, before and after.
- **SC-004** `mvn test`, the js-unit tests and the full regression (`./test-plans/scripts/run-regression.sh`) green,
  reported as counts; `check-deploy-freshness.sh` quiet.

## Assumptions

- perf hub (its spec 027) reads `status`, `serverStatus` and each assert's `status` and stops reading the reason and the
  group; it shows "No asserts" only for `UNKNOWN`.
- Release 5.1.0: the JSON gains no key and loses none; one value changes meaning for one case.

<!-- made with love for performance testing -->
