# Feature Specification: Server asserts are judged on whatever data there is

**Feature Branch**: `feat/007-judge-whatever-server-data` (stacked on `feat/006-asserts-for-perf-hub`)

**Created**: 2026-12-10

**Status**: spec written 2026-12-10, iteration 15 of the workspace's one-convention plan, Part 2
(`tmp/project-convention/plan.md` in the jPlugins workbook, section "Iteration 15 (G1)"). The behaviour is the owner's
decision G1 (2026-12-10). **Owner's go, 2026-12-10 (N15)**: build all of it; the recommended names and words below
were chosen as written; three petstore-browse SMOKEs on the second perf hub are allowed for the proof (T019).

**Input**: the owner, 2026-12-10: "why we need in WIR point atleast to judge ? ... our tools should not be limited and
be generic ... in some companies pormetheus will scrape every second , in other every 5 minutes .... whataver it is ,
the WIR and perf hub should give generic abilites to display correctly expected vs actual results and judgements".
Decision G1, the same day: **yes**, WIR judges whatever server data it has; no minimum coverage unless the tester sets
one; the data's own spacing is used; every row shows its measured number, its points and the time they cover. This
finishes C7 of spec 006 ("WIR judges what it has and says on how many points").

## Why

Five fixed rules decide today whether a server assert is judged at all. None of them is a switch the tester set:

| # | The rule today | Where |
|---|---|---|
| 1 | A server assert is judged only when 90% of the expected points exist, unless the file sets `collection.coverageFloor` | `ServerMetricsConfig.DEFAULT_COVERAGE_FLOOR`, `ServerMetricsMapper`, the schema's `"default": 0.9`, the page's own default |
| 2 | The floor is applied when the data is collected, over the whole collected time, and stored in the data file as the series' status ("insufficient", read as LOW COVERAGE) | `Collector.statusFor`, `CollectionStatus` (D28 in `CLAUDE.md`) |
| 3 | Points are counted in 15-second steps, unless the file's spacing can be read, which needs the same gap at least 3 times | `ServerSource.DEFAULT_STEP_MILLIS`, `CsvSource.MIN_STEP_REPEATS`, `measuredStepMillis` |
| 4 | A spacing read from the file that is coarser than 15 seconds is dropped when it leaves fewer than 10 points in the run | `WirCollect.measureCsv`, `MIN_MEASURED_POINTS` |
| 5 | Expected points = run length ÷ step + 1, counted from the run's first millisecond, so complete data reads 75%, 83% or 92% | `Coverage.of`, `Coverage.longestGap` |

So an hour of data scraped every 20 minutes (3 points) is not judged ("coverage 1% ... below the floor 90%"), a
5-minute run scraped every minute reads 24%, and complete data never reads 100%. A row that is not judged shows no
number. Grafana's alert rules judge whatever points their query returned and give "no data" its own state; WIR should
do the same (constitution II).

Measured on 2026-12-10 with the 4.8.2 jar, eleven made-up runs (`tmp/project-convention/generic-judging-experiment/` in
the workbook, `results.json`): scenarios 01, 02, 06, 08 and 09 judged nothing; 03 judged with "coverage 1%"; 05 and 07
read 92% and 91% on complete data.

## The owner's decisions this spec builds

| # | Decision | Date |
|---|---|---|
| G1 | WIR judges whatever server data it has. Anything that refuses to judge is a switch the tester turned on. No default is sized for one test bed | 2026-12-10 |
| C7 | A short run is judged on what it has and says on how many points (spec 006, iteration 5) | 2026-12-08 |
| A4 | `webinsight.report.server.minimumpoints`: absent = judge any data (spec 006) | 2026-12-08 |
| A30 | A LOW COVERAGE is a JUnit `<skipped>` (spec 006, 4.8.2) | 2026-12-09 |

## User Story 1 - Any server data is judged, on its own spacing (Priority: P1)

A tester whose servers are scraped every second, every 5 minutes or every 20 minutes gets PASS, WARN or FAIL on every
enabled, valid server assert that has data in the judged time, with no setting.

**Independent Test**: scenario 01 below (1 hour, 3 points 20 minutes apart, no setting) reads PASS, PASS, WARN, FAIL on
3 points, one point every 20 minutes, coverage 100%.

**Acceptance Scenarios**:

1. **Given** a series with three or more points at a regular spacing, **When** the report judges, **Then** the assert
   gets PASS, WARN or FAIL, and the spacing is the series' own (the step the tester gave wins).
2. **Given** complete data at any spacing, **Then** its coverage reads 100%, wherever its measuring times fall against
   the run's edges.
3. **Given** one or two points, or points at no regular spacing, and no step given, **Then** the assert is judged on
   those points, and no spacing, coverage or hole is claimed.
4. **Given** a series with no point in the judged time, **Then** NOT JUDGED / NO VALUE (with no floor set).

## User Story 2 - Refusing to judge is a switch the tester turns on (Priority: P1)

**Independent Test**: scenarios 11, 13 and 17 below.

**Acceptance Scenarios**:

1. **Given** no `collection.coverageFloor`, or `"coverageFloor": 0`, **Then** no minimum coverage applies. A value
   that is not a fraction from 0 to 1 warns, as today, and sets no minimum (today it falls back to 0.9).
2. **Given** a floor, **When** the report judges, **Then** it is compared with the coverage of the **judged** time (the
   ramp-up left out is not counted), and a miss is NOT JUDGED / LOW COVERAGE naming both figures and the hole. The
   collector no longer decides: it writes what it found.
3. **Given** a floor and a spacing that cannot be read or was not given, **Then** LOW COVERAGE, in a sentence that says
   the spacing could not be read and names `--step`.
4. **Given** `webinsight.report.server.minimumpoints` or `requiresLoad`, **Then** they refuse as today (TOO FEW
   POINTS, LOAD NOT ACHIEVED).

## User Story 3 - A row that is not judged still shows what was measured (Priority: P1)

**Independent Test**: scenario 11 below: TOO FEW POINTS, and the rows show 62, 48.33, 78 and 47 on 3 points.

**Acceptance Scenarios**:

1. **Given** an assert refused by TOO FEW POINTS, LOW COVERAGE or LOAD NOT ACHIEVED whose series has points in the
   judged time, **Then** its `actual` carries the measured number, and its status and reason still say it was not
   judged. JUnit and the page show the number beside the reason.
2. **Given** a disabled assert, **Then** no number, as today.

## User Story 4 - Every verdict says what it stands on (Priority: P1)

**Independent Test**: scenario 12 below: judged on 9 points, "no point between" minute 20 and minute 40, coverage 75%
(9 of 12).

**Acceptance Scenarios**:

1. **Given** a judged or not-judged server assert with points in the judged time, **Then** the JSON, the JUnit file
   and the Server tab carry: the points, the first and last point's time, the spacing, the coverage (`null` when it
   cannot be counted) and the longest hole ("no point between A and B").
2. **Given** a series the page drew thinned, **Then** the page keeps the build's figures, as it keeps the build's
   verdict.

## The scenarios (the contract)

The first eleven are the made-up runs of the proposal ("Orders API": two client asserts and four server asserts,
whose data repeats three values, so a tester expects PASS (CPU peak 62%), PASS (CPU average about 48%), WARN (memory
peak 78%) and FAIL (database connections peak 47)). The client asserts read PASS 2 of 2 and the exit code is 0 in
every one, before and after.

| # | The run and its server data | Setting | Today (4.8.2) | After |
|---|---|---|---|---|
| 01 | 1 hour; 3 points, 20 minutes apart | none | nothing judged ("coverage 1% ... below the floor 90%"), no number | PASS, PASS, WARN, FAIL · on 3 points · one point every 20 min · coverage 100% |
| 02 | the same | step 20 minutes | nothing judged (75%) | as 01 |
| 03 | the same | the file sets the minimum coverage to 0 | judged; the Coverage column says 1% | as 01 |
| 04 | the same | step 20 minutes and minimum coverage 0 | judged | as 01 |
| 05 | 1 hour; a point every 5 minutes (12 points) | none | judged, coverage 92% | judged on 12 points, coverage 100% |
| 06 | 30 minutes; a point every 5 minutes (6 points) | none | nothing judged (5%) | judged on 6 points, coverage 100% |
| 07 | 10 minutes; a point every minute (10 points) | none | judged, coverage 91% | judged on 10 points, coverage 100% |
| 08 | 5 minutes; a point every minute (5 points) | none | nothing judged (24%) | judged on 5 points, coverage 100% |
| 09 | the same | step 1 minute | nothing judged (83%: 5 of 6) | as 08 |
| 10 | 2 minutes; a point every second (121 points) | none | judged, coverage 100% | the same |
| 11 | as 04 | the run asks for at least 5 points | not judged: TOO FEW POINTS, no number | not judged: TOO FEW POINTS, and the rows show 62, 48.33, 78 and 47 · on 3 points |
| 12 | 1 hour; a point every 5 minutes, but the points of minutes 25, 30 and 35 are missing | none | not judged: LOW COVERAGE, about 69% (9 of 13) | judged on 9 points; "no point between" the point of minute 20 and the point of minute 40; coverage 75% (9 of 12) |
| 13 | as 12 | the file sets the minimum coverage to 90% | not judged: LOW COVERAGE, about 69%, no number | not judged: LOW COVERAGE (75% against 90%), with the hole and the measured numbers |
| 14 | 10 minutes; a point every 15 seconds, but none in the first 90 seconds; the ramp-up of 2 minutes is left out | the file sets the minimum coverage to 90% | not judged: LOW COVERAGE, 85% (35 of 41), the shape of perf hub's run #1006 | judged on 33 points; the coverage of the judged time is 100% (33 of 33) |
| 15 | 1 hour; 1 point | none | not judged: LOW COVERAGE (1 of 241) | judged on 1 point; no spacing, no coverage |
| 16 | 1 hour; 2 points | none | not judged: LOW COVERAGE (2 of 241) | judged on 2 points; no spacing, no coverage |
| 17 | as 15 | the file sets the minimum coverage to 90% | not judged: LOW COVERAGE (1 of 241) | not judged: LOW COVERAGE; the sentence says the spacing could not be read |

"Today" of 01 to 11 was run on 2026-12-10. "Today" of 12 to 17 is read from today's rules and is checked when each
test is first written (red first).

## Names (C8; chosen by the owner 2026-12-10, N15: the recommended column)

New keys in each `serverAsserts[]` entry of the report's JSON, after the existing ones (spec 006's rule: key order is
the contract). `pointsJudged` and `coverage` keep their names; `coverage` becomes the coverage of the judged time on
the data's own spacing, and `null` when it cannot be counted.

| What it says | Recommended key | Example |
|---|---|---|
| the first point's time in the judged time | `firstPointTime` | `"2026-12-10T10:00:00Z"` (ISO, as `window.start`) |
| the last point's time | `lastPointTime` | `"2026-12-10T10:40:00Z"` |
| the spacing the points were counted on | `pointSpacingSeconds` | `1200` (`null` when not known) |
| the longest hole | `dataGap` with `from` and `to` | `{"from": "…T10:20:00Z", "to": "…T10:40:00Z"}` (`null` when none) |

In the data file `wir-collect` writes (`server-metrics.json`), one key beside the source's `step` says where the
step came from: recommended `stepFrom`, one of `given`, `asked`, `measured` or `assumed`. An older data file without it
counts as `given`.

Words a tester reads (JUnit body and the Server tab), recommended: `on 9 points`, `one point every 5 min`,
`coverage 75% (9 of 12)`, `no point between 10:20:00 and 10:40:00`. The page and JUnit use the same words.

## Requirements

- **FR-001**: `collection.coverageFloor` has no default anywhere (Java, the page, the schema and its published copy).
  Left out or 0 means no minimum. A bad value warns and sets no minimum.
- **FR-002**: the collector compares nothing with a floor and writes no "insufficient". A data file written before the
  change that says "insufficient" for a series is read as a series with data and judged by the new rule.
- **FR-003**: one function reads a series' spacing, for the collector and the judge: the most common gap between its
  points, taken when at least two gaps are equal and it is at least half of all gaps (a jittered export still reads as
  not known). The 10-points rule goes. A step the tester gives (`--step`, `webinsight.report.servermetrics.step`)
  wins. Prometheus and `--recording` use the step they asked for.
- **FR-004**: one count, over the judged time, on the data's own grid: points, expected points, coverage, first and
  last point, spacing and the longest hole. The grid starts at the series' first point in the judged time and repeats
  every spacing both ways; a point belongs to the nearest grid time; expected = the grid times inside the judged time;
  covered = those holding a point of any instance; a hole = two or more uncovered grid times in a row, named from the
  last point before it to the first point after it (or from/to the judged time's edge).
- **FR-005**: a floor, when set, is compared with FR-004's coverage when the report judges. No point at all in the
  judged time is 0% (LOW COVERAGE with a floor, NO VALUE without one).
- **FR-006**: the measured number of a not-judged row goes into the same `actual` key under TOO FEW POINTS, LOW
  COVERAGE and LOAD NOT ACHIEVED when its series has points in the judged time; a disabled assert has none.
- **FR-007**: the order of reasons stays: disabled, a rule that is not valid, the load not reached, no series, the
  source failed or was empty, a minimum coverage not met, `sustainedFor` not answerable, too few points, no value. A
  result only gains its figures.
- **FR-008**: the JSON (the keys above), the JUnit body and the Server tab carry the figures of FR-004, in the same
  words. The page's copy (`WIR.serverKpis`) computes them as Java does, held by `server-parity-vectors.json`; a thinned
  series keeps the build's figures.
- **FR-009**: unchanged: `webinsight.report.server.failonerror=true` and the STRICT line of
  `test-plans/goldens/jq-gate.txt` still treat LOW COVERAGE as a check that never ran; JUnit still writes it as
  `<skipped>` (A30); how asserts fold into a component's and a run's status; the client side.
- **FR-010**: `wir-collect` prints the spacing it read ("step 20m, measured from the file's rows") and hints `--step`
  only where a given step disagrees with the data. The Collection panel opens by itself on a series that left an
  enabled assert not judged, and lists a hole without opening.
- **FR-011**: docs in the same change: Tutorials 10, 11, 13, 14, 15 and 16, FEATURES, Instructions, README, the
  published schema and `CLAUDE.md` (D28, decision 12, the LOW COVERAGE sentences). Release notes list each behaviour
  change below.

## Success Criteria

- **SC-001**: every rule above is a case in `server-parity-vectors.json` before either side changes; `ServerParityTest`,
  `server-parity.test.js` and `server-parity.spec.ts` pass them.
- **SC-002**: the seventeen scenarios run as one table-driven test through the real collector and the real judge; each
  fails before the change and gives the "After" column after it.
- **SC-003**: scenario 01 runs end to end through `build-report`, holding the JSON, the JUnit file and the page together.
- **SC-004**: the counting alone is tested: a grid that does not start at the run's first second, a point just outside
  each edge, a hole at the start, middle and end, several instances, a jittered export.
- **SC-005**: one LOW COVERAGE stays alive in the fixed cases: G7 and E26 set a floor in their files, and a new golden
  holds the new default (the same data with no floor: judged, the hole named). Every golden that moves is re-accepted
  and committed with the change, the message saying why.
- **SC-006**: `mvn test`, the js-unit tests, the goldens and `run-regression.sh` green, with counts against the baseline
  (`mvn test` 825 + 1185 run, 0 failed, 2 skipped; js-unit 1051; Playwright 1304).
- **SC-007**: the workbook's experiment run again with the new jar gives the "After" column for 01 to 11; perf hub's
  saved runs built again give the predicted results (petstore SMOKE #1051: all 34 asserts get a verdict; tails-mixed
  #1006: all judged; petstore LOAD #1025: unchanged).

## Release notes (users of 4.8.1 see these change)

- Server asserts are judged on whatever data there is. LOW COVERAGE appears only when the server asserts file sets
  `collection.coverageFloor`. One line (`"coverageFloor": 0.9`) keeps the old behaviour.
- A pipeline that uses the strict setting no longer fails on thin server data unless that line is set. A series that
  came back with no value at all reads NO VALUE, where it read LOW COVERAGE.
- A minimum coverage counts only the judged time; the ramp-up left out no longer counts.
- `coverage` in the JSON is counted on the data's own spacing over the judged time. Complete data reads 1.0.
- A CSV's spacing is read from three points up; the 10-points rule is gone.
- A server assert that is not judged carries its measured number when there is data. New keys say what a verdict
  stands on.

## Out of scope

- Limits written for a LOAD still warn on a SMOKE (open decision D2, asked with this iteration's SMOKE results on
  screen). No rule is added for it.
- The rate window of the built-in metric list (iteration 17).
- A block that gathers the strictness switches; any change to how the client side is judged.
