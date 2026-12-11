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
   "DISABLED") and `wireName()`; `NotJudged.group()` an exhaustive switch. The definition is two blocks of the
   server parity vectors, `reasonGroups` and `groupWords` (built: no new vectors file, the existing one already holds
   every reason), read by `ServerParityTest` and by `server-parity.test.js` against the page's `REASON_GROUP` and
   `GROUP_WORD`.
2. The JSON: `notJudgedGroup` written as the **last** key of every not-judged entry (`putNotJudgedGroup`; key order is
   the contract, so nothing that was there moves), in the JSON and in `print-asserts`. The page's server entries get it
   through the shared builder, before the page-only `figures`; the page's client rules do not carry it, the page reads
   the word from `REASON_GROUP`. The goldens are re-accepted; a throwaway script under `tmp/` (not committed) showed
   each one equal to the previous golden once the key is removed, key order included.
3. The console: the count lines read "2 error, 1 no data" (`Group.word()` in lower case, groups in the order ERROR, NO
   DATA, SKIPPED, DISABLED); a component or run with nothing judged reads NOT JUDGED.
4. The page: `DISPLAY` maps each reason to its group's word; `SORT_RANK` and `STATUS_ORDER` become FAIL, WARN, ERROR,
   PASS, NO DATA, SKIPPED, DISABLED (ERROR above PASS, as the three config errors sat; LOW COVERAGE moves into SKIPPED,
   below PASS; built in this order, NO DATA before SKIPPED, as UNMATCHED and NO VALUE sat above LOAD NOT ACHIEVED's
   neighbours before); `CHIP_LABEL` NOT_EVALUATED reads NOT JUDGED. The Summary strip and the toolbar count by group
   ("1 error, 1 no data"), as the console does. The sentence under each not-judged row is unchanged. The
   header chip: NOT COLLECTED reads NO DATA, REFUSED reads ERROR; the state names inside the code and the JSON stay.
   Colours: NO DATA and SKIPPED the muted grey of a skipped test; ERROR, as built, keeps INVALID's look (the fail
   colours with an outline) rather than a new red-orange, so it reads as the state it replaces. One CSS class per word,
   and `.badge-error` for the header chip. Asked of the owner with the screenshots.
5. The documents: every place that lists a reason as a status word says the group's word with the reason as detail;
   one note that LOW COVERAGE reads SKIPPED and STRICT still treats it as a check that never ran.

## Tests (red first)

- `NotJudgedTest`, `ServerParityTest`: the group of every reason, and every group's word, from the vectors; the switch
  has no default.
- js-unit `server-parity.test.js`: the page's mirror against the same vectors.
- `CiCdJsonSerializerTest`: `notJudgedGroup` beside each `notJudged`, client and server; no key of today moved.
- R06 goldens: re-accepted; the tmp script above showed only `notJudgedGroup` was added.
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
