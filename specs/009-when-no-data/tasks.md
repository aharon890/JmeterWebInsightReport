# Tasks: `whenNoData`

- [x] T001 Vectors and the `decidedBy` check in the three runners; red on both sides.
- [x] T002 Java: bean, mapper, model, result, evaluator; `ServerParityTest` green.
- [x] T003 Page: reader, mirror, board; js-unit `server-parity.test.js` green.
- [x] T004 JSON and JUnit, red first in their tests.
- [x] T005 Schema both copies, the onMissing sentence, docs.
- [x] T006 Version 4.11.0; `mvn test`, js-unit, goldens unchanged, sanity.
- [x] T007 Golden G18 (`gate-server-when-no-data.json` over G5's payload): the only new baselines; G1-G17 unchanged.

Results, 2026-12-11: the parity vectors 241 cases (19 new) and 4 gate cases (1 new). Red first on both sides: the node
runner failed 11 of the new checks before the page change; with the Java judging line removed the Java runner failed 8.
`mvn test` 842 (core) + 1239 (report, 2 skipped as before), js-unit 47 files PASS (the new
`server-when-no-data.test.js` 11/11, red when its two page changes are switched off), goldens 17 sets (G18 new).
- [x] T008 Full regression on b7f51d7: 8 of 8 stages, 1305 browser tests (10m55s); `check-deploy-freshness.sh` quiet.
  Pushed with this line, which changes no stamped file; pull request stacked on #69. Nothing merges without the owner.
