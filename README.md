# JMeter Web Insight Report

![License](https://img.shields.io/badge/license-Apache%202.0-blue)
![Java](https://img.shields.io/badge/java-21%2B-orange)
![Release](https://img.shields.io/github/v/release/aharon890/JmeterWebInsightReport)
![Build](https://img.shields.io/github/actions/workflow/status/aharon890/JmeterWebInsightReport/ci.yml?branch=main&label=build)

A JMeter plugin that generates modern, interactive web reports from your load test results — a powerful alternative to JMeter's built-in dashboard.

Full documentation, with a tutorial for every tab: **https://aharon890.github.io/JmeterWebInsightReport/**

## Modules

| Module | Description |
|--------|-------------|
| `jmeter-report-core` | Shared models, statistics engine, assertion engine, server-metrics model and collection, baseline comparison |
| `jmeter-web-insight-report` | Web Insight Report generator plugin, and the `wir-collect` server-metrics collector |

## Building

```bash
mvn clean package
```

The deployable plugin JAR is produced at:
```
jmeter-web-insight-report/target/jmeter-web-insight-report-<version>.jar
```

`<version>` is the `<revision>` property from the parent `pom.xml` — the one
place the suite version is defined.

## Installation

### Download (recommended)

1. Download `jmeter-web-insight-report-X.Y.Z.jar` from the
   [latest release](https://github.com/aharon890/JmeterWebInsightReport/releases/latest).
2. Copy it into `$JMETER_HOME/lib/ext/`, removing any older `jmeter-web-insight-report-*.jar`
   first. One plugin JAR belongs there, never two: with two, JMeter runs the one whose name sorts first,
   which is usually the older ([how to see which one ran](docs/FEATURES.md#two-copies-of-the-plugin)).
3. To generate the report with `jmeter -g results.jtl -o dir`, register the exporter by adding one
   line to `$JMETER_HOME/bin/reportgenerator.properties`:

   ```properties
   jmeter.reportgenerator.exporter.webinsight.classname=com.jmeterwebinsightreport.report.exporter.WebInsightDataExporter
   ```

   The listener (GUI and `jmeter -n -t`) needs no registration.

Each release also carries `wir-collect.sh` and `wir-collect.bat`, the server-metrics collector
(see [Server asserts](#server-asserts)), and `report-annotations.schema.json`,
which gives an editor completion and typo checking for the annotations file.

### Build from source

The quickest route builds both modules, installs the plugin, and registers the
`-g -o` CLI exporter in one step:

```bash
./scripts/build-and-deploy.sh
```

It auto-detects `JMETER_HOME` (env var → a project-local `apache-jmeter-*/` →
`jmeter` on `PATH`); override it explicitly if you need a specific install:

```bash
JMETER_HOME=/opt/apache-jmeter-5.6.3 ./scripts/build-and-deploy.sh
```

To install by hand, remove the older JAR and copy **only** the shaded fat JAR:

```bash
rm -f $JMETER_HOME/lib/ext/jmeter-web-insight-report-*.jar
cp jmeter-web-insight-report/target/jmeter-web-insight-report-*.jar $JMETER_HOME/lib/ext/
```

> **Do not also copy `jmeter-report-core-*.jar`.** The fat JAR already contains
> it. Adding the plain core JAR puts duplicate classes on JMeter's flat
> `lib/ext` classpath, so which copy wins becomes non-deterministic.

## Report Output Configuration

### GUI

The **Web Insight Report** listener has seven fields, a checkbox and a button:

| Field | Description | Default |
|-------|-------------|---------|
| Report Title | Title shown in the report header | `JMeter Web Insight Report` |
| Report Filename | Output filename | `web-insight-report.html` |
| Output Directory | Where report files are written | Resolved — see [Where the report goes by default](#where-the-report-goes-by-default) |
| Annotations File | The `report-annotations.json` holding the asserts, timeline markers and notes the run is judged against | Auto-detected in the output directory |
| Server Asserts File | A file of its own holding the server asserts (`{"serverMetrics": {…}}`), read beside the Annotations File for the server side only. `webinsight.report.serverasserts` overrides it. See [The server asserts file](docs/Tutorial/16-Server-Reference.md#the-server-asserts-file) | Empty: the Annotations File's own `serverMetrics` block, if any. Never auto-detected |
| Results file (JTL) | Where the run's samples are written, as a Simple Data Writer would. Needed to add server data afterwards: the **Rebuild report with server data** button reads it. Leave empty when `-l` or another writer already saves the JTL, and add server data to that JTL with `jmeter -g` or Tools › Generate HTML report | Empty: no JTL |
| Server data (CSV) | The CSV exported from your monitoring tool after the run (or a `server-metrics.json` payload), read only by **Rebuild report with server data**. The line under it shows the file it resolves to, or that `webinsight.report.servermetrics` overrides it. JMeter functions and properties work, such as `${__P(runs.dir)}/server.csv` | Empty |
| Generate JUnit XML | Also write `<name>.xml` | Off |
| **Rebuild report with server data** (button) | Rebuilds the run's report from its Results file with the server data, as `jmeter -g` would, and writes it over the report the run wrote (built from the JTL, so with no response bodies). A dialog shows the verdict, the collector's lines and any problem, with **Open report** and **Copy**. Refused while a test is running. See [Getting Server Data In](docs/Tutorial/14-Server-Data.md#by-hand-in-the-jmeter-gui) | — |

### CLI Properties

All settings can be controlled via JMeter properties (`-J` flags). In bash, zsh or Git Bash:

```bash
jmeter -n -t test.jmx \
  -Jwebinsight.report.title="Checkout Load Test" \
  -Jwebinsight.report.filename='report_${timestamp}.html' \
  -Jwebinsight.report.output=results/reports
```

In Git Bash give a relative folder or one with its drive letter (`C:/results`): Git Bash rewrites a value that begins
with `/`.

Windows PowerShell needs each `-J` argument whole in single quotes (`'-Jwebinsight.report.title=Checkout Load Test'`): it
splits an unquoted one at the first dot, and quotes around the value alone don't stop that. The same settings in a
properties file, given with `-q run.properties`, need no quoting in any shell. Save it as plain text
(`Set-Content -Encoding ascii` there): PowerShell's `>` and `Out-File` write UTF-16, which JMeter can't read, and the run
ends with a `CONFIG ERROR` that names the settings it lost. Write a letter that is not plain English by its number,
`\u00DC` for `Ü`: [typed as it is, it can be lost](docs/Tutorial/14-Server-Data.md#letters-in-a-properties-file).

Precedence: **`-J` property > GUI field > default.**

| Property | Description | Default |
|----------|-------------|---------|
| `webinsight.report.title` | Report title | `JMeter Web Insight Report` |
| `webinsight.report.filename` | Report filename. The `.json`, `.xml` and `-data.js` names are derived from it | `web-insight-report.html` |
| `webinsight.report.output` | Output directory of the listener's report, and of its **Rebuild report with server data** button. Nothing else reads it: `jmeter -g` and `-e` write to `-o`, `build-report` to `--out`. Set explicitly, it is never relocated — it fails instead | Resolved — see [below](#where-the-report-goes-by-default) |
| `webinsight.report.junit` | Also write a JUnit XML summary | `false` |
| `webinsight.report.annotations` | Path to `report-annotations.json` (asserts, server asserts, markers, notes) | auto-detected in the output directory |
| `webinsight.report.serverasserts` | The server asserts in a file of their own: its `serverMetrics` block is judged as if it were in the annotations file, but read on its own: a file that cannot be read costs only its own side, and a `serverMetrics` block left in the annotations file is not read. The listener's **Server Asserts File** field; `build-report --serverasserts`. See [Server asserts](#server-asserts) | none — never auto-detected |
| `webinsight.report.servermetrics` | The *actual* numbers the server asserts are judged against: a CSV exported from your monitoring tool, which `jmeter -g` collects itself, or the `server-metrics.json` payload `wir-collect` wrote. Read by the `-g -o` step and by the listener's **Rebuild report with server data** button, where it wins over the **Server data (CSV)** field. The listener writes its own report when the run ends, before the server data exists, so at that point it ignores the property (and says so in `jmeter.log`). One `run.properties` can therefore serve both commands. A relative path missing where JMeter runs is looked up beside the JTL. See [Server asserts](#server-asserts) | none — never auto-detected |
| `webinsight.report.servermetrics.*` | For a CSV, read by `jmeter -g` and the Rebuild button alike: `step`, `clockoffset`, `timezone`, `from`, `layout`, `columns`, `csvcolumns`, `component`, `env`, `scrapeinterval`, `ratewindow` — each the collector's flag of the same name. The last two change nothing for a catalogue metric. An assert whose own query holds `${rateWindow}` is looked up in the CSV under that query with the window filled in (`[1m]` unless one of the two says otherwise) | none |
| `webinsight.report.baseline` | Path to a baseline, which enables the Compare tab: a JMeter results file, or run data of any tool (`.jsonl` / `.jsonl.gz`), read by content | auto-detected as `baseline.jtl` in the output directory |
| `webinsight.report.rampup` | Ramp-up duration in ms: the timeline overlay, and the start of the run the server asserts leave out of the time they judge (unless the file sets `collection.excludeRampUp` to `false`) | none |
| `webinsight.report.rundata` | Also write the run's samples as [run data](docs/Tutorial/18-Run-Data.md) beside the report, in `<name>-run-data.jsonl.gz`: a file `build-report` rebuilds the report from without JMeter, and another run can be compared with | `false` |
| `webinsight.report.externaldata` | Force the chart payload into a separate `.js` file | `false` |
| `webinsight.report.externaldata.threshold` | Payload size (chars) above which that happens automatically. Values ≤ 0 are rejected with a warning | `10000000` |
| `webinsight.report.failonerror` | Exit non-zero when the plugin could not do what it was told: the artifact set is incomplete (the report itself, or its `.json`/`.xml` sibling, could not be written, or [JMeter broke the test off](docs/FEATURES.md#a-test-that-jmeter-breaks-off)), **or** the client gate could not be built from what the annotations file declared — a rule that cannot run, an annotations file that is not JSON, a `webinsight.report.*` setting PowerShell split into a property named `webinsight`, or settings in a properties file saved as UTF-16. Server-side problems are governed by `webinsight.report.server.failonerror` instead. **On by default**; `=false` makes these exit 0 and changes nothing else — every marker still prints | `true` |
| `webinsight.report.server.failonerror` | Exit non-zero when a server check never ran: a server assert that cannot run, a series that could not be collected (SOURCE FAILED), data under a `collection.coverageFloor` the file sets, a `serverMetrics` block that does not read, a refused or missing server-metrics payload when an enabled server assert is declared. **Off by default**: the server tab is a bonus on the client report, so these are said (`SERVER NOT JUDGED` on stderr, the Server tab, the JSON, JUnit) and never change the exit code unless this is set | `false` |
| `webinsight.report.server.minimumpoints` | The fewest points a server assert is judged on: steps of the judged window that hold a value from any instance. Under it the assert reads `NOT JUDGED` (`TOO_FEW_POINTS`) (`3 points; webinsight.report.server.minimumpoints asks for 10`), which never fails a build. A value that is not a whole number of 1 or more is ignored, with a warning | none: judged on the points it has |
| `webinsight.report.failonassert` | Exit non-zero when the client gate's verdict is `FAIL`, or any server component FAILed. **Off by default and staying that way** — a verdict is yours to act on. Fires on `FAIL` only, never on `WARN` or a rule that did not judge | `false` |
| `webinsight.apdex.threshold` | The Apdex's T in ms, for this report alone: it wins over JMeter's own `jmeter.reportgenerator.apdex_satisfied_threshold`. F, the end of the tolerating band, is JMeter's `jmeter.reportgenerator.apdex_tolerated_threshold` (`1500`), so by default the scores are those of JMeter's HTML report; its limits for single samplers (`jmeter.reportgenerator.apdex_per_transaction`) are not read. A value that cannot be used (not a number above 0, or a T above F) is ignored, with a warning. See [FEATURES](docs/FEATURES.md#apdex-score) | JMeter's (`500`) |
| `webinsight.error.body.maxsize` | Response-body characters kept per error record. Listener runs only: the `-g` path reads no response bodies from the JTL. Negative values are rejected | `16384` |
| `webinsight.compare.p95.threshold` | Compare tab: % 95% Line change that counts as a regression | `10` |
| `webinsight.compare.p99.threshold` | Compare tab: % 99% Line change | off (`-1`) |
| `webinsight.compare.mean.threshold` | Compare tab: % mean change | off (`-1`) |
| `webinsight.compare.errorrate.threshold` | Compare tab: absolute error-rate change in points | `2` |
| `webinsight.compare.throughput.threshold` | Compare tab: % throughput drop | off (`-1`) |

### Boolean properties accept only `true` or `false`

`junit`, `externaldata`, `rundata`, `failonerror`, `server.failonerror` and `failonassert` are parsed
case-insensitively as exactly those two words. Not `yes`, not `1`, not `on` — JMeter's own `getPropertyAsBoolean` is
`Boolean.parseBoolean`, so a wider vocabulary here would mean the same value did two different
things in two fields of one test plan.

Anything else **warns and is treated as unset**, so the GUI/JMX field decides where there is one
(the JUnit checkbox) and the default decides everywhere else — `failonerror=0` leaves
`failonerror` on. Treating it as `false` would still void a ticked checkbox, just noisily.
The warning names the property and its value. `build-report` does not read `rundata`, `webinsight.report.output` or
`webinsight.error.body.maxsize`: given one, it says so, with what to use instead.
On `jmeter -g` and `build-report` it is on the console
(`WEB-INSIGHT-REPORT: WARNING - …`), like the warning about a number written as a word, a file name that is
refused, or server data that cannot be read. `jmeter -g` reads the three `failon…` switches only in a run that has
something for them to decide, and warns of one only then. A listener run writes the warning to `jmeter.log`.

### Where the report goes by default

With no output directory configured, a listener run writes to the first of these it can actually
write to (each is probed with a real write, and the log names the one chosen):

1. the directory of the listener's own results file — its **Results file (JTL)** field, which `-l`
   does not set
2. the working directory
3. the test plan's directory
4. `~/.jmeter-web-insight-report`
5. a `web-insight-report` folder in the system temp directory

So an ordinary `jmeter -n -t plan.jmx -l results.jtl` run writes the report to the working
directory. In GUI mode that is normally `$JMETER_HOME/bin`, which is read-only on many managed
installs; the chain then moves on, and the log says where the report went.

A `jmeter -g … -o DIR` run writes to `DIR`. When neither `-o` nor the exporter's own
`jmeter.reportgenerator.exporter.webinsight.property.output_dir` (in `reportgenerator.properties`)
names a directory, the `-g` exporter tries the JTL's directory, then the working directory, then
the last two entries above.

`report-annotations.json` and `baseline.jtl` are auto-detected in that output directory only; with
`-g -o` (which needs an empty directory) pass them with `-Jwebinsight.report.annotations` /
`-Jwebinsight.report.baseline`.

The probe is a real create-and-delete, not `File.canWrite()` — on Windows that method reflects
only the DOS read-only attribute and returns true for an ACL-denied directory.

**An explicitly configured directory is never relocated.** It hard-fails instead: silently
moving a path someone asked for means the report is not where they put it and the overwrite
target drifts between runs.

### Reserved report filenames

Under `-e -o dir` or `-g -o dir` the plugin writes into the same directory as JMeter's own
HTML dashboard, so `index` and `statistics` are rejected, in every mode — a report named `index.html` would
replace the dashboard's entry point, and `statistics` would put our summary on top of
JMeter's `statistics.json`. Both fall back to the default name with a warning, and the report
is still produced. Path separators, `..`, and characters outside
`letters / digits / . / _ / - / space` are rejected the same way, as are three names that are
legal on Linux and broken on Windows — so one configuration cannot behave differently per
platform:

- a **trailing dot or space** (Windows strips both silently, so the file is not where you asked)
- names longer than **180 characters** (most filesystems cap one path component at 255 *bytes*,
  and the `.json`, `.xml` and `-data.js` siblings are derived from this name)
- **Windows device names** — `CON`, `PRN`, `AUX`, `NUL`, `COM1`–`COM9`, `LPT1`–`LPT9`, including
  `CON.html` and anything else up to the first dot

### Finding out what was written

Every run prints the verdict, the resolved path of each artifact, plus one greppable line:

```
Asserts: PASS - 3 declared, 3 passed; Server kafka: FAIL - 4 declared, 1 passed, 1 failed, …
Web Insight Report generated:
  HTML : /out/web-insight-report.html
  JSON : /out/web-insight-report.json
  XML  : disabled
  DATA : inline
WEB-INSIGHT-REPORT: OK /out/web-insight-report.html
```

The verdict line has one clause per side and never a rollup: the client gate, then one
`Server <component>` clause per server component.

These markers are what a pipeline should grep rather than parsing the block above them or reading
`jmeter.log`:

| Marker | Stream | Means |
|---|---|---|
| `WEB-INSIGHT-REPORT: OK <path>` | stdout | the report was published |
| `WEB-INSIGHT-REPORT: INCOMPLETE - <reason>` | stderr | the report exists but a sibling does not; the reason names the artifact |
| `WEB-INSIGHT-REPORT: FAILED <reason>` | stderr | no report was published; the reason names what stopped it (a path, an out of memory with the heap setting to raise), the line under it the exception class |
| `WEB-INSIGHT-REPORT: CONFIG ERROR - <reason>` | stderr | every artifact is there, but the client gate is not the one your file declared, or nobody can tell whether it is; the reason says why |
| `WEB-INSIGHT-REPORT: SERVER NOT JUDGED - <reason>` | stderr | server checks the file asked for never ran (a failed collection, coverage under the floor, a server assert that cannot run, a refused payload). The report and the client verdict are complete; the exit code is unchanged unless `webinsight.report.server.failonerror=true`, which prints this as `CONFIG ERROR` instead |
| `WEB-INSIGHT-REPORT: NEXT - <what to do>` | stdout | enabled server asserts are declared and no server data was given to this report: the window to export, the names, and the command that adds it |
| `WEB-INSIGHT-REPORT: SKIPPED - <reason>` | stdout | `-n -t … -e -o` with the listener writing into the same `-o` folder: the run's report is already there, so JMeter's report step wrote no second one |
| `WEB-INSIGHT-REPORT: WARNING - <reason>` | stderr | a `webinsight.*` property nothing reads (with the nearest known name), a setting whose value is ignored (`junit=yes`, a word for a number) or a baseline that is missing or can't be read (a listener run writes most of these to `jmeter.log`), a path mangled by single backslashes in a properties file, or a properties file that holds text saved as UTF-16 and no setting of this report in it, or a setting lost to its file's encoding that the run has with the same value |
| `WEB-INSIGHT-REPORT: ASSERT FAIL - <verdict line>` | stderr | `failonassert=true` and the client gate or a server component said FAIL (`-g -o` only; the listener writes it to `jmeter.log`) |
| `WEB-INSIGHT-REPORT: exiting 1 because <flag>=true` | stderr | printed as JMeter exits, naming the flag that turned this run into exit 1 |

A `WARNING` also says that a results file seems to hold more than one run, one written behind the other, and what shows it
([when](docs/FEATURES.md#transaction-controller-hierarchy)). The report and the exit code stay as they are. A listener run
says it of its baseline only, in `jmeter.log`.

A `WARNING` also says for how many transactions and requests the results file leaves open what ran inside them, in this
run or in the baseline ([known gaps](docs/FEATURES.md#transaction-controller-hierarchy)). Another one names the
transactions for which JMeter wrote a huge negative time because users were stopped at their start: the average is wrong
then, an assert on it can pass that should fail, and the warning does not change the exit code. A listener run has that one on the
console too, but the baseline's only in `jmeter.log`.

`INCOMPLETE`, `FAILED` and a client `CONFIG ERROR` exit non-zero by default, `SERVER NOT JUDGED` never
does; `-Jwebinsight.report.failonerror=false` makes them exit 0. A server problem has its own switch:
only `-Jwebinsight.report.server.failonerror=true` makes it a `CONFIG ERROR` that exits non-zero, and
then it does so whatever `failonerror` says. The one exception is a `-g -o` run that fails outright: the
exporter's exception propagates, and JMeter exits non-zero whatever the flag says.

`CONFIG ERROR` is the one that arrives *with* a complete, readable report — the report is where
you diagnose the config, and its Asserts and Server tabs say which rule or server assert could not
run, and why. It is a configuration error rather than a verdict: a broken rule contributes nothing
to `gate.status` or `serverStatus`, and a gate that genuinely **FAILED** exits 0 unless you asked
for `failonassert`. See [Exit codes and the console
markers](docs/Tutorial/11-Export-Integration.md#exit-codes-and-the-console-markers) for the full
list, server side included.

The `.json` also carries an `artifacts` object listing the absolute path and outcome of every
file, so a pipeline never has to reconstruct the names itself.

### Seeing the plugin's log output

JMeter's default `log4j2.xml` has **no Console appender** — the Root logger writes only to
`jmeter.log` and the GUI panel. So the terminal shows the lines above and nothing else. Three
ways to see more:

```bash
# 1. Keep JMeter's log for the run, instead of letting the next run truncate it
#    (the file appender is append="false").
jmeter -n -t plan.jmx -j artifacts/jmeter.log ...

# 2. Raise the level for this plugin only.
jmeter -n -t plan.jmx -Lcom.jmeterwebinsightreport=DEBUG ...
```

3. For CI, add a Console appender to `$JMETER_HOME/bin/log4j2.xml` so warnings reach stdout:

```xml
<Console name="console" target="SYSTEM_OUT">
  <PatternLayout><pattern>%d %p %c{1.}: %m%n</pattern></PatternLayout>
</Console>
<!-- ...then add <AppenderRef ref="console"/> inside <Root> -->
```

### Timestamp in Filename

Use `${timestamp}` in the filename to auto-insert `yyyyMMdd_HHmmss`:

```bash
-Jwebinsight.report.filename='report_${timestamp}.html'
```

The quotes keep the shell from reading `${timestamp}` as a variable of its own, and each shell has its own way:

| Where you write it | What to write |
|---|---|
| A properties file given with `-q` (every system, no quoting) | `webinsight.report.filename=report_${timestamp}.html` |
| bash, zsh, Git Bash | `-Jwebinsight.report.filename='report_${timestamp}.html'` |
| Windows cmd | `-Jwebinsight.report.filename=report_${timestamp}.html` |
| Windows PowerShell | `'-Jwebinsight.report.filename=report_${timestamp}.html'` |
| Docker Compose, `command:` as one line of text | `-Jwebinsight.report.filename='report_$${timestamp}.html'` |
| Docker Compose, `command:` as a list | `-Jwebinsight.report.filename=report_$${timestamp}.html`, without the quotes: in a list they become part of the name |
| A Jenkinsfile's `sh '''…'''` | the bash form |
| A Jenkinsfile's `sh "…"` | `-Jwebinsight.report.filename='report_\${timestamp}.html'` |

In bash, zsh or Git Bash, unquoted or in double quotes, `${timestamp}` becomes nothing before JMeter ever sees it and the
report lands as `report_.html`; so it does inside a double-quoted `sh -c "…"`, where the properties file is the way out.
PowerShell does the same to an argument that stands whole in double quotes. One that is unquoted, or quoted around the
value only, it cuts at the first dot: the run then ends with `CONFIG ERROR - JMeter received a property named
"webinsight"` and exit 1. PowerShell itself gets 0 from `jmeter.bat` (and so from
`jmeter`) all the same: see [Exit codes on Windows](docs/Tutorial/14-Server-Data.md#by-hand-from-a-terminal-windows-macos-linux).
In cmd single quotes are part of the text: the plugin cannot use such a name, warns (`Ignoring report filename`; a
listener run writes that to `jmeter.log`, not to the console), and writes `web-insight-report.html`, over the previous
run's.

Produces: `report_20260321_165234.html` and `report_20260321_165234.json`

The stamp has second resolution, so back-to-back runs get distinct names.

### Docker / CI Example

```bash
jmeter -n -t /tests/load-test.jmx \
  -l /results/results.jtl \
  -Jwebinsight.report.output=/results \
  -Jwebinsight.report.filename='report_${timestamp}.html'
```

This is the form for bash. [Timestamp in Filename](#timestamp-in-filename) has the one for Compose, a Jenkinsfile and
the Windows shells.

## Annotations & Asserts

On a listener run, place a `report-annotations.json` file **in the report output directory** —
that is the only place auto-detection looks. Or point at it from anywhere with
`-Jwebinsight.report.annotations=/path/to/report-annotations.json`, which is the only way under
`-g -o`: that output directory must be empty, so there is nothing to auto-detect.

An auto-detected file is announced at **WARN**, not INFO. It is an *input* being read out of an
*output* directory, so in a shared directory someone else's thresholds silently decide your
run's gate verdict — and a wrong verdict looks exactly like a right one.

> Nothing else is searched: not the JTL's directory, not JMeter's `bin/`. A missing annotations
> file means no asserts, so the quality gate would silently stop gating. A file named with
> `-Jwebinsight.report.annotations` that does not exist is therefore a configuration error: an
> ERROR finding and a `CONFIG ERROR` line, exit 1 under `failonerror`.

```json
{
  "testNotes": "## Objective\nValidate checkout under 500 concurrent users.",
  "assertions": [
    { "id": "checkout-p95",
      "target": { "sampler": "POST /api/checkout" },
      "metric": "p95", "warn": { "gt": 1500 }, "fail": { "gt": 2000 } },
    { "id": "api-errors",
      "target": { "match": "POST /api/*" },
      "metric": "errorRate", "fail": { "gt": 5 } },
    { "id": "run-throughput",
      "target": { "scope": "overall" },
      "metric": "throughput", "fail": { "lt": 30 } }
  ],
  "samplerNotes": {
    "POST /api/checkout": "Includes 2s payment processing delay"
  },
  "timelineMarkers": [
    { "timestamp": 1773702727000, "label": "DB Failover", "type": "warning", "description": "Primary DB switched to replica" }
  ]
}
```

- **Asserts** — the quality gate. Any metric, any percentile strictly between p0 and p100 (`p95`, `p99.9`; for the extremes
  use `min` and `max`), per sampler, per
  pattern, or for the whole run, each with its own warn/fail bands. Only what you declare ever
  decides the verdict. The report shows every rule with its verdict, lets you tune a limit
  against the observed number with the verdict recomputing as you type, and saves the updated
  file for the next run — see [docs/Tutorial/10-Asserts-Apdex.md](docs/Tutorial/10-Asserts-Apdex.md)
  and [12-Asserts-Tab.md](docs/Tutorial/12-Asserts-Tab.md).

  You can also author them without writing JSON at all: press the ⊕ beside any number in the
  Samplers table, press **+ Assert from chart** on a chart and click a level, or run
  **Generate from run…**. Every metric
  cell a rule already judges shows its verdict, so you can see what is gated before adding to it.
- **Server asserts** — a `serverMetrics` block in the same file: what the *server* should look like
  under this load (CPU, consumer lag, pool usage…), judged against metrics collected after the run.
  See [Server asserts](#server-asserts) below.
- **Test notes** — Markdown rendered in the Notes tab.
- **Sampler notes** — info icon with tooltip next to sampler names in the table.
- **Timeline markers** — vertical dashed lines at annotated timestamps, on the Timeline tab's
  Response Time, Throughput and Error Rate charts and on the Summary tab's chart.

The file has a JSON Schema, published at
`https://aharon890.github.io/JmeterWebInsightReport/schema/report-annotations.schema.json` (and
attached to every release as `report-annotations.schema.json`). Put that URL in the file's
`"$schema"` key and an editor that reads JSON Schema gives you completion and typo squiggles on
every key, `serverMetrics` included:

```json
{
  "$schema": "https://aharon890.github.io/JmeterWebInsightReport/schema/report-annotations.schema.json",
  "assertions": []
}
```

### Baseline Comparison

On a listener run, copy a previous run's JTL into the report output directory as `baseline.jtl`,
or point at it from anywhere with `-Jwebinsight.report.baseline` (the only way under `-g -o`,
whose output directory must be empty). The plugin picks it up and adds a **Compare** tab with:
- Current vs baseline response time and throughput comparison charts
- Per-sampler diff table with regression detection — by default a p95 more than 10% higher, or an
  error rate more than 2 points higher; the thresholds are editable on the tab and settable with
  the `webinsight.compare.*` properties

Since 4.8.0 the baseline can also be run data of any tool (`.jsonl` / `.jsonl.gz`, as `build-report
--write-run-data` writes it), and a k6 run gets the Compare tab too ([`build-report`](docs/Tutorial/17-Other-Load-Tools.md) `--baseline`):
- **k6 against k6** reads like a JMeter pair, with its regression badges, in k6's words
- **JMeter against k6** (either way round) judges nothing: each cell shows the baseline's number →
  this run's, with the difference in grey, and no badges, colours or thresholds; a line says why
  connection time differs between the two tools. See [Compare tab](docs/Tutorial/06-Compare-Tab.md)

### Server asserts

The client asserts judge what JMeter measured. **Server asserts** judge what the servers did under
that load: you write what you expect (the *server asserts*, in the annotations file),
`wir-collect` fetches what happened (the *server metrics*, from Prometheus, a recording of it, or a
CSV export), and the report compares the two. The result is its own tab, its own header chip and
its own status — client and server are judged separately and never rolled into one word.

```json
{
  "serverMetrics": {
    "components": {
      "orders-db": { "type": "postgres", "description": "Orders DB",
                     "match": "instance=\"orders-db:5432\"" },
      "api":       { "type": "custom", "description": "API" }
    },
    "asserts": [
      { "id": "db-connections", "component": "orders-db", "metric": "connections.used.pct",
        "warn": { "gt": 70 }, "fail": { "gt": 90 } },
      { "id": "api-cpu", "component": "api",
        "query": "max(rate(process_cpu_seconds_total{job=\"api\"}[1m]))",
        "reduce": { "kind": "p95" }, "warn": { "gt": 0.7 }, "fail": { "gt": 0.9 } }
    ]
  }
}
```

The block can also be a file of its own, `{"serverMetrics": {…}}`, named with
`-Jwebinsight.report.serverasserts` (the listener's **Server Asserts File** field, or
`build-report --serverasserts`) beside the annotations file, or alone. The report reads both files,
each for its own side and never merged: the client asserts, markers and notes from the annotations
file, the server asserts from the server file. A CSV given to `jmeter -g` is collected for the server file's asserts. The server file names
nothing in the annotations file: an assert that should be judged only under a load states that load
itself, `"requiresLoad": {"target": {"scope": "overall"}, "metric": "throughput", "gte": 0.8}`. Give the same file to `wir-collect --annotations`.
With a `serverMetrics` block in both files the server file wins: the annotations file's block is not
read, and a warning names both files. A server file that is missing or does not
read costs the server side only (`SERVER NOT JUDGED`); the client asserts are judged as usual. On
such a run's report each tab saves its own file: the Asserts tab's **Download** (and the Notes tab's
*Save Annotations*) writes `report-annotations.json` without the `serverMetrics` block, and the Server
tab's **Download** writes `server-asserts.json`, the server file's own keys and the block. The
message after each names the file this run read, to save it over.

`java -jar jmeter-web-insight-report-<version>.jar print-asserts --annotations FILE [--serverasserts FILE]`
prints what a run would be judged with, as JSON in the report JSON's own keys, a client part and a server part per
input, without running anything ([Printing the asserts a test declares](docs/Tutorial/12-Asserts-Tab.md#printing-the-asserts-a-test-declares)).

A **component** is what is measured: a built-in catalogue type — `postgres`, `kafka`, `redis`,
`host-linux` (a Linux machine through node_exporter), `aws-ec2` (CloudWatch's view of an EC2
instance: CPU credits, EBS burst balance, IOPS, throughput and limits, ENA network allowances,
status checks), `oracle` (the Oracle Database Metrics
Exporter), `influxdb2` or `influxdb3` (InfluxDB's own `/metrics`), `jvm` and `http-service` (a Java
service's JVM and its request timer, through Micrometer and Spring Boot Actuator), `kubernetes-pod`
(cAdvisor and kube-state-metrics) or `mysql` (mysqld_exporter) — or `custom`, with an optional PromQL
`match` selector that narrows the catalogue's queries to its instances. A server assert names its
`component` and either a catalogue `metric` — query, unit and reducer come from the catalogue — or
its own `query`, which a `custom` component requires. Every component can fail the build; to only
watch a metric, give it a warn band and no fail band. The catalogue also knows each metric's name
in Telegraf, Datadog, OpenTelemetry and CloudWatch, so `wir-collect --csv FILE --from TOOL` reads a
file exported from any of them and converts it to the catalogue's unit.

**Where the metrics come from is never in the file.** It is a flag to `wir-collect`, exactly one of
`--prometheus-url URL` (with `--prometheus-token-env NAME` naming the variable that holds the
token; behind a proxy, or with a company certificate, see
[Tutorial 16](docs/Tutorial/16-Server-Reference.md#behind-a-proxy-or-with-a-company-certificate)),
`--recording DIR`, or `--csv FILE [--from TOOL] [--layout wide] [--csv-columns SPEC]
[--component ID] [--time-zone ZONE]` (one row per point: `time,component,metric,instance,value`;
`--from` reads another tool's metric names and units, `--layout wide` reads Grafana's CSV download,
a time column and one column per series, `--csv-columns` and `--component` read a long export whose
columns have other names and no component, such as InfluxDB's annotated CSV or Dynatrace's, and
`--time-zone` reads a time written with no zone, which is otherwise refused, never guessed).

The metrics exist only after the run, so the flow is three steps:

```bash
# 1. the run — its report, if the listener is in the plan, is the interim one (client rules only)
jmeter -n -t plan.jmx -l results.jtl

# 2. collect the server metrics over the run's window, into one payload
./scripts/wir-collect.sh --jtl results.jtl --annotations report-annotations.json --out server-metrics.json \
  --prometheus-url https://prometheus.example:9090/api/v1 --prometheus-token-env PROM_TOKEN

# 3. the report that judges the server asserts and decides the exit code
jmeter -g results.jtl -o report \
  -Jwebinsight.report.annotations=report-annotations.json \
  -Jwebinsight.report.servermetrics=server-metrics.json
```

- Step 3 names the annotations file explicitly: `-g -o` requires an empty output directory, so
  there is nothing for it to auto-detect.
- `wir-collect` exits **0 whenever it wrote the payload**, whatever each series' status — a dead
  source or a query that matched nothing is recorded in the payload, and step 3 says what it means:
  exit 0 by default, 1 for a dead source under `webinsight.report.server.failonerror=true`. It exits 1
  only when nothing was written (a usage, input or
  environment fault, or an annotations file with nothing to collect), so under `set -e` step 3
  always gets to run.
- If step 3 sets `-Jwebinsight.report.title`, pass the same text to `wir-collect --test-name`: the
  run's identity hashes the title, and a payload from a different identity is refused. Pass the
  same ramp-up to both, too (`--rampup` and `-Jwebinsight.report.rampup`, in milliseconds); a
  mismatch is a warning, and the payload's window is the one judged.

The full walk-through — reading the Server tab, the editor, Validate query, the reference for
every key — is [Tutorial 13 — Server tab](docs/Tutorial/13-Server-Tab.md), with the catalogue in
[Tutorial 15](docs/Tutorial/15-Server-Catalogue.md) and `wir-collect` and every key in
[Tutorial 16](docs/Tutorial/16-Server-Reference.md).

#### Running `wir-collect` from a release

A release attaches `wir-collect.sh` and its `wir-collect.bat` wrapper beside the plugin JAR, and
both scripts are in its source archive. `wir-collect.sh`
is self-contained: copy it anywhere, set `JMETER_HOME`, and run it as `bash wir-collect.sh ...` —
a downloaded release asset has no executable bit, so `./wir-collect.sh` needs a `chmod +x` first.
Neither script is needed, though: the plugin JAR runs the collector itself, with the same command on
Windows (PowerShell or cmd), macOS and Linux. It finds JMeter from its own place in `lib/ext`:

```
java -jar <JMETER_HOME>/lib/ext/jmeter-web-insight-report-X.Y.Z.jar --jtl results.jtl ...
```

Replace `X.Y.Z` with the JAR's version, or run it once with `--help`: that prints the options, the
exit codes and this line with the actual JAR name filled in. Two plugin JARs in `lib/ext` are
refused, naming both.

**On Windows**, `wir-collect.bat` is one `java` line, no bash. It runs the plugin JAR it finds
beside itself, else in `..\lib\ext` (the `.bat` copied into `$JMETER_HOME\bin`), else in
`%JMETER_HOME%\lib\ext`, so in `bin` or beside the JAR it needs no `JMETER_HOME`; a JAR beside it
that is not in a `lib\ext` still needs `JMETER_HOME` to find JMeter, and says so.

### CI/CD Integration

Every report generation produces `web-insight-report.json` (abridged here — each `[...]` and
`{...}` stands for content):

```json
{
  "runId": "3f2a7c19b40de85a",
  "testName": "Checkout Flow Load Test",
  "status": "PASS",
  "serverStatus": "FAIL",
  "assertsEvaluated": true,
  "totalSamples": 847293,
  "errorRate": 0.12,
  "samplers": [...],
  "assertViolations": [...],
  "gate": {...},
  "assertions": [...],
  "serverComponents": [...],
  "serverAsserts": [...],
  "findings": [...]
}
```

`status` is the client verdict: `PASS`, `WARN` or `FAIL`; `NOT_EVALUATED` when client rules were
declared and none of them judged anything, as `gate.status` says (5.1.0; it read `UNKNOWN` before); and `UNKNOWN`
when the file declares no client rule —
including a file with only server asserts, so a pipeline that tests `.status == "PASS"` fails every
server-only run. `serverStatus` is the server verdict — the worst status over all server
components, `FAIL` > `NOT_EVALUATED` > `WARN` > `PASS`. They are never folded into
one word; `serverStatus`, `serverComponents[]` and `serverAsserts[]` are present only on a report
that judged server asserts against a payload.

Use this in Jenkins/GitLab/GitHub Actions for automated pass/fail decisions. The line to gate a
pipeline on reads both sides and holds on every shape of run, with or without client rules or a
server block:

```bash
jq -e '(.gate.failed // 0) == 0 and (.serverStatus // "PASS") != "FAIL"' web-insight-report.json
```

It refuses a verdict — a breached client rule, or a server component FAILing — and leaves
configuration errors to the exit code (`failonerror`, on by default, for the client side;
`server.failonerror`, off by default, for the server side). For `failonerror=false` there
is a STRICT line that also refuses every check that never ran. Both are tested on every build;
[Tutorial 11](docs/Tutorial/11-Export-Integration.md#gating-on-the-gate) explains each, along with `serverComponents[]`, `serverAsserts[]` and the JUnit suites.

### Run identity

`runId` is 16 hex characters derived from the run itself — test name, start time, duration, and
the top-level sample and error counts, hashed with SHA-256 over their UTF-8 bytes. **All four
artifacts carry it**: the HTML, `web-insight-data.js`, the `.json` (first key), and the JUnit XML
(a `<property name="webinsight.runId">` in every testsuite). So does the `server-metrics.json`
payload `wir-collect` writes, and the report refuses a payload whose `runId` is not its own.

The contract is: **same JTL and same title ⇒ same runId; distinct executions ⇒ distinct runId.** A
`jmeter -g` re-export of a run's own JTL, given the same title, therefore derives the same id as the
listener that ran it, which is what lets both ingestion paths answer "is the report already sitting
here mine?" instead of guessing from a filename.

The results file does not hold the title, and `jmeter -g` cannot see the listener's **Report Title**
field. When the run's title came from that field, give the same text to `-g` with
`-Jwebinsight.report.title` (and to `wir-collect` with `--test-name`). Without it the rebuilt report
has the default title and another id: edits kept in the browser for the first report are not restored,
and a `server-metrics.json` collected under the title is refused. The id also moves when the results
file hides a request's redirects or embedded resources, because `-g` then counts each as a sample, and
it can move when the file leaves open what ran inside a transaction, which a note in the report says:
[Features](docs/FEATURES.md#transaction-controller-hierarchy) names the cases.

Filenames bind the four artifacts together, and filenames are not unique per run. A job handed a
`.json` out of a shared output directory can check it against the HTML beside it.

### Output Files

| File | Description |
|------|-------------|
| `web-insight-report.html` | Self-contained interactive Web Insight Report (on a large run, keep its `-data.js` beside it) |
| `web-insight-report.json` | Machine-readable CI/CD summary |
| `web-insight-report.xml` | JUnit XML (when enabled via `-Jwebinsight.report.junit=true`) |
| `web-insight-data.js` | External chart data, written when the payload passes `externaldata.threshold` (10,000,000 characters) or `externaldata=true` forces it; `<name>-data.js` for a report with another name |
| `web-insight-report-run-data.jsonl.gz` | The run's samples as [run data](docs/Tutorial/18-Run-Data.md), written when `-Jwebinsight.report.rundata=true` asks for it |
| `.web-insight-publish.lock` | Empty dotfile. Two runs sharing an output directory take a lock on it while renaming their artifacts into place, so one cannot interleave its four files with the other's. **Deliberately never deleted** — removing the name while another process holds a lock on that inode lets a third create a fresh file and lock that instead, which is two holders and exactly what the lock prevents. Harmless to delete when nothing is running; it will reappear |

## Documentation

See the [documentation site](https://aharon890.github.io/JmeterWebInsightReport/) ([source in docs/](docs/README.md)) for full documentation with screenshots covering every tab, feature, and control.

See [docs/FEATURES.md](docs/FEATURES.md) for the feature list.

[`reportExample/web-insight-report.html`](reportExample/web-insight-report.html) is a report the
plugin generated, beside the [annotations file](reportExample/report-annotations.json) that produced
it; the report's footer names the version that wrote it. Download it and open it in a browser: GitHub
shows its source. `./scripts/refresh-report-example.sh` regenerates it with the build in your tree, in
the three steps above: a 20-sampler run, `wir-collect --csv`, then `jmeter -g -o`. Its Server tab is
judged against **demo data** the script generates from the run's own load, not against a measured server.

## Requirements

- Java 21+
- Apache JMeter 5.6.3+
- Maven 3.8+

## License

Apache License 2.0 — see [LICENSE](LICENSE).
