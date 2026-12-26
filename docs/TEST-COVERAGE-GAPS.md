# Test Coverage Gap Analysis — Complete Audit

> **No longer kept up to date (2026-12-19).** WIR's test gaps are now kept in the maintainer's test-coverage map,
> which took over every entry of this file that still holds, each checked against the code of 5.2.1. This file stays
> as a record of 4.0.18, because other files cite its sections; a gap found from now on is not written here.

Comprehensive review of ALL scenarios across runtime, configuration, data, UI, and integration dimensions.

**Last updated:** 2026-10-23 (4.0.18)

No counts are written here, of scenarios, tests or rows. Every one that was drifted within
weeks, and a stale count reads as a verified figure. `./scripts/list-scenarios.sh --count`
prints how many scenarios the runners record, `--text` lists them by runner, and each
runner and `mvn test` print their own totals.

Two things to know when reading a citation:

- `list-scenarios.sh` reads `record` calls only. The `run_test` scenarios of
  `run-all-tests.sh` (E01–E25) and `run-docker-tests.sh` (E16, E17) are not in its list,
  and neither are the exporter scenarios `run-family-cd-tests.sh` records as C01–C08, whose
  ids `run-config-tests.sh` also uses. "C01 (cd)" below means the family runner's.
- E01, E03, E04, E13, E15, E22 and E24 are **manual tier**: `validate_results` asks only
  whether the report files exist, and no spec opens them. A row backed by one of them alone
  is partial, not covered.

## Legend

- [x] Covered — an automated test asserts the scenario
- [~] Partial — adjacent behaviour is tested, or the check is manual
- [ ] Gap — nothing tests it

---

## 1. Runtime Modes

| # | Scenario | Status | Existing Test |
|---|----------|--------|---------------|
| 1.1 | Non-GUI listener mode (`jmeter -n -t test.jmx`) | [x] | E02, E05–E12, E19, E25 (fixtures Playwright opens); S04/E24 smoke |
| 1.2 | GUI listener mode (open JMeter GUI, run, report generates on stop) | [~] | Manual smoke check (the GUI is a thin config wrapper over the `-J` properties tested in C01–C13) |
| 1.3 | `-g -o` CLI pipeline (`jmeter -g results.jtl -o report/`) | [x] | C01–C08 (cd), E20, E26, E27, R06 goldens |
| 1.4 | `-g -o` with `-J` properties (title, filename, baseline, annotations) | [x] | I35 (title), C04/C05 (cd) (filename), C34 (baseline), E26/E27 and C35 (annotations) |
| 1.5 | Docker containerized execution | [x] | E16, E17 (`run-docker-tests.sh`); G01–G05 |
| 1.6 | Listener + `-g -o` collision (both produce report — exporter should skip) | [x] | D01–D06 |
| 1.7 | Multiple Web Insight listeners in same test plan | [x] | A07, A08, C26 |
| 1.8 | GUI **Rebuild report with server data** (the listener's Server data (CSV) field, the button, its result dialog) | [~] | The rebuild and its inputs: `ReportRebuildTest` (equal to the `-g` route), `GuiRebuildTest`, `RebuildRequestTest`, `FieldValueTest`, `WebInsightReportListenerTest` (`LastRun`, the clone link), `WebInsightReportListenerGuiTest` (field round-trip). The click, the status line, the dialog and Open report: manual on Windows, macOS and Linux before a release (`EXPLORATORY-LOG.md`, 2026-10-23); a Swing button is not driven by any suite |

## 2. Output Path Configuration

| # | Scenario | Status | Existing Test |
|---|----------|--------|---------------|
| 2.1 | Custom absolute output directory | [x] | All tests use -Jwebinsight.report.output |
| 2.2 | Default output dir (no -J, writes to working directory) | [x] | C01 |
| 2.3 | Relative output path (`reports/` → resolves from working dir) | [x] | C07 |
| 2.4 | Output dir that doesn't exist (auto-created) | [x] | C08, A11 |
| 2.5 | Path with spaces (`D:\My Reports\load test\`) | [ ] | — (no runner passes one; quoting a `-J` value with spaces is JMeter's) |
| 2.6 | Custom filename | [x] | All tests |
| 2.7 | Default filename (no -J, uses `web-insight-report.html`) | [x] | C01 |
| 2.8 | Filename with `${timestamp}` placeholder | [x] | C05 |
| 2.9 | Custom title | [x] | All tests |
| 2.10 | Default title (no -J, uses "JMeter Web Insight Report") | [x] | C03 |
| 2.11 | Title with special characters (`&`, `<`, quotes) | [x] | C09 |
| 2.12 | Two consecutive runs with `${timestamp}` — unique filenames | [x] | C14 |
| 2.13 | Two runs without timestamp — second overwrites first | [x] | A01, A02, B02, N06 |

## 3. Output File Validation

| # | Scenario | Status | Existing Test |
|---|----------|--------|---------------|
| 3.1 | HTML file exists after test | [x] | All E-tests check this |
| 3.2 | HTML is valid (opens in browser without error) | [x] | Playwright tests |
| 3.3 | JSON file exists alongside HTML | [x] | C04, C06 |
| 3.4 | JSON is valid and has correct schema (testName, status, totalSamples, errorRate, samplers) | [x] | R06 (the goldens diff the whole `.json` of a fixed JTL), CiCdJsonSerializerTest |
| 3.5 | JSON `status` field: PASS when the asserts pass | [x] | E10 |
| 3.6 | JSON `status` field: FAIL when an assert fails | [x] | E11 |
| 3.7 | JSON `status` field: UNKNOWN when no asserts are configured, NOT_EVALUATED when client rules judged nothing | [x] | R06 G1, G19 |
| 3.8 | JSON samplers array has correct count | [x] | R06 goldens, and R07 against JMeter's Aggregate Report |
| 3.9 | JSON samplers have apdex field | [x] | CiCdJsonSerializerTest |
| 3.10 | JSON assertViolations populated when an assert fails | [x] | CiCdJsonSerializerTest |
| 3.11 | JUnit XML generated when `-Jwebinsight.report.junit=true` | [x] | C10 |
| 3.12 | JUnit XML NOT generated by default | [x] | C11 |
| 3.13 | JUnit XML is valid XML with testsuites/testsuite/testcase | [x] | JunitXmlWriterTest |
| 3.14 | JUnit XML: assert failures produce `<failure>` elements | [x] | JunitXmlWriterTest |
| 3.15 | JUnit XML: no asserts = all test cases pass | [x] | JunitXmlWriterTest |
| 3.16 | JUnit XML filename matches HTML filename (.xml extension) | [x] | C10 (C10.html → C10.xml) |
| 3.17 | External data mode:  `web-insight-data.js` created for large tests | [x] | E20, F01, F05, C25 |
| 3.18 | External data mode: HTML loads data via `<script src>` | [x] | E19, E20; external-data.spec.ts |
| 3.19 | HTML + JSON filenames derived correctly (my-report.html → my-report.json) | [x] | C05-C06 |

## 4. Asserts / Apdex Configuration

| # | Scenario | Status | Existing Test |
|---|----------|--------|---------------|
| 4.1 | No asserts (no annotations file) | [x] | E02 (header-global), R06 G1 |
| 4.2 | Blanket (`match: "*"`) rules only | [x] | E10, E11 |
| 4.3 | Rules with per-sampler targets | [x] | AssertionEngineTest |
| 4.4 | Rules on p95, p99, errorRate and mean | [x] | AssertionEngineTest |
| 4.5 | PASS (all inside the bands) | [x] | E10 |
| 4.6 | WARN (value in the warn band) | [x] | GateOutputTest |
| 4.7 | FAIL (value in the fail band) | [x] | E11 |
| 4.8 | Apdex default thresholds (T 500 ms, F 1500 ms), as JMeter's HTML report scores the same file, a transaction's requests counted in the run's score | [x] | LiveStatisticsEngineTest, ApdexFollowsJMeterTest, Playwright samplers-tab |
| 4.9 | Apdex thresholds set: JMeter's two properties, `-Jwebinsight.apdex.threshold` over T, and values that cannot be used | [x] | ApdexFollowsJMeterTest, C12, C50 |
| 4.10 | Apdex score in JSON output | [x] | CiCdJsonSerializerTest |
| 4.11 | Apdex score in samplers table | [x] | Playwright asserts-apdex |
| 4.12 | Apdex color coding (excellent/good/fair/poor/unacceptable) | [x] | Playwright summary-tab |
| 4.13 | Threshold lines on charts (per metric) | [x] | Playwright asserts-chart-lines |
| 4.14 | Threshold line label text per rule | [x] | Playwright asserts-chart-lines |
| 4.15 | A rule stops drawing when its sampler is filtered off the chart | [x] | Playwright asserts-charts |
| 4.16 | A `scope: overall` rule draws whatever the sampler filter says | [x] | Playwright asserts-charts |
| 4.17 | Chart placement seeds a floor on throughput, a ceiling on latency | [x] | Playwright asserts-charts |
| 4.18 | The place button is offered on a report with no rules | [x] | Playwright asserts-charts |
| 4.19 | A gated metric cell shows its own verdict; an ungated one does not | [x] | Playwright asserts-seeding |
| 4.20 | The cell marker names the rule and its limit, and edits it on click | [x] | Playwright asserts-seeding |
| 4.21 | The ⊕ says "Add another" where a rule already exists | [x] | Playwright asserts-seeding |
| 4.22 | A cell is marked as soon as a rule is drafted for it | [x] | Playwright asserts-seeding |
| 4.23 | A capped (>200 match) result set still judges every matched sampler | [x] | Playwright asserts-seeding |
| 4.24 | Header badge reads ASSERTS PASS / WARNING / FAIL | [~] | PASS (E10) and FAIL (E11): header-global, asserts-apdex. ASSERTS WARNING: no fixture's client gate lands on WARN |
| 4.25 | Header badge reads NO ASSERTS DECLARED on a run with no rules | [x] | header-global (E02) |
| 4.26 | Header badge reads ASSERTS NOT EVALUATED when the declared asserts decided nothing | [ ] | computed only (verdict-block.test.js); no fixture renders it |
| 4.27 | Header badge reads SERVER ASSERTS ONLY on a run with no client rule whose server asserts were judged, ASSERTS NOT JUDGED beside them when client rules judged nothing | [~] | ThymeleafReportRendererTest; E27 renders it, no browser test reads it |
| 4.28 | A rule that reads NO VALUE renders as such | [ ] | computed only (asserts-pure.test.js, the parity vectors); no fixture has one, client or server |
| 4.29 | Server board on the interim report and over a refused payload (rows NOT JUDGED with their reason line, chip `Server NOT JUDGED`, its state in data-wir-chip-state) | [~] | server-tab, external-data — over a rewritten or spliced copy; server-fixtures over E28's real interim and refused pages of E26/E19 only; no spec opens a report Java rendered in that state |

## 5. Annotations Configuration

| # | Scenario | Status | Existing Test |
|---|----------|--------|---------------|
| 5.1 | No annotations file — editor shown in Notes tab | [x] | Playwright notes tests |
| 5.2 | Auto-detect `report-annotations.json` in output dir | [x] | E10, E11, E12 |
| 5.3 | Custom annotations path via `-Jwebinsight.report.annotations` | [x] | E26, E27, C35 |
| 5.4 | Annotations with only testNotes | [ ] | — |
| 5.5 | Annotations with only assertions | [x] | E10, E11 |
| 5.6 | Annotations with only timeline markers | [~] | E13 (manual tier) |
| 5.7 | Annotations with everything (notes + asserts + markers + sampler notes) | [x] | E12 |
| 5.8 | Annotations JSON that will not parse — graceful handling | [x] | N02, AnnotationLoaderTest |
| 5.8b | Annotations JSON that parses, whose **rules** are unreadable (listener) | [x] | N08, ErrorSelectorTest, assert-parity-vectors |
| 5.8c | The same, through the `-g -o` exporter — different failure mode (exit 1) | [x] | N09 |
| 5.9 | Missing version field in annotations | [x] | AnnotationLoaderTest |
| 5.10 | Annotations with comparisonThresholds | [x] | AnnotationLoaderTest |
| 5.11 | Timeline markers appear as vertical lines on charts | [~] | asserts-apdex.spec.ts checks the markers list, not the lines on the charts |

**Why 5.8, 5.8b and 5.8c are three rows.** They were one row, marked covered by a unit test, and
that is how a crash in rule evaluation stayed invisible through 19 scenarios, 33 config
tests and 7 error tests. A file that will not parse never reaches the evaluator — the
loader gives up before a rule exists — so N02 could not have caught a rule that parses and
then throws. The distinction is not pedantry: it is the difference between the two failure
modes, and the second one is where the interesting bugs are, because the run has to get all
the way to judging before anything goes wrong. Both rows must stay populated by an
end-to-end test, not only by a unit test: "the report is still generated" is a claim about
a file existing after a run, and nothing below the scenario tier can observe it.

Both ingestion paths, because they are built differently: the exporter re-parses the JTL
where the listener is fed live samples, so "same evaluator" is not "same input". On both,
the report is written with the broken rules isolated (`gate.passed` is the one healthy
rule) and the run exits non-zero as a CONFIG ERROR through `NonZeroExit`, with no stack
trace. N08 asserts that on the listener and N09 on the exporter, so 5.8b and 5.8c are two
rows rather than one with two test names.

## 6. Baseline Comparison Configuration

| # | Scenario | Status | Existing Test |
|---|----------|--------|---------------|
| 6.1 | No baseline — Compare tab hidden | [x] | Playwright compare-tab |
| 6.2 | `baseline.jtl` auto-detected in the output dir — Compare tab shown | [x] | H11 (the listener) and H12 (`-g`), run-family-fh-tests.sh |
| 6.3 | Custom baseline path via `-Jwebinsight.report.baseline` | [x] | CMP (compare-tab.spec.ts), C16, C34 |
| 6.4 | Custom regression thresholds via annotations | [x] | ComparisonResultTest |
| 6.5 | Custom thresholds via `-Jwebinsight.compare.*` properties | [x] | C34, ComparisonThresholdResolverTest |
| 6.6 | Disabled thresholds (-1 value) | [x] | ComparisonThresholdsTest |
| 6.7 | Regression detected (>10% 95% Line increase) | [x] | ComparisonResultTest |
| 6.8 | New sampler (in current but not baseline) | [x] | ComparisonResultTest |
| 6.9 | Baseline with different samplers than current | [x] | ComparisonResultTest |

## 7. Ramp-Up Marking

| # | Scenario | Status | Existing Test |
|---|----------|--------|---------------|
| 7.1 | No ramp-up configured (default) — no overlay | [x] | All tests |
| 7.2 | Ramp-up via `-Jwebinsight.report.rampup=5000` — overlay on charts | [x] | C13 |
| 7.3 | Ramp-up marking visible in Playwright (semi-transparent overlay) | [ ] | — |

## 8. Data Scenarios

| # | Scenario | Status | Existing Test |
|---|----------|--------|---------------|
| 8.1 | Single sampler | [~] | E04 (manual tier); E19 is single-sampler and is opened by external-data.spec.ts |
| 8.2 | Many samplers (20+) | [x] | E05 |
| 8.3 | Zero errors | [x] | E06 |
| 8.4 | 100% errors | [x] | E07 |
| 8.5 | Mixed error codes (400, 401, 404, 500, 503, 504) | [~] | E03, E15 (manual tier) |
| 8.6 | Very long sampler names | [x] | E08 |
| 8.7 | Special characters in sampler names (`&`, `<`, `/`, `?`) | [~] | E01 (URL-like names, manual tier); escaping of hostile names: xss-escaping.spec.ts |
| 8.8 | Transaction controllers (parent/child hierarchy) | [x] | E02 |
| 8.9 | Very short test (1 thread, 5s) | [~] | E24 (S04 smoke: the report is written; nothing reads it) |
| 8.10 | Medium test (50 threads, 120s) | [x] | E02 |
| 8.11 | Large sample volume (210k samples) | [x] | E20 (generated JTL, `-g -o`) |
| 8.11b | Genuine high-throughput load generation | [ ] | Not tested, and not testable as written — no test plan contains an HTTP sampler, so thread count produces rows, not throughput. E18 (100 threads) claimed this and was removed: it asserted only that a file appeared. |
| 8.12 | Utility samplers auto-hidden (JSR223, Debug, BeanShell) | [x] | LiveStatisticsEngineTest |
| 8.13 | Connect time and latency data present | [x] | JtlParserTest |
| 8.14 | Connect time and latency NOT present (JTL without columns) | [x] | JtlParserTest missing-optional |
| 8.15 | Error response bodies captured (listener mode) | [x] | E02 |
| 8.16 | Error URL captured | [x] | LiveStatisticsEngineTest |
| 8.17 | Very large JTL (210k rows, 26MB) | [x] | E20 (a generated 210k-row JTL through `-g -o`, external data forced) |
| 8.18 | Error body truncation (>16KB) | [x] | LiveStatisticsEngineTest |
| 8.19 | Custom max body length via `-Jwebinsight.error.body.maxsize` | [ ] | — |

## 9. JTL Parser Scenarios (for -g -o path)

| # | Scenario | Status | Existing Test |
|---|----------|--------|---------------|
| 9.1 | Standard JTL with all columns | [x] | JtlParserTest |
| 9.2 | JTL with missing optional columns | [x] | JtlParserTest |
| 9.3 | JTL with quoted fields (commas inside quotes) | [x] | JtlParserTest |
| 9.4 | JTL with malformed rows (skips and continues) | [x] | JtlParserTest |
| 9.5 | Empty JTL (header only) | [x] | JtlParserTest |
| 9.6 | JTL with transaction controller naming | [x] | JtlParserTest |
| 9.7 | Very large JTL performance (210k rows) | [~] | E20 generates it; no time bound is asserted |
| 9.8 | Generate report from JTL via `-g -o` (end-to-end) | [x] | C01 (cd), E20, R06 |
| 9.9 | Generate report from JTL with annotations present | [x] | E26, E27, N09, R06 G2–G9 |
| 9.10 | Generate report from JTL with a baseline | [x] | C34 |

## 10. Playwright UI — Still Missing

| # | Scenario | Status | Existing Test |
|---|----------|--------|---------------|
| 10.1 | Drag-and-drop chart reorder (Timeline tab) | [x] | advanced-interactions.spec.ts |
| 10.2 | Drag-and-drop column reorder (Samplers table) | [x] | advanced-interactions.spec.ts |
| 10.3 | Chart zoom via mouse drag | [x] | advanced-interactions.spec.ts |
| 10.4 | Chart pan via shift+drag | [~] | Zoom tested, pan similar mechanism |
| 10.5 | Cross-chart hover sync (hover one chart, tooltip on others) | [x] | advanced-interactions.spec.ts (echarts.connect verified) |
| 10.6 | Time range slider interaction | [x] | advanced-interactions.spec.ts (dataZoom dispatch) |
| 10.7 | Ramp-up overlay visible on charts (when configured) | [~] | C13 generates report, visual verification manual |
| 10.8 | localStorage persistence: ALL settings survive reload | [~] | Dark mode, palette, detail charts, columns |
| 10.9 | localStorage: detail chart config persists | [x] | ui-interactions.spec.ts |
| 10.10 | localStorage: hidden columns persist | [x] | ui-interactions.spec.ts |
| 10.11 | localStorage: chart order persists after drag-reorder | [ ] | — |
| 10.12 | localStorage: filter row collapse persists | [ ] | — (no spec collapses a filter row and reloads) |
| 10.13 | Report title matches `-Jwebinsight.report.title` value | [x] | ui-interactions.spec.ts |
| 10.14 | Default title "JMeter Web Insight Report" when no -J | [x] | C03 |
| 10.15 | Sampler search in filter bar (type partial name → filtered) | [x] | Playwright filter-controls |
| 10.16 | Transaction hierarchy in filter bar (children indented) | [x] | ui-interactions.spec.ts |
| 10.17 | Copy Summary: verify clipboard content is HTML table | [x] | ui-interactions.spec.ts |
| 10.18 | CSV download: verify file is downloaded + content verified | [x] | csv-export.spec.ts |
| 10.19 | Smart Y-axis units (ms → s → min for large values) | [x] | advanced-interactions.spec.ts |
| 10.20 | Chart tooltip shows human-readable duration | [x] | Smart Y-axis test covers formatter |
| 10.21 | Legend truncation (long names cut to 30 chars in legend) | [x] | advanced-interactions.spec.ts (E08) |
| 10.22 | Error Details: JSON response body auto-formatted | [x] | remaining-gaps.spec.ts (pretty-print, syntax highlighting, Copy/Wrap/Raw buttons) |
| 10.23 | Compare tab: live threshold adjustment via Apply button | [x] | remaining-gaps.spec.ts (low threshold → more regressions, high → none) |
| 10.24 | Notes tab: markdown editor live preview | [x] | ui-interactions.spec.ts |
| 10.25 | Notes tab: "Save Annotations" downloads JSON file | [x] | asserts-save.spec.ts (a Notes edit reaches the downloaded document) |

## 11. Data Integrity

| # | Scenario | Status | Existing Test |
|---|----------|--------|---------------|
| 11.1 | Sample counts equal JMeter's Aggregate Report: the whole run against the Aggregate Report in the test plan, each sampler against every row of the file | [x] | R07 (`run_counts_against_jmeter`, `verify-data-integrity.py`) over every fixture, plus E31's `-g` rebuild |
| 11.2 | Error counts equal, the same two ways | [x] | R07 |
| 11.3 | Average response time | [ ] | no tracked check; the 2026-10 Aggregate Report retests measured it equal on 69 runs |
| 11.4 | P95/P99 equal to JMeter's Aggregate Report | [x] | `ResponseTimeDistributionJMeterParityTest` against JMeter's `StatCalculatorLong`; the 69 campaign runs equal value for value (4.2.6) |
| 11.5 | Throughput | [ ] | no tracked check; the 2026-10 Aggregate Report retests measured it equal on 69 runs |
| 11.6 | Samplers table values match JSON output values | [x] | `whole-run-totals.spec.ts` (Samples, Errors and Error % of every row, every fixture) |
| 11.7 | Every tab shows the whole run's counts: the Summary tiles, the Σ Total row and the Timeline's Σ Total lines equal the JSON's totals | [x] | `whole-run-totals.spec.ts`, read off each tab, over every fixture; with R07 holding the JSON to JMeter, a tab that differs from JMeter fails one of the two |
| 11.8 | The Errors tab counts each sampler's failures as the Samplers table does, and names no sampler the table and the filter bar leave out | [x] | `whole-run-totals.spec.ts` |
| 11.9 | Each Samplers row reads as JMeter's own Aggregate Report table writes that row (Average rounded, B8; "/s" for "/sec") | [x] | R07 (`--report-html`, the referee's `shown_*` columns) over every fixture |
| 11.10 | Every reader sees the same page: no number follows the browser's language, no time the reader's zone | [x] | `every-reader-same-page.spec.ts` (en-US in Jerusalem against de-DE in New York, every fixture, every tab, chart, copy and download) |
| 11.11 | A comparison reads each run's whole run: the Compare Σ Total row and the Notes What Changed rows equal each run's own Σ Total row | [x] | `whole-run-totals.spec.ts` on CMP and CMP31 |

R07 compares counts only, exactly, but for an error count it cannot tell from a 2-decimal rate (a row
of more than about 10,000 samples: UNDECIDED, not a failure); how is in § 7 of Instructions.md. It used to be a by-hand comparison
with the HTML report's `statistics.json`, which no runner called.

## 12. Error Handling / Negative Tests

| # | Scenario | Status | Existing Test |
|---|----------|--------|---------------|
| 12.1 | Invalid output directory path → error logged, no crash | [x] | B09 (output path is a file), H04 |
| 12.2 | Read-only output directory → error logged | [x] | C19, B10 |
| 12.3 | Invalid annotations JSON → warning logged, report still generates | [x] | AnnotationLoaderTest |
| 12.4 | Missing baseline.jtl path in -J property → no Compare tab | [x] | N03 |
| 12.5 | Corrupt baseline.jtl → warning logged, no Compare | [x] | H13, run-family-fh-tests.sh (eight baselines that cannot be read, and one with a broken row) |
| 12.6 | Zero samples (empty test run) → report generates without crash | [x] | N01 |
| 12.7 | Sampler name with only special chars | [x] | N05 (empty label) |

---

## Summary

The rows are the summary. A partial is not a pass, so the markers are never rolled
together, and there is no totals table: the one that stood here had drifted from the rows
it claimed to count. To count them, grep the tables, for example
`grep -c '| \[ \] |' docs/TEST-COVERAGE-GAPS.md` for the gaps.

Recent tests not tied to one row: `docs-check-bugs.spec.ts` (the product bugs a docs
review found — Compare Apply, the Default preset, Columns after a drag, Show all, Error
Breakdown fullscreen, and more), `js-unit/docs-links.test.js` (every docs link resolves as
the docs site resolves it) and `js-unit/schema-published.test.js` (the published schema
copy is the plugin's).

---

## 13. Specified, and automated since

These scenarios were designed — entry point, precondition, expected result — before any
runner recorded them. Since pull request #84 (merged 2026-12-21) every row is recorded by a
runner, under the id in the last column, so none is still missing; the rows stay as the
record of what each was designed to show, which the runners' comments cite. They came from
a scenario matrix kept as a spreadsheet outside version control; that file has been
retired, because a hand-maintained list of what the runners cover drifts from the runners
(it had, badly: 43 rows claimed and never executed, 24 executed and never listed) and the
runners are the only list that cannot lie.

`./scripts/list-scenarios.sh` prints what is actually executed, from the runners themselves.
This section was the other half — what was intended and still missing — which is the one
thing that could not be regenerated. A scenario designed from now on goes to the maintainer's
test-coverage map (the note at the top), not here.

| # | Scenario | Expected | Entry | Recorded as |
|---|----------|----------|-------|-------------|
| | **A-Listener repeated runs** | | | |
| A13 | Run the same plan twice into $SHARED under distinct filenames, titles RUN-1 then RUN-2. Compare the runId in each pair. | Two DIFFERENT 16-hex ids. The fingerprint carries startTime as an Instant, so two runs of one unchanged plan are distinct at the millisecond and A04-style same-second col | CLI-listener | A13, run-family-ab-tests.sh |
| A14 | Three filenames in turn: one ending in a space, CON.html, and a 200-character name. | All three rejected, each with a WARN naming the value, each falling back to web-insight-report.html with the report still produced - the A05 shape. Rejected on every plat | CLI-listener | A14, run-family-ab-tests.sh |
| | **B-CLI listener** | | | |
| B13 | One run with JUnit on and external data forced, so all four artifacts exist. Read the runId out of each. | One 16-hex value in all four: inlined into the HTML identity check, first key of web-insight-data.js, first top-level key of the .json, and a property name=webinsight.runId in the .xml | CLI-listener | B13, run-family-ab-tests.sh |
| B14 | Output directory exists and cannot be written; nothing else configured. | Refused BEFORE rendering by a create-and-delete probe write, not by File.canWrite(), which answers true for an ACL-denied directory on Windows and let the whole 1.5 MB re | CLI-listener | B14, run-family-ab-tests.sh |
| B15 | JSON write fails while the HTML succeeds. | HTML kept and the write failure still swallowed - a report without its CI/CD sibling is worth having. What is new is that the run no longer ends well: INCOMPLETE on stder | CLI-listener | B15, run-family-ab-tests.sh |
| B16 | -Jwebinsight.report.failonerror=false with an output path that cannot be written. | Exit 0, exactly as before the default flipped. It buys back the status and nothing else: FAILED is still on the console and the ERROR is still in the log. An unrecognised | CLI-listener | B16, run-family-ab-tests.sh |
| | **D-Both paths** | | | |
| D07 | -e -o over a directory holding a same-named report from an unrelated earlier run; then the same again where the report IS this run (the listener wrote it first). | Opposite answers, both decided on the runId in the .json sibling rather than on the name. The foreign report is OVERWRITTEN with a line saying so; this run own report is  | CLI-both | D07, run-family-cd-tests.sh |
| | **F-External data** | | | |
| F07 | External run into a directory already holding a complete external pair from an earlier run, with THIS run payload path seeded as a directory so its write fails after the HTML has been produced. | Nothing published: all four artifacts are staged before any of them is moved, so a payload that cannot be staged takes its HTML with it. The earlier pair survives byte-id | CLI-listener | F07, run-family-fh-tests.sh |
| | **G-Docker** | | | |
| G06 | Lock spike on the G02 harness: two containers, one bind-mounted lock file, one holding a FileChannel lock for eight seconds while the other spins on tryLock. | Answers whether FileChannel.lock is mutual exclusion or a silent no-op ACROSS CONTAINERS on a Docker Desktop for Windows bind mount. A no-op would mean the publish sequen | Docker | G06, run-family-g-tests.sh |
| | **H-Negative and edge** | | | |
| H08 | No output directory configured anywhere, launched from a working directory that cannot be written. | A report is still produced and the intent line names where it went, absolutely, before any work is done. The default is a probe-tested chain - directory of -l, directory  | CLI-listener | H08, run-family-fh-tests.sh |
| H09 | -Jwebinsight.report.output points at a directory that exists and cannot be written. | Fails, naming the directory, and writes nothing anywhere else. The chain applies to the DEFAULT only: a report that quietly turns up somewhere other than where it was con | CLI-listener | H09, run-family-fh-tests.sh |
| H10 | Run into a shared output directory that already holds another run report-annotations.json, with no annotations configured. | Auto-detection still happens - it is the documented convenience - but it is now a WARN naming the file it adopted, not an INFO. It is an INPUT being read out of an OUTPUT | CLI-listener | H10, run-family-fh-tests.sh |
| | **I-Report title** | | | |
| T01 | Nothing configured anywhere. | Hardcoded default 'JMeter Web Insight Report'. | CLI-listener | T01, run-title-junit-tests.sh |
| T02 | Literal title via -J. | Applied verbatim to HTML, JSON and XML. | CLI-listener | T02, run-title-junit-tests.sh |
| T03 | Literal title in the JMX element. | Applied verbatim. | CLI-listener | T03, run-title-junit-tests.sh |
| T04 | EMPTY -J with a JMX title set. | -J is empty so it falls THROUGH to the JMX field, which wins. Not the hardcoded default. | CLI-listener | T04, run-title-junit-tests.sh |
| T05 | Non-empty -J and a JMX literal. | -J wins. | CLI-listener | T05, run-title-junit-tests.sh |
| T06 | Blank JMX field and no -J. | Hardcoded default. | CLI-listener | T06, run-title-junit-tests.sh |
| T08 | JMX full property reference ${__P(wir.jmx.title)}, property set. | Evaluated to the property's value. | CLI-listener | T08, run-title-junit-tests.sh |
| T09 | Same, property unset. | The __P default argument is used: 'JMX Fallback Title'. | CLI-listener | T09, run-title-junit-tests.sh |
| T10 | JMX PARTIAL reference 'Load ${__P(wir.env)} build ${__P(wir.build)}', both set. | Both substituted, literal text preserved: 'Load staging build 42'. | CLI-listener | T10, run-title-junit-tests.sh |
| T11 | Same, one property missing. | The missing one takes its __P default: 'Load staging build 0'. Surrounding text intact. | CLI-listener | T11, run-title-junit-tests.sh |
| T12 | -J title containing a function reference. | NOT evaluated - the literal ${__P(wir.jmx.title)} becomes the title. | CLI-listener | T12, run-title-junit-tests.sh |
| T13 | -J function reference plus a good JMX literal title. | -J wins and is literal, so the working JMX title is discarded. Worst-of-both combination. | CLI-listener | T13, run-title-junit-tests.sh |
| T14 | Title containing the plugin's own ${timestamp}. | ${timestamp} is a FILENAME placeholder only, so it survives literally in the title. Confirms the two substitution mechanisms do not leak into each other. | CLI-listener | T14, run-title-junit-tests.sh |
| T17 | Non-ASCII title via the JMX path (UTF-8 bytes inside the .jmx). | Round-trips exactly through HTML, JSON and XML. Tests the PLUGIN's encoding with no argv in the way. | CLI-listener | T17, run-title-junit-tests.sh |
| T18 | Very long title (520 characters). | Handled; round-trips intact. | CLI-listener | T18, run-title-junit-tests.sh |
| I37 | -J title of ${__P(env)} with a working literal title in the JMX field. | The title is still the literal ${__P(env)} - -J values are never function-evaluated (F14) and -J still wins (F13) - but an unevaluated ${...} surviving into the rendered  | CLI-listener | T30, run-title-junit-tests.sh (I37 is another scenario there) |
| | **J-JUnit XML** | | | |
| T20 | Nothing set on either surface. | No .xml. Assertion must first prove a report WAS produced - an absence check passes for free when nothing ran. | CLI-listener | T20, run-title-junit-tests.sh |
| T24 | -J false with the JMX checkbox true. | No .xml. Note it disables via the DEFAULT, not by reading the flag - the checkbox is never consulted. | CLI-listener | T24, run-title-junit-tests.sh |
| J35 | -Jwebinsight.report.junit=yes with the JMX checkbox TICKED. | A WARN naming the property and the value it got, and the .xml IS written - from the ticked box, because an unrecognised boolean is treated as UNSET rather than as false,  | CLI-listener | T25, run-title-junit-tests.sh |
