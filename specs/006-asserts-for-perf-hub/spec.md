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

(Scenarios 1 to 3 describe the answer of iteration 3; its shape is replaced by iteration 14, FR-009 to FR-013.)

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
- **FR-004** (3; the answer's shape is iteration 14's, FR-009): `print-asserts` reads through the run's own reading point (`AnnotationLoader`), mappers and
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

## Iteration 14 (D1, 2026-12-10): `print-asserts` answers in two parts

**Status**: spec written 2026-12-10. The owner, 2026-12-10: **go, build it**, and the recommended names below (C8):
parts `client` and `server`, each with `file`, `problem`, its list and `findings`. Plan and tasks of this iteration: `plan.md` and
`tasks.md` beside this file. It replaces User Story 2's scenarios 1 to 3 and FR-004's flat lists where they describe
the answer's shape.

**Input**: the owner, 2026-12-10, on the review's finding D1 (one `problem` for both sides): "ADD IT NOW , but should
it be seaprate for client vs server ? or it will print both if both exists ? how it will work ? i prefer , again ,
client and server to have separate logic and implementation as much as possible for separate logic and development ."

**Why.** Today each input of the answer holds one `problem` (the client file's read problem and the server block's,
joined with "; ") and one `findings` list (the client findings, then the server findings). So a client file that still
holds an old, broken `serverMetrics` block prints the block's problem as the input's problem, and a reader that asked
about the client side (perf hub) marks the client asserts "not known" although they are fine. Nothing in one side may
empty or mark the other (C2, A22).

### The answer's keys, before and after (the owner's choice, 2026-12-10, C8)

| Today (`formatVersion` 1.0) | After (`formatVersion` 2.0) |
|---|---|
| `inputs[].annotationsFile` | `inputs[].client.file` |
| `inputs[].serverAssertsFile` | `inputs[].server.file` (the file the server asserts were read from) |
| `inputs[].problem`, one for both files | `inputs[].client.problem` and `inputs[].server.problem` |
| `inputs[].assertions` | `inputs[].client.assertions` |
| `inputs[].serverAsserts` | `inputs[].server.serverAsserts` |
| `inputs[].findings`, both sides in one list | `inputs[].client.findings` and `inputs[].server.findings` |
| `formatVersion`: `1.0` | `2.0` |

Unchanged: `type`, `producer`, `inputs`, every entry's keys.

### User Story 2, iteration 14 - each side answers on its own (Priority: P1)

**Independent Test**: over a client file whose old `serverMetrics` block does not bind, `print-asserts --annotations`
prints a client part with `problem: null` and every client assert, and a server part that holds the block's problem.

**Acceptance Scenarios** (each input of `inputs[]`):

1. **Given** `--annotations A` and A holds no server asserts, **Then** the input has a `client` part only:
   `{"file": A, "problem": null, "assertions": [...], "findings": [...]}`.
2. **Given** `--serverasserts S` alone, **Then** the input has a `server` part only:
   `{"file": S, "problem": null, "serverAsserts": [...], "findings": [...]}`.
3. **Given** `--annotations A --serverasserts S`, **Then** the input has both parts, client first; the client part is
   built from A alone and the server part from S alone.
4. **Given** a good A beside a broken S, **Then** the client part is clean (`problem` null, its asserts, its findings)
   and the server part carries S's problem and no asserts; **and the reverse** for a broken A beside a good S. A missing
   file is its own part's problem the same way.
5. **Given** `--annotations A` alone and A holds a `serverMetrics` block that declares something (a combined file, as
   WIR's public users keep them), **Then** the input has both parts, the server part's `file` being A; a block that
   does not bind is the server part's `problem`, and the client part is clean.
6. **Given** `--annotations A --serverasserts S` and A still holds a `serverMetrics` block, **Then** the server part
   comes from S (A29: the server file wins); the loader's warning that the block is not read is a `WARNING` finding of
   the server part; the client part says nothing about the block.
7. **Given** any input, **Then** a finding of one side is never in the other part, and each part's `problem` speaks of
   its own file only.
8. **Given** A cannot be read at all (missing, or not JSON) and no S, **Then** the input has a `client` part with the
   problem and no `server` part: nothing of the server side was asked about or can be known.
9. **Given** the goldens' inputs, **Then** every entry of `client.assertions` and `server.serverAsserts` still equals
   the goldens' expected JSON, key for key (the rule of iteration 3).

### Requirements, iteration 14

- **FR-009**: Each input of the answer is an object with at most two keys, `client` and `server` (the owner's
  names, 2026-12-10, C8), in that order. A part is written when its side was asked about (`--annotations` asks the client side,
  `--serverasserts` the server side) or when the files asked about hold that side's asserts (a combined client file's
  `serverMetrics` block). It is left out otherwise, and never written empty: an empty part would read as "this side
  has no asserts".
- **FR-010**: Each part holds, in order, `file` (the path as given: the server part's is the file its block came from),
  `problem` (null, or one sentence about that file only), its list in the run JSON's name (`assertions` in the client
  part, `serverAsserts` in the server part, A2), and `findings` (that side's only, in the run JSON's form).
- **FR-011**: Each part is built by its own piece of code from its own reading of the files: the client piece reads the
  client file through `AnnotationLoader` and judges nothing of the server block; the server piece reads the server side
  through `AnnotationLoader` (the server file, or a client file's block) and takes nothing of the client file but its
  block. The two share only the command, the frame of the answer (`type`, `formatVersion`, `producer`) and
  `CiCdJsonSerializer`'s writers. Whether a client file's block declares anything is the loader's one rule (an absent
  block and `{}` declare nothing).
- **FR-012**: The loader's warnings about the server side (an old block not read, A29; keys beside `serverMetrics` not
  read) are `WARNING` findings of the server part, in the loader's words, ruleId `serverMetrics` (the id the mapper's
  block findings use). The plan asks for the first; the second is the same kind of sentence about the same side, so it
  goes with it (technical call, beyond the plan). A block that does not bind stays both the part's `problem` and the
  mapper's ERROR finding, as today.
- **FR-013**: `formatVersion` becomes `2.0`. No older form is kept: `print-asserts` has never been in a release.
  Exit codes, the command line and `--help`'s exit-code sentence are unchanged; `--help` describes the two parts.
- **FR-014**: WIR's documentation of the command (Tutorial 12, "Printing the asserts a test declares") is the
  contract's home: every key of the answer and every rule above. perf hub's `contracts/print-asserts.md` and the
  workbook's `tmp/project-convention/contract.md` point to it (review item C1).

### Success Criteria, iteration 14

- **SC-007**: red-first `PrintAssertsTest` cases for scenarios 1 to 8, each failing on today's code for the stated
  reason; the existing contract test (`everyEntryIsTheRunJsonsEntryOverTheGoldens`) reads the two parts and still
  compares more than 60 entries.
- **SC-008**: C47 reads the two parts: the G14 pair's client and server parts against `expected/G14.json`; the broken
  server file's problem in the server part with the client part clean and printed.
- **SC-009**: `mvn test`, the js-unit tests, sanity and the full regression green; the docs that describe the answer
  (Tutorial 12, 16, 17, `FEATURES.md`, `Instructions.md`, `README.md`) describe the two parts.
