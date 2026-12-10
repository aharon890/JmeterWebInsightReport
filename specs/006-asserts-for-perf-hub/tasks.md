# Tasks: spec 006, iteration 14 (`print-asserts` answers in two parts)

- [x] T140 Red: `PrintAssertsTest` cases for spec scenarios 1 to 8 (client file alone; server file alone; the pair;
  good beside broken both ways and a missing file; a combined file that binds, and a client file whose old
  `serverMetrics` block does not bind, asked about alone: client part clean, server part holds the block's problem;
  an old block beside a server file, its warning in the server part; no finding crosses; an unreadable client file
  alone has no server part). Run on 78f881a: each
  fails for the flat keys.
- [x] T141 `AnnotationLoader.declaresServerAsserts` public (today's `declaresSomething`); `PrintAssertsClientPart`
  and `PrintAssertsServerPart`; `PrintAsserts.input` writes the two parts; `formatVersion` 2.0; `--help` text.
- [x] T142 The existing `PrintAssertsTest` tests and the goldens contract test read the two parts; all green.
- [x] T143 C47 (`run-config-tests.sh`) reads the two parts; `--stages C47` green.
- [x] T144 Docs: Tutorial 12's section is the contract's home (every key and rule); Tutorial 16 and 17,
  `FEATURES.md`, `Instructions.md` (C47), `README.md`; WIR `CLAUDE.md`'s `print-asserts` paragraph. Outside the
  repository: the workbook's `tmp/project-convention/contract.md` section 2 becomes a pointer to Tutorial 12.
- [x] T145 Revision 4.8.3; build and deploy; `check-deploy-freshness.sh`; `mvn test`, js-unit, sanity, full
  regression with counts. Commit on `feat/006-asserts-for-perf-hub`, push, PR #67's body. Security bar: WIR's code
  scan runs only on a pull request that targets `main`, and #67 targets #66's branch, so the scan of this code comes
  when #67 is pointed at `main` (a merge condition, review item A2). Report that, and that the change adds no
  dependency and reads no input the command did not read before.
- [x] T146 For the owner: `print-asserts` over the G14 pair, the answer drawn as a picture with the client part and
  the server part marked, saved under the workbook's `tmp/project-convention/part-2-screens/`.
