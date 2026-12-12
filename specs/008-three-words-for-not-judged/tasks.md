# Tasks: Three words for "no verdict"

- [x] T001 Vectors (built as `reasonGroups`/`groupWords` in the server parity vectors); `NotJudgedTest`, `ServerParityTest` and js-unit `server-parity.test.js` red.
- [x] T002 `NotJudged.Group`, `NotJudged.group()`, the page's mirror; both tests green.
- [x] T003 `CiCdJsonSerializerTest` red for `notJudgedGroup`; the writers; green.
- [x] T004 R06 goldens re-accepted; the diff is `notJudgedGroup` only.
- [x] T005 Console count lines and NOT JUDGED; the tests that read them.
- [x] T006 The page: `DISPLAY`, `SORT_RANK`, `STATUS_ORDER`, `CHIP_LABEL`, header chip, CSS; browser specs.
- [x] T007 Documents.
- [x] T008 Version 4.10.0, build and deploy, `mvn test`, the full regression, screenshots for the owner. (2026-12-11:
  `run-regression.sh` 8 of 8 stages, R05 1304 of 1304, after two findings: the first run's live smoke failed once on
  JMeter's shared `temp` folder while four `-g` producers ran side by side (passed alone; a harness race older than this
  spec), and U9b still pinned "invalid (could not run)", now "1 error (could not run)". `check-deploy-freshness.sh`
  quiet. Screenshots: the workbook's `tmp/wider-testing/screens/008/`, on the owner's review page.)
- [x] T009 The owner sees the words with screenshots and answers the open questions (spec.md). (2026-12-11: the
  words stay as built; question 4 "Count as the words do".)
- [x] T010 The Server tab's box counts as the words do (question 4), red first: `js-unit/server-problems.test.js`
  (8 cases, 7 red on the old box), the E28 pin in `server-fixtures.spec.ts` (4 became 5: the NO VALUE row is NO DATA
  and is now counted), a new E26 pin in `server-board.spec.ts`, the Server tab tutorial.
- [x] T011 Push and the pull request stacked on #68, after the full regression. Nothing merges without the owner.
  (2026-12-11: regression 4 at 4c8d181, 8 of 8 stages, 1305 browser tests; pushed with this line, which changes no
  stamped file.)

<!-- made with love for performance testing -->
