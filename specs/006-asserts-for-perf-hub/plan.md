# Plan: spec 006, iteration 14 (`print-asserts` answers in two parts)

Spec: `spec.md`, section "Iteration 14". Branch `feat/006-asserts-for-perf-hub` (PR #67), as iteration 13 was.
Revision 4.8.2 -> 4.8.3, so a jar built from this iteration is told apart from iteration 13's.

## Today (commit 78f881a)

- `PrintAsserts.input(Input)` reads both files as one document (`AnnotationLoader.read(client, server)`) and writes,
  per input: `annotationsFile`, `serverAssertsFile`, one `problem` (the read problem and the server block's
  `getUnreadable()`, joined with "; "), `assertions`, `serverAsserts`, one `findings` list (client then server).
- The loader's warnings (`Result.warnings()`: the old block not read, keys beside `serverMetrics`) reach stderr only.
- `GateEvaluation.of(null, annotations, problem)` and `ServerGateEvaluation.of(annotations, null, null)` judge the two
  lists apart already; `CiCdJsonSerializer` writes each entry and each finding.

## Design

- `PrintAsserts` keeps the command: `run`, `parse`, `help`, `version`, and the frame (`type`, `formatVersion` 2.0,
  `producer`, `inputs`). Per input it asks two pieces and writes what each returns, client first; a piece that
  returns nothing is left out.
- `PrintAssertsClientPart` (new, package-private, one file): `of(String annotations)` -> the client part or null when
  no client file was given. Reads `new AnnotationLoader().read(file)`; `problem` is `Result.problem()`; entries and
  findings from `GateEvaluation.of(null, annotations, problem)` (today's `clientEntries`, moved). It never reads
  `getServerMetrics()`.
- `PrintAssertsServerPart` (new, package-private, one file): `of(String annotations, String serverAsserts)` -> the
  server part or null.
  - With a server file: `new AnnotationLoader().read(client, server)`, of which it takes only `getServerMetrics()`
    and `warnings()`; `file` is the server file.
  - With a client file alone: `read(client)`; a part only when the loader says the block declares something
    (`AnnotationLoader.declaresServerAsserts`, today's private `declaresSomething` made public, one rule); `file` is
    the client file.
  - `problem` is the block's `getUnreadable()`; entries from `ServerGateEvaluation.of(...)` (today's
    `serverEntries`, moved); findings: each loader warning as `AssertionValidator.finding(WARNING, "serverMetrics",
    warning)`, then the evaluation's findings. It never reads `Result.problem()` (the client file's).
- Both pieces write entries and findings through `CiCdJsonSerializer` as today; nothing else is shared.

## Tests first (red)

`PrintAssertsTest`, one test per acceptance scenario 1 to 8 of the spec, written against the new keys, each run on
today's code to see it fail for the reason stated (today's flat keys), then the existing tests moved to the two parts.
The contract test over the goldens reads `client.assertions` and `server.serverAsserts`. C47 reads the parts.

## Gates

`mvn test` (both modules), the js-unit tests, `./test-plans/scripts/run-sanity.sh` while working; a green
`./test-plans/scripts/run-regression.sh` before the push; `./scripts/check-deploy-freshness.sh` after deploying. C47
alone through `run-config-tests.sh --stages C47` before the regression.

## Not in this iteration

The goldens' `.json`/`.xml` (print-asserts is not a report artifact: nothing moves); how either side is judged; the
report page.
