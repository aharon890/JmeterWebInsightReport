# Tasks: spec 012

- [x] T001 Red: `CiCdJsonSerializerTest` key lists for `samplers[]` and `total` with the new keys; KB/s values; null on
  a run that does not measure bytes; `exact` only where rounding changed a figure; nesting keys; `generator` last.
- [x] T002 Red: `JunitXmlWriterTest` every suite has `webinsight.version`.
- [x] T003 Red: the page footer names the version (`ThymeleafReportRendererTest`).
- [x] T004 `report/PluginVersion`; `PrintAsserts` reads it.
- [x] T005 `CiCdJsonSerializer`: the new keys.
- [x] T006 `JunitXmlWriter`: the version property. Template footer.
- [x] T007 Canonicalisers drop `generator` and `webinsight.version`; goldens and R08 re-accepted.
- [x] T008 Tutorial 11, FEATURES.md.
- [x] T009 `run-regression.sh` green (17 Dec 2026: 8 of 8 stages, R05 1305 passed, plugin 5.2.0); PR.
