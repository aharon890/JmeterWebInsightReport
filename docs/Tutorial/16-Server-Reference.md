# Server Data Reference

The collector, `wir-collect`, for Prometheus and recorded responses, and every key of the
`serverMetrics` block and the payload. For a CSV, [Getting Server Data In](14-Server-Data.md) is all
most runs need; the [Server tab](13-Server-Tab.md) explains what the report shows.

## wir-collect

Step 2. It reads the JTL for the window and the run's identity, reads the `serverMetrics` block,
fetches every distinct component and query that an enabled server assert names from the one source
its flags give, and writes one payload. Beside those it fetches every catalogue metric of each
component of a catalogue type and keeps the ones that returned data, which is what the
[metric picker](13-Server-Tab.md#adding-metrics-the-picker) shows. That works before the first server assert: a
file that declares catalogue components and no assert yet is collected too.

```text
usage: wir-collect (--jtl <results.jtl> | --run-data <run-data.jsonl.gz> | --k6-results <results.csv.gz>) --annotations <report-annotations.json> --out <server-metrics.json> (--prometheus-url URL [--prometheus-token-env NAME] | --recording DIR | --csv FILE [--from TOOL] [--layout wide [--columns MAP]] [--csv-columns SPEC] [--component ID] [--time-zone ZONE]) [--step 15s] [--scrape-interval 15s] [--rate-window 1m] [--clock-offset 0s] [--env NAME] [--test-name NAME] [--rampup MILLIS] [--max-wait 10m] [--no-wait] [--collected-at TIME]
```

| Option | |
|---|---|
| `--jtl FILE` | The finished run. Its first and last sample are the window |
| `--run-data FILE` | Or the run as [run data](18-Run-Data.md), of any tool, instead of `--jtl`. Its test name is the file's |
| `--k6-results FILE` | Or k6's own `--out csv` file, instead of `--jtl`. Its test name is `--test-name`: give the report's title |
| `--annotations FILE` | The file that declares `serverMetrics`: components and server asserts |
| `--out FILE` | Where the payload is written, e.g. `server-metrics.json` |
| `--prometheus-url URL` | A Prometheus HTTP API, e.g. `https://prometheus.example/api/v1` |
| `--prometheus-token-env NAME` | With `--prometheus-url`: the environment variable holding a bearer token |
| `--recording DIR` | Recorded Prometheus responses, replayed instead of a live server |
| `--csv FILE` | A CSV export, one row per point: `time,component,metric,instance,value` |
| `--from TOOL` | With `--csv`: the file was exported from `telegraf`, `datadog`, `otel` or `cloudwatch`. Its `metric` column holds that tool's names, and a value read under one is converted to the catalogue's unit. See [Where the metrics come from](#where-the-metrics-come-from) |
| `--layout long\|wide` | With `--csv`: `long` (the default) is one row per point; `wide` is a time column and one column per series, the shape of Grafana's CSV download. See [From Grafana](#from-grafana-the-wide-layout) |
| `--columns MAP` | With `--layout wide`: a CSV of `column,component,metric,instance` naming each export column by its exact header |
| (no `--layout`) | A header whose first column is `Time` and whose every other column is `component/metric` or `component/metric/instance` is read as wide, and the console says `layout wide, read from the header`; `--layout long` reads it otherwise. Any other header is long |
| `--csv-columns SPEC` | With a long `--csv`: the file's names for the columns, as `key=column` pairs — `time`, `component`, `metric`, `instance`, `value`; a key not given keeps its own name. `metric=_measurement+_field` joins two columns as `<measurement>.<field>`. See [From InfluxDB 2](#from-influxdb-2-csv-columns-and-a-fixed-component) |
| `--component ID` | With a long `--csv`: every row belongs to component `ID`, for an export with no component column whose asserts are all on `ID` — an assert on any other component finds no rows and reads `NOT JUDGED` (`NO_MATCH`). Refused beside `--csv-columns component=` (exit 1). Beside a component column of the file's own, the file is refused and every series fails ([below](#from-influxdb-2-csv-columns-and-a-fixed-component)) |
| `--time-zone ZONE` | With `--csv`: the zone of a time written with none — an IANA id (`Europe/Berlin`), `UTC`, or an offset (`+03:00`). Without it such a time is refused |
| `--step DURATION` | The resolution asked for. Given, it is also the spacing every series' points are counted on (`stepFrom: given`). Default: with `--csv`, the spacing measured from the file's rows as the report reads them (the most common gap between rows with a value within the run's window, taken when at least two gaps are equal and it is at least half the gaps; within a series the finest of its instances, then the widest over the series the asserts read; with no assert yet, over the declared components' catalogue metrics), printed as `wir-collect: step 5s, measured from the file's rows - pass --step to collect at another` (`measured`); with no measurable spacing, `15s` (`assumed`). Prometheus uses its scrape interval, read from its targets as [The rate window](#the-rate-window) says (`15s` when it cannot say; the smallest whole second that fits when the run is longer than 11,000 of them), and `--recording` `15s` (both `asked`). Without a given step the report counts each series on its own spacing |
| `--scrape-interval DURATION` | How often Prometheus scrapes the servers. Default: the interval most of Prometheus's active targets report, else `15s`. Given, Prometheus is not asked. Four of it is the rate window. See [The rate window](#the-rate-window) |
| `--rate-window DURATION` | The range every catalogue rate query reads, and `${rateWindow}` in an assert's own query: a Prometheus duration such as `1m`, `90s` or `2m30s`. Default: four scrape intervals, or one step and one scrape interval when that is wider. It wins over `--scrape-interval` |
| `--clock-offset DURATION` | Added to every timestamp the source reports: `-30s` lines up servers whose clocks run 30 s ahead. Default `0` |
| `--env NAME` | The `serverMetrics.environments` entry to resolve `${env.*}` from. Default: the file's `defaultEnv` |
| `--test-name NAME` | The same text as `-Jwebinsight.report.title` when step 3 sets one. Default: `JMeter Web Insight Report` |
| `--rampup MILLIS` | Leave the first MILLIS of the run out of the judged window. The same number as `-Jwebinsight.report.rampup` |
| `--max-wait DURATION` | How long a source may take to settle, all its series together. Default `10m` |
| `--no-wait` | Take what the source holds now. Right for a re-collection long after the run, a recording or a CSV |
| `--collected-at TIME` | The time to stamp the collection with, in ISO 8601 (`2026-10-02T15:04:05Z`). Default: now. The `collectionId` hashes it, so a payload collected again from the same file keeps its id under the same time; `jmeter -g` passes the CSV's own time |
| `--help`, `-h` | The options, the exit codes and the plain `java -jar` command |

Exactly one of `--jtl`, `--run-data` and `--k6-results` is required, and exactly one of `--prometheus-url`,
`--recording` and `--csv`; two are refused.
`--key=value` works too. An unknown or repeated option is refused, because a misspelt
`--test_name` that was quietly ignored would change the run's identity. `--recording` and `--csv`
paths are relative to where the command runs, and are written into the payload as typed.

**Settling.** Straight after a run, Prometheus may not yet hold the last scrapes. Unless told
`--no-wait`, the collector polls until each series reaches the end of the window and two polls
agree, for up to `--max-wait` in all for the source, then takes what arrived. A target that went away
before the run's end leaves every series of it short of the end; they share one `--max-wait`, rather
than waiting it out one after another. The report judges what arrived; a `collection.coverageFloor`, when the file sets one, decides whether that was
enough.

**Exit codes.**

| Code | Means |
|---|---|
| `0` | The payload was written, **whatever each series' status**. A failed source, a bad CSV row or an empty query is recorded in the payload, and step 3 decides what it means |
| `1` | Nothing was written: bad arguments (no source flag, or two), an unreadable or empty JTL, an unreadable annotations file, a file with nothing to collect (no server assert and no component of a catalogue type), an undeclared `--env` or `--component`, an unwritable `--out`, a ramp-up as long as the run, or (from `wir-collect.sh`) no `java`, no JMeter install, or not exactly one plugin JAR in `lib/ext` |

There is no other code, on purpose. A collector that exited non-zero on a dead source would
stop a `set -e` script or a Jenkins `sh` step before step 3, and step 3 is the only report that
gates: the collector would be deciding what a collection failure means, which is the report's call.

A file with catalogue components and no server assert writes a payload of those components'
catalogue metrics and exits 0, under the same rule. If the source holds none of them, the payload
has no series and the summary line says so. A `custom` component alone still exits 1: it has no catalogue, so there is nothing to
fetch until an assert writes a query. A file whose every assert is disabled writes an empty payload
too, and its summary says no enabled server assert had a query to collect.

Each series gets one ASCII line, for grepping a CI log, followed by a summary. A series is named
by its component and what the file asked for: `orders-db/connections.used.pct` for a catalogue
metric, `api/<query>` for a custom one, so two components asking one query print two lines.
`coverage=` is the collector's figure, of the collected window; the report's coverage is of the judged time. The payload is written with LF line
endings on every OS.

```text
wir-collect: OK api/sum by (pod) (rate(container_cpu_usage_seconds_total{...}[1m])) coverage=100% of the collected window
wir-collect: wrote /ci/ws/server-metrics.json - run 967a1b397b7fb1d2, collection eab10c9be95a3345, 1 series, 0 not judgeable
```

Typography gets an ASCII spelling (an em dash prints as `-`), and anything else outside ASCII its
Java escape — a backslash, `u` and four hex digits — so a query that a no-break space pads reads `EMPTY bus/\u00a0lag` rather than looking like the plain-space
padding the query is trimmed of. A tab or a line break inside a multi-line query prints as `\t` or
`\n`, so one series stays one line. Such a series also gets a `WARNING` line naming the character,
and saying so when it comes from an `${env.*}` value rather than the file. It gets none when it
came back `OK` or `PARTIAL` (or `INSUFFICIENT`, which collectors before 4.9.0 wrote): the source answered the text as written, character
and all:

```text
wir-collect: EMPTY bus/\u00a0lag coverage=0% of the collected window
wir-collect: WARNING bus/\u00a0lag: the query has an invisible character at its start (U+00A0) that is not trimmed like a plain space, so no series will match it - delete it (it comes from a value ${env.q} interpolates)
```

### Where the metrics come from

**`--prometheus-url URL`** queries a live Prometheus. The token is never on the command line:
`--prometheus-token-env PROM_TOKEN` names the environment variable that holds it. Blanks, line breaks
and invisible characters at the token's ends are left out, as Prometheus leaves them out of a token it reads
from a file; with one inside it, the token cannot be sent and the source is `FAILED`. A variable that is not set is
said without its name, for `${secret.NAME}` below too: a token given in the name's place stays out of the build log,
the payload and the report. So does one typed behind it (`--prometheus-token-env Bearer …`): of a word that no option
takes, the command says the place and never the word. A URL with
userinfo (`https://bob:secret@…`) is refused. A query parameter whose name contains `token`, `key`,
`secret`, `password`, `passwd`, `auth`, `credential` or `sig` (`api_key`, `access_token`) must take
its value from `${secret.NAME}`,
an environment variable the collector resolves and masks wherever the URL is written. The URL may
also carry `${env.*}` placeholders.

A secret, the token included, is also masked where the server's refusal or error repeats it, but only in these forms:

- as it is, and decoded when you gave it percent-encoded;
- percent-encoded (`/` as `%2F`), or escaped in HTML (`&` as `&amp;` or `&#38;`) or in JSON (`"` as `\"`), when only its
  signs are written that way and its letters and digits stay as they are.

**Written in any other way, a secret can stay readable**: cut short, in other capitals, in base64, encoded twice, with every
letter encoded (`%5A%71`), or with a sign by a rarer HTML name (`&plus;`), for example. So read the error text before you
share the console output, the payload or the report.

Where a secret holds the address or a piece of it (`http://${secret.REST}`), the login, host, path steps and parameter
values it gave are each masked in the same forms, and in Java's own error text too. The labels of a good answer are not
masked, but written as the server sent them: Prometheus's own `instance` label, say, holds a host. A secret of one or two
characters is masked wherever those stand, in `wir-collect`'s own words as well (`HTTP 40***`), so keep such a value out of
`${secret.*}`.

An address Java's HTTP client cannot use is a `FAILED` source, said in a sentence, and the payload is written: a
host name with an underscore (Docker Compose allows one, Java does not: give the service a name or a network alias
with a hyphen), a port that is not a number up to 65535, or an address that does not begin with `http://` or
`https://`.

**What a range query returns where Prometheus stored nothing.** `wir-collect` asks Prometheus's `query_range`, as
Grafana does, and Prometheus answers each step with the newest sample at or before it, up to 5 minutes old (its
lookback, `--query.lookback-delta`). A target that goes down ends its series at once, because Prometheus marks it
stale. But where it stored neither a sample nor that mark (Prometheus itself not scraping for a while, or samples
that come by remote write or federation), every step of up to 5 minutes repeats the last value, so a stretch with no
data reads as a flat line, is judged on that value, and shows no gap; only a stretch longer than 5 minutes is a
hole. To see such a stretch, ask for the samples themselves (`count_over_time(heap_used[1m])`, or the target's
`up`), or read the export from the tool that stored the data with `--csv`.

**`--recording DIR`** replays recorded Prometheus `query_range` responses, one file per query,
named by the first 16 hex characters of the SHA-256 of the resolved query text:
`<digest>.json`, where the digest is `printf '%s' 'up' | sha256sum | cut -c1-16`. A missing file
reads as `EMPTY`, an unreadable one as `FAILED`, and so does a metric that only an earlier version's
recording holds, under the query that version asked ([The rate window](#the-rate-window)). Use it for offline replay and for repeatable
tests.

**`--csv FILE`** reads an export from anything that is not Prometheus. The format:

```text
time,component,metric,instance,value
2026-10-02T14:02:15+03:00,orders-db,connections.used.pct,pg-1,41.5
2026-10-02T14:02:15+03:00,api,queue-depth,,17
```

- **Long format**: one row per point. A header row is required; columns are found by name, in any
  order, and extra columns are ignored. Quoted cells and a UTF-8 BOM are allowed.
- **`time`**: ISO 8601 **with** an offset or `Z`, or epoch milliseconds. A time with no zone is
  refused, never guessed, unless `--time-zone` says which zone the file's times are in. An all-digit
  time below 100000000000 (before 1973) is refused as epoch seconds — `time "1759406535" looks like
  epoch seconds - this reader takes epoch milliseconds` — because read as milliseconds it lands in
  January 1970, outside the run, and the series would come back `EMPTY` with nothing to say why.
  An all-digit time of 15 digits or more is refused the same way, as epoch microseconds or
  nanoseconds.
- **`component`**: a component id from the file. A series is its component and its query, so two
  components of one type are told apart by this column alone.
- **`metric`**: a catalogue metric's name (`connections.used.pct`), or a custom assert's `query`
  text exactly as written.
- **`instance`**: optional. Empty is one instance; a value becomes the chart label
  `instance=<value>`, or the value alone when it already reads as a label (`routeId=catalog`, as an
  exporter that writes a series' own labels into the cell gives it).
- **`value`**: a number with `.` as the decimal point and no thousands separator. Empty, `NaN`, and
  the infinities Prometheus and Grafana write (`+Inf`, `-Inf`, `Inf`, `Infinity`) are a gap, not
  zero, exactly as a live collection drops such a sample. A number too big for a double (`1e400`)
  is refused by line. Without `--from` it is the metric's value in the catalogue's unit and nothing is
  converted, so a counter must be exported as the rate the catalogue's query would have computed.
- Rows more than one step outside the run's window are dropped. **A series whose every row falls
  outside the run is said**, not dropped in silence: `server.csv has 62 rows for db/connections and
  none inside the run: they run 2026-10-20T23:21:44Z .. 2026-10-20T23:22:45Z, after the run (…). They
  start 3h late, which is usually a time zone: were local times written with Z? Give the file's zone
  with --time-zone, or move the rows with --clock-offset -3h` — the series is `SOURCE_FAILED` (ERROR) with
  that sentence on the console and the Server tab. A shift of seconds is named as clock skew, with
  the `--clock-offset` that moves it; rows before and after the run with none inside it (an export
  of two other runs) are named as such, with `export the run's window`. Nothing is ever shifted
  without being asked. Rows inside the run whose every value is a gap make an instance with no point,
  as a live series of `NaN` samples does: its assert reads `NOT JUDGED` (`NO_VALUE`; `LOW_COVERAGE` under a
  `collection.coverageFloor`), never `SOURCE_FAILED`, which is for a file or a row that could not be read. Under
  `--from`, rows that hold numbers a counter conversion leaves nothing of (no row before the run to
  take a rate from) are said as that, with `export from one step before the run`.
- **The names must match exactly.** `component` and `metric` are compared as written; a row whose
  names differ from the annotations only by case or by `.`, `_` and `-` (`App` for `app`,
  `cpu_pct` for `cpu.pct`) fails the series with a sentence naming both spellings, and every
  component/metric pair in the file that nothing asked for is listed on the console.
- **A row with more cells than the header is refused by line**: an unquoted `90,9` is two cells,
  and read cell by cell it would be 90. Quote such a value, or write it with a `.`. A row that
  stops before the value column, and a quoted cell that never closes, are refused the same way.
- A repeated time with another value keeps the later row and says so on the console (two hosts
  exported without an `instance` column, or an export appended twice).
- A `;` or tab delimiter and a UTF-16 file are refused by name; export comma-separated UTF-8.
- **A bad row fails only the series it belongs to**, naming the line — e.g.
  `metrics.csv line 1328: time "2023-11-14 22:13:20" has no time zone - …` — and the source
  reads `PARTIAL`. A missing required column fails the whole file, quoting the header it has.
- A `metric` cell that is a name padded with an invisible character a plain trim leaves (a
  no-break, zero-width or bidi character) is a bad row of the series that name asks for, not a
  series of its own: `m.csv line 3: metric "connections.used.pct" has an invisible character at
  its end (U+00A0) that is not trimmed like a plain space, so no row written that way is read as
  this series - delete it`.
- A file another tool wrote under other column names, or with no component column, is read with
  `--csv-columns` and `--component`: see [From InfluxDB 2](#from-influxdb-2-csv-columns-and-a-fixed-component).

Whichever flag is used, the payload names the collection's one source `metrics`.

#### The reader options as properties

`jmeter -g` and the GUI's **Rebuild report with server data** read a CSV themselves, and take the
reader options as JMeter properties. Five of them are not spelled as the flag is:

| Property | Flag |
|---|---|
| `webinsight.report.servermetrics.step` | `--step` |
| `webinsight.report.servermetrics.clockoffset` | `--clock-offset` |
| `webinsight.report.servermetrics.timezone` | `--time-zone` |
| `webinsight.report.servermetrics.from` | `--from` |
| `webinsight.report.servermetrics.layout` | `--layout` |
| `webinsight.report.servermetrics.columns` | `--columns` |
| `webinsight.report.servermetrics.csvcolumns` | `--csv-columns` |
| `webinsight.report.servermetrics.component` | `--component` |
| `webinsight.report.servermetrics.env` | `--env` |
| `webinsight.report.servermetrics.scrapeinterval` | `--scrape-interval` |
| `webinsight.report.servermetrics.ratewindow` | `--rate-window` |

The reader's sentences name the flag on both paths: under `jmeter -g`, `move the rows with
--clock-offset -3h` means `webinsight.report.servermetrics.clockoffset=-3h`. A property spelt as
the flag (`webinsight.report.servermetrics.time-zone`) does nothing, and the console's WARNING says
so, with `did you mean webinsight.report.servermetrics.timezone?`.

#### `--from`: a file exported from another tool

Every monitoring tool names a metric its own way and hands over its own kind of number: Telegraf
and OpenTelemetry export raw cumulative counters, Datadog some metrics as rates per second, CloudWatch
a sum per period, and a fraction where the catalogue reads a percentage. A value read as it stands
would be judged on the wrong number, and pass or fail without a word. `--from TOOL` says which tool
the file came from — `telegraf`, `datadog`, `otel` or `cloudwatch`, and only with `--csv`:

```bash
./scripts/wir-collect.sh --jtl results.jtl --annotations report-annotations.json --out server-metrics.json \
       --csv datadog-export.csv --from datadog
```

The `metric` column then holds that tool's names, written as [the catalogue writes them for that
tool](15-Server-Catalogue.md#which-name-each-tool-uses) — `postgresql.deadlocks` from Telegraf or Datadog,
`AWS/EC2:CPUCreditBalance` from CloudWatch — and the export holds the series each name's note
describes. The catalogue says, for each metric, what each tool calls it, what kind of number that
is, and the scale to apply. For a catalogue metric the collector looks, in this order:

1. **Under the tool's name** for it, and converts each value to the catalogue's unit.
2. **Under the catalogue's own name** (`connections.used.pct`), and reads the values as they are. This
   is the way in for a series you computed yourself, already in the catalogue's unit.
3. **Neither**: when the catalogue says the tool has no single metric for it, the series fails with
   `telegraf has no single metric for postgres.connections.used.pct - put the computed series in the
   file under connections.used.pct`; when the catalogue does not name it in that tool's export at
   all, with `the catalogue does not name … in otel's export - put the series in the file under …`.
   A tool that names it but is missing from the file is a missing series, as without `--from`.

How a value is converted, by the kind of number the tool hands over:

| Kind | Conversion |
|---|---|
| `gauge` | Used as it is |
| `rate` | Already per second; used as it is |
| `counter` | A raw cumulative count, turned into a rate per second between consecutive values and stamped at the later one. A drop is a restart, counted from zero; the first value gives no point, and a gap is skipped. It is converted before the run's window is applied, so the run's first rate comes from the row just before the run |
| `sum-per-period` | Divided by the export's period: the spacing an instance's rows keep, or `--step` where they keep none, as one row alone does |

Then the value is multiplied by the **scale**: 100 for a 0–1 fraction the catalogue reads as %, 0.001 for
milliseconds read as seconds.

**A metric the catalogue reads per minute** (unit `/min`, scale 60: restarts, deadlocks, slow queries) is a count,
and is counted: each row reads what the rows of the 60 seconds before it hold together, so one deadlock reads 1 at a
row every 10, 15, 30 or 60 seconds. What follows from that:

- **The run's first minute.** Each row counts the events of the 60 seconds before it. In the run's first minute that
  reaches back before the run, but a row never reads more than the run's first minute itself held. So a steady count reads
  the same from the first row on, and an event before the run never raises the highest number, but it can make a number
  the run reaches itself begin earlier: one deadlock 15 seconds before the run and one at 45 seconds read 1 from the run's
  start to 100 seconds.
- **Export from at least a minute before the run.** A file that begins with the run doesn't hold the time before it, and
  its rows of the first minute read the pace since the file began, again never more than that minute held. Two events, at
  5 and at 35 seconds, then read 2 from the first of them on, and 1 and later 2 with the minute before in the file. And the
  first row of a running total has nothing before it to count from: a deadlock at 3 seconds is not seen in a file whose
  first row is at 7.
- **Have the periods with no event written as 0, and give `--step`.** A file that leaves them out has rows as far apart as
  its events, so only `--step` says how long a period is: the `60` of Datadog's `.rollup(sum, 60)`. Without it a rate
  goes by the distance between its events and reads too high: one deadlock reads 6 from rows of 10 seconds. A sum can read
  too low, where its events are evenly far apart or another metric of the file has a longer period. Write all of them. A
  sum with blank cells beside a column with a longer period, or with only some of the 0s, can read too low even with the
  right `--step`: one OOM kill read 0.2. In the first minute a file without those periods begins at its first row.
- One kind of export can't be told apart even with `--step`: a rate without those periods, where at least two of the
  distances between its rows, and half of them all, are the same and no longer than a minute. One slow query every 60
  seconds, from rows of 10 seconds, looks like an export of a row a minute and reads 6 instead of 1. A handful of events at
  random can fall like that too. The number is then too high, never too low. Export the periods with no event too, as 0; a
  blank cell is not enough.
- **A `--step` shorter than the export's period** can read a rate too low, where the rows are more than a minute apart or
  there are only two: 15 seconds, given for a row every 5 minutes, read 3 instead of 12. A sum reads too high there, 60 instead
  of 12. `wir-collect` says when the points are further apart than `--step`. Keep yours only if the file leaves out the
  periods with no event.
- A rate whose rows change their distance in the middle of the file, from 10 seconds to a minute, reads `avg` and `min` too
  low.
- A gap in the rows of a rate or a sum counts as no event. A running total has the gap's events in the next row, spread
  evenly over the gap.
- An event counts for the minute after it, so one in the last minute of the ramp-up is still in the first judged rows.
- The run's first row holds its own time before the run too. With a row a minute, the first at 1 second of the run, a
  deadlock 50 seconds before the run reads 1.
- A run shorter than a minute reads what it held: a steady 12 a minute reads 8 in a run of 30 seconds with a row every 10.
- With rows a minute apart, a short burst that falls across two of them reads as two halves. Rows that don't divide a
  minute (every 40, 45 or 50 seconds) are shared out by their length, so two bursts of 10, 65 seconds apart, read 15 at a
  row every 40. Export the tool's own rows where you can.
- With rows more than a minute apart, the number is the average minute between two of them: the file holds no better one.

> **From 5.2.1 or earlier:** the growth between two rows was multiplied up to a minute, so one deadlock read 6 at a row
> every 10 seconds, 4 at 15 and 2 at 30. Collect again to judge an old export by the count. An event in the last minute of
> a ramp-up that is left out can now fail "more than 0", as it does with Prometheus; 5.2.1 passed it.

A custom assert's `query` is never one of a tool's names: it is looked up and read exactly as
without `--from`. The payload records the tool on the source and, on every series read under the
tool's name, that name, its kind and the scale, and the report shows both: the Collection panel's
source row says the file was read as the tool's export, and an open row's note says
`read as postgresql.percent_usage_connections (datadog, gauge, x100)`. A collection without `--from`
writes neither. The tool enters the `collectionId` only when given: the same file read as a tool's
export is a different collection, with different numbers.

#### From Grafana: the wide layout

Grafana sits in front of Prometheus, InfluxDB, CloudWatch, Datadog and the rest, so its CSV download
is the export most people can produce. It is **wide**: a time column, then one column per series.

**Exporting it.** On the panel: menu → **Inspect** → **Data** → **Data options**:

- **Series joined by time**: on. Every series goes into one file, a column each.
- **Formatted data**: **off**. Off, the time is epoch milliseconds and each value a plain number. On,
  the time has no zone (it is the dashboard's, or the browser's) and a value may carry a unit
  (`41.5%`, `1.20 K`), which is refused.
- **Download CSV**, not **Download for Excel**: that one is UTF-16 and tab-separated, and is refused
  by name.

**Naming the columns.** A header is free text chosen by whoever built the dashboard, and a raw
exporter metric is not a catalogue metric (`connections.used.pct` and `connections.active` are both
computed from `pg_stat_activity_count`), so nothing is guessed. Set the panel's **legend** to the
component and the metric before exporting, `component/metric` or `component/metric/instance`:

```text
"Time","orders-db/connections.used.pct/pg-1","orders-db/connections.used.pct/pg-2","events/consumer.lag.max"
1700000000000,40,12,100
1700000001000,43,,112
```

With a Prometheus legend, that is `orders-db/connections.used.pct/{{instance}}`. Each part is
trimmed; the instance becomes the chart label `instance=<value>` (the value alone when it already
reads as a label, `routeId=catalog`), and without one the column is one
instance with no label.

**`--columns MAP`**, for a legend you cannot change, or a metric name with a `/` in it: a custom
assert's query, or a CloudWatch name read with `--from cloudwatch` whose namespace is one of AWS's
(`AWS/EC2:CPUCreditBalance`; the agent's `CWAgent:` names have none). The legend convention splits a
header at every `/`, so `web/AWS/EC2:CPUCreditBalance` reads as component `web`, metric `AWS` and
instance `EC2:CPUCreditBalance`, and a header with four parts is not read at all. The map is a CSV
that names each export column by its exact header text, and its `metric` cell holds the name whole.
Its columns are found by name, in any order:

```text
column,component,metric,instance
orders-db:5432 deadlocks,orders-db,deadlocks,pg-1
web CPUCreditBalance,web,AWS/EC2:CPUCreditBalance,
```

A map entry wins over the header convention. An entry for a column the export does not have maps
nothing, and the console says so.

```bash
./scripts/wir-collect.sh --jtl results.jtl --annotations report-annotations.json --out server-metrics.json \
       --csv grafana.csv --layout wide --columns columns.csv --step 15s
```

- **The time column** is the one whose header is `Time` (any case), or else the first.
- **A column neither names is ignored and listed**, one line for all of them:
  `wir-collect: 1 column not mapped to a component and metric: "orders-db:5432 pg_stat_activity_count"`.
- **So is a column that names a series nothing asks for** — a typo in the legend's component, or a
  header that only looks like `component/metric` (a label-set legend with a path in it, an expression
  with a `/`, a CloudWatch name in an `AWS/` namespace):
  `wir-collect: 1 column names a component and metric the annotations do not ask for:
  "order-db/connections.used.pct/pg-1"`. Without it the only trace is the series it was meant for,
  `EMPTY` further down.
- **An empty cell, `NaN`, or an infinity (`+Inf`, `-Inf`, `Inf`, `Infinity`, as Grafana's export and
  Prometheus write them) is a gap**, never a zero. Joined by time is an outer join, so an empty cell
  is a series with no point at another series' timestamp. A column with no number in the run is an
  instance with no point: `NOT JUDGED` (`NO_VALUE`; `LOW_COVERAGE` under a floor), as in the long layout.
- **A cell that is not a plain number fails its series**, naming the line. One that looks formatted
  says so: `value "41.5%" is not a plain number - it looks formatted, with a unit or a thousands
  separator: export it with Formatted data off`.
- **Two columns naming the same series and instance** fail that series, naming both columns.
- A `;` or tab delimiter is refused by name; an older Grafana's `sep=,` first line is skipped.
- `--from TOOL` works on a wide file exactly as on a long one: a column may name the tool's metric.
  A legend can carry a name with no `/` in it (Datadog's, OpenTelemetry's, Telegraf's, CloudWatch's
  `CWAgent:` ones). A CloudWatch name in an AWS namespace (`AWS/EC2:`, `AWS/RDS:`) has one, so a
  column holding one is named through `--columns`.

**`--time-zone ZONE`** reads a time written with no zone (`2026-10-02 14:02:15`, a `T` or a space,
seconds and a fraction optional) in that zone: an IANA id (`Europe/Berlin`), `UTC`, or an offset
(`+03:00`). It works in both layouts. Use it for a file whose times carry no zone, such as an export
made with Formatted data on (whose values must still be plain numbers), and set it to the dashboard's
zone. A time with its own offset, and epoch milliseconds, are what they say whatever it is. A time
the zone's daylight-saving change repeats or skips (02:30 on the night the clocks go back happens
twice) is refused rather than resolved to one of its moments: give the offset the file was written
in instead (`+02:00`), or export epoch milliseconds.

**`--step`: match the panel's interval.** Grafana exports the points the panel drew, at its
interval (`$__interval`: typically 15 s to 60 s on a one-hour run), not the raw scrape. Without
`--step` the collector measures that interval from the file and uses it, and says so, and the report counts each
series on its own spacing. A step you give wins: points are then counted one slot per `--step`, so a 60 s export read
at an explicit `--step 15s` covers a quarter of the slots at most (`LOW_COVERAGE` under a floor). When you gave the
step, the collector says so for every CSV series whose points are more than 1.5 steps apart, and for one further
apart than a step at all when that left it `PARTIAL` (20 s rows in 15 s slots cover three in four):

```text
wir-collect: orders-db/connections.used.pct points are 60s apart but --step is 15s - coverage counts 15s slots; pass --step 60s
```

The payload records `"layout": "wide"` and the `"timeZone"` on the source, each only when given, and
the Collection panel says both beside the source's id — `wide CSV, times without a zone read in UTC`.
A long collection with no zone writes neither. Each enters the `collectionId` only when given.

#### From InfluxDB 2: CSV columns and a fixed component

InfluxDB 2 writes one format from all three of its paths — `influx query --raw`, the API
(`POST /api/v2/query` with `Accept: application/csv`) and a cell's CSV download — its **annotated
CSV**. It is long, one row per point, but its columns have their own names (`_time`, `_value`,
`_measurement`, `_field`, and one per tag), and it names no component:

```text
#group,false,false,true,true,false,false,true,true,true,true
#datatype,string,long,dateTime:RFC3339,dateTime:RFC3339,dateTime:RFC3339,double,string,string,string,string
#default,mean,,,,,,,,,
,result,table,_start,_stop,_time,_value,_field,_measurement,host,region
,,0,2022-12-31T05:41:24Z,2023-01-31T05:41:24.001Z,2023-01-01T00:52:00Z,15.43,mem,m,A,east
```

```bash
influx query --raw 'from(bucket: "telegraf")
  |> range(start: 2026-10-02T13:59:00Z, stop: 2026-10-02T15:00:00Z)
  |> filter(fn: (r) => r._measurement == "postgresql" and r._field == "numbackends")
  |> filter(fn: (r) => r.host == "orders-db" and r.db == "orders")' > influx.csv

./scripts/wir-collect.sh --jtl results.jtl --annotations report-annotations.json --out server-metrics.json \
       --csv influx.csv --csv-columns time=_time,value=_value,metric=_measurement+_field,instance=host \
       --component orders-db
```

- **The range begins a minute before the run** (14:00 to 15:00 here): under `--from`, a count per minute reads the 60
  seconds before each row, and a running total needs a row to count from.
- **`--csv-columns SPEC`** names the file's column for each of the reader's own, as `key=column`
  pairs: `time`, `component`, `metric`, `instance`, `value`. A key not given keeps its own name, and a
  column is matched as a header always is, trimmed and in any case. `metric=_measurement+_field` joins
  two columns into `<measurement>.<field>` — `postgresql.numbackends`, the name Telegraf gives a metric
  it writes to InfluxDB; a row with either half empty names no series. Only `metric` joins. An unknown
  key, a key given twice or a key with no column is refused, naming it.
- **One row per instance per time.** InfluxDB writes one table per tag set, and Telegraf's
  `postgresql` measurement has one per database (its `db` tag) as well as per `server` and `host`.
  Mapped to `instance=host`, every database's rows land on one instance, and a repeated timestamp keeps
  the last row read: one database's number, whichever table came last, and nothing says so. Filter the
  query down to one series per instance, as the `db` filter above does, or map `instance` to the tag
  that tells the tables apart (`instance=db`, one instance per database).
- **The metric is the file's name for it.** `postgresql.numbackends` (the backends connected to one
  database) is not what any catalogue metric means, so the assert that reads it is a custom one whose
  `query` is that name (`"query": "postgresql.numbackends"`). A catalogue assert reads the rows named
  by the catalogue's own name (`connections.active`).
- **`--component ID`** puts every row in that component. It is for a file whose asserts are all on
  that one component: a payload is one collection, and step 3 reads one, so an assert on any other
  component finds no rows and reads `NOT JUDGED` (`NO_MATCH`) — counted and reported, never judged. A file that
  covers several components needs a component column, or `--csv-columns component=<tag>` naming a tag
  whose values are the component ids. An id the annotations do not declare is refused (exit 1), and so
  is `--component` beside `--csv-columns component=`: the component is said in one place. Beside a
  component column of the file's own, the file is refused instead: every series fails, naming both,
  the payload is written with the source `FAILED`, and `wir-collect` exits 0, like any other source
  that could not be read.
- **`--from telegraf`** reads a catalogue metric under Telegraf's name for it, converted to the
  catalogue's unit ([which name each tool uses](15-Server-Catalogue.md#which-name-each-tool-uses)). `metric=_measurement+_field`
  joins exactly that name: rows of `postgresql`'s `deadlocks` field read `postgresql.deadlocks`, a
  raw counter, which `deadlocks` turns into deadlocks per minute; summed per server first, as its
  note says, since Telegraf writes one series per database. Where Telegraf has no single metric for a
  KPI (`connections.used.pct` is a ratio, and `connections.active` needs `inputs.postgresql_extensible`),
  the catalogue says `null`, and the assert reads the computed series only under the catalogue's own
  name — `numbackends` alone answers no catalogue metric. A custom assert's query is read as written
  either way.
- **The annotations need no flag.** A line whose first cell starts with `#` is skipped, the leading
  empty column maps nothing, and each block — a table whose columns differ starts one after a blank
  line, with fresh annotations and a header of its own — is read by its own header: the line after
  `#group`, `#datatype` or `#default`, or, after a blank line, a line that names the time column. Any
  other `#` line is a comment and starts nothing. `_start` and `_stop` are the query's range, not the
  point: leave them unmapped. Times are RFC 3339 with a `Z`.
- **A column the spec maps and the header lacks fails the file**, naming it and quoting the header:
  `influx.csv line 4: the header has no column "_tme" (--csv-columns time) - the header is: "",
  "result", "table", ...`. An export handed over with no flags is refused the same way, and the
  sentence names both flags.

#### From InfluxDB 3

InfluxDB 3 writes no annotations: `influxdb3 query --format csv` (or `/api/v3/query_sql` with
`format=csv`) writes the SQL result's columns, as many fields side by side as the `SELECT` names.
Shape the SQL long, in the reader's own column names, and `--csv-columns` is not even needed:

```bash
influxdb3 query --database telegraf --format csv \
  "SELECT time, 'postgresql.numbackends' AS metric, host AS instance, numbackends AS value
     FROM postgresql
    WHERE host = 'orders-db' AND db = 'orders'
      AND time >= '2026-10-02T13:59:00Z' AND time < '2026-10-02T15:00:00Z'" > influx3.csv

./scripts/wir-collect.sh --jtl results.jtl --annotations report-annotations.json --out server-metrics.json \
       --csv influx3.csv --component orders-db --time-zone UTC
```

- **`--time-zone UTC` is required.** InfluxDB 3 writes `time` in UTC with no zone
  (`2025-01-20T17:01:40.690067`), and a zone-less time is refused unless told — never guessed.
- **The `WHERE` begins a minute before the run**, as above.
- **`--component`** stands in for the component column the result does not have, for a file whose
  asserts are all on that component, as above.
- **One row per instance per time**, as above: `db = 'orders'` keeps one database's rows. Without it,
  every database's rows land on one instance and the last one read wins; select `db AS instance`
  instead to keep them apart.
- `metric` is whatever the assert names: a custom assert's query text, as here
  (`"query": "postgresql.numbackends"`), or a catalogue metric's own name (`'connections.active' AS
  metric`) for a column that measures what that metric means. `UNION ALL` of one `SELECT` per metric
  puts several in one file.

#### From Dynatrace

The metrics API v2, `GET /api/v2/metrics/query` with `Accept: text/csv; header=present`, is long, with
the metric id, a column per dimension, a time with no zone (UTC) and the value:

```bash
curl -s -H "Authorization: Api-Token $DT_TOKEN" -H "Accept: text/csv; header=present" \
  "https://<environment>.live.dynatrace.com/api/v2/metrics/query?metricSelector=builtin:host.cpu.usage&from=2026-10-02T14:00:00Z&to=2026-10-02T15:00:00Z&resolution=1m" \
  > dynatrace.csv

./scripts/wir-collect.sh --jtl results.jtl --annotations report-annotations.json --out server-metrics.json \
       --csv dynatrace.csv --csv-columns metric=metricId,instance=dt.entity.host \
       --component web --time-zone UTC --step 60s
```

```text
metricId,dt.entity.host,time,value
builtin:host.cpu.usage,HOST-0956C3557E9109C1,2026-10-02 14:00:00,19.0
```

- **Pass `resolution=1m`** (or finer). The default is about 120 points per series over the whole range,
  whatever its length, and coverage counts one slot per `--step`: set `--step` to the resolution.
- `time` and `value` keep their own names; the spec maps the metric id and the dimension that is the
  instance. `--time-zone UTC`, because the CSV's times carry no zone.
- The metric is Dynatrace's id, so the assert that reads it is a custom one whose `query` is that id
  (`"query": "builtin:host.cpu.usage"`).

The payload records `"columns"` — the spec in one spelling, its keys in the order time, component,
metric, instance, value — and `"component"` on the source, each only when given, and the Collection
panel says both beside the source's id: `columns time=_time metric=_measurement+_field instance=host
value=_value, every row in orders-db`. Each enters the `collectionId` only when given.

#### From CloudWatch

`aws cloudwatch get-metric-data` (AWS CLI version 2) returns every query's points as JSON, and the
few lines of Node.js below write them as the long CSV. Each query's `Label` names its series,
`component|metric|instance`: with `--from cloudwatch` the metric is the catalogue's CloudWatch name
for it, `<Namespace>:<MetricName>` ([which name each tool uses](15-Server-Catalogue.md#which-name-each-tool-uses)), and a
KPI computed with metric math is labelled with the catalogue's own name. For an `aws-ec2` component
`web` — the instance's status check, a gp2 volume's burst balance, and `ebs.iops` computed for that
volume — `cloudwatch-queries.json`:

```json
[
  { "Id": "status", "Label": "web|AWS/EC2:StatusCheckFailed|i-0abc12345def67890",
    "MetricStat": { "Metric": { "Namespace": "AWS/EC2", "MetricName": "StatusCheckFailed",
      "Dimensions": [ { "Name": "InstanceId", "Value": "i-0abc12345def67890" } ] },
      "Period": 60, "Stat": "Maximum" } },
  { "Id": "burst", "Label": "web|AWS/EBS:BurstBalance|vol-0123456789abcdef0",
    "MetricStat": { "Metric": { "Namespace": "AWS/EBS", "MetricName": "BurstBalance",
      "Dimensions": [ { "Name": "VolumeId", "Value": "vol-0123456789abcdef0" } ] },
      "Period": 60, "Stat": "Minimum" } },
  { "Id": "reads", "ReturnData": false,
    "MetricStat": { "Metric": { "Namespace": "AWS/EBS", "MetricName": "VolumeReadOps",
      "Dimensions": [ { "Name": "VolumeId", "Value": "vol-0123456789abcdef0" } ] },
      "Period": 60, "Stat": "Sum" } },
  { "Id": "writes", "ReturnData": false,
    "MetricStat": { "Metric": { "Namespace": "AWS/EBS", "MetricName": "VolumeWriteOps",
      "Dimensions": [ { "Name": "VolumeId", "Value": "vol-0123456789abcdef0" } ] },
      "Period": 60, "Stat": "Sum" } },
  { "Id": "iops", "Label": "web|ebs.iops|vol-0123456789abcdef0",
    "Expression": "(reads + writes) / PERIOD(reads)" }
]
```

`cloudwatch-to-csv.js` needs Node.js and nothing else:

```js
// cloudwatch-to-csv.js FILE...: aws cloudwatch get-metric-data output -> wir-collect's long CSV.
// Each query's Label names its series: component|metric|instance.
const fs = require('fs');
const cell = v => /[",\r\n]/.test(String(v)) ? '"' + String(v).replace(/"/g, '""') + '"' : String(v);
const rows = ['time,component,metric,instance,value'];
for (const file of process.argv.slice(2)) {
  for (const r of JSON.parse(fs.readFileSync(file, 'utf8')).MetricDataResults) {
    const [component, metric, instance = ''] = r.Label.split('|');
    if (!metric) throw new Error(file + ': query ' + r.Id + ' is labelled "' + r.Label + '", not component|metric|instance');
    r.Timestamps.forEach((t, i) => rows.push([t, component, metric, instance, r.Values[i]].map(cell).join(',')));
  }
}
process.stdout.write(rows.join('\n') + '\n');
```

```bash
aws cloudwatch get-metric-data --metric-data-queries file://cloudwatch-queries.json \
    --start-time 2026-10-02T13:59:00Z --end-time 2026-10-02T15:00:00Z \
    --scan-by TimestampAscending --output json > cloudwatch.json
node cloudwatch-to-csv.js cloudwatch.json > cloudwatch.csv

./scripts/wir-collect.sh --jtl results.jtl --annotations report-annotations.json --out server-metrics.json \
       --csv cloudwatch.csv --from cloudwatch --step 60s --no-wait
```

```text
time,component,metric,instance,value
2026-10-02T13:59:00+00:00,web,AWS/EC2:StatusCheckFailed,i-0abc12345def67890,0
```

- **The label is the mapping.** CloudWatch hands each query's `Label` back with its points; `|`
  separates the parts because a CloudWatch name has a `:` in it, and one in an AWS namespace a `/`
  as well. A query with
  `"ReturnData": false` only feeds an expression and writes no rows. A query left without a label
  gets CloudWatch's default one, and the script stops on it, naming the query.
- **The times are read as written.** The CLI version 2 prints a timestamp in ISO 8601 with its offset
  (`2026-10-02T13:59:00+00:00`; `cli_timestamp_format = iso8601` is its default), which `--csv` reads
  as it stands. `--start-time` is inclusive and `--end-time` exclusive: give the run's window (14:00 to
  15:00 here), beginning one period before it, a minute at least. The CLI fetches every page of a long
  answer itself.
- **A row stands for the period after its time**, because CloudWatch stamps a statistic with the beginning of its
  period, and the rows judged are those whose time lies in the run. So the run's two ends lie the other way round than
  with [Prometheus](#the-rate-window). For a run from 14:00:30 to 14:05:30, with a row a minute, the rows of 14:01 to
  14:05 are judged, and they cover 14:01 to 14:06:
  - an event in the run's first part-minute is not seen: a status check that fails at 14:00:50 is in the row of 14:00;
  - an event just after the run can count: one that fails at 14:05:50 is in the row of 14:05.

  At a period of 300 seconds each end is up to five minutes. No reading of a row a minute tells an event just before
  the run from one just after its start, so look at an event at either end in CloudWatch itself.
- **`--step` is the period**, and one collection has one: 60 s here, because status checks and
  `AWS/EBS` are 1-minute data. `cpu.credit.balance` is 5-minute data whatever the monitoring, so a
  file that asserts on it is exported with `"Period": 300` throughout and collected at `--step 300s`.
- **Read under its CloudWatch name**, `AWS/EC2:StatusCheckFailed` and `AWS/EBS:BurstBalance` are
  converted as the catalogue says (both gauges, used as they are); `ebs.iops` is read under the
  catalogue's own name, as it is — the [metric-math KPIs](15-Server-Catalogue.md#aws-ec2-four-kpis-computed-with-metric-math)
  are computed in the request, as here.
- **Through Grafana's CloudWatch data source**, a name in an AWS namespace cannot be a legend: the
  [header convention](#from-grafana-the-wide-layout) splits on `/`, so
  `web/AWS/EC2:StatusCheckFailed/i-0abc12345def67890` is not a component, a metric and an instance,
  and the column is listed as not mapped. (The agent's `CWAgent:` names have no `/`, and a legend
  can carry them.) Name such a column in a `--columns` map, whose `metric` cell holds the name
  whole, and pass `--from cloudwatch` beside it:

  ```text
  column,component,metric,instance
  StatusCheckFailed i-0abc12345def67890,web,AWS/EC2:StatusCheckFailed,i-0abc12345def67890
  ```

#### From Datadog

Datadog's `GET /api/v1/query` returns one query's points as JSON — Datadog now recommends
`/api/v2/query/timeseries` over it, but still documents it — and the few lines of Node.js below write
them as the long CSV. One request per metric, written for what the catalogue's note for it asks
([which name each tool uses](15-Server-Catalogue.md#which-name-each-tool-uses)):

```bash
curl -s -G "https://api.datadoghq.com/api/v1/query" \
     -H "Accept: application/json" -H "Authorization: Bearer ${DD_BEARER_TOKEN}" \
     --data-urlencode "from=1790949540" --data-urlencode "to=1790953200" \
     --data-urlencode "query=max:postgresql.percent_usage_connections{host:orders-db} by {host}.rollup(max, 60)" \
     > connections.json
node datadog-to-csv.js orders-db postgresql.percent_usage_connections=connections.json > datadog.csv

./scripts/wir-collect.sh --jtl results.jtl --annotations report-annotations.json --out server-metrics.json \
       --csv datadog.csv --from datadog --step 60s --no-wait
```

`datadog-to-csv.js` needs Node.js and nothing else:

```js
// datadog-to-csv.js COMPONENT METRIC=FILE...: GET /api/v1/query responses -> wir-collect's long CSV.
// Each FILE is one query's response, written under METRIC; a series' tag_set is its instance.
const fs = require('fs');
const cell = v => /[",\r\n]/.test(String(v)) ? '"' + String(v).replace(/"/g, '""') + '"' : String(v);
const [component, ...pairs] = process.argv.slice(2);
const rows = ['time,component,metric,instance,value'];
for (const pair of pairs) {
  const metric = pair.slice(0, pair.indexOf('=')), file = pair.slice(pair.indexOf('=') + 1);
  const response = JSON.parse(fs.readFileSync(file, 'utf8'));
  if (response.status !== 'ok') throw new Error(file + ': ' + (response.error || JSON.stringify(response.errors || response)));
  for (const s of response.series) {
    for (const [t, v] of s.pointlist) {
      if (v !== null) rows.push([t, component, metric, s.tag_set.join(','), v].map(cell).join(','));
    }
  }
}
process.stdout.write(rows.join('\n') + '\n');
```

```text
time,component,metric,instance,value
1790949540000,orders-db,postgresql.percent_usage_connections,host:orders-db,0.4
```

- **The host is your site's**: `api.datadoghq.com` for an account on `app.datadoghq.com`,
  `api.datadoghq.eu` for `app.datadoghq.eu`; Datadog's API reference lists one per site. The token is
  a personal or service access token with the `timeseries_query` permission.
- **`from` and `to` are the run's window in seconds since the epoch, begun a minute before it** (13:59 to
  15:00 UTC here, for a run from 14:00). Each
  point comes back as `[milliseconds, value]`, and the script writes the milliseconds as the time,
  which `--csv` reads as epoch milliseconds. The script leaves out a point whose value is `null`: a
  gap, never a zero.
- **A row stands for the interval after its time**, as in Datadog's own graphs, and the rows judged are those whose
  time lies in the run. As with [CloudWatch](#from-cloudwatch), an event in the run's first part-minute is not seen, and
  one just after the run can count: for a run from 14:00:30 to 14:05:30 a deadlock at 14:00:50 is in the row of 14:00,
  which is not judged, and one at 14:05:50 in the row of 14:05, which is.
- **`.rollup(<aggregator>, 60)` sets the spacing to `--step`.** Without it the API picks the interval
  from the range, 10 s for half an hour and 20 s for an hour, and coverage counts one slot per `--step`.
  The Agent's 15 s check doesn't fit those, and a rate can then read a third too low: 8 instead of 12, or
  0.67 for one deadlock. The aggregator says what each interval keeps, and it follows the `kind` in the
  catalogue's Datadog entry for the metric:
  - a `gauge` keeps the end its asserts judge: `max` for one that fails high, as
    `connections.used.pct` here, `min` for one that fails low, as `memory.available.pct`.
  - a `rate` takes `avg`. An Agent check's `rate()` is stored as a gauge, the change per second over
    each check interval, 15 s by default. One deadlock reads 1/15 a second in its interval and 0 in
    the other three, so `avg` gives the minute its 1 deadlock, and `max` would give it 4. The points as
    stored, one every 15 s, give 1 as well.
  - a `sum-per-period`, a count per check interval, takes `sum`: the minute's count, which
    `--from datadog` divides by the 60 s between points.
  - a `counter`, a raw total, takes `max`: a total that only climbs is highest at the interval's last
    point, and `--from datadog` takes the rate between consecutive points.
- **The note's fold is the query's.** `one series per db tag: export the sum by host` is
  `sum:postgresql.deadlocks{host:orders-db} by {host}.rollup(avg, 60)`, a `rate`. A series'
  `tag_set`, from `by {host}`, becomes its instance, `host:orders-db`.
- **The metric is the name the script is given**, the catalogue's Datadog name for it, and
  `--from datadog` converts what is read under it: `postgresql.percent_usage_connections` is a 0–1
  fraction, read ×100 as `connections.used.pct`. Several responses go in one file:
  `node datadog-to-csv.js orders-db postgresql.percent_usage_connections=connections.json postgresql.deadlocks=deadlocks.json`.

### The rate window

Every catalogue query that takes a rate reads `[${rateWindow}]`, and the collector fills it as Grafana's
`$__rate_interval` does: four scrape intervals, or one step and one scrape interval when that is wider. That is
`[1m]` at 15 s, `[2m]` at 30 s, `[4m]` at 1 m (Prometheus's own default), and `[315s]` at 15 s under `--step 5m`, so no
stretch between the first and the last judged point falls between two points' windows. The two ends are not the run's
alone: the first judged point's window reaches back before the run starts, so it counts traffic from just before it,
and the stretch after the last point is in no judged point. A short run is judged mostly on its first windows, and
other traffic on the same service in that minute moves its number. A shorter window holds fewer than two scrapes, and `rate()`
then returns nothing. Write `${rateWindow}` in an assert's own query (`sum(rate(http_requests_total[${rateWindow}]))`)
and it is filled the same way.

**Counts per minute.** The catalogue's metrics in `/min` (restarts, deadlocks, GC pauses, evicted keys, slow queries)
count what happened in the window and divide it back to one minute: `increase(x[4m]) * 60 / 240` at a 1 m scrape
interval, plain `increase(x[1m])` at 15 s. They never count over less than a minute: where the window is shorter, at 5
or 10 s, they are asked over `[1m]` too, and the rates keep their short window. The highest value each reads, measured
on Prometheus 3.12:

| Scraped every | Counted over | A steady 1 a minute | A steady 6 a minute | 5 events in one burst | One event |
|---|---|---|---|---|---|
| 5 s | `[1m]` | 1.09 | 6.55 | 5.45 | 1.09 |
| 10 s | `[1m]` | 1.20 | 6.00 | 6.00 | 1.20 |
| 15 s | `[1m]` | 1.33 | 6.67 | 6.67 | 1.33 |
| 30 s | `[2m]` | 1.33 | 6.00 | 3.33 | 0.67 |
| 1 m | `[4m]` | 1.00 | 6.00 | 1.67 | 0.33 |

- **A steady count reads about its own rate**, up to a third above it: the scrapes inside a window span a little less
  than the window, and Prometheus stretches the count to its edges.
- **A single event or a short burst is averaged over the window**, so it reads lower the wider the window is, and a wide
  `--step` widens it too. For a limit on a burst, scrape every 15 s or faster. The first restart a counter ever sees
  reads 1, 0.5 and 0.25 where the table says 1.09 to 1.33, 0.67 and 0.33: Prometheus stretches no count below zero.
- **A limit of "more than 0"** (`"gt": 0`, the safe default of `restarts`, `oom.kills`, `deadlocks` and the like) is right
  at every one of them.
- **A limit above 0 needs room.** These are Prometheus' estimates (`increase()`, the same numbers Grafana draws), not
  whole counts: one event reads up to 1.33, and more than 2 in the first minute after Prometheus began to scrape that
  series. To fail on more than one event, at a scrape of 15 s or faster, write `"gte": 2`, not `"gt": 1`, which fails on a
  single one. Put a larger limit a third above the count you mean. Another tool's export is counted from its rows instead
  (`--from`, above): one event reads 1 there, but for the exports named there.
- **An event before the run can count.** The first judged point looks back over its whole window, so at a minute's
  window an event up to a minute before the run started is in it, at 5 and 10 s as at 15 s. A row of
  [CloudWatch](#from-cloudwatch) or [Datadog](#from-datadog) looks forward: there both ends are the other way round.
- **An event at the very end of the run is not seen**, and the count reads 0 for it. The last judged point reads the newest
  scrape before it, so about one scrape interval before the end is unseen, two at most, and more under a `--step` wider
  than the scrape interval. Nor is an event before the first scrape of a new series (a container that has just started)
  seen: Prometheus needs a value from before the event. A container that crashes in the last seconds of the load is worth
  a look of your own.

An assert's own query is sent as written: for a count per minute in it write `60 * rate(x[${rateWindow}])`.

Version 5.2.1 and the earlier ones asked for these counts undivided, over the rate window itself. What they collected or
recorded at another window than `[1m]` (at 15 s it is `[1m]`, and reads as before) is not judged by a newer version:

- **A `server-metrics.json`** reads `NOT JUDGED`, "the payload has restarts under another query": run `wir-collect` again.
- **A recording (`--recording DIR`)** is found by its query's text. An assert on such a count reads `NOT JUDGED`, "only an
  earlier version's recording of restarts is there", and never as no data, so `"whenNoData": "pass"` does not pass it:
  record the query again.

`kafka` `requests.produce.failed` asks another question than 5.2.1 did, at 15 s too: what 5.2.1 collected or recorded of
it reads `NOT JUDGED` in the same words at every window, unless the component's `match` leaves topics out.

Against `--prometheus-url`, `wir-collect` asks Prometheus for its active targets (`GET /api/v1/targets`,
with the range queries' token) and takes the scrape interval most of them report: Prometheus's global
`scrape_interval`, wherever a job does not set its own. A tie goes to the slower one. A target slower than that is
named in a WARNING, with the `--scrape-interval` to give when an assert reads it, rather than slowing every query.
The interval is also the default `--step`, unless the run is longer than 11,000 of them: then the step is the
smallest whole second Prometheus answers the run at. The console says what it used:

```text
wir-collect: scrape interval 1m, read from Prometheus (3 targets) - rate window [4m], step 1m
wir-collect: scrape interval 15s, the most common of 4 targets (15s x3, 5m x1) - rate window [1m], step 15s
wir-collect: WARNING 1 target scrapes every 5m, slower than 15s - a rate over [1m] spans fewer than four of its scrapes; give --scrape-interval 5m if an assert reads it
wir-collect: scrape interval 4s, read from Prometheus (1 target) - rate window [16s], step 5s (at 4s the run is 11700 steps, and Prometheus answers at most 11000)
wir-collect: scrape interval not read from Prometheus (it has no active target) - keeping 15s: rate window [1m], step 15s
```

`--scrape-interval` skips the question. `--rate-window` and `--step` each win over what was read; with both
given, nothing is asked. The setting matters for Prometheus and for `--recording`: a recording is replayed
under the window it was recorded at, so give the scrape interval it was recorded with. For a `--csv` it matters
only to an assert whose own `query` holds `${rateWindow}`: the CSV's `metric` cell must hold that query with the
window filled in. The first report lists that name, under the settings it was given: give both reports the same ones.

The payload records the window as `rateWindow` when it is not `1m`, and the report and the page fill the same
slot from it, so each assert finds the series that was collected for it. An assert with no `id` and its own
`${rateWindow}` query is named after the filled query (`c-sum-rate-errors-total-4m`); give it an `id` to keep
one name across windows.

### Why `--test-name` must match the report title

The payload carries the run's `runId`, a hash of the run that includes its name. The report refuses
a payload whose `runId` is not its own, because drawing another run's metrics under this run's
headings is exactly what the id exists to prevent. The tab then says the payload was refused, and
why.

`jmeter -g` names a run by its report title, `JMeter Web Insight Report` unless
`-Jwebinsight.report.title` says otherwise. `wir-collect` defaults to the same text. Set a title on
step 3 and step 2 needs the same text in `--test-name`. Feeding step 3 a different JTL from the one
step 2 read has the same effect.

### Running it from a release

Deploy the release's JAR to `$JMETER_HOME/lib/ext` as usual. The JAR runs the collector itself, with
the same command on Windows (PowerShell or cmd), macOS and Linux; it finds JMeter from its place in
`lib/ext`, and refuses a `lib/ext` that holds two plugin JARs. A plugin JAR run from anywhere else
(a release folder) is the collector that runs, against the JMeter `JMETER_HOME` names (else the one
`jmeter` on `PATH` belongs to), whatever version that JMeter's `lib/ext` holds. `--help` prints the line with your JAR's real name:

```
java -jar <JMETER_HOME>/lib/ext/jmeter-web-insight-report-X.Y.Z.jar --jtl results.jtl ...
```

**The wrapper scripts** are attached to the release beside the JAR, and are in its source archive,
under `scripts/`:

- **`wir-collect.sh`** is self-contained. Copy it beside a Jenkinsfile, onto a CI image or into
  `$JMETER_HOME/bin`, and it needs nothing else. Run it as `bash wir-collect.sh ...`: a file
  downloaded from a release has no executable bit, so `./wir-collect.sh` needs a `chmod +x` first.
  It finds JMeter from `JMETER_HOME`, then from `jmeter` on `PATH` (symlinks followed, so
  Homebrew's wrapper resolves), honours `JAVA_HOME`, refuses a `lib/ext` holding two plugin JARs,
  and builds the right classpath under Git Bash, MSYS2 and Cygwin as well.
- **`wir-collect.bat`** is one `java` line, no `bash`, for cmd and PowerShell. It runs the plugin
  JAR it finds beside itself, else in `..\lib\ext` (the `.bat` copied into `$JMETER_HOME\bin`),
  else in `%JMETER_HOME%\lib\ext`, so in `bin` or beside the JAR it needs no `JMETER_HOME`; a JAR
  beside it that is not in a `lib\ext` finds JMeter from `JMETER_HOME`, else from `jmeter` on
  `PATH` (as `wir-collect.sh` does), and says so when neither is there. Two
  plugin JARs beside it are refused, naming both, as two in `lib\ext` are. With
  no plugin JAR in any of the three, Java prints
  `Could not find or load main class com.jmeterwebinsightreport.WirCollectLauncher`.

**On a machine with more than one JMeter**, set `JMETER_HOME` to the one that holds the plugin JAR
you mean to collect with. Without it the script, and a plugin JAR run from outside `lib/ext` (by
`java -jar` or the `.bat`), take the JMeter that `jmeter` on `PATH` belongs to; the script then
collects with whichever plugin JAR that one holds.

### Behind a proxy, or with a company certificate

`wir-collect --prometheus-url` reaches Prometheus with Java's own HTTP client, so it takes Java's own
options, given before `-jar`:

| Option | For |
|---|---|
| `-Dhttp.proxyHost=…`, `-Dhttp.proxyPort=…` | the proxy, when Prometheus' address begins with `http://` |
| `-Dhttps.proxyHost=…`, `-Dhttps.proxyPort=…` | the proxy, when it begins with `https://`. The two pairs are separate: `http.proxyHost` alone does nothing for an `https://` address |
| `-Djavax.net.ssl.trustStore=…` | a trust store file that holds your company's certificate, when Java does not know who issued Prometheus'. The console then says `unable to find valid certification path to requested target` |
| `-Djavax.net.ssl.trustStorePassword=…` | that file's password. A PKCS12 file, which `keytool` makes by default, cannot be read without it |

One line for every shell. PowerShell cuts an unquoted option at its first dot, and the quotes do no harm
elsewhere:

```
java "-Dhttps.proxyHost=proxy.example.internal" "-Dhttps.proxyPort=8080" "-Djavax.net.ssl.trustStore=company-ca.p12" "-Djavax.net.ssl.trustStorePassword=changeit" -jar <JMETER_HOME>/lib/ext/jmeter-web-insight-report-X.Y.Z.jar --jtl results.jtl ...
```

In Git Bash give the trust store as a relative path or with its drive letter (`C:/certs/company-ca.p12`): Git Bash
rewrites a value that begins with `/`.

`keytool`, which comes with Java, makes the trust store from the certificate file your company gives you:

```
keytool -importcert -noprompt -alias company-ca -file company-ca.crt -keystore company-ca.p12 -storetype PKCS12 -storepass changeit
```

`wir-collect.sh` and `wir-collect.bat` take no Java option. Put the options in `JAVA_TOOL_OPTIONS`, for that
step only, because every Java program started with it reads it, JMeter too:

```bash
# Git Bash, macOS, Linux
JAVA_TOOL_OPTIONS="-Dhttps.proxyHost=proxy.example.internal -Dhttps.proxyPort=8080" bash wir-collect.sh --jtl results.jtl ...
```

```powershell
# PowerShell
$env:JAVA_TOOL_OPTIONS = "-Dhttps.proxyHost=proxy.example.internal -Dhttps.proxyPort=8080"
.\wir-collect.bat --jtl results.jtl ...
Remove-Item Env:JAVA_TOOL_OPTIONS
```

```
rem Windows cmd, the same at the prompt and in a .bat or .cmd file
cmd /c "set "JAVA_TOOL_OPTIONS=-Dhttps.proxyHost=proxy.example.internal -Dhttps.proxyPort=8080" && wir-collect.bat --jtl results.jtl ..."
```

In cmd keep it one line: the variable ends with it, and the collector's exit code is the line's. A
`set JAVA_TOOL_OPTIONS=` after the collector can end a script with 0 although the collector failed.

Java prints the whole variable at every start (`Picked up JAVA_TOOL_OPTIONS: …`), so a password in it ends up in
the build's log.

**What does not work:**

- The variables `HTTP_PROXY`, `HTTPS_PROXY` and `ALL_PROXY`, `JVM_ARGS`, and JMeter's `system.properties`: the
  collector reads none of them.
- A proxy that asks for a user and a password. There is no option for it: collect from a machine that reaches
  Prometheus without it, or export the data and read it with `--csv`.

When the proxy itself is down, the console names Prometheus' address and says `could not connect`, not the proxy: check
the proxy first.

---

## Reference

### The `serverMetrics` block

```json
"serverMetrics": {
  "components":   { "<id>": { "type": "postgres", "description": "…", "match": "…" } },
  "environments": { "<NAME>": { "vars": { "<key>": "<value>" } } },
  "defaultEnv":   "<NAME>",
  "requiresLoad": { "target": { "scope": "overall" }, "metric": "throughput", "gte": 0.8 },
  "collection":   { "coverageFloor": 0.9, "excludeRampUp": true },
  "asserts":      [ { … } ]
}
```

Unknown keys are ignored and carried through a Save untouched. A few keys are refused instead,
each with a sentence naming what to write ([below](#retired-and-refused-keys)). A container of the wrong shape (`"asserts": {}`,
`"warn": 640`, `"reduce": "max"`, a `null` entry in `asserts`) costs the whole `serverMetrics` block at
load: nothing in it is judged and the run says `SERVER NOT JUDGED`, while the client asserts are read
and judged as usual. Elsewhere a written `null` means absent.

Durations are written `500ms`, `30s`, `2m`, `1h`: lowercase, no space, never a bare number, because a
bare number is ambiguous between seconds and milliseconds.

### The server asserts file

The block can live in a file of its own, `{"serverMetrics": {…}}`, beside the annotations file that
keeps the client asserts, markers and notes:

| Where | How to name it |
|---|---|
| `jmeter -n`, `jmeter -g` | `-Jwebinsight.report.serverasserts=server-asserts.json` |
| The listener | its **Server Asserts File** field (the property wins over it) |
| `build-report` | `--serverasserts server-asserts.json` |
| `wir-collect` | `--annotations server-asserts.json` (it reads only the `serverMetrics` block) |
| `print-asserts` | `--serverasserts server-asserts.json`, after the `--annotations` it joins ([Printing the asserts a test declares](12-Asserts-Tab.md#printing-the-asserts-a-test-declares)) |

The report reads both files, each for its own side and never merged: the client asserts, markers
and notes from the annotations file, the server asserts from the server file, and everything on
this page applies to the server file unchanged. The server file names
nothing in the annotations file (a `requiresLoad` states its own load), so it can also be given
alone, with no annotations file. It is never auto-detected. What can go
wrong costs the server side only, as an unreadable block does:

| The server asserts file | What the run does |
|---|---|
| does not exist, is not JSON, or is not one object | `SERVER NOT JUDGED`, naming the file |
| has no `serverMetrics` block | `SERVER NOT JUDGED`: it declares nothing |
| holds a block of the wrong shape | as an unreadable block above |
| is given while the annotations file also holds a `serverMetrics` block | the server file wins: the annotations file's block is not read, and a warning in `jmeter.log` names it. The server side is judged from the server asserts file only (since 2026-12-09; before, neither was judged) |
| holds other keys (`assertions`, `testNotes`, …) | a warning naming them; they are not read. `$schema`, `version` and `_comment` are allowed |

An empty `"serverMetrics": {}` in the annotations file declares nothing, so it is not a conflict.

The report of such a run saves the two files apart, each from its own tab:

| Saved from | Writes | Holds |
|---|---|---|
| The Asserts tab's **Download**, *Copy file*, *Download to apply*; the Notes tab's *Save Annotations* | `report-annotations.json` | every key of the annotations file but `serverMetrics` |
| The Server tab's **Download** | `server-asserts.json` | the server file's own keys (`$schema`, `_comment`, …), then `serverMetrics` |

The names are fixed, so the two never collide in your downloads folder; the message after each
names the file this run read, to save it over. Each tab's unsaved pill counts its own file's
changes. **Open file…** on the Asserts tab takes the opened file's client part only: a
`serverMetrics` block in it is left out, and the message says so. A Download is off, with the
reason, where saving would replace a file with something the page never held: the server one when
the server file could not be read or is not one object, and the annotations one when the annotations
file still holds a `serverMetrics` block the run did not read (saving it would drop that block: remove it by hand).

### Components

| Key | | Default |
|---|---|---|
| `type` | `postgres`, `kafka`, `redis`, `host-linux`, `aws-ec2`, `oracle`, `influxdb2`, `influxdb3`, `jvm`, `http-service`, `kubernetes-pod` or `mysql` ([the catalogue](15-Server-Catalogue.md#the-catalogue)), or `custom` | required |
| `description` | The label on its card, the header chip, the Summary card and the CI/CD JSON's `label`. The JUnit suite is named by the id | the id |
| `match` | A PromQL label selector, expanded into a catalogue query's `${match}` / `${andMatch}` slots. Read trimmed of surrounding spaces; an invisible character at either end (a no-break or zero-width space, a bidi or tag character, a C1 control) is not trimmed, goes into every catalogue query of the component as it is, and raises a warning under the component that names it by its code point. A `custom` component's asserts write their own query, so its match is never expanded and never warned about | — |

A component with no type or an unknown type is a configuration error, and every server assert on
it is `INVALID_RULE`, with a sentence naming the component, its type and the types there are.
`assertions` and `(no gate)` are reserved ids: the JUnit report already names suites that. There is
no implicit component — every server assert names a declared one.

### Credentials stay out of the file

The annotations document is written into every report and sidecar. Connection details are
`wir-collect` flags, so the file has no place for a credential at all. What is checked:

- an `environments.*.vars` value holding a URL with userinfo or a credential parameter is refused;
- a `sources` block is refused whatever it holds, and never read.

The page and the download mask each of those shapes too. A credential in a shape none of them
recognises, such as text in a `description` or a bare value in a var a query uses, is not detected,
and it is published as written. On the command line, see
[Where the metrics come from](#where-the-metrics-come-from).

### Environments and interpolation

```json
"environments": {
  "TEST":    { "vars": { "cluster": "eu-test" } },
  "STAGING": { "vars": { "cluster": "eu-stg" } }
},
"defaultEnv": "TEST"
```

`wir-collect --env STAGING` picks one, `defaultEnv` otherwise, and the choice is stamped into the
payload. Placeholders are resolved in **queries and the `--prometheus-url` value only**:

| Placeholder | Resolves to |
|---|---|
| `${env.NAME}` | the selected environment's `vars.NAME`. `${env.name}` is the environment's own name, unless its `vars` declare a `name` |
| `${run.startTs}`, `${run.endTs}` | the window, epoch milliseconds |
| `${run.runId}`, `${run.testName}` | the run's identity and name, for a query that selects the test's own traffic by label |
| `${secret.NAME}` | the environment variable `NAME`. The `--prometheus-url` value only, and refused in a query, which is written as resolved |

An unknown name, or anything else shaped like a placeholder (`${evn.x}`, `${ENV.x}`, a nested one),
is refused. Left in place it would reach Prometheus as literal text, match nothing and read as
`NO_MATCH`. Bands are never interpolated: a threshold is a literal number. A `defaultEnv` that names
no declared environment is a configuration error.

### Server asserts

| Key | | Default |
|---|---|---|
| `id` | Unique. Names the JUnit testcase and every message | [a name of its own](#an-assert-without-an-id) from the component and the metric or query |
| `description` | Free text | — |
| `enabled` | `false` parks it: `DISABLED`, never judged. A custom `query` is not collected; a catalogue `metric` still is, as every metric of the component is, for the picker | `true` |
| `component` | A declared component id | required |
| `metric` | A catalogue metric of the component's type. Supplies the query, `unit`, `reduce` and `across` | one of `metric` or `query` |
| `query` | PromQL (or a CSV `metric` text), with `${env.*}` / `${run.*}`. Required on a `custom` component. Read trimmed of surrounding spaces, tabs and newlines, as every other text field is; an invisible character at either end (a no-break or zero-width space, a bidi or tag character, a C1 control) is not trimmed and raises a warning, because nothing will match it. One that an `${env.*}` value brings is invisible to the file's checks, so `wir-collect` prints the warning for the query it resolved | one of `metric` or `query` |
| `unit` | The series' unit: what the collected values are in, written beside the numbers. Converts nothing. A verdict's number is written in it with `/min` added for a `slope` (`B/min`, or `/min` with no unit), wherever a verdict's number is written: the board, the Summary card, the Per instance panel, the picker, Set thresholds, the Generate review, the editor and JUnit; the CI/CD JSON keeps it as declared. So a slope's `unit` is `B`, never `B/min`, which would read `B/min/min` | the catalogue's, for a `metric` |
| `reduce.kind` | `max`, `min`, `avg`, `last`, `pN` (0 < N < 100, e.g. `p95`, `p99.9`), `slope` (least squares, **per minute**). A percentile is the point JMeter's Aggregate Report would take, as WIR's response times do: the one at rank N% x the number of judged points, rounded (the 29th smallest of 31 for `p95`), so it is always a value the series had. JMeter's HTML dashboard and Prometheus's `quantile_over_time` interpolate between two points, so a Grafana panel of the same series can read a little differently | the catalogue's for a `metric`; otherwise required |
| `reduce.over` | `max` and `min` only, one of: `{"sustainedFor": "30s"}`, the highest (lowest) level held for at least that long; `{"breachBudget": 0.02}`, the highest (lowest) level once that fraction of the points, the worst of them, is set aside: the assert breaches only when more than that fraction of the points is in breach, so 1 of 50 passes a budget of `0.02` and 2 of 50 do not. Not the same as a percentile: a budget of `0.05` never sets aside more than 5% of the points, where `p95` rounds and can leave out one more | — |
| `across` | How instances fold into one number: `max` (the worst instance when higher is worse), `min` (the worst when lower is worse) or `avg` | the catalogue's for a `metric` (`min` on most metrics where lower is worse, such as `up` or a hit ratio, else `max`); otherwise `max` |
| `whenNoData` | What no data means for this assert: `notJudged`, `pass` or `fail`. It reads only no data (`NO_MATCH`: nothing in the data answers for the assert; `NO_VALUE`: no point, or no complete window, in the judged time). `pass` and `fail` are a verdict with no number, and the row and JUnit say `no data, read as PASS (whenNoData: pass): …`. A failed source, a broken rule, a coverage floor, a minimum of points, a load not reached and `DISABLED` are never read through it. For an assert where no data is the good answer, such as "the rejected-orders counter stays at zero" on an exporter that publishes nothing until the first one. Written in the file only: the editor has no control for it, and every Save keeps it | `notJudged` |
| `warn`, `fail` | One operator each, `gt`, `gte`, `lt` or `lte`, and a literal number. `fail` is tested first | at least one |
| `requiresLoad` | The load the assert is judged under: `{"target": {…}, "metric": "throughput", "gte": …}` (or `"gt"`), a target as a client rule writes it and a positive number of requests a second; `metric` may be left out. Not reached: `LOAD_NOT_ACHIEVED` ([Advanced](13-Server-Tab.md#requiresload-judge-only-under-the-load-you-asked-for)) | the block's `requiresLoad` |

`metric` and `query` together, or neither, is `INVALID_RULE`.

#### An assert without an id

It is named after its component and its metric, or the first 40 characters of its query: a limit on
`connections-used-pct` of `orders-db` is `orders-db-connections-used-pct`. No two asserts of a file get the same
name. The first one that fits the short name gets it. The next one is named after more of its query (80 characters),
and when that is taken too a number follows the short name: `orders-db-connections-used-pct-2`. A name you wrote
yourself always stays with its assert. The page and the run use the same names, and the page doesn't write one into
your file, except on a copy (**Duplicate**). Such a name can move to another assert when you add, remove or reorder
asserts, so give an assert an `id` when a pipeline looks for it by name.

An `id` written on two asserts is an ERROR finding: the CI/CD JSON, JUnit and every finding would name them alike.
Both are still judged and the exit code does not change; the [STRICT line](11-Export-Integration.md) refuses it.
A client rule and a server assert may share an `id`: JUnit and the JSON keep the two sides apart.

A band takes **one** operator. `outside`, `min` and `max` are not operators: a corridor is two server
asserts, or two bands in opposite directions, so each says which end was missed. `sustainedFor` must
be a whole number of the collection's steps, and of the data's own spacing when that differs.
One no longer than a step is the plain reducer.
`"0s"` is refused: a level held for no time is the reducer without a tolerance, so remove
`reduce.over` instead.
`breachBudget` is a fraction: 2% is `0.02`. A budget of `1` still judges the best point, so it fails when every point is
in breach.

These shapes are **warnings, not refusals**, because the verdicts are still correct: a warn band the
fail band already covers; a downward band at or below zero on a reducer other than `slope` (a gauge
can be negative, so the report does not guess); an upward band at or past a catalogue metric's
[ceiling](13-Server-Tab.md#setting-thresholds), unless the assert is a `slope`; and a `query` or
a component's `match` with an invisible character at either end. Two server asserts under one id is
a warning too.

### Collection

| Key | | Default |
|---|---|---|
| `collection.coverageFloor` | Fraction 0..1 of the judged time a series must cover, on its own spacing; below it the assert is `LOW_COVERAGE`. Compared when the report judges, so no new collection is needed. Left out or `0`: no minimum. A bad value warns and sets none | none |
| `collection.excludeRampUp` | Cut `[start, start + --rampup]` from the judged window | `true` |

The fewest points a server assert is judged on is the run's, not the file's: the JMeter property
`webinsight.report.server.minimumpoints` (a whole number of 1 or more; absent, no minimum; a bad value warns
and is ignored). A point is one time of the data's own grid in the judged window holding a value from any instance. An assert
judged on fewer is `NOT_JUDGED / TOO_FEW_POINTS` (`3 points; webinsight.report.server.minimumpoints asks for
10`), which never fails a build. See [Judge only on enough points](13-Server-Tab.md#judge-only-on-enough-points-minimumpoints).

### Retired and refused keys

A file that carries one of these keys means something by it, so ignoring the key would change what
is judged. Each is refused with a sentence naming what to write instead.

**In the block**: refused, so nothing it says is judged (exit 1 only under
`webinsight.report.server.failonerror=true`):

| Key | Write instead |
|---|---|
| `sources` | Nothing in the file: where the metrics come from is a `wir-collect` flag (`--prometheus-url`, `--recording`, `--csv`) |
| `gates` | `components`, and a `component` on each server assert |
| `kpis` | `asserts`. Nothing under `kpis` is read |
| `packs` | `packs` is not a key: declare each server assert under `asserts`. The [catalogue](15-Server-Catalogue.md#the-catalogue) is the built-in set of metrics |

**On a component**:

| Key | Write instead |
|---|---|
| `failsBuild` | Nothing: every component can fail the build. To watch a metric without failing it, give it only a warn band |

**In a server assert**: `INVALID_RULE`:

| Key | Write instead |
|---|---|
| `source` | Nothing: name the `component` the assert judges |
| `gate` | `component` |
| `assert` | `"reduce": {"kind": …}` and `warn`/`fail` bands |
| `range` | Two bands in opposite directions, on two server asserts |
| `warnAt` | The warn band you mean, `"warn": {"gt": 640}`. There is no implicit 80% |
| `onMissing` | `whenNoData` (`pass` or `fail`; the default `notJudged`). It reads no data only (`NO_MATCH`, `NO_VALUE`), where `onMissing` defaulted to fail and failed builds over a renamed request |
| `onLoadShortfall` | `"requiresLoad": {"target": {"scope": "overall"}, "metric": "throughput", "gte": 10}`: a run that missed it leaves the assert `LOAD_NOT_ACHIEVED`, and a band is never rescaled |
| `loadValidity` | `requiresLoad`, the load stated on the assert or the block |
| `divideBy` | Nothing: divide inside the query (PromQL `/`), as Prometheus and Grafana do |
| `required` | Nothing: every server assert can fail the build; one to watch gets a warn band and no fail band |
| `scope` | Nothing: one window, the run's, minus the ramp-up with `collection.excludeRampUp` |
| `overlayOn` | Nothing: which chart a series overlays is chosen in the report |
| `sustainedFor`, `breachBudget`, `over` at the top level | Under `reduce.over`: `"reduce": {"kind": "max", "over": {"sustainedFor": "30s"}}` |

### The payload, `server-metrics.json`

Written by `wir-collect` (LF line endings on every OS), read by `-Jwebinsight.report.servermetrics`.
You rarely need to open it, but it is plain JSON:

```json
{
  "schema": "wir-server-metrics/1",
  "runId": "967a1b397b7fb1d2",
  "collectionId": "eab10c9be95a3345",
  "environment": "TEST",
  "collectedAt": "2026-08-22T14:30:47.216764100Z",
  "window": { "start": 1700000000026, "end": 1700000048490, "rampUpEnd": 1700000010026 },
  "rateWindow": "4m",
  "sources": [
    { "id": "metrics", "type": "prometheus", "status": "OK", "stepMillis": 60000, "stepFrom": "asked",
      "clockOffsetMs": 0, "resolvedUrl": "https://prom-test.example/api/v1" }
  ],
  "series": [
    { "source": "metrics", "component": "api", "query": "node_load1{cluster=\"${env.cluster}\"}",
      "resolvedQuery": "node_load1{cluster=\"eu-test\"}", "status": "OK", "coverage": 1.0,
      "instances": [ { "labels": { "instance": "api-1:9100" },
                       "points": [ [1700000000000, 0.42], [1700000060000, 0.57] ] } ] }
  ]
}
```

| Field | |
|---|---|
| `runId` | The run the payload belongs to. Must equal the report's, or the payload is refused |
| `collectionId` | A hash of the source, the resolved queries, the window and `collectedAt`. Stamped into each `serverComponents[]` entry. A page's server-assert drafts are tied to it: a draft made against another collection is not restored ([Drafts and saving](13-Server-Tab.md#drafts-and-saving)) |
| `window` | Epoch milliseconds. `rampUpEnd` only when `--rampup` was given |
| `rateWindow` | The window every `${rateWindow}` was filled with ([The rate window](#the-rate-window)), only when it is not `1m`. A value that is not a Prometheus duration is refused |
| `sources[]` | The collection's one source, `metrics`: `type` is `prometheus`, `file` (`--recording`) or `csv`. `status` is `OK`, `PARTIAL` (some series failed, others came back) or `FAILED` (nothing came back). `stepFrom` says where `stepMillis` came from: `given` (by you), `asked` (Prometheus, at its scrape interval, and `--recording`), `measured` (from a CSV's rows) or `assumed` (nothing to read) |
| `sources[].resolvedUrl`, `error` | The URL, recording directory or CSV path, and what failed. A URL is redacted: userinfo stripped, credential parameters and every secret value masked. An `error` can repeat the server's own words, where a secret is masked [in some forms only](#where-the-metrics-come-from) |
| `sources[].from`, `layout`, `timeZone`, `columns`, `component` | How a CSV was read: `--from`, `--layout wide`, `--time-zone`, `--csv-columns` and `--component`, each only when given |
| `series[]` | One per distinct component and query. `component` says which component it was collected for, and `metric` which catalogue metric it is, when it is one |
| `series[].readAs` | Only on a series read under a tool's name (`--from`): the tool, its name for the metric, the kind of number and the scale applied |
| `series[].status` | `OK`, `PARTIAL` (points missing from the data's own grid; judged on what is there), `EMPTY` (→ `NO_MATCH`), `FAILED` (→ `SOURCE_FAILED`). `INSUFFICIENT`, which collectors before 4.9.0 wrote, is read as `PARTIAL`. A series with no status is read as `NOT_REQUESTED` (→ `INVALID_RULE`): nothing in the collected file asked for it. `wir-collect` always writes one |
| `points` | `[timestamp, value]`, the timestamp a whole epoch millisecond on the JTL's clock |

The report refuses a payload that is missing, unparseable, of another `schema`, of another `runId`,
or carries a series status it does not know. A refused payload is not embedded. A server assert
whose query is not in an accepted payload (the file changed after collection) is `INVALID_RULE`:
re-collect.

---
