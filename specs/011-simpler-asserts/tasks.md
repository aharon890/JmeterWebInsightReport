# Tasks: Simpler asserts: one true status per assert

- [x] T001 Red: `GateSummaryTest` (merged counts, `countsText`), `NotJudgedTest` (words), the vectors' `groupWords` and a
  new `chipWords` block, `ServerParityTest` and js-unit `server-parity.test.js`.
- [x] T002 `Group.word()`, `notJudgedCounts()`, `countsText()`; the page's `GROUP_WORD`, `CHIP_LABEL`; green.
- [x] T003 Red: the chip's text, class and title (`ServerGateEvaluationTest`), the console (`ReportArtifactsTest`,
  `ServerMetricsGenerationTest`), `countLine` (`GatePayloadTest`), the client badge (`ThymeleafReportRendererTest`),
  the JSON's `status` (`GateOutputTest`).
- [x] T004 `headerChip`, `Chip`, `verdictOf`, `appendCounts`, the log lines, the template, `CiCdJsonSerializer`; green.
- [x] T005 G19 golden (`gate-judged-nothing.json`), accepted and committed with the fix; R06 green.
- [x] T006 Red: js-unit `server-problems`, `server-when-no-data`, `verdict-block`, `asserts-cosmetics`, the card.
- [x] T007 The page: `SORT_RANK`, `STATUS_ORDER`, `groupCounts`, the toolbar, the card, the box, the board, Copy
  Verdict, the sentences, CSS; green.
- [x] T008 Browser specs and `save-from-page.js` moved to the new words; the blind ones retargeted to the reason.
- [x] T009 Documents, both schema copies, CLAUDE.md, `docs/todo.md` (items 89 and 102), `TEST-COVERAGE-GAPS.md`.
- [ ] T010 Version 5.1.0, build and deploy, `mvn test`, js-unit, the full regression, `check-deploy-freshness.sh`,
  `refresh-report-example.sh`, the docs screenshots.
- [ ] T011 The owner's before and after screenshots (Light theme); push and the pull request. Nothing merges without
  the owner.

<!-- made with love for performance testing -->
