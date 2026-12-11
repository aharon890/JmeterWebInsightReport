# Tasks: The rate window follows the scrape interval

- [x] T001 Version 4.12.0; the snapshot of every catalogue identity from today's code (`catalogue-identities-at-15s.json`,
  143 metrics x 3 matches, generated from the 4.10.0 classes before any change).
- [x] T002 Red: `CatalogueTest` (snapshot, 30 s / 60 s fills, no `[1m]`), `RateWindowTest`, `ServerMetricsMapperTest`.
  The snapshot test ran green against the old type files first (54 run, 0 failed), then the rest red (compile).
- [x] T003 `RateWindow`, `CatalogueMetric`, `ServerMetricsConfig.rateWindow`, the mapper; the type files (100 windows in
  11 files); green. Core: 860 run, 0 failed.
- [x] T004 Red then green: the payload key, the loader's refusal, the report's mapping from the payload, the payload writer
  (`ServerMetricsPayloadLoaderTest`, `ServerMetricsPayloadWriterTest`: 33 run, 2 red, then 0 failed).
- [x] T005 Red then green: the page's fill (js-unit `server-rate-window.test.js`, the same snapshot: 1 of 4, then 4 of 4).
- [x] T006 Red then green: `PrometheusSource.scrapeIntervals`, `Collector.scrapeIntervals` (`SourcesAndCollectorTest`),
  `WirCollect`'s flags, lines and step (`WirCollectTest`, 6 red then 47 run 0 failed); the reader options and
  `PropertyCheck` (`PropertyCheckTest`, 1 red then 11 run 0 failed).
- [x] T007 Documents: Tutorials 13-16, FEATURES.md, CLAUDE.md, `--help`. docs-links 299 links PASS.
- [x] T008 Gates: `mvn test` (core 860/0, report 1226/0, 2 skipped as before), js-unit (47 files PASS), R06 (16 artifact
  sets unchanged), config tests C35-C48 (12 of 14; C38 and C46 fail on spec 008's stale `save-from-page.js`
  expectation, fixed on feat/008 in 309c2ee); the live check against prom/prometheus:v2.53.0 scraping
  every minute: read 1m, window [4m], step 1m, the ${rateWindow} assert PASS at 0.0443, the fixed [1m] one NO DATA.
- [x] T009 Stacked on spec 009 (merge 32bd4ba; the pom keeps 4.12.0). On the combined tree: `mvn test` 860 + 1250
  run, 0 failed (2 skipped as before); full regression 8 of 8 stages, 1305 browser tests (R06: 17 sets, G18 included);
  `check-deploy-freshness.sh` quiet. Pushed with this line; pull request stacked on #70. Nothing merges without the owner.

<!-- made with love for performance testing -->
