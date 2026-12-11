# Implementation Plan: Three words for "no verdict"

**Spec**: [spec.md](spec.md) · **Branch**: `feat/008-three-words-for-not-judged` · **Version**: 4.10.0

## Today (read 2026-12-11)

- `core/assertion/NotJudged.java`: the eight reasons, each with `phrase()`, `wireName()`, `countKey()`, `label()`
  (the console's "2 invalid, 1 unmatched"), `isConfigError()` and `serverOnly()`, every one an exhaustive switch.
- The JSON writes a reason as `notJudged` in `CiCdJsonSerializer` (client results, line 701) and `GatePayloadBuilder`
  (the page's payload, lines 337 and 371); the server asserts go through the same writers (`putNotJudged`).
- The page: `report.js` `DISPLAY` (line 7908) turns each reason into its own word, `SORT_RANK` and `STATUS_ORDER` order
  rows and chips by those words, `CHIP_LABEL` writes NOT_EVALUATED as NOT EVALUATED. The comment above `DISPLAY` says
  why the reasons were expanded: each has its own fix. G2 keeps the fix visible in the sentence under the word.
- Java's own display words: `ServerGateEvaluation.headerChip` (lines 969-970: NOT EVALUATED, NOT COLLECTED, and
  `REFUSED`), the console's count lines in `GateEvaluation` (190), `ServerGateEvaluation` (449, 1049) and
  `ReportArtifacts` (462, 490, 510).
- JUnit (`JunitXmlWriter`) and STRICT (`jq-gate.txt`) read the reasons, not words, and do not change.

## Design

1. `NotJudged.Group` (NO_DATA, ERROR, SKIPPED, DISABLED), each with its `word()` ("NO DATA", "ERROR", "SKIPPED",
   "DISABLED") and `wireName()`; `NotJudged.group()` an exhaustive switch. One vectors file,
   `jmeter-report-core/src/test/resources/assertion/not-judged-groups.json` (reason, group, word), read by
   `NotJudgedTest` and by `test-plans/js-unit/not-judged-groups.test.js` against the page's mirror.
2. The JSON: `notJudgedGroup` written right after every `notJudged`, by the same writer, in the JSON and the page's
   payload. The goldens are re-accepted, and a check script shows the diff is that one key and nothing else.
3. The console: the count lines read "2 error, 1 no data" (`Group.word()` in lower case, groups in the order ERROR, NO
   DATA, SKIPPED, DISABLED); a component or run with nothing judged reads NOT JUDGED.
4. The page: `DISPLAY` maps each reason to its group's word; `SORT_RANK` and `STATUS_ORDER` become FAIL, WARN, ERROR,
   PASS, SKIPPED, NO DATA, DISABLED (ERROR above PASS, as the three config errors sat; LOW COVERAGE moves into SKIPPED,
   below PASS); `CHIP_LABEL` NOT_EVALUATED reads NOT JUDGED. The sentence under each not-judged row is unchanged. The
   header chip: NOT COLLECTED reads NO DATA, REFUSED reads ERROR; the state names inside the code and the JSON stay.
   Colours: NO DATA and SKIPPED the muted grey of a skipped test, ERROR the error red-orange (Grafana's "Error" state),
   one CSS class per word.
5. The documents: every place that lists a reason as a status word says the group's word with the reason as detail;
   one note that LOW COVERAGE reads SKIPPED and STRICT still treats it as a check that never ran.

## Tests (red first)

- `NotJudgedTest`: the group of every reason from the vectors; the switch has no default.
- js-unit `not-judged-groups.test.js`: the page's mirror against the same vectors.
- `CiCdJsonSerializerTest`: `notJudgedGroup` beside each `notJudged`, client and server; no key of today moved.
- R06 goldens: re-accepted; `test-plans/scripts/` diff check that only `notJudgedGroup` lines were added.
- `JunitXmlWriterTest` and the JUnit goldens: unchanged.
- Browser specs that hold the words (E25 client states, E26 server states, chips, filters, sort): the new words.
- The full regression, green.

## Stages

1. Core group and vectors (Java + js-unit), red then green.
2. The JSON field; goldens re-accepted; the diff check.
3. Console words.
4. The page: words, order, chips, header chip, colours; browser specs.
5. Documents.
6. Version 4.10.0, build and deploy, the full regression, screenshots for the owner (E25 and E26, light and dark).

<!-- made with love for performance testing -->
