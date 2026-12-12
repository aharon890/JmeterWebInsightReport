# Implementation Plan: Simpler asserts: one true status per assert

**Spec**: [spec.md](spec.md) · **Branch**: `feat/011-simpler-asserts` · **Version**: 5.1.0

## Today (read 2026-12-12)

- The header chip: `ServerGateEvaluation.headerChip()` folds the components and builds a `Chip` that names the worst one
  and counts the rest by state (`getText`: "Server · Kafka FAIL · 1 warn · 1 pass"). `Chip.wordOf` reads NOT_COLLECTED
  as NO DATA and REFUSED as ERROR (spec 008); `getBadgeClass` paints REFUSED with `.badge-error`. The console's
  "Server: NO DATA — …" (`ReportArtifacts.verdictLine`, the log lines in `ServerGateEvaluation.of`) reads the same word.
- The Summary card: `report.js` `renderSummaryCard` prints the word from `chartData.serverVerdict` (`GatePayloadBuilder
  .verdictOf`: status, the chip's component, label, others, othersText), a sub-line "2 components, 12 server asserts —
  the worst component is the server verdict", one chip per component (`.wir-gate-counts`) and "Needs looking at".
- The words: `NotJudged.Group.word()` gives ERROR, NO DATA, SKIPPED, DISABLED; `label()` is the lower-case word the
  console counts with (`GateSummary.notJudgedCounts`: "2 error, 1 no data"). The page mirrors it in `WIR.status`
  (`GROUP_WORD`, `DISPLAY`, `SORT_RANK`, `STATUS_ORDER`, `groupCounts`); the parity vectors' `groupWords` hold both.
  The Server tab's box (`problemsHtml`) counts ERROR and NO DATA and names SKIPPED after them.
- The JSON: `CiCdJsonSerializer.serialize` writes `status` as `overallStatus` or `UNKNOWN`, so a declared client gate that
  judged nothing reads `UNKNOWN` beside `gate.status` `NOT_EVALUATED`.
- The client badge: `report.html` reads `SERVER ASSERTS ONLY` whenever the server side was evaluated and the client
  verdict is null, so declared client rules that judged nothing beside judged server asserts never read ASSERTS NOT JUDGED
  (`assertsDeclared` is overwritten by the server in `ThymeleafReportRenderer.render`).

## Design

1. **The header chip** is the side's word only. `headerChip()` returns a `Chip` of one state: `serverStatus()` on an
   evaluated run (PASS, WARN, FAIL or NOT_EVALUATED, the last also when no component was reported), REFUSED or
   NOT_COLLECTED otherwise. `getText()` is "Server " and the word ("Server WARN"; the badge's CSS draws it in capitals,
   and the page text stays apart from the console marker `SERVER NOT JUDGED`). `wordOf` reads NOT_COLLECTED and REFUSED
   as NOT JUDGED; REFUSED is painted `badge-none`, and `.badge-error` goes. The tooltip still says which state it is
   (four texts: refused, nothing collected, nothing judged, a verdict). The Chip's component, label and counts go, with
   the `verdictOf` keys that copied them. `data-wir-chip-state` stays.
2. **The client badge** reads ASSERTS NOT JUDGED whenever client rules were declared and none was judged: the template
   asks a new `clientAssertsDeclared` (the client gate's `hasGate()`), so SERVER ASSERTS ONLY is left for a run with no
   client rule.
3. **The Summary card**: the word, one count line, "Needs looking at". Java writes the line, so one sentence serves the
   card and Copy Verdict: `GateSummary.countsText()` ("4 passed, 1 warned, 1 failed, 5 not judged, 1 disabled", zero
   parts left out, the console's order), and `verdictOf` ships `countLine`, "12 server asserts: " and that text, from
   `GateSummary.of(server.results())`. `ReportArtifacts.appendCounts` writes through `countsText()` too. The component
   chips go from the card (they stay on the Server tab). The interim and refused cards keep their sentences. Among the
   NOT JUDGED rows of "Needs looking at", a config error sorts first. Copy Verdict's server line: "Server: WARN — 34
   server asserts: 32 passed, 2 warned".
4. **One word**: `Group.word()` is NOT JUDGED for ERROR, NO_DATA and SKIPPED, DISABLED for DISABLED; `label()` follows.
   The groups, their order and `wireName()` stay: they are the JSON's `notJudgedGroup` and `whenNoData`'s test.
   `notJudgedCounts()` merges the three into one "N not judged" entry, then "N disabled". The log lines print "N not
   judged, N disabled" instead of "N not judged (…)". On the page, `GROUP_WORD`, `SORT_RANK` and `STATUS_ORDER` read
   FAIL, WARN, NOT JUDGED, PASS, DISABLED; `groupCounts` merges as Java does; the Asserts toolbar's "(could not run)"
   hint goes (the row's reason and the broken-rule banner say it). On the Server board an uncollected row reads NOT
   JUDGED too, so there is one NOT JUDGED chip. The not-judged box counts every NOT JUDGED row ("5 server asserts were
   not judged") and its fatal sentence names "the N that could not run" and "the N under the coverage floor". One look
   for NOT JUDGED, the muted grey; the CSS for the retired words goes, and `.wir-count-not-judged` and its pressed chip
   come. Sentences that named a retired word (the stale row, the seed, the no-data warning, the retired `onMissing`
   key) say NOT JUDGED or describe the data; data cells ("— no data —", the picker's observed NO DATA, the Collection
   panel's Grafana word) stay.
5. **The JSON's `status`**: `NOT_EVALUATED` when the client gate was declared (`gate.hasGate()`, never `gate != null`:
   a run with no rule hands over an empty gate) and judged nothing, a DISABLED-only file included, as `gate.status`
   says; `UNKNOWN` stays for no client rule, a missing or unreadable file included. Same key, same place.
6. **Unchanged**: judging, exit codes, JUnit, STRICT and the jq lines, `notJudged`, `notJudgedGroup`, every other JSON
   key, NEEDS RE-COLLECTION and NOT RE-JUDGED.

## Tests (red first)

- `GateSummaryTest` (merged counts, `countsText`), `NotJudgedTest` (the words, `wireName` unchanged), the parity vectors:
  `groupWords` moves, and a new `chipWords` block holds `Chip.wordOf` (`ServerParityTest`) and `chipLabel`
  (`server-parity.test.js`) to one list.
- `ServerGateEvaluationTest`, `ReportArtifactsTest`, `ServerMetricsGenerationTest`, `GatePayloadTest`,
  `ThymeleafReportRendererTest` (the client badge): the chip's text and class, the console lines, `countLine`.
- `GateOutputTest`: `NOT_EVALUATED` for rules declared and none judged (unmatched, DISABLED-only, INVALID-only),
  `UNKNOWN` for no file and for an empty gate. A new golden **G19** (an unmatched and a disabled client rule over
  `plain.jtl`) pins the `-g` path; no other golden moves.
- js-unit: `server-problems`, `server-when-no-data`, `verdict-block`, `asserts-cosmetics`, a Summary card test.
- Browser specs that hold the words, the chips, the order, the header and the card (the maps in the workbook's
  `JmeterWebInsightReport/tmp/011-map/` list them); `save-from-page.js` (C38).
- `mvn test`, js-unit, R06, the full regression, `check-deploy-freshness.sh`.

## Stages

1. Core: the words, the merged counts, `countsText`; the vectors (Java and js-unit), red then green.
2. Java: the chip, the console, `verdictOf`, the client badge, the JSON's `status`, G19.
3. The page: `WIR.status`, the card, the box, the board, Copy Verdict, CSS; js-unit and browser specs.
4. Documents, the schema description, CLAUDE.md, `docs/todo.md`.
5. Version 5.1.0, build and deploy, the full regression, the report example, the docs screenshots, the owner's
   before and after screenshots (Light theme).

<!-- made with love for performance testing -->
