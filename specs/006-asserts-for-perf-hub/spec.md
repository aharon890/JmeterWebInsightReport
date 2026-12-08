# Feature Specification: The asserts a run is judged with, readable by the tools that read many runs

**Feature Branch**: `feat/006-asserts-for-perf-hub`

**Created**: 2026-12-08

**Status**: Approved by the owner on 2026-12-08, as iterations 2 to 5 of the workspace's one-convention plan
(`tmp/project-convention/plan.md` in the jPlugins workbook, decisions C1, C5, C7 and C10). The owner's answers of the
same day, A1 to A4, chose every name below. C10: the whole plan is built on branches and tested end to end before
anything merges.

**Input**: the owner's decisions of 2026-12-08: WIR owns what one run is measured and judged with, and perf hub builds
every view across runs from what WIR gives (C1); the server asserts file stands alone (C5); a short run is judged on what
it has and says on how many points (C7).

## Why

perf hub compares many runs of one test. To say whether two runs were judged with the same asserts, and to show the
asserts a test uses now, it needs each assert's limits from WIR, never from its own reading of the files:

- The run's JSON carries a server assert's bands, but a client assert only as scraps: the fail value without its
  operator, and a warn band only on a run that warned. Neither side carries the criteria text JUnit and the page write.
- Nothing prints a runner's current asserts without a run.
- A server assert's load condition names a client rule, so the server file cannot be read alone.
- The test beds refuse to build a server report under 10 judged steps, a rule WIR does not have; WIR says nothing about
  how many points an assert was judged on.

## The owner's answers (2026-12-08)

| # | Question | Answer |
|---|---|---|
| A1 | Iteration 2: the JSON's limits per assert | **warn/fail + criteria**: client `warn`/`fail` in the server's `{"gt": 300}` shape, a `criteria` text on both sides, one space around the dot everywhere (JUnit's two spaces become one) |
| A2 | Iteration 3: the command | **`print-asserts`, JSON** on stdout in the report JSON's key names; many `--annotations`/`--serverasserts` pairs per call |
| A3 | Iteration 4: the server file's own load condition | **`requiresLoad` holds the load** (`{"target": {...}, "metric": "throughput", "gte": 0.8}`); the old form naming a client rule is refused with a sentence showing the new one; `divideBy` retired (ratios in the query) |
| A4 | Iteration 5: short runs | **`webinsight.report.server.minimumpoints`** (absent = judge any data); `pointsJudged` per server assert; under the minimum NOT_JUDGED / `TOO_FEW_POINTS`, JUnit `<skipped>`, never fails the build |

## User Story 1 - Every assert's criteria in the report's JSON (Priority: P1, iteration 2)

**Independent Test**: the goldens' JSON (R06) carries `warn`, `fail` and `criteria` on every client assert and
`criteria` on every server assert, and the page's Criteria cells read the same text.

**Acceptance Scenarios**:

1. **Given** a client assert with any bands, **When** the report is built, **Then** its `assertions[]` entry ends with
   `warn` and `fail`, each `{"<op>": <number>}` (op `gt`, `gte`, `lt` or `lte`), then `criteria`, whatever the assert
   decided: PASS, WARN, FAIL, or NOT_JUDGED (DISABLED, NO_MATCH, INVALID_RULE).
2. **Given** a band the file wrote and the run could not read, **Then** that band is absent, and `criteria` is absent
   when no band is readable; the entry's `notJudged` and `reason` say what is wrong.
3. **Given** a judged server assert, **Then** its `serverAsserts[]` entry ends with `criteria`, in the verdict's unit
   (`/min` for a slope).
4. **Given** any assert, **Then** `criteria` reads as JUnit's `criteria:` line and both tabs' Criteria columns:
   `warn > 300 ms · fail > 600 ms`, one space each side of the dot, the report's symbols `>` `≥` `<` `≤`, the band in
   plain digits.

## User Story 2 - A command prints a runner's current asserts (Priority: P1, iteration 3)

**Independent Test**: `print-asserts` over the goldens' annotation files prints, for every assert, the id, bands and
criteria the goldens' expected JSON holds.

**Acceptance Scenarios**:

1. **Given** `java -jar <jar> print-asserts --annotations A [--serverasserts S] [--annotations A2 ...]
   [--serverasserts S-alone]`, **Then** stdout holds one JSON document, UTF-8 with LF: `type` `asserts`,
   `formatVersion` `1.0`, `producer`, and one input per `--annotations` (a following `--serverasserts` joins it) or per
   `--serverasserts` with no open client file.
2. **Given** an input, **Then** it lists `assertions[]` and `serverAsserts[]` in the run JSON's key names and spelling,
   each with `idDerived`, `enabled`, `warn`, `fail` and `criteria`, and `notJudged` plus `reason` for an assert the
   file makes unjudgeable (INVALID_RULE, DISABLED), in the run's own words; and `findings[]`.
3. **Given** a file that cannot be read, **Then** that input's `problem` says why, and the other file of the pair still
   prints.
4. **Given** a usage error or no input, **Then** it exits 1; otherwise 0, whatever the files held. `print-asserts --help`
   exits 0. It loads no `org.apache.jmeter` class, so it runs from the standalone bundle.

## User Story 3 - The server file states its own load condition (Priority: P1, iteration 4)

**Independent Test**: a server file with `requiresLoad` as an object, read with no client file, judges the assert or
says LOAD_NOT_ACHIEVED from the run's own samplers.

**Acceptance Scenarios**:

1. **Given** `"requiresLoad": {"target": {"sampler": "POST message"}, "metric": "throughput", "gte": 0.8}`, **When**
   the run's `POST message` throughput is 0.8/s or more, **Then** the assert is judged; **otherwise** it is NOT_JUDGED /
   LOAD_NOT_ACHIEVED, naming the load measured.
2. **Given** the block-level default `requiresLoad`, **Then** it applies to every assert that writes none, as today.
3. **Given** the old string form, `"requiresLoad": "load:x"`, **Then** the assert is INVALID_RULE: `requiresLoad now
   states the load itself: {"target": {…}, "metric": "throughput", "gte": …}; it no longer names a client rule`.
4. **Given** `divideBy`, **Then** the assert is INVALID_RULE: `divide inside the query (PromQL /), as Prometheus and
   Grafana do`.
5. **Given** the run's JSON, **Then** `serverAsserts[].requiresLoad` is the object as written, and no `divideBy` is
   written.

## User Story 4 - A short run is judged on what it has, and says on how many points (Priority: P1, iteration 5)

**Independent Test**: a report built with `-Jwebinsight.report.server.minimumpoints` above the run's point count shows
TOO_FEW_POINTS on the Server board, in the JSON and as JUnit `<skipped>`.

**Acceptance Scenarios**:

1. **Given** a judged server assert, **Then** its JSON entry carries `pointsJudged` after `coverage` (the step slots in
   the judged window with a value, over all instances), its JUnit body a `points:` line beside `criteria:`, and the
   Server board says "on N points".
2. **Given** `webinsight.report.server.minimumpoints` (a whole number of at least 1) on any path (the listener,
   `jmeter -g`, the Rebuild button, `build-report`), **When** an enabled assert was judged on fewer points, **Then** it
   is NOT_JUDGED / TOO_FEW_POINTS, detail `3 points; webinsight.report.server.minimumpoints asks for 10`; JUnit writes it
   as `<skipped>`; jq's STRICT line does not count it; it never fails the build.
3. **Given** the property absent, **Then** any data is judged, as today. **Given** a bad value, **Then** a warning,
   and no minimum.

## Requirements

- **FR-001** (2): `assertions[]` entries append `warn`, `fail` (through the server's `bandOf`) and `criteria`;
  `serverAsserts[]` entries append `criteria`. New keys go after the existing ones: key order is the contract.
- **FR-002** (2): one criteria writer in Java (`Predicate.describeCriteria`, called by `AssertionRule` and `ServerKpi`)
  and one on the page (`WIR.javaText.criteria`, called by both tabs), held together by `criteriaCases` in
  `digits-vectors.json` (`DigitsTest`, `digits.test.js`). Separator ` · `.
- **FR-003** (2): server criteria stay where server asserts were judged: no change to the interim and refused reports.
- **FR-004** (3): `print-asserts` reads through the run's own reading point (`AnnotationLoader`), mappers and
  usability checks; no second reader. Client and server entries use iteration 2's keys and spelling, held by a contract
  test against the goldens' expected JSON.
- **FR-005** (4): `requiresLoad` is read with the client target and band grammar (`AssertionRuleMapper`), metric only
  `throughput`, one band `gte` or `gt` with a positive number, and judged by the client's own evaluator over the run's
  samplers. The page's mirror judges it the same way, held by the server parity vectors.
- **FR-006** (4): the schema declares the object; `AnnotationsSchemaTest` holds it to the bean.
- **FR-007** (5): `KpiResult.pointsJudged`; the page mirror computes the same number, held by the server parity
  vectors.
- **FR-008** (5): `webinsight.report.server.minimumpoints` is read once on every path and known to `PropertyCheck`.

## Success Criteria

- **SC-001**: red-first unit tests for each rule shape (warn only, fail only, both, opposite directions, DISABLED, a
  half-readable band, loadValidity, overall scope, `gt 0`); the criteria vectors pass on both sides.
- **SC-002**: a contract test runs the goldens' annotation files through `print-asserts` and compares id, bands,
  criteria and enabled with the goldens' expected JSON; a config scenario (C47) runs it from the standalone bundle.
- **SC-003**: the server parity vectors cover the load condition (holds, fails, no match, non-throughput metric, the
  old string form, `divideBy`) and the minimum (under, at, over, absent); three runners pass them.
- **SC-004**: the goldens are re-accepted and committed with the change that moved them; E26's `runId` and
  `collectionId` do not move.
- **SC-005**: a golden or config scenario proves the minimum property through a real `jmeter -g`.
- **SC-006**: `mvn test`, the js-unit tests, the goldens and the full regression green; the docs describe each change.
