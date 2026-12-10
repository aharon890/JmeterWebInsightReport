# Tasks: spec 007 (server asserts are judged on whatever data there is)

The owner's go and names: 2026-12-10 (workbook plan N15). Red first in every task that adds a
test: run it on the old code, see it fail for the right reason, then change the code.

## Stage 1: the count

- [x] T001 Red: `server-parity-vectors.json` cases for every rule of the spec (spacing from 3 points, not from 2, not
      from a jittered export; the grid against the judged time's edges; the hole at the start, middle and end; the
      floor absent, 0, set, and set with no readable spacing; a not-judged row's number; a thinned series' figures).
      `ServerParityTest` and `server-parity.test.js` fail on them.
- [x] T002 Red: `CoverageTest` for `Coverage.readableSpacingMillis` and `Coverage.over` (a grid not on the run's first
      second, a point just outside each edge, several instances, one and two points, jitter).
- [x] T003 `Coverage.readableSpacingMillis` (2 equal gaps, at least half) and `Coverage.over` -> `DataFigures`;
      `CsvSource.intervalOfAll` calls the first (`MIN_STEP_REPEATS` goes). T002 green.

## Stage 2: the collector writes what it found

- [x] T004 Red: `CollectPureTest`/`SourcesAndCollectorTest`/`CsvSourceTest` cases: no `insufficient` written; a step
      read from 3 rows is adopted; `stepFrom` written (`given`, `asked`, `measured`, `assumed`).
- [x] T005 `Collector` without `statusFor` and the floor; `series.coverage` by the one count over the collected
      window; `sources[].stepFrom` (not in `collectionId`); `WirCollect.measureCsv` without the 10-points rule, its
      console lines (spec FR-010). `CollectionStatus.INSUFFICIENT` read, mapped to no reason.
- [x] T006 Re-collect E26's, E27's and the goldens' committed data files with each README's command;
      `WirCollectTest.theCommittedPayloadsAreWhatTodaysCollectorWritesFromTheirCsv` green.

## Stage 3: the judge

- [x] T007 Red: `GenericJudgingScenariosTest`, the spec's seventeen scenarios through the real collector and judge
      (inputs built in the test as the workbook experiment's `run-experiment.mjs` builds them), held to the "After"
      column. 01 to 11 fail as the experiment recorded; 12 to 17 checked against today's rules when first run.
- [x] T008 `ServerMetricsConfig`/`ServerMetricsMapper`: no default floor; 0 = none; a bad value warns and sets none.
- [x] T009 `ServerKpiEvaluator`: the row's spacing (given, own series, asked, not known), `Coverage.over` over the
      judged window, the floor at judging (both sentences), the number of a not-judged row, `pointsJudged` from the
      figures; `KpiResult` carries the figures; every reader that took a number to mean judged reads the status
      (listed by grep, one test each). T001 (Java side) and T007 green.

## Stage 4: what the run writes

- [x] T010 Red: `CiCdJsonSerializerTest`, `JunitXmlWriterTest`, `ServerMetricsPayloadWriterTest` for the new keys
      (after `criteria`), the JUnit words, a not-judged `actual`, a thinned series' figures.
- [x] T011 The three writers. `G7` and `E26` files gain `"coverageFloor": 0.9`; new golden **G17** (G7's data, no
      floor: judged, the hole named) in `run-goldens.sh`; every moved golden re-accepted and committed with the reason
      per golden; `selftest_jq_idioms` and `jq-gate.test.js` green.

## Stage 5: the page

- [x] T012 `WIR.serverKpis`: the same count, the floor at judging, the not-judged number, the figures on the board and
      in the row detail in JUnit's words; no page default floor; the Collection panel's opening rule. T001 (page side)
      green; `server-parity.spec.ts` green.
- [x] T013 The page unit tests and browser tests the plan lists, each change explained; E28's cases walked one by one.
- [x] T014 Scenario 01 end to end through `build-report` as a config scenario (C48): the JSON, JUnit and the page's
      chart data agree.

## Stage 6: docs and gates

- [x] T015 Docs: Tutorials 10, 11, 13 (the "three points says little" line), 14, 15, 16 (the default of `--step`),
      FEATURES (the 10-points rule), Instructions (C48, G17), README, the schema and its published copy, `CLAUDE.md`
      (D28, decision 12, the LOW COVERAGE sentences). The release notes list (spec) kept for M1.
- [x] T016 Revision 4.9.0; build and deploy; `check-deploy-freshness.sh`; `mvn test`, js-unit, sanity, full
      `run-regression.sh`, counts against the baseline; commit, push, pull request stacked on #67 (security: the scan
      runs when it targets `main`).

## Stage 7: the proof on runs (with perf hub spec 024)

- [x] T017 The workbook experiment again with the 4.9.0 jar (its 2026-12-10 results kept aside first); the seventeen
      scenarios' table with what WIR really said.
- [x] T018 perf hub's saved runs built again offline (`jmeter -g` over each run's saved files in a tmp folder, as
      iteration 12 did; perf hub cannot read a saved run's asserts again), with no new load: petstore SMOKE #1051, tails-mixed #1006, petstore LOAD
      #1025, against the spec's predictions. Screenshots (before/after) in `tmp/project-convention/part-2-screens/`.
- [x] T019 After asking the owner: one petstore-browse SMOKE with JMeter and one with k6 on the second perf hub, with
      the test beds' files changed (their `coverageFloor` lines removed), and one more JMeter SMOKE with
      `webinsight.report.server.minimumpoints` above its points (perf hub spec 024's live proof).

## Build notes (2026-12-10)

- Stages 1-5 are commit 79e0232. The first full regression on it: R01-R04, R06-R08 PASS; R05 1291 passed, 13 failed.
  Nine specs pinned the words before spec 007 (server-board, server-editor, server-fixtures, server-tab F17) and were
  brought to the new words, each change explained in the spec; one was a real bug, fixed in report.js: a page-side
  series with no shipped figures (the capped series path) read `figures.points` of null in `evaluateOne`
  (server-parity E26), now `pageFigures`; two were `newPage` timeouts under load (tool-tab K2, whole-run-totals E05).
- T014 is C48 (`test-plans/scripts/c48-scenario-01.js`, in `run-config-tests.sh`): red on the 4.8.2 jar (all four
  NOT_JUDGED, coverage 1% of the collected window), green on 4.9.0.
- T015: Tutorials 10, 11, 13, 14, 15, 16, FEATURES, Instructions (C48, G17), README and CLAUDE.md say the new rule;
  docs-links 292 PASS. The release notes list stays in the spec for M1.
- E28's box now counts 4 not-judged asserts, not 5: blank values are NO VALUE, which the box does not count.
- T016: ac271c8 pushed, PR #68 on #67, not merged. Regression on ac271c8: R01-R04, R06-R08 PASS; R05 1303 of 1304, the one
  a `newPage` timeout under load (alone 1/1, then `--browser-tests-only` 1304/1304). Java core 840 / plugin 1214 run, 0
  failed; js-unit 1064; goldens 16 sets unchanged; deploy fresh.
- Stage 7 found the board's Coverage cell broke "100% (3 of 3)" as "100% (3 of" over "3)": 831ce8b puts the count on
  its own line (column 110px from 1240px up; SF24 holds it at 1440 and 1024). Full regression on 831ce8b: 8 of 8 PASS,
  R05 1304/1304. Pushed to #68.
- T017: all seventeen scenarios with 4.9.0 match the spec's "After" column; 12 to 17 run with 4.8.2 too match its
  "Today" column (workbook `tmp/project-convention/generic-judging-experiment/table-17.md`).
- T018: #1051 34 judged (32 PASS, 2 WARN; the 6 LOW COVERAGE ones on 2 points), #1006 NOT_EVALUATED -> PASS (10 LOW
  COVERAGE judged; 1 NO_MATCH as before), #1025 unchanged (34 PASS on 10 points): the plan's predictions.
- T019 (perf hub 18081, WIR 4.9.0 LOCAL_BUILD c2bad623, petstore 8ba1ef2): JMeter #1053 (client FAIL: browse-pets p95
  1278 ms on a cluster idle for 3 hours, k6 right after passed), k6 #1054, JMeter #1055 with minimumpoints=4: 33
  TOO_FEW_POINTS with their numbers. One NO_MATCH in all three: orders-api requests.rate has no series on a cluster
  whose orders service had no request since its restart (the export's `unexpectedEmpty`; a test bed finding).
