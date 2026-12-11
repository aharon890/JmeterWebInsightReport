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
- [ ] T009 The owner sees the words with screenshots and answers the three open questions (spec.md); then commit,
  push and the pull request stacked on #68. Nothing merges without the owner.

<!-- made with love for performance testing -->
