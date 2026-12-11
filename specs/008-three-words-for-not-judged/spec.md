# Feature Specification: Three words for "no verdict": NO DATA, ERROR, SKIPPED

**Feature Branch**: `feat/008-three-words-for-not-judged` (stacked on `feat/007-judge-whatever-server-data`)

**Created**: 2026-12-11

**Status**: spec written 2026-12-11, iteration 16 (G2) of the workspace's one-convention plan, Part 2
(`tmp/project-convention/plan.md` in the jPlugins workbook, section "Iteration 16 (G2)"). The words are the owner's
decision G2 (2026-12-10, option 1). Built with the recommended answers to the plan's open questions; those are shown to
the owner with screenshots before the pull request, and a different answer is a rename, not a redesign.

**Input**: the owner, 2026-12-10: "i think today we have too many statuses for not judged". Decision G2, the same day:
"Three words in both tools: NO DATA, ERROR, SKIPPED. The exact reason stays as the sentence under the row."

## Why

Besides PASS, WARN, FAIL and DISABLED, a reader of the report meets eight more words for "this assert has no
verdict": UNMATCHED, NOT MEASURABLE (NO VALUE), INVALID, SOURCE FAILED, LOW COVERAGE, LOAD NOT ACHIEVED, TOO FEW POINTS,
and NOT EVALUATED for a component or a run. They answer one question, "why no verdict?", at a level of detail the
reader needs only after the first look. The standard tools keep that first look short: Grafana's alert rules show
"No data" and "Error" as states of their own, and Jenkins counts skipped tests apart from failed ones (constitution II:
follow the standard tools).

## The groups

One definition, in `NotJudged` (the enum that already names the eight reasons once):

| Reason (wire name, unchanged) | Group | The sentence under the row keeps saying |
|---|---|---|
| NO_MATCH | **NO DATA** | nothing in the data answers for this assert |
| NO_VALUE | **NO DATA** | no point inside the judged time |
| INVALID_RULE | **ERROR** | what is wrong in the file |
| SOURCE_FAILED | **ERROR** | what the source answered |
| LOAD_NOT_ACHIEVED | **SKIPPED** | the load measured and the load asked for |
| TOO_FEW_POINTS | **SKIPPED** | the points found and the minimum asked for |
| LOW_COVERAGE | **SKIPPED** | the coverage found and the minimum asked for |
| DISABLED | DISABLED (its own word, as today) | unchanged |

A component or a run where nothing was judged reads **NOT JUDGED** (today NOT EVALUATED on the page), with how many
were no data, error and skipped. The Server tab's header chip: no server data given reads **NO DATA**, refused server
data reads **ERROR**.

## User stories

### US1: the reader sees one of three words, and the reason under it (P1)

A tester opens a report whose asserts were not all judged. Each such row shows NO DATA, ERROR or SKIPPED where a
verdict would be, and the sentence that says exactly why under it, on both tabs (Asserts and Server).

**Acceptance**: on the pages that show every state (E25 client, E26 server), every not-judged row shows its group's
word and its sentence; no page shows UNMATCHED, NOT MEASURABLE, INVALID, SOURCE FAILED, LOW COVERAGE, LOAD NOT ACHIEVED,
TOO FEW POINTS or NOT EVALUATED as a verdict word.

### US2: programs that read the JSON keep working, and can read the group (P1)

A pipeline reads `web-insight-report.json`. Every key and value it reads today is still there (`notJudged` with the
eight codes, every count of the `notJudged{}` blocks, `NOT_JUDGED` and `NOT_EVALUATED` as status values). Each assert
that has a `notJudged` reason also has `notJudgedGroup`: `NO_DATA`, `ERROR`, `SKIPPED` or `DISABLED`.

**Acceptance**: the JSON goldens change by the new field only; any other difference is a bug.

### US3: the console and the documents use the same words (P2)

The console's count line and the documents name the groups ("2 error, 1 no data"), with the reasons as detail where
they are listed.

## Requirements

- **FR-001** `NotJudged.group()`: an exhaustive switch (no default arm, as `countKey()` and `label()`), giving the
  group of every reason as in the table. The page's script mirrors it, and the shared vectors hold both.
- **FR-002** The JSON: `notJudgedGroup` beside every `notJudged` (client rules, server asserts, the gate payload).
  Nothing else in the JSON changes.
- **FR-003** The page: a not-judged row's status is its group's word; the reason's sentence stays under it. A
  component or run with nothing judged reads NOT JUDGED with the three counts. The header chip reads NO DATA (no
  server data given) or ERROR (refused).
- **FR-004** The console's count line uses the group words. The reason labels stay where reasons are listed.
- **FR-005** Unchanged: how either side is judged, the `strict` setting, `failonerror`, the exit code and the JUnit
  file (INVALID_RULE and SOURCE_FAILED stay failures, the rest skipped). The documents say once that LOW COVERAGE reads
  SKIPPED and that `strict` still treats it as a check that never ran.
- **FR-006** The two states of the page's own editing (NEEDS RE-COLLECTION, NOT RE-JUDGED) keep their words: they
  describe the page's draft, not the run (recommended answer to the plan's question 4).

## What behaves differently

- On the page and in the console: three words instead of eight; NOT JUDGED instead of NOT EVALUATED where nothing was
  judged.
- In the JSON: one more field per not-judged assert. Nothing else.
- Nothing else: verdicts, exit codes, JUnit, strict.

## Success criteria

- **SC-001** A vector for the group of every reason passes in Java and in the page's script, red first.
- **SC-002** The JSON goldens differ from today's by `notJudgedGroup` only; the JUnit goldens do not move.
- **SC-003** E25 and E26 show the three words with their sentences (screenshots for the owner, light and dark).
- **SC-004** The full regression (`./test-plans/scripts/run-regression.sh`) is green.

## Open answers (recommended, built, shown to the owner before the pull request)

1. The JSON field's name: `notJudgedGroup`, values `NO_DATA`, `ERROR`, `SKIPPED`, `DISABLED`.
2. The look of the three words on the page: the standard tools' (Grafana's grey "No data", red-orange "Error";
   Jenkins' grey "skipped"), shown in screenshots.
3. The two editing states keep their words (FR-006).
4. Found in the screenshots (2026-12-11): the Server tab's line "N server asserts were not judged" counts the
   configuration and collection errors and NO_MATCH (`problemsHtml`, older than this spec), so it leaves out NO_VALUE,
   which now reads NO DATA, and the SKIPPED reasons of the load and the points, while it counts LOW_COVERAGE (SKIPPED,
   fatal under `server.failonerror`). E26 reads "4" above 2 ERROR, 1 NO DATA and 2 SKIPPED rows. Recommended: the number
   counts every NO DATA and ERROR and names the SKIPPED ones after it; the `server.failonerror` note keeps naming what it
   makes fatal. Asked of the owner.

**Answered 2026-12-11** (review page with screenshots; verbatim in the workbook's `tmp/wider-testing/answers-2026-12-11.md`):
question 4, "Count as the words do". On the rest the owner asked for a plan to simplify: "i do not want component's
verdict in WIR in summary . leave this to detailed view , not summary"; "the whole refactoring was meant to simplify the
flow and present 1 source of truth , but somehow it became overengeniered"; "perf hub and WIR are separate". Nothing
more is built here until that plan is approved; question 4 is folded into it.

**Later the same day the owner set that plan aside:** "just return to original plan, finish it , get it done . i want
to test it as a whole instead of patches ... do it according to the original plan, test it ... then give it to me
straight". So the words stay as built, and question 4 is built: the Server tab's box counts every ERROR and NO DATA
row and names the SKIPPED ones after the number (T010). The simplify feedback is kept in the workbook's
`tmp/simpler-asserts/plan.md` for later.

## Assumptions

- perf hub (its spec 026) keeps the group WIR gives, never works it out from the codes; a run from before has no group
  and keeps NOT JUDGED with its sentence.

<!-- made with love for performance testing -->
