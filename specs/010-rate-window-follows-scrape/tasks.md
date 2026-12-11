# Tasks: The rate window follows the scrape interval

- [ ] T001 Version 4.12.0; the snapshot of every catalogue identity from today's code (`catalogue-identities-at-15s.json`).
- [ ] T002 Red: `CatalogueTest` (snapshot, 30 s / 60 s fills, no `[1m]`), `RateWindowTest`, `ServerMetricsMapperTest`.
- [ ] T003 `RateWindow`, `CatalogueMetric`, `ServerMetricsConfig.rateWindow`, the mapper; the type files; green.
- [ ] T004 Red then green: the payload key, the loader's refusal, the report's mapping from the payload, the payload writer.
- [ ] T005 Red then green: the page's fill (js-unit, the same snapshot).
- [ ] T006 Red then green: `PrometheusSource.scrapeIntervals`, `Collector.scrapeIntervals`, `WirCollect`'s flags, lines and
  step; the reader options and `PropertyCheck`.
- [ ] T007 Documents.
- [ ] T008 Gates: `mvn test`, js-unit, R06 unchanged, config tests; the live check.

<!-- made with love for performance testing -->
