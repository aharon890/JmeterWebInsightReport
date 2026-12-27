# Feature Specification: The rate window follows the scrape interval

**Feature Branch**: `feat/010-rate-window-follows-scrape` (stacked on `feat/008-three-words-for-not-judged`)

**Created**: 2026-12-11

**Status**: spec written 2026-12-11, iteration 17, additions 2 and 3, of the workspace's one-convention plan, Part 2
(`tmp/project-convention/plan.md` in the jPlugins workbook, section "Iteration 17"). Approved by the owner the same day:
"get it done ... rigorous testing is required". The names below are the plan's recommended ones; a different answer is a
rename, not a redesign.

**Input**: the plan, addition 2: "The rate window of the built-in metric list follows the scrape interval. All 100 rate
windows of the list are `[1m]` today ... A rate needs two measurements inside its window ... Prometheus's own default is
one scrape a minute. There the list's rate metrics return nothing." Addition 3: "With a live Prometheus, the scrape
interval that Prometheus reports is the default. It becomes the default step and feeds addition 2. When it cannot be
read, WIR keeps 15 seconds and says so on the console."

## Why

Every rate metric of the built-in catalogue asks `rate(...[1m])`. A rate needs two scrapes inside its window, so at
Prometheus's own default of one scrape a minute every one of them comes back empty, and the report says NO DATA, which
does not point at the cause. Grafana solves this with `$__rate_interval`: four times the scrape interval. WIR does the
same, and fills it in from what Prometheus itself reports.

## What changes

1. **A placeholder for the window.** Every `[1m]` of the catalogue's type files becomes `[${rateWindow}]` (100 of them,
   in 11 of the 12 type files; `aws-ec2` has no Prometheus query). It is filled where `${match}` and `${andMatch}` are
   filled, on both sides, from one value:
   - Java: `CatalogueMetric.identity(match, window)` and the mapper (`ServerMetricsMapper.map(block, window)`), which
     also fills an assert's own custom `query` when it writes `${rateWindow}` (Grafana's `$__rate_interval` works in any
     query). One function, `RateWindow.fill`.
   - The page: `catalogueIdentity` and `kpiFromJson`, from the same value (below).
2. **The value.** 4 x the scrape interval (Grafana's rule), written as a Prometheus duration in the largest whole unit
   of ms, s, m, h, d: 60 s is `1m`, 40 s `40s`, 120 s `2m`, 4 h `4h`, 90 s `90s`. A given window wins over the scrape
   interval.
   **Changed 2026-12-25:** 23 of the 100 windows are not in a `rate()` but in an `increase()`, whose number grows with
   its window, under labels that say "per minute". Filling such a query (a metric in `/min`) also divides it back to one
   minute: `increase(x[4m]) * 60 / 240` (`RateWindow.fillPerMinute`, and the page's). At `1m` its text is unchanged.
   Under a minute the count is asked over `1m` as well: Prometheus stretches a count to the edges of its window, so over
   `20s` a steady 1 a minute read 4 and a burst of 5 read 20; over `1m` they read 1.1 and 5.5.
3. **Where it comes from.** Never the asserts file (where the data comes from is not in the file, C8):
   - `wir-collect --scrape-interval DURATION` and `--rate-window DURATION`; a bad duration is refused with a sentence,
     as `--step` is. `--help` lists both.
   - `jmeter -g` reading a CSV (and the listener's Rebuild button): `webinsight.report.servermetrics.scrapeinterval`
     and `webinsight.report.servermetrics.ratewindow`, the reader options' existing pattern; both become known names of
     `PropertyCheck`.
   - **With a live Prometheus and no `--scrape-interval`**: `GET <url>/targets?state=active`, each active target's
     `scrapeInterval`, with the token, error handling and redaction of the range queries. The targets disagree: the
     largest, and the console says so. **Changed by the code review of 2026-12-12 (owner R1):** the most common, a tie
     to the slower, and a WARNING naming the slower targets; one slow unrelated target no longer sets every query's
     step and window. The window is also Grafana's whole rule, max(4 x scrape, step + scrape), and a run longer than
     11,000 scrape intervals is asked at the smallest whole-second step that fits. Not readable (an error, no targets, no field): 15 s, said in one ASCII line.
     A given `--scrape-interval` skips the request.
   - With a live Prometheus, the scrape interval (read or given) is also the default `--step`; a given `--step` wins.
     A CSV keeps its measured step and `--recording` its 15 s.
4. **The report uses the window the collection used.** The payload records it, `"rateWindow": "4m"` at its top level
   after `window`, **only when it is not `1m`**. The report's mapper fills from it, and the page reads the same
   key from its copy of the payload (`chartData.serverMetrics.rateWindow`, also only when present). A payload with a
   `rateWindow` that is not a Prometheus duration is refused as unreadable. Without a payload (the first report) the
   window is the one its settings give a collection, `ratewindow`, else four times `scrapeinterval`, else the default,
   so the rows it names are the rows the rebuild looks for (the owner, 2026-12-27; it was always the default, and a
   file filled in as told was then not judged).
5. **Decided while building (2026-12-11).**
   - The console line, one per collection that is told or reads something (nothing given and no Prometheus: no line,
     so a CSV collection's console is as before):
     `scrape interval 1m, read from Prometheus (2 targets) - rate window [4m], step 1m`;
     `scrape interval 1m, the largest Prometheus reports (3 targets: 15s, 1m) - rate window [4m], step 1m`;
     `scrape interval not read from Prometheus (it has no active target) - keeping 15s: rate window [1m], step 15s`;
     `scrape interval 30s, given - rate window [5m] (given), step 15s (given)`. The step is named for Prometheus only.
   - `--rate-window` and `--step` both given: nothing is left to read, so Prometheus is not asked.
   - `--recording` and `--csv` never ask. A recording is replayed under the window it was recorded at, so its
     `--scrape-interval` is given by hand.
   - An assert with no `id` and its own `${rateWindow}` query derives its id from the filled query
     (`c-sum-rate-errors-total-4m`), as `ServerKpi.deriveId` derives every id from the query it judges. Documented:
     give it an `id` to keep one name across windows.
   - The page's editor shows and saves an assert's own query as the file wrote it, `${rateWindow}` kept; the board
     and the lookup use the filled text.
   - A CSV row that answers an assert's own `${rateWindow}` query names the filled text (`rate(x[1m])`), because the
     query is filled before the rows are matched. Before this feature such a query was refused outright.

## The names (before / after)

| What | Before | After |
|---|---|---|
| The window in a catalogue query | `[1m]` | `[${rateWindow}]`, filled with `1m` at the default |
| The collector's flags | `--step` only | `--scrape-interval DURATION`, `--rate-window DURATION` |
| `jmeter -g`'s CSV reader options | `webinsight.report.servermetrics.<step, clockoffset, ...>` | adds `.scrapeinterval`, `.ratewindow` |
| The payload | no key | `rateWindow` (top level), only when not `1m` |
| The page's copy of the payload | no key | `chartData.serverMetrics.rateWindow`, only when present |

## User stories

### US1: a Prometheus that scrapes once a minute answers the catalogue's rates (P1)

A tester collects from a Prometheus that scrapes every minute, with no new flag. The console says the scrape interval
was read from Prometheus and the window is `[4m]`; the rate metrics come back with data and are judged.

**Acceptance**: the live check at the end (one throwaway Prometheus container with a one-minute scrape): the console line,
and a custom assert on `rate(prometheus_http_requests_total[${rateWindow}])` reads a number, not NO DATA.

### US2: nothing moves at the default (P1)

At a 15 s scrape interval every catalogue query is today's text, character for character, so every `collectionId`,
every recorded `--recording` answer (found by the query's hash), every golden and every committed payload is what it was.

**Acceptance**: a snapshot of every catalogue metric's identity, with no match and with two matches, taken from today's
code before the type files changed (`catalogue-identities-at-15s.json`), equals the default fill on both sides;
`WirCollectTest.theCommittedPayloadsAreWhatTodaysCollectorWritesFromTheirCsv` green with nothing re-collected; R06's goldens
unchanged.

### US3: the tester can say it (P2)

A tester whose Prometheus cannot be asked (no access to `/targets`), or who collects from a recording or a CSV, gives
`--scrape-interval` (or the property), or the window itself with `--rate-window`.

## Requirements

- **FR-001** `RateWindow` (core): the default (`1m` = 4 x 15 s), `forScrapeInterval`, `of`, `parse` (a Prometheus
  duration, compound ones included, as Prometheus writes `scrapeInterval`), `format` (largest whole unit), `fill`.
- **FR-002** The type files say `[${rateWindow}]`; no `[1m]` is left in any of them; every template still expands with
  no slot left over.
- **FR-003** Java: `CatalogueMetric.query(backend, match)` and `identity(match)` fill the default; `identity(match, window)`
  fills a given one. `ServerMetricsConfig.rateWindow()` carries the mapper's window to the collector's catalogue extras
  and the payload writer's lookups, so every Java reader resolves with one value.
- **FR-004** The page: `kpiFromJson` fills `${rateWindow}` in the catalogue identity and in a written query, from the
  payload copy's `rateWindow`, else `1m`.
- **FR-005** The collector: the two flags; the targets request; the console lines; the payload key; Prometheus's step.
- **FR-006** `jmeter -g`: the two reader options, handed to the in-process collection as the flags.
- **FR-007** Unchanged: how anything is judged; the three words of spec 008; the Server tab's box; what a CSV reads
  (it runs no PromQL: the window changes only the query text it records and a custom query's row name).

## What behaves differently

- A live Prometheus is asked for its targets once per collection (unless `--scrape-interval` is given), and its scrape
  interval is the default `--step`. At 15 s, nothing a reader sees changes but one console line.
- At any other interval the catalogue's rate queries carry another window, so their text, the `collectionId` and the
  payload's `rateWindow` differ from a 15 s collection's.
- A custom assert that writes `${rateWindow}` gets it filled. With no `id`, its derived id is made from the filled query,
  so it differs between scrape intervals: give such an assert an `id` to keep its name.

## Success criteria

- **SC-001** The snapshot test (US2) is green before and after the type files change; `[2m]` at 30 s and `[4m]` at 60 s
  for every rate metric; no `[1m]` in any type file. The page's mirror is held to the same snapshot in js-unit.
- **SC-002** `mvn test` (both modules), every js-unit test, R06 (goldens unchanged) green; the collector's config
  scenarios that touch the flags green.
- **SC-003** The live check (US1) prints the read line, `[4m]`, a number for the custom assert, and the 15 s fallback
  line against a closed port.

## Assumptions

- Prometheus 2.x reports `scrapeInterval` on each active target (`/api/v1/targets`); an older one that does not is the
  "no field" case and keeps 15 s, saying so.

<!-- made with love for performance testing -->
