# Plan: spec 012

## Constitution check

- I (go-ahead): the owner approved the re-test plan on 2026-12-17.
- II (follows JMeter): the KB/s columns are JMeter's Aggregate Report's; the exact figures are the same values, unrounded.
- III (tests gate): red first in `CiCdJsonSerializerTest`, `JunitXmlWriterTest`, `ThymeleafReportRendererTest`; R06, R08
  re-accepted; full regression before the push.
- IV (one artifact): no new dependency.

## Where

- `CiCdJsonSerializer.serialize`: `samplers[]` after `max`; `total` after `throughput`; `generator` last in the root.
  `exact` through the same rule `ReportDataSerializer.exact` uses (only where round2 changed the value).
- The version: `PrintAsserts.version()` moves to `report/PluginVersion` (one reader), and `PrintAsserts`, the JSON,
  `JunitXmlWriter.appendRunIdProperty` and the template's footer (`ThymeleafReportRenderer` context `pluginVersion`) read it.
- `test-plans/scripts/canonicalise-artifact.py`: `generator` beside `runId` in `DROP_KEYS`; the JUnit canonicaliser
  drops the `webinsight.version` property as it drops `webinsight.runId`.
- Docs: Tutorial 11's key lists, FEATURES.md.

## Stages

1. Red: the new tests fail on main's serializer (key lists, values, null for k6, exact, nesting, version).
2. Green: the code; `mvn test`.
3. Goldens and run data re-accepted (`run-goldens.sh --accept`, R08's expected), each changed line read.
4. Docs; `run-regression.sh` green; PR.
