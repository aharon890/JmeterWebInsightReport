# Implementation Plan: The rate window follows the scrape interval

**Spec**: [spec.md](spec.md) · **Branch**: `feat/010-rate-window-follows-scrape` · **Version**: 4.12.0

## Today (read 2026-12-11)

- The catalogue (`core/servermetrics/catalogue/*.json`): 100 `[1m]` windows in 11 type files, 143 metrics.
  `CatalogueMetric.expandMatch` fills `${match}`/`${andMatch}`; `query(backend, match)` and `identity(match)` are what
  every Java reader resolves a catalogue metric by: the mapper (`ServerMetricsMapper.readKpi`, the assert's `query`),
  the collector's catalogue extras and its neutral check (`Collector.collectCatalogue`, `catalogueRequests`,
  `neutralMetricOf`) and the payload writer's `catalogueMetricsOf` (`judgedActuals`).
- The page: `expandMatch` and `catalogueIdentity`, called only from `kpiFromJson`, which every page path goes through
  (the board's lookup, Validate query, the picker's "this run", Set thresholds, Generate).
- An assert's `query` is the series' identity: the evaluator, the payload writer and the page find a series by it
  (`findByQuery`/`findSeries`), first as the series' `query`, then its `resolvedQuery`.
- `Interpolation` resolves `${env.*}`, `${run.*}`, `${secret.*}` at collect time and refuses any other `${...}` left over.
- `PrometheusSource` asks `query_range` only; its tests fake HTTP (`FakeHttp`) and once use the JDK's own `HttpServer`.
- The `-g` CSV route's reader options are `ReportRebuild.CSV_OPTIONS`; `PropertyCheck.KNOWN` is built from that table.

## Design

1. `core/servermetrics/RateWindow`: value class (millis, text). `DEFAULT` = 4 x 15 s = `1m`. `format` writes the largest
   whole unit of ms, s, m, h, d. `parse` reads Prometheus's duration grammar (`1m30s`, `500ms`, `1d`...). `fill(text)`
   replaces `${rateWindow}`; a null window is the default.
2. The type files: `[1m]` to `[${rateWindow}]`, by a script over the files (not committed), after the snapshot test.
3. `CatalogueMetric`: `query(backend, match, window)`, `identity(match, window)`; the two-argument forms fill the default,
   so every existing caller and test reads today's text. `ServerMetricsConfig` gets `rateWindow()` (set by the mapper,
   kept by `withSource`). The mapper: `map(json)` is `map(json, null)`; `readKpi` fills the identity and a written query
   with the window. The collector and the payload writer resolve with `config.rateWindow()`.
4. The payload: `ServerMetricsPayload.rateWindow` (after `environment`, NON_NULL); the collector writes it only when not
   the default; its setter refuses a text that is not a Prometheus duration, so the loader's UNREADABLE refusal says it.
   `collectionId` needs nothing: it already hashes every resolved query. The report: `ServerGateEvaluation` maps with
   `payload.getRateWindow()`. The page's copy: `ServerMetricsPayloadWriter` writes `rateWindow` only when present.
5. The page: a module value `runRateWindow` set in `readPayload` from `data.serverMetrics.rateWindow` (else `1m`);
   `expandMatch`'s sibling `fillRateWindow`; `catalogueIdentity` and the written query in `kpiFromJson` fill it. A test
   seam `_setRateWindow` for js-unit.
6. `PrometheusSource.scrapeIntervals(source)`: `GET <url>/targets?state=active`, the range queries' headers, its
   `httpFailure`/`describe`, its `Redaction.url`; answers the largest interval, the distinct ones, the target count, or
   the reason it could not. `SeriesSource.scrapeIntervals` defaults to "not known" for the other readers.
   `Collector.scrapeIntervals(config, env, run, source)` resolves the URL as `collect` does and masks its secrets by value.
7. `WirCollect`: the flags (parsed and refused in `parseArgs`); after the annotations are read, the scrape interval
   (given, else read from a live Prometheus, else 15 s), the window (given, else 4x), one console line saying which,
   the mapping under that window, and Prometheus's default step from the scrape interval. `--help` and `USAGE` list both.
8. `ReportRebuild.CSV_OPTIONS` gains `scrapeinterval` and `ratewindow` (so `PropertyCheck.KNOWN` does).
9. `Interpolation`'s leftover sentence names `${rateWindow}` among what is resolved.
10. The documents: Tutorial 16 (the flags, the reader options, the payload key), 15 (the catalogue's window, `${match}`
    beside it), 14 (where it matters for a CSV), 13's rate tips, FEATURES.md, CLAUDE.md "Server asserts" in two sentences.

## Tests (red first)

- `CatalogueTest`: the snapshot equality at the default (green before and after, by design); `[2m]` at 30 s, `[4m]` at
  60 s for every rate metric; no `[1m]` left in any type file; `${rateWindow}` allowed by the slot check.
- `RateWindowTest`: format, parse, fill, the default.
- `ServerMetricsMapperTest`: a catalogue assert and a custom `${rateWindow}` query under a 60 s window.
- `SourcesAndCollectorTest`: the targets request against the JDK's `HttpServer` (the token, one interval, disagreeing
  ones, an error, no targets, no field), and the collector's `rateWindow` key only off the default, with the catalogue's
  extras filled.
- `WirCollectTest`: the flags' refusals, `--help`, the console line for given / read / unreadable, the payload key, the
  default step from the scrape interval, the committed payloads unchanged.
- `PropertyCheckTest`: the two names known.
- Report side: `ServerGateEvaluation` over a payload collected at 60 s judges its catalogue assert (no NOT_REQUESTED);
  the payload writer's `rateWindow`; the loader refuses a bad `rateWindow`.
- js-unit: the page's default fill equals the same snapshot; a 60 s payload's `rateWindow` fills `[4m]` and finds the
  series; a custom query's `${rateWindow}`.
- R06 goldens unchanged; `run-config-tests.sh` for the stages that run the collector's flags.

## Stages

1. Spec, the snapshot (from today's code), the red tests.
2. `RateWindow`, `CatalogueMetric`, the config, the mapper; the type files; Java green.
3. The payload key, the report side, the page; js-unit green.
4. `PrometheusSource`, `Collector`, `WirCollect`, the reader options.
5. Documents. Gates: `mvn test`, js-unit, R06, config tests. The live check.

<!-- made with love for performance testing -->
