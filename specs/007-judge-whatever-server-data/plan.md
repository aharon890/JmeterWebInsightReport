# Plan: spec 007 (server asserts are judged on whatever data there is)

Spec: `spec.md`. Branch `feat/007-judge-whatever-server-data`, stacked on `feat/006-asserts-for-perf-hub` (PR #67), with
its own pull request so #67 stays as tested. Revision 4.8.3 -> **4.9.0**: the defaults of judging change, so a jar built
from this branch is told apart from 4.8.x at a glance (the release number itself is decided at M1).

## Today (commit 326078e)

Paths: `core/` = `jmeter-report-core/src/main/java/com/jmeterwebinsightreport/core/servermetrics/`,
`plugin/` = `jmeter-web-insight-report/src/main/java/com/jmeterwebinsightreport/`, `report.js` =
`jmeter-web-insight-report/src/main/resources/static/js/report.js`.

- **Coverage** (`core/collect/Coverage.java`): `of(instances, window, step)` = distinct slots holding a point over
  `window.duration / step + 1` slots counted from the window's start; `longestGap` names the longest run of 2+ empty
  slots; `spacingMillis` = the most common gap over every instance (`pooledSpacingCounts`), with no floor.
- **The collector** (`core/collect/Collector.java`): per series, `Coverage.of` over the **run window** at the
  source's step, then `statusFor(coverage, config.coverageFloor())` writes `insufficient` below the floor (lines
  231-237 and 519-521). The data file's `sources[].stepMillis` is the step used.
- **The floor** defaults to 0.9 (`core/ServerMetricsConfig.java` `DEFAULT_COVERAGE_FLOOR`, read in
  `plugin/report/annotation/ServerMetricsMapper.java`, the schema's `"default": 0.9` and its published copy, and the
  page's own default in `report.js`).
- **A CSV's spacing** (`core/collect/CsvSource.java`): `intervalOfAll` takes `pooledSpacingCounts` and refuses unless
  the most common gap repeats `MIN_STEP_REPEATS` (3) times and is at least half of the gaps; `measuredStepMillis`
  takes the widest over the series the asserts read. `plugin/WirCollect.measureCsv` drops a measured step coarser than
  15 s that leaves fewer than `MIN_MEASURED_POINTS` (10) points in the run.
- **The judge** (`core/ServerKpiEvaluator.evaluateOne`): disabled, invalid rule, load not reached (`loadBlocks`), no
  series, the series' stored status (`insufficient` -> LOW_COVERAGE, `collectionDetail` says "below the floor"),
  `sustainedFor` whole steps, `pointsJudged` (slots of the judged window at the source's step) and the minimum
  points, then `reduce` and `judge`. Every not-judged result returns before `reduce`, so it has no number.
  `coverage` reported is the series' stored one (the collected window, D28).
- **Writers**: `plugin/report/template/CiCdJsonSerializer` (`serverAsserts[]`: ... `actual`, `coverage`,
  `pointsJudged`, `instances`, bands, `breached`, `criteria`), `JunitXmlWriter` (`points:`, `coverage:` lines),
  `ServerMetricsPayloadWriter` (the page's chart data, `judgedActuals` for a thinned series).
- **The page** (`WIR.serverKpis` in `report.js`): `judgedWindow`, `rowsFor`, `rowDisplay`, `collectionDetail` (the
  "below the floor" sentences), `pointsJudged`, `evaluateKpis`, the floor warning, "on N points", "N of M steps have
  a point", its own default floor, the status-to-reason map, and the Collection panel, which opens by itself on an
  `insufficient` series. Held to Java by `server-parity-vectors.json`.

## Design

### One count (`core/collect/Coverage.java`)

- `Coverage.readableSpacingMillis(instances)`: `pooledSpacingCounts`, taken when the most common gap occurs at least
  **twice** and is at least half of all gaps, else 0 (not known). `CsvSource.intervalOfAll` calls it instead of its
  own floor, so the collector and the judge read a spacing by one rule. `MIN_STEP_REPEATS` goes (3 points have 2
  gaps).
- `Coverage.over(instances, from, to, spacing)` returns one record, `DataFigures`: `points` (grid times holding a
  point of any instance), `expected` (grid times inside `[from, to]`), `coverage` (`points / expected`, NaN when the
  spacing is 0), `firstPoint`, `lastPoint` (epoch ms of the first and last point inside the time), `spacing`, and the
  longest hole `gapFrom`/`gapTo` (2+ empty grid times in a row, named from the last point before it to the first
  after it, or from/to the edge). The grid starts at the first point inside the time and repeats every spacing in
  both directions; a point belongs to the nearest grid time. With spacing 0, `points` counts distinct times and the
  spacing, coverage and hole are not claimed.
- `of` and `longestGap` keep their callers only until the collector and the judge move; then they go (no second
  count). `pointsJudged` in `ServerKpiEvaluator` becomes `DataFigures.points`.

### The collector writes what it found

- `Collector` no longer calls `statusFor` with a floor: a series with points is `ok`; `empty` and `failed` are as
  today. `series.coverage` in the data file stays, as the collected window's figure by the one count (what the
  Collection panel shows), so the data file still says what was found. `statusFor` and the floor argument go.
- `sources[]` gains `stepFrom` (`given` for `--step` or the `-J` step, `asked` for Prometheus and `--recording`,
  `measured` for a CSV spacing read from its rows, `assumed` for 15 s with nothing read). It enters the payload only,
  never the `collectionId` (a re-collection keeps its id).
- `WirCollect.measureCsv`: the 10-points rule and `MIN_MEASURED_POINTS` go; a step read from three points is adopted
  and said ("step 20m, measured from the file's rows"). The `--step` hint is printed only where a given step
  disagrees with the data.
- `CollectionStatus.INSUFFICIENT` stays readable for older data files and maps to no reason: such a series is judged
  by the new rule.

### The judge (`core/ServerKpiEvaluator`)

- **Which spacing a row uses**: the step the tester gave (`stepFrom` `given`, or an older file with no `stepFrom`);
  else `Coverage.readableSpacingMillis` over the row's own series; else, for `asked`, the step asked for; else 0 (not
  known).
- **Figures first**: once the series is found and its status is not empty/failed, `Coverage.over(series, judged
  window, spacing)` gives the row's figures; every later result (judged or not) carries them.
- **The floor at judging**: `config.coverageFloor()` is null when the file sets none (or 0). When set: spacing 0 ->
  LOW_COVERAGE "the spacing of the points could not be read, so coverage cannot be counted; pass --step"; coverage
  below the floor -> LOW_COVERAGE naming both figures and the hole. Same place in the order as today's stored status.
- **The number of a not-judged row**: under TOO_FEW_POINTS, LOW_COVERAGE and LOAD_NOT_ACHIEVED, when the series has
  points in the judged time, `reduce` runs and the result carries `actual` with its status and reason unchanged. The
  load check stays first in the order; its result gets the number afterwards (the series is looked up for it).
- **Unchanged**: `reduce`, `sustainedFor` and the slope keep the source's step (their meaning is not this iteration's);
  the order of reasons; `judge`; the fold into components.

### The result and its writers

- `KpiResult` gains the figures (`firstPoint`, `lastPoint`, `spacingMillis`, `gapFrom`, `gapTo`) and may carry
  `actual` on a not-judged result. `coverage` is the judged time's.
- `CiCdJsonSerializer`: after `criteria`, the keys the owner names (recommended `firstPointTime`, `lastPointTime`,
  `pointSpacingSeconds`, `dataGap` {`from`, `to`}), times as ISO text in UTC as `window.start` writes them; `null`
  where not known. `actual` is written for a not-judged row that has one.
- `JunitXmlWriter`: the body's `points:` line becomes "on 9 points · one point every 5 min · coverage 75% (9 of 12)";
  a `gap:` line "no point between 10:20:00 and 10:40:00" when there is one; a not-judged row's `actual:` beside its
  `problem:`.
- `ServerMetricsPayloadWriter`: a thinned series ships the build's figures beside `judgedActuals`.
- `ServerGateEvaluation`: no change to the fold; it passes the figures through.
- **A number no longer means judged.** Every reader that takes `actual != null` (Java) or a number on the page as
  "judged" reads the status instead; they are listed by `grep` in stage 3 and each gets a test. `breached` stays
  false on a not-judged row, and `GateSummary`'s counts do not move.

### The page (`WIR.serverKpis`)

- The same count (`readableSpacing`, `dataFigures`), the floor at judging, the number of a not-judged row, and the
  figures on the board and in the row's detail, in JUnit's words. A thinned series keeps the build's figures.
- The page's default floor goes; its warning reads the file's floor only.
- The Collection panel opens by itself on a series that left an enabled assert not judged; a hole is listed without
  opening it.

### Schema and the file

- `collection.coverageFloor` loses its `"default"`; its description says "no minimum unless set".
  `AnnotationsSchemaTest` and `schema-published.test.js` keep the two copies equal.

## Tests first (red)

1. **Vectors**: each rule of the spec as a case in `server-parity-vectors.json` (spacing read from 3 points, not from
   2, not from jitter; the grid and its edges; the hole; the floor absent/0/set/unreadable spacing; a not-judged row's
   number; a thinned series' figures). They fail on both sides before the change.
2. **The seventeen scenarios** (`GenericJudgingScenariosTest`, report module): one table-driven test that builds each
   scenario's CSV and annotations (the experiment's `inputs/` show how), runs the real collector and the real judge,
   and holds status, `actual`, points, spacing, coverage and hole to the spec's "After" column. Red first.
3. **Scenario 01 end to end** through `build-report` (C-tier): the JSON, the JUnit file and the page's chart data
   agree.
4. **The count alone** (`CoverageTest`): a grid not starting at the run's first second, a point just outside each
   edge, a hole at the start, middle and end, several instances, a jittered export.

What moves with the change, each read and explained in the commit message, never just accepted: the Java tests the
workbook plan lists (`CollectPureTest`, `CsvSourceTest`, `SourcesAndCollectorTest`, `CollectionStatusTest`,
`KpiResultTest`, `NotJudgedTest`, `GateSummaryTest`, `ServerMetricsMapperTest`, `ServerGateEvaluationTest`,
`ServerParityTest`, `JunitXmlWriterTest`, `ServerMetricsPayloadWriterTest`, `AnnotationsSchemaTest`); the page unit
tests (`server-parity`, `server-findings`, `server-problems`, `server-isolated-block`, `document-replace`, `jq-gate`);
the browser tests (`server-fixtures`, `server-identity`, `server-parity` and the Server tab's own); the goldens that
hold a LOW COVERAGE (G4, G7, G10, G12, G13, G14, G16); E28's cases (a series whose rows in the run have no value: NO
VALUE); the committed data files (`WirCollectTest` re-collects E26's, E27's and the goldens'; E26's pinned ids and
times move with them).

**Keeping a LOW COVERAGE alive**: G7 and E26 set `"coverageFloor": 0.9` in their files, so the STRICT line's own check
(`selftest_jq_idioms`) keeps a golden that holds one. A new golden **G17** is G7's data with no floor: judged, the hole
named.

## Stages (each ends green on `mvn test` and js-unit)

1. Vectors and `CoverageTest` red; `Coverage.readableSpacingMillis` and `Coverage.over`; green on the count alone.
2. The collector, `CsvSource`, `WirCollect.measureCsv`, `stepFrom`; the committed data files re-collected.
3. The judge and `KpiResult`; the seventeen scenarios green.
4. JSON, JUnit, payload writer; goldens re-accepted with reasons (G17 added); `jq-gate` selftest.
5. The page mirror, its vectors, the Collection panel; browser tests; E26/E28 fixtures.
6. Docs (spec FR-011), `CLAUDE.md`, the published schema; revision 4.9.0; full `run-regression.sh`;
   `check-deploy-freshness.sh`.
7. The proof on runs (spec SC-007): the experiment again with the new jar (its "before" kept aside first), perf hub's
   saved runs #1051, #1006 and #1025 built again with no new load; screenshots in
   `tmp/project-convention/part-2-screens/`.

## Gates

`mvn test` (baseline 825 + 1185 run, 0 failed, 2 skipped), js-unit (1051), `run-sanity.sh` while working; a green
`run-regression.sh` (8 of 8, Playwright 1304) before the push and the pull request; `check-deploy-freshness.sh` after
deploying. Counts in every report.

## Not in this iteration

D2 (LOAD limits on a SMOKE), the metric list's rate window (iteration 17), a block gathering the strictness switches,
the client side.
