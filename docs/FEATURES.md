# JMeter Web Insight Report — Feature Guide

A single self-contained web report generated from JMeter test results. No server, no CDN, no internet required — just open in any browser.

---

## Report Structure

The report is organized into **8 tabs**:

| Tab | Purpose |
|-----|---------|
| **Summary** | At-a-glance metrics, quality gate strip and server card, response time chart, top 5 slowest samplers, Copy Verdict and Copy Summary |
| **Timeline** | Full time-series charts — response time, throughput, error rate, bytes, connect/latency, response codes, percentile comparison, scatter plot |
| **Samplers** | Detailed statistics table with sorting, filtering, column control, inline detail expansion, per-cell assert verdicts |
| **Errors** | Error breakdown charts, error timeline, error detail records with expandable response bodies |
| **Compare** | Baseline vs current run overlay and regression detection; for k6 runs too, and across tools (JMeter against k6, not judged) since 4.8.0 |
| **Asserts** | The client quality gate — rules table, editor, wizard, findings banner, save/round-trip. **Always reachable**, whether or not the run declared a rule |
| **Server** | Server asserts — the values you expect from the servers, compared with the metrics `wir-collect` fetched for the run: one badge per component, a board of asserts, charts, an editor. **Shipped visible**: on a run that declared nothing it says so, and on the interim report it says what was declared and not yet collected. See [Server tab](Tutorial/13-Server-Tab.md) |
| **Notes** | Test notes (Markdown), timeline annotations, what changed against the baseline |

---

### Numbers and times: the same for every reader
As JMeter's own HTML report, the page reads the same in every browser:
- **Numbers** use `.` for decimals and no thousands separator (`1200`, `60000000 B/min`), whatever the
  browser's language. The Samplers table writes each column as JMeter's Aggregate Report does
  (Throughput with one decimal, per second, minute or hour; Received and Sent KB/sec with two decimals); Apdex has three
  decimals, as the HTML report writes it. A JVM in another language never changes a digit either.
- **Times** are in the time zone of the machine that built the report (the JVM's, as the template's own
  times), whatever the reader's, with no zone written beside them: chart axes and tooltips, the Time
  Range, the Errors tab, the Notes markers, the Server tab and "Generated". Chart ticks fall on the same
  instants for every reader.

## Interactive Charts (Apache ECharts)

The time-series charts support:
- **A dot where a line has nothing to join** — a request with no sample in the seconds on either side of a point is drawn as
  a dot, as JMeter's charts draw it. A chart with more than 10,000 such points has no dots: choose a wider Granularity,
  which joins them
- **Hover tooltips** — exact values at any data point; a series with no value at that time is left out. The box stays inside
  its chart; a list too long for it scrolls: move the mouse into the box and turn the wheel
- **Zoom** — mouse wheel over the chart to zoom into a time range
- **Pan** — click-drag a zoomed chart to scroll the view without losing zoom level
- **Time range slider** — draggable slider at the bottom of each chart, except the charts of an opened Samplers or
  Server row. A Samplers row's time charts zoom with the wheel, pan by dragging and follow a zoom made on another
  chart; the Time Range's Reset takes them back to the whole run
- **One time range for every chart** — a chart drawn after a zoom opens at the same part of the run: a Samplers row, a tab
  opened for the first time, and every chart after a change in the filter bar or of the theme. Above a Granularity of 1 s
  the chart you turn yourself shows exactly what you turned it to. The others the Granularity applies to, and the Time Range,
  show the whole windows around the part, so they can begin or end a window or two away from it; a part inside the run's
  last window is shown with the window before it, since one point draws no line. Back at 1 s it is the part you zoomed to.
  If you zoomed on one chart and then on another, it can begin and end up to two windows inside what the second one showed
- **Legend toggle** — click legend items to show/hide individual series
- **Legend truncation** — sampler names longer than 30 characters are cut to 27 and an ellipsis in chart legends; hover tooltip shows full name. An emoji or an accented letter at the cut is
  left out whole
- **Hide/show charts** — hide individual charts via "Hide" button on any tab (Timeline, Errors, Compare); "Show N Hidden Charts" restores them
- **Drag-and-drop reorder** — drag charts by grip handle to rearrange them on the Timeline, Errors and Compare tabs, or press the up and down keys on the handle; the layout of each tab is [remembered for this report](#what-a-browser-remembers)
- **Cross-chart synchronization** — zoom one chart over time, and every other chart over time follows. Hover a line chart or
  the Response Codes bars, and the others of them show the same time; the heatmap, the scatter chart and the Error Timeline
  show a box only for the item under the mouse. The Percentiles Comparison and the Errors tab's Error Breakdown have no time
  axis: they stay as they are, and the comparison's own slider moves that chart alone
- **Keys on every chart** — Tab to a chart, then the arrows for its values and its legend, + and - for the zoom; what the
  hover box shows is read out by a screen reader ([the keys](Tutorial/03-Timeline-Tab.md#with-the-keyboard))
- **Timer/Clock toggle** — switch between wall-clock time (14:30:50) and elapsed timer (1:20:15) on every chart with a time axis, the heatmap included. Adaptive precision: seconds shown when zoomed in, hidden for long tests. Time Range selector always shows full date+time.
- **Smart Y-axis units** — response time axes auto-adapt: ms for fast responses, sec/min/hr for slow ones. Unit determined by the max value in the chart. Tooltips also show human-readable durations (e.g., `5m 50s` instead of `350000 ms`).
- **PNG export** — **Save PNG** on the card of the Summary chart, the Timeline's charts, the Error Timeline and the Compare
  tab's charts saves that chart alone, at twice its size on screen. The Error Breakdown charts and the charts of an opened
  Samplers or Server row have no such button ([which charts have it](Tutorial/11-Export-Integration.md#chart-pngsvg-export))
- **SVG export** — **Save SVG**, the button next to it, for vector graphics
- **CSV export** — every data table downloads the rows and columns it shows (see [Table CSV Export](#table-csv-export))
- **Fullscreen** — expand any chart to full viewport
- **Ramp-up marking** — semi-transparent overlay on the ramp-up period (when configured)

### Available Charts

**Timeline tab:**
- Response Time Over Time (per sampler, with a **Max Active Threads** overlay: the most threads running in the window, all thread groups and engines together, as the Max Threads tile counts them — JMeter's Active Threads Over Time draws each group's mean instead)
- Throughput Over Time (per sampler)
- Error Rate Over Time (per sampler)
- Bytes Throughput Over Time (received/sent bytes per sampler)
- Connect Time vs Latency vs Processing (stacked area breakdown)
- Response Codes Over Time (stacked bars, responses per second by code: every response, successes included, of every sampler — JMeter's Codes per Second; the sampler filter does not apply, and a transaction's own result is not a response)
- Response Time Percentiles Comparison (grouped bar: p50/p90/p95/p99/max per sampler; where the groups stand too close, some names are left out)
- Response Time Scatter Plot (one point per sampler per time bucket, at that bucket's mean response time)
- Response Time Heatmap (response time distribution over time — see below)

**Error tab:**
- Error Breakdown — pie chart by HTTP status code
- Error Breakdown — bar chart by sampler
- Error Timeline — scatter plot of individual errors over time

**Compare tab:**
- Response Time Comparison — current vs baseline overlay
- Throughput Comparison — current vs baseline overlay

**Per-sampler detail view (inline in Samplers tab, configurable via dropdown):**
- Response Time Histogram (distribution bins)
- Per-Sampler Response Time Over Time
- Per-Sampler Bytes (received/sent)
- Throughput Over Time
- Error Rate Over Time
- Connect Time & Latency
- Percentiles Over Time (P50/P90/P95/P99)

---

## Sampler Filtering

A persistent **filter bar** appears below the tabs on every tab but Server, whose charts and board it does not affect.
On a k6 run's k6 tab it shows its Samplers row only: the chart controls and time range narrow no k6 number.

- **Sampler checkboxes** — toggle each sampler on/off; affects the charts and the tables on every tab (spec 002)
- **All / None** — quick toggle buttons
- **Deselected samplers** show an empty box and a grey name, still readable (4.5:1 or more)
- **Auto-hide utility samplers** — JSR223, Debug, BeanShell, and JMeter internal samplers (\_\_*) are unchecked by default
- **Auto-hide 0-request samplers** — samplers with no requests are unchecked by default
- **Sampler name truncation** — long names truncated with ellipsis + hover tooltip in filter bar

When samplers are deselected:
- Their lines disappear from all time-series charts
- Their errors disappear from the error charts (see [Error Deep-Dive](#error-deep-dive)) — unless
  Σ Total is ticked, in which case the error charts count every sampler's errors
- Their rows leave every table: Samplers, both error tables, Compare, the Asserts rules on that one
  sampler, and the k6 tab's thresholds, timings, checks and groups; a table's CSV follows. What belongs to
  no single sampler stays: the Σ Total row, whole-run rules and thresholds, the k6 counters
- A sampler the bar unchecks by default (utility, or no samples) still shows in the tables, as JMeter's
  Aggregate Report lists every sampler; a sampler only the baseline ran has no checkbox and stays
- While "Show transaction details" is off, a request inside a transaction follows its transaction's checkbox
- The Summary tab's response time chart follows; the header and summary cards always cover every sampler

### Filter Presets
Save and load filter configurations:
- **Save** — saves current sampler visibility, metric, palette, line thickness, and hidden columns, [for this report](#what-a-browser-remembers): a preset names its samplers
- **Presets dropdown** — select a saved preset to load it
- **Delete** — removes the selected preset
- **Default** — the dropdown's first entry; resets sampler visibility, metric, palette, line thickness and columns to their initial state

### Time Range Selector
A read-only time range display in the filter bar shows the current zoomed range:
- Automatically syncs with chart zoom/pan state
- **Reset** button restores all charts to full time range

### Collapsible Filter Rows
A **"Filters ▾"** dropdown in the tab navigation bar with per-row visibility toggles:
- ☑ Palette / Line / Metric (the row that also holds Granularity)
- ☑ Time Range / Presets
- ☑ Samplers

Uncheck any row to fully collapse it and reclaim vertical screen space. Each row is independently toggleable. The next report opens with the same rows. Hidden rows don't affect active settings — all filters remain applied.

---

## Color Customization

### Palette Selection
Three built-in palettes available via toggle buttons:
- **Default** — standard ECharts palette
- **Okabe-Ito** — colorblind-friendly palette (deuteranopia/protanopia safe)
- **High Contrast** — maximum visual separation

Charts draw a palette for the theme that is on: a colour under 3:1 on the chart's card is swapped for a darker shade of
its hue in light mode and a lighter one in dark mode. In light mode Okabe-Ito's sky blue becomes a slate blue and its
yellow an olive. The swatches keep the palette as published.

### Per-Sampler Color Override
Click the **color dot** next to any sampler name in the filter bar to open a color picker:
- Grid of swatches from all palettes
- Native color input (`<input type="color">`) for any custom color
- Custom colors are remembered for this report, across page reloads; choosing a palette clears them
- The Server tab's **Line colour** dot opens the same picker for the first line of every server chart
  (and the metric picker's chart), and the dot on each legend entry under a server chart opens it for
  that instance, on every chart of its component whose legend shows the same name; a Per instance
  bar takes its instance's colour.
  Kept and cleared as sampler colours are

### Line Thickness
Toggle between **Thin** (1px), **Medium** (2px), and **Thick** (3px) line widths for all chart lines.

The palette and the line thickness travel to the next report; a custom colour stays with its own.

### What a browser remembers

A report remembers your choices in the browser that opened it (localStorage), never in its own file:

- **For every report, so the next one opens the same way:** the theme, the palette, colour-blind mode, the line
  thickness, which filter rows are shown, and Show transaction details. These are the reader's own.
- **For this report alone:** custom sampler colours, filter presets, the order of the charts you dragged, the Timeline's
  hidden charts, the charts a Samplers row opens, the column order and widths, and each table's sort, grouping, hidden
  rows and hidden columns. These come from this run's samplers and columns. The interim report and its rebuild are one
  run, so they share them. Hiding a chart on the Errors or the Compare tab is not remembered by itself, only together
  with a chart dragged there afterwards.

Up to 5.2.1 the choices of the second group, bar each table's sort, grouping, hidden rows and columns, were kept for every
report. A newer report does not take them over, as nothing says which report they were made in; a report made by 5.2.1 or
earlier still shows them.

A browser that keeps nothing for the page (site data blocked, a viewer without a store) shows the whole report all the
same: your choices hold while the page is open, and the next one opens with the defaults. Up to 5.2.1 such a browser drew
no chart where it refuses even to read.

---

## Percentile Toggle

Switch the response time charts between metrics:
- **Average** — average response time
- **P50** — 50th percentile (median)
- **P90** — 90th percentile
- **P95** — 95th percentile
- **P99** — 99th percentile
- **Max** — maximum response time

The selected metric applies to the Summary and Timeline response time charts and to the Compare
tab's Response Time Comparison. Per-sampler percentiles are computed per 1-second time bucket.

**Which second a request belongs to** is JMeter's choice: the second it **ended** (start + elapsed),
as JMeter's HTML report keys every over-time chart — response times, percentiles, error rate, bytes,
connect time and latency, the heatmap, active threads — and the second it **started** for the
Throughput line, which is JMeter's Hits per Second. A 3-second request that started at 0.6 s
counts in the throughput of second 0 and in the response time of second 3. Both reports of a run
place it alike (a transaction's idle time does not move it). A second where requests started and none
ended has a throughput and no response time, and the reverse; the line breaks where it has no value.
A second with no request at all is not in the data, so the line joins straight across a stretch with no
load, as JMeter's HTML report joins it.
A Statistical-mode result's elapsed is its samples' total, so it lands at its start plus that total,
which is where JMeter's HTML report puts the row too.

### Granularity Control

A dropdown in the filter bar lets you adjust the time-series aggregation level: **1s, 5s, 10s, 30s, 1min, 5min, 10min**. Higher granularity smooths charts by folding data points into larger buckets — a sample-weighted average for response times, percentiles and error rates, the bucket's rate for throughput and bytes, the maximum for Max — useful for long tests where 1-second resolution produces too many points.

**Auto-detection:** The default granularity adapts to test duration:
- < 5 minutes → 1s (raw)
- 5-15 minutes → 10s
- 15-30 minutes → 30s
- 30-60 minutes → 1min
- 1-2 hours → 5min
- 2+ hours → 10min

Changing granularity instantly re-renders the time-series charts, the response-code bars included (responses per second in each window, as JMeter's Codes Per Second); the heatmap, the percentile bars and the Compare tab's charts keep their own resolution. The underlying data remains at 1-second resolution — only the display aggregation changes.

---

## Response Time Heatmap

A heatmap visualization at the bottom of the Timeline tab showing response time distribution over time:
- **X-axis:** time, one column per time bucket (a bucket in which nothing ran may have no column) — the Granularity selector does not apply to it
- **Y-axis:** response time buckets — 0-50ms, 50-100ms, 100-200ms, 200-500ms, 500-1K, 1K-2K, 2K-5K, 5K+
- **Color intensity:** number of samples in each bucket (light blue = few, red = many)

Reveals patterns that line charts miss:
- Bimodal distributions (fast cache hits + slow DB queries in different buckets)
- Response time shifts over time (e.g., requests gradually moving to a higher bucket)
- Outlier bursts (a cluster of slow requests appearing in a higher bucket)

**Per-sampler tooltip:** When more than one sampler contributed to a cell, hovering it shows the per-sampler breakdown (which samplers contributed how many samples to that bucket).

**Sampler filter integration:** Respects the sampler filter bar — deselecting a sampler removes its data from the heatmap. Transaction children excluded when toggle is off.

All standard chart features: drag-to-reorder, hide/show, fullscreen, PNG/SVG export, zoom slider, dark/light mode.

---

## Tables: one toolbar for every table

Every table of the report (Samplers, Error Summary, Error Details, Compare, Asserts, the Server board and the k6
tab's four) has the same toolbar row and does the same things (spec 002):

- **Search** — narrows the rows as you type
- **Status chips** with counts — press several at once; each counts every row, whatever else is selected
- **Group by** — the groupings that table has (Samplers: transaction, assert status, Apdex rating; Errors: error
  class, response code, sampler and type of error; Compare: REGRESSION / NEW / REMOVED / OK; Asserts and the Server
  board: status; the Server board's cards are Group by component), with **Expand all / Collapse all** while grouped.
  A group's header counts its rows; it never sums or averages their numbers
- **Sort** — every header is a button, from the keyboard too; it sorts by the column's value, never its text, and the
  sorted column carries ▲ or ▼
- **×** on a row and **Show N hidden**; **Columns** to hide a column, even after a drag
- **CSV** — the rows and columns shown, in the shown order and format
- **Remembered** — each table's sort, grouping, open groups and hidden rows and columns, for that report in that
  browser; the search and the chips start empty

## Samplers Tab

### Statistics Table
Full table with columns: Sampler, # Samples, Errors, Error %, Average, Median, 90% Line, 95% Line, 99% Line, Min, Max, Throughput, Received KB/sec, Sent KB/sec, Apdex: JMeter's Aggregate Report columns in its own words, plus Errors and Apdex. Every table, tooltip and CSV download of the report names a figure the same way.

- **The toolbar every table has** — search, status chips (the assert verdicts), Group by (Transaction, the tree and
  the default; Assert status; Apdex rating), Expand all / Collapse all, Columns, Show N hidden and CSV (see
  [Tables](#tables-one-toolbar-for-every-table))
- **Sortable by value** — a header sorts by the run's own number, so 20.7/min sorts below 8.3/s; within a transaction
  its requests stay under it
- **A transaction's ▸** — opens that one transaction in the table; Expand all / Collapse all are the filter bar's
  "Show transaction details" switch
- **Drag-and-drop column reorder** — drag column headers to rearrange, or press Alt with the left and right keys on a header; the order is remembered for this report
- **Column resize** — drag the divider on the right edge of any column header. Double-click a divider to fit the column to its widest value. With the keyboard, Alt+Shift with the left and right keys on a header. Widths are remembered for this report and are keyed to the column, so they survive a reorder or a hide/show. Once any column has been resized a "Reset Widths" button appears in the toolbar to return every column to its automatic width. Also available on the error tables and the Compare table.
- **Row hiding** — × on a row hides it and whatever is open under it; "Show N hidden" brings it back
- **Assert badges** — PASS/WARN/FAIL text badge next to each sampler name, the worst verdict of
  the rules judging that sampler. Click it to list every rule that judged the row, with the
  number and the limit.
- **Per-metric assert markers** — every metric cell a rule judges carries its own verdict
  (`✓` PASS, `!` WARN, `✕` FAIL, `?` not measurable), so the table shows *what is gated and how
  it did*, not just a row-level answer. Clicking a marker edits the rule that decided it; the
  tooltip of the ⊕ beside it then reads "Add another assert on …", because the likeliest mistake
  here is a second rule for something already covered.
  Glyph as well as colour, so the distinction survives the colourblind palettes and print.
  Hovering names the rule, the value and the limit.
- **⊕ seeding** — every assertable metric cell offers a ⊕ that opens the editor pre-filled from
  the number you are looking at.
- **Sampler notes** — blue (i) icon with tooltip when notes are defined in annotations

### Virtual "Σ Total" Sampler
A synthetic aggregate row at the top of the statistics table, shown when **Σ Total** is ticked in
the filter bar (it is unticked by default):
- The whole run, whatever the filter bar shows: every sample a listener in the test plan received,
  counted per sample as JMeter's Aggregate Report counts its TOTAL row: its samples and errors, error
  rate, throughput, Average and percentiles. It is not the sum of the rows shown: a name that also
  ran inside a transaction counts those runs in its own row too
- Its Apdex is the run's, the one on the Summary tab's card, whatever the filter bar shows or a row's × hides. It
  also counts the requests inside a transaction, as JMeter's HTML report does ([Apdex Score](#apdex-score))
- Toggled on/off via the filter bar like any sampler
- Each cell written as the rows below it are, in every browser
- Included in the time-series charts when ticked, as a dashed line; on the Compare tab the current
  run's Σ Total line is solid and the baseline's dashed, and both follow the Metric toggle
- On the Compare tab's table too, as its first row: this run's whole run against the baseline's, the
  two Aggregate Reports' TOTAL rows a JMeter user reads side by side, judged by the same thresholds

### Click-to-Expand Detail View
- **Expand indicator** — chevron (▼) on each row hints at expandable detail; flips ▲ and turns blue when expanded
- **Long name truncation** — the sampler column is about its 260px floor wide, and a longer name ends in an ellipsis rather than pushing the table past its card; hover tooltip shows full name, and a double-click on the column's divider fits the whole name
- **Fits its card** — the table fits the page's card from a 1366px screen: each ⊕ sits in its cell's right padding, and a header label takes two lines when the table is short of room (4.6.1)
- **Compact name cell** — expand icon, sampler name, and hide button merged into a single cell

Click any sampler row to expand an inline detail panel with **configurable mini-charts**:
- **7 chart types** available via dropdown selector on each slot:
  - Response Time Distribution (histogram)
  - Response Time Over Time
  - Bytes (Received / Sent)
  - Throughput Over Time
  - Error Rate Over Time
  - Connect Time & Latency (3-line: connect, latency, response time)
  - Percentiles Over Time (4-line: P50, P90, P95, P99)
- **3 default slots** — histogram, response time, bytes
- **+ Add Chart / × Remove Chart** buttons in the toolbar — adds or removes a 4th slot across all expanded rows
- **Global sync** — changing a dropdown or adding/removing a slot applies to all currently expanded sampler rows
- **Persistent** — the charts chosen are remembered for this report, across page reloads

### Transaction Controller Hierarchy
Transaction Controllers are detected from the sample tree the listener receives — a Transaction
Controller's sample and the sub-samples inside it — never guessed from sampler names. A `-g` report
rebuilds the same tree from the JTL. JMeter writes the row of a transaction with a parent sample first and the rows
of its N requests after it (its response message is `Number of samples in transaction : N, ...`), and the row of one
without a parent sample after its requests. Which of the two a transaction is, WIR finds out from the whole file before
it counts: by what the row itself says (only one without a parent sample has the latency of its requests, only one with
it has the response code of a failed one), by the times of the rows beside it, and by its numbers, as the requests, the
failed ones, the bytes and the elapsed times after it have to add up to its own. What one row leaves open, the nearest
row of the same transaction decides. Both reports of one run therefore count the same totals (B5). A request's own sub-results (redirect hops, embedded resources) are nested under
that request as the listener nests them, inside a transaction or outside one, and count neither among
the transaction's N nor as samples of the run. JMeter writes them right after their request, as
`<request>-0`, `<request>-1`, with times inside the request's own; a sampler the plan itself names
`Login-0` starts after `Login` ended and is counted. The part that JMeter's Debug PostProcessor adds to a request, or a
script with `addSubResult`, comes last and often takes 0 ms, so it starts in the millisecond in which its request ends,
where the next sampler of the plan can start too. For those the whole file decides, by the other rows of that name in the
thread group: a part starts now and then a millisecond before its request's end, a sampler of the plan never does, and
sometimes goes on after it. A sub-result can have sub-results of its own (an
embedded picture that is redirected, a frame with its own pictures), and with parallel downloads another
thread fetches them; they are nested in it too. So both reports of one run, and a baseline read
from its results file, show the totals of JMeter's Aggregate Report in the test plan, when the file was
saved with sub-results, as JMeter does by default. The limits are named below. JMeter tools that read the
file afterwards count its every row.
A transaction without a parent sample is written after its requests, and is a sample of its own beside
them, as JMeter's Aggregate Report counts it.
Four things hide sub-results from a `-g` report, which then counts them as samples of their own:
`subresults.disable_renaming=true` (or functional mode); a script that adds them with
`addSubResult(result, false)`, because then the names have no such numbers; a script that gives a sub-result a
start outside its request's time, before it or after its end, as a post-processor does that measures something of its own
and adds it with `prev.storeSubResult(result)`; and a script that renames the request (`prev.setSampleLabel`) after the
Debug PostProcessor added its part, which keeps the old name.
A file saved without the `responseMessage` column (`jmeter.save.saveservice.response_message=false`) does not say which
rows are transactions, so each transaction and each of its steps counts as a sample.
A results file saved without the `threadName` column gives no `-g` report at all: JMeter itself stops with an
error. As a baseline such a file is read, and its every row counts, because no row can be told to follow another.
JMeter stops in the same way at a file without the thread counts (`grpThreads`, `allThreads`), and there too a
baseline is read: a sub-result of a sub-result can now and then count as a sample then.
In a file whose rows name their threads, a row that names none and has a thread count of 0 or an empty one is taken for a
part of the request before it. JMeter writes no sample of a run like that, but a file joined from two tools can have such
rows, and they are then missing from the totals.

**Known gaps of a `-g` report, and of a baseline read from a results file.** The run's own report does not read the
file and counts right in all of these cases:
- **Some transactions, and some requests, can be read either way, and the report says how many,** in a note under the
  summary and in a line on the console, also when it is built from the run data `-g` wrote. The Compare tab says it of the
  baseline. For these transactions the
  report takes the next request for a step when it begins inside the transaction, and can have too many samples or too
  few, failed ones among them. It happens where nothing in the file tells the two kinds of
  transaction apart: when all steps are scripts (JSR223, Debug Sampler) that take 0 ms, or when one transaction lies
  right around another one and nothing else, with scripts inside. The latency of requests tells nearly always.
- **A file without the `IdleTime` column** (`jmeter.save.saveservice.idle_time=false`) does not say how long its
  transactions waited. More of them can then be read either way, above all one right around another one, also with HTTP
  requests inside. A failed transaction can also be judged wrongly, so that a few of its steps or the samples after it are
  lost or counted twice, mostly with the note, not always. Saved without sub-results as well
  (`jmeter.save.saveservice.subresults=false`), a file does not have the steps of a transaction with a parent sample. WIR
  sees that when more transactions lack their steps than seem to have them, so not always: where the next row mostly took as
  long as the transaction and has as many bytes, as when all of them take 0 ms, that row is read as its step and is missing
  from the totals, mostly without a note. The other way round, a file that has the steps can be taken for one without them,
  and they are counted twice, with the note: when transactions that include their timers run inside one with a parent sample
  that does not, and a timer or a pause comes before its first request. Keep both settings on, as they are by default.
- **A file that was sorted by its time stamps** no longer has the rows in the order JMeter wrote them. WIR sees that when
  several threads ran, or when a transaction stands amid its steps; then only what a transaction's own row says is certain,
  and the note counts the others. A sorted file of one thread whose steps all take about a millisecond shows neither: a few
  samples too many or too few there, and no note.
- **Two runs, or two computers, mixed row by row in one file under the same thread names** cannot be told apart by the
  rows. The totals can be wrong, and the note counts only the transactions beside requests that overlap.
- **A second run written to the results file of one that was cut short** (JMeter adds to a file that is there). Complete
  runs of a plan one after the other are read right. After a run that was killed, the file has transactions whose steps
  are missing, and the first row of the second run can be taken for one of them. Steps of transactions with a parent sample
  can then be counted twice, in both runs, where one transaction lies right around another with only scripts of a
  few milliseconds inside. The same can happen when the runs are of two plans that use one transaction name with
  **Generate parent sample** and without. Give every run a results file of its own, or start it with `jmeter -f`, which
  deletes the old results file and the old web report folder first.
- **A file that seems to hold more than one run is named as one,** in a note under the summary, or of a baseline on the
  Compare tab, and in a `WARNING`: on the console of `jmeter -g` and `build-report`, and in `jmeter.log` with the Rebuild
  button. A listener run reports what it received itself, which is one run, so it says it of its baseline only, in
  `jmeter.log`. The report is still of the whole file, as JMeter's own is. A long pause looks the same as the time between
  two runs, so the note says what was seen: from when to when nothing ran, how many threads have samples both before and
  after that, and that JMeter counted fewer running threads (`allThreads`) next to it. A thread that has ended does not
  start again within a run. Not seen, because their rows are those of a pause: a second run of one user, one whose users
  have all started before its first sample ends, when the run before it was killed or its users ended together, and one
  of another plan. A file without the thread counts shows nothing either. Where the names of the thread groups differ in front of a dash
  (`API-Browse` and `Web-Buy`), they can be of several computers, as JMeter puts a remote computer's name there. Each
  group is then looked at by itself, and a second run can go unseen. Where WIR says that it cannot tell the JMeter engines
  of a file apart, it says nothing of a second run. The note can be wrong in two rare cases. One is a file with the
  results of two JMeters that ran at the same time, sorted by time, with the same thread names and no Hostname column,
  when no two users of one name had requests that overlapped by more than 20 ms. The other is a run with a pause between its setUp or
  tearDown Thread Group and another group of the same name: JMeter gives the threads of both the same names, so they look
  like threads that came back.
- **A run that ended while users were inside a transaction with a parent sample.** That happens when the test's time is up,
  after Stop or Shutdown, and when a thread stops itself after an error. JMeter then writes the transaction without the
  message that says how many steps it had. WIR knows it by its name, when a user finished it at another time in the run,
  and by the rows after it, and counts its steps with it. So the steps of a transaction that no user finished in the whole
  run still count as samples of their own, and no note says so. A file that was saved without the `dataType` column
  (`jmeter.save.saveservice.data_type=false`) or sorted by its time stamps does not say it as clearly: there the last step
  can count once more when it took 0 ms (a JSR223 or Debug Sampler), and if it had failed, its failure too. And when a
  transaction without a parent sample had just finished inside the one that was cut off, the outer one can be missing. You
  see these in Total Samples: the report made during the run, or an Aggregate Report in the test plan, has the right total.
- **A sampler that the plan itself names like its request's next sub-result,** right after that request, can be read as
  one when it takes no more than a millisecond. A `Login-0` is, when it never took longer or started later in the whole
  run, as in a run of a few loops; the note counts these requests, and a part that none of its name shows to be one. A
  `Login-2` of 1 ms after a `Login` with one redirect is too, without a note.
- **The hint "Also runs inside" can name one request too many** for a part of a page (a picture in a frame, a redirect of
  one) when several users load pages at the same moment, because the file does not say whose page such a part belongs to;
  every number is right, and the report made during the run names the right requests.

**An average of minus some billion milliseconds** comes from JMeter itself, in the run's own report as well. When a user
is stopped before the first step of a transaction that begins with another transaction, both with **Generate parent
sample**, JMeter gives the outer one no end and writes its time as 0 minus its start, about minus 1.8 trillion ms. The
end of the test can do that, and so can a plan that stops the user there, for example with a Flow Control Action. The
report shows the numbers as JMeter's reports do. So the average, the minimum and the standard deviation of that
transaction are wrong, and those of the whole run too when no other transaction with a parent sample is around it. One
such row is enough, however long the test was. A note under the summary and a `WARNING` on the console name each such
transaction and its number of rows (the Rebuild button writes the warning to `jmeter.log`). The Compare tab says the
same of a baseline, and so does a `WARNING`: on the console of `jmeter -g`, and otherwise in `jmeter.log`. An assert
judges the number that the report shows: a limit such as "average at most 500 ms" then passes whatever the run did and
stops no build, also with `webinsight.report.failonassert=true`. The warning does not change the exit code. Put such a
limit on the median or a percentile, which a few of these rows hardly move. When many of a transaction's rows are like
this, as in a short run, its median and percentiles are wrong as well.

When transactions are nested,
the Summary tab says that each one counts once, as JMeter's Aggregate Report in the test plan counts it:
- **Default view:** Only transactions and samplers a listener in the test plan received on their own are shown, as an Aggregate Report in the test plan shows them. Child samplers are hidden from the table, filter bar, and charts to avoid double-counting. A name that runs both on its own and inside a transaction is shown, and its row counts every run of it.
- **"Show transaction details":** A checkbox in the filter bar's Samplers row, after All / None, on every tab that shows that row. Ticked, child samplers appear under their own transaction, a level deeper each time, with full statistics and mini-charts; a sort orders each transaction's rows among themselves, so they never leave it. It also reveals child sampler checkboxes in the filter bar, in the same order, and the charts draw them. A name that also runs on its own is a top-level row, and says which transactions it also ran inside.
- **Σ Total always correct:** The total row is the whole run counted per sample, regardless of toggle state: every sample a listener in the test plan received, a transaction's requests inside it. It does not add up the rows, so a name that also runs inside a transaction is counted once per run of it, and children are never double-counted.
- **Parent indicators:** Transaction parents display a ▶ triangle icon
- **Child indentation:** Children are visually indented in both the table and filter bar
- **Hierarchy detection:** Only real parent/child pairs from the sample tree are grouped, so REST-style names that share a prefix are never nested by accident. A sampler's own sub-samples (embedded resources, redirects) are nested so their time is not counted twice, but only a Transaction Controller is shown as a transaction

---

## Error Deep-Dive

The Errors tab counts **failed requests**, as JMeter's HTML report's Errors table does: a
Transaction Controller's own result is left out of every view and of "% in all samples", since a
transaction fails because a request inside it did, and its requests are listed as rows of their own
(E3). The Summary tab's Error Rate counts samples as JMeter's Aggregate Report does, transactions
included, so on a run with transactions a line above the charts says which is which. The asserts'
`errorRate:code=` / `errorRate:class=` keep counting a failed transaction, as the Error Rate does.
While "Show transaction details" is off, the sampler filter shows a request's errors when the
transaction it is inside is ticked.

The Errors tab provides four views:

1. **Error Breakdown** — side-by-side:
   - Pie/donut chart by HTTP status code (fixed color per code: 500=red, 401=blue, etc.), each
     slice labelled with its error class (`500 · HTTP`)
   - Bar chart by sampler (uses sampler palette colors). It makes room for the first names, up to 40 % of its width:
     in a phone's window a long first name is still cut at the edge. Where the bars stand too close (a phone's window,
     or more than about 30 requests), some names are left out. Pointing at a bar shows the whole name
2. **Error Timeline** — scatter plot showing individual error occurrences over time, colored by
   sampler. The report keeps the details of the first 500 failed samples; past that the timeline
   plots those 500 and says so under the chart, with the time of the last one plotted
3. **Error Summary Table** — grouped by sampler + JMeter's type of error (`500/Internal Server
   Error`, or a failed assertion's message, read from the sample or the JTL's `failureMessage`), with
   the code, the error class, count and percentages, counting every failed request
   - Search filter, column toggle, row hide
   - A long sampler name ends in an ellipsis, with the full text in a native title tooltip
   - **⊕ on the Class cell** — opens the assert editor with an `errorRate:class=…` rule for that
     sampler and class, seeded from the observed rate
4. **Error Details Table** — the first 500 error records, one row per error in the order they happened, with time,
   sampler, code, class, message and thread. **Group by** in its toolbar groups them by sampler and type of error
   (most frequent first), by error class or by response code, and the choice is remembered; click a group's header
   to open it, or use Expand all / Collapse all
   - Search filter, column toggle, row hide
   - A long sampler name or message ends in an ellipsis, with the full text in a native title tooltip

### Expandable Error Rows
Click any error detail row to expand and see:
- **Request URL** — the URL that failed. Listener mode reads it from the sample; JTL mode reads a
  `URL` column when the file has one (JMeter writes it under `jmeter.save.saveservice.url=true`).
- **Response Body** — the error response, with JSON auto-formatting and **Copy**, **Wrap** and
  **Raw** buttons. **Listener mode only** — the JTL carries no response bodies, so a `-g` report
  shows code, message, thread and URL but no body. Truncated to 16,384 characters by default,
  configurable via `-Jwebinsight.error.body.maxsize`.

Request headers are not captured in either mode.

Note: URL and response body are captured in listener mode. When parsing JTL files, URL is captured if the `URL` column is present; response body is not available in JTL format.

The error charts respect the sampler filter while Σ Total is unticked (ticked, they count every
sampler's errors) — deselecting a sampler hides its errors from all three, from the two breakdown charts only while the run kept every error's details: past 500
errors they count every error, the filter not applied, and their caption says so. The two error
tables follow the checkboxes whether Σ Total is ticked or not: an unticked sampler's rows leave both, and the
Error Summary's Total adds up the rows left (`Total (3 of 5 rows)`). A table's search narrows it further.

---

## Asserts — the quality gate

> **One word, on purpose.** The tab, the header badge and the gate strip all say **Asserts**,
> and the CI/CD JSON emits **`assertsEvaluated`**, **`assertViolations`** and a per-sampler
> **`assertStatus`**. Note that JMeter's own **Assertions** (Response Assertion, JSON Assertion)
> are a different feature entirely.
>
> **Two sides, judged separately.** This section is the *client* side: rules over what JMeter
> measured. The *server* side — **server asserts** over metrics fetched from Prometheus, a
> recording or a CSV export — has its own tab, its own components, its own header chip and its own top-level
> `serverStatus` in the CI/CD JSON. Nothing anywhere rolls the two into one verdict; a pipeline
> that wants one answer writes the `and` itself (see [Gating a pipeline with jq](#gating-a-pipeline-with-jq)).

### Assertions — the declarative quality gate

A tester declares exactly which checks decide a run:

```json
{
  "assertions": [
    { "id": "checkout-p95",
      "target": { "sampler": "POST /api/checkout" },
      "metric": "p95", "warn": { "gt": 650 }, "fail": { "gt": 800 } },
    { "id": "run-throughput",
      "target": { "scope": "overall" },
      "metric": "throughput", "fail": { "lt": 30 } }
  ]
}
```

- **Targets** — one sampler, several, a glob or regex pattern with excludes, or the whole run.
- **Metrics** — any of the 13 per-sampler statistics, any percentile (`p50`, `p99.9`, any `pN`
  above 0 and below 100), or 7 whole-run figures. Includes `latency` (time to first byte) and
  `connectTime`, which `elapsed` cannot see: a connect-time regression is the signature of a TLS,
  DNS or pool problem while the total response time barely moves. Byte rates are named in kilobytes, matching the column they sit
  under, so a rule judges the number the report shows.
- **Predicates** — `gt`, `gte`, `lt`, `lte`. One threshold each, so every rule can show actual
  against expected. The tester writes the direction.
- **Error-classified metrics** — `errorRate` and `errorCount` take an optional selector, so a
  rule can name *which* failures it means: `errorRate:class=transport` (no HTTP response at
  all), `class=protocol` (an HTTP failure), `class=nonProtocol` (a 2xx JMeter marked failed —
  an Assertion or script), or `code=` for the response code itself, a glob where `*` is the
  only special character, `regex:` for the rest. A 2% error rate that is all 404s from a stale
  data file is not the same run as 2% connection resets under load, and one scalar could not
  tell them apart. A selector that cannot be read — unknown key, unknown class, uncompilable
  pattern — makes the rule NOT_JUDGED / INVALID_RULE at load with a sentence naming the fix;
  it never widens quietly to "all errors". `code=` is case-sensitive. Full grammar:
  [Gating one kind of error](Tutorial/10-Asserts-Apdex.md#gating-one-kind-of-error).
- **`errorRate` and `errorCount` include HTTP 200s.** An error is any sample JMeter marked
  `success = false`, which covers assertion and script failures as well as HTTP ones. That is
  deliberate: a gate ignoring assertion failures would pass a run where every response was wrong.
  See [What `errorRate` counts](Tutorial/10-Asserts-Apdex.md#metrics).
- **`enabled: false`** parks a rule without deleting it. It is the only modifier: a rule
  either judges or it does not.
- **An unknown key is not an invalid file.** This plugin parses one specific shape; a key outside
  it — a field from a newer version, a note added by hand, something another tool writes — is
  ignored in silence and **preserved** when the report saves the file back, per-rule keys
  included. It cannot change a verdict by definition, and a key mistyped from one of ours still
  surfaces through its consequence: `"faill"` leaves the rule with no band, which is
  `INVALID_RULE`, which is loud.
- **`-Jwebinsight.report.failonassert=true`** makes a FAIL verdict exit non-zero. **Default off**,
  and it stays off — deciding what a FAIL means is the tester's. It folds the client gate's FAIL
  **and a FAIL on any server component** — every component can fail the build. It does not fire on WARN, or on `NOT_JUDGED` for any
  reason. Read the same way on both ingestion paths.
- **A rule the file got wrong exits non-zero anyway, under `failonerror`** — and this is not the
  same statement as the one above. `INVALID_RULE` is not a verdict and never moves `gate.status`;
  it means the gate was not built from what the file declared, which is the plugin failing at its
  job rather than the run failing at its targets. `CONFIG ERROR` on stderr, every artifact still
  written, `=false` to opt out. A rule that merely **matched nothing** is not covered: that one
  can legitimately be a plan running a subset.
- **An Annotations File field in the listener GUI**, so a GUI run can name its asserts file.
  `-J` overrides it; left empty, the file is auto-detected.
- **Only what is declared is judged.** A run with no rules reports `assertsEvaluated: false` — it
  was reported, not judged.

### Evaluation — four statuses, three of which are verdicts

Full reference with the meaning and the fix for each:
[Asserts & Apdex → The statuses](Tutorial/10-Asserts-Apdex.md#the-statuses).

| Gating | Never gates |
|---|---|
| **PASS** · **WARN** · **FAIL** | **NOT_JUDGED**, carrying a reason |

- **A status is a judgement, and only a comparison makes one.** PASS, WARN and FAIL come from
  one function testing a declared band against a measured number. Everything else — a parked
  rule, a target that matched nothing, a metric this run cannot produce, a rule the file got
  wrong — is `NOT_JUDGED` with a `reason`: `DISABLED`, `NO_MATCH`, `NO_VALUE`, `INVALID_RULE`.
  Four more reasons belong to server asserts only and never appear on a client rule:
  `SOURCE_FAILED` (the series could not be collected: the source refused or never answered it, a
  placeholder could not be resolved, a catalogue metric has no Prometheus query, or the CSV, or a row of it,
  could not be read; the reason says which), `LOW_COVERAGE` (data covered less of the judged time than the
  `collection.coverageFloor` the file sets; with none set it never occurs), `LOAD_NOT_ACHIEVED` (the run did not reach the load its
  `requiresLoad` asks for, or the condition's target matched no sampler; the reason names the
  throughput measured), `TOO_FEW_POINTS` (the judged window held fewer points than the run's
  `webinsight.report.server.minimumpoints` asks for; the reason names both). One vocabulary
  for both kinds of gate, so a server assert and a client rule that matched nothing say the same
  word.
- **`NOT_JUDGED` never moves the verdict in either direction.** It cannot fail a run and cannot
  pass one. A mistyped metric name never turns the verdict to FAIL when no measured number
  exceeded anything; it is a configuration error, reported as one.
- **Every rule has a name of its own.** A rule or server assert without an `id` is named after what it judges,
  and never with a name another one of the file has: `api-v1-orders-p95`, then `post-api-v1-orders-p95`, then
  `api-v1-orders-p95-2`. The page, the console, JUnit and the CI/CD JSON use the same names. An `id` written
  twice is an ERROR finding; both rules are still judged.
- **A broken rule is loud, and countable on its own.** The finding names it with a
  "did you mean", the JUnit `<failure>` carries the sentence, and the CI/CD JSON publishes
  `gate.notJudged.invalidRule`. Strictness is the pipeline's opt-in: the STRICT line under
  [Gating a pipeline with jq](#gating-a-pipeline-with-jq). (A bare `.gate.failed == 0` reads false
  on every run that declared no client rule, because the `gate` block is written only when one
  was; both lines there read it as `(.gate.failed // 0)`.)
- **Two arithmetics, both closed.** `passed + warned + failed + notJudged.total == declared`,
  and `disabled + noMatch + noValue + invalidRule + sourceFailed + lowCoverage + loadNotAchieved
  + tooFewPoints == notJudged.total`, so a pipeline can check the sums itself. The four
  server-only keys are always present — zero on a run with no server metrics — because a key
  that appears only when non-zero is a key a sum check cannot rely on.
- **Every declared rule is counted**, including one whose target is missing, empty, written in
  two forms at once, or scoped to something other than `overall`. Such a rule is `INVALID_RULE`,
  and it is in `gate.declared`, in `assertions[]` and in the JUnit suite, so a file of three rules
  reports three.
- **FAIL is tested before WARN**, so a value past both bands is a failure, not a warning.
- **One fold, used twice.** Rule status is the worst JUDGED match; the run verdict is the
  worst judged rule — the same function both times, so a badge and the row it summarises
  cannot be computed by two different rules. A rule that measured eleven samplers and could not
  measure a twelfth reports the worst of the eleven, so a genuine `FAIL` among them stands.
- **Nothing gated ≠ passed.** A gate of nothing but NOT_JUDGED rules reports NOT JUDGED
  (`gate.status` and the top-level `status` `NOT_EVALUATED`, since 5.1.0). A run with no rules at all has no
  gate: the header reads NO ASSERTS DECLARED, the top-level `status` is `UNKNOWN`, and the JSON reports
  `assertsEvaluated: false` unless server asserts were judged. It was reported, not judged.
- **There is deliberately no "inconclusive".** In CI a fifth status must resolve to pass or
  fail anyway — as a failure it is FAIL with extra words, as a pass it is the silent green this
  feature exists to prevent. Where the honest answer is "the question was wrong", the report
  states it as a fact about the run, not as a verdict that withholds judgement.

### Display
- **Header badge** — the client gate's verdict (ASSERTS PASS / ASSERTS WARNING / ASSERTS FAIL;
  when no client rule decided anything, NO ASSERTS DECLARED, ASSERTS NOT JUDGED when client rules were
  declared, or SERVER ASSERTS ONLY on a run with no client rule whose server asserts were judged), never a
  draft, and never moved by a server assert
- **Server chip** — beside the badge on a run with server asserts, and a link to the Server tab.
  It says the server side's word and nothing else: `Server PASS`, `Server WARN`, `Server FAIL` or
  `Server NOT JUDGED` — the JSON's `serverStatus`, the worst over the components (FAIL > NOT JUDGED >
  WARN > PASS), so the two cannot disagree. It names no component and counts nothing (5.1.0): the Server
  tab's component cards do. Declared and judged against nothing — the interim report, which has collected
  nothing yet, or a payload that was refused — it reads `Server NOT JUDGED` in the neutral style, and its
  tooltip and the Server tab say which. No chip at all on a run that declared no server assert
- **Summary gate strip** — verdict, counts, and the three worst breaches with actual vs limit
- **Summary server card** — the server side's word, one line counting every server assert in the
  console's words (`12 server asserts: 4 passed, 1 warned, 1 failed, 5 not judged, 1 disabled`), and the
  three that most need looking at; no component is counted there
- **Asserts tab** — every rule, its verdict, its matches; the editor; drafts; saving
- **Budget column** — how much of each fail band the measured value used: `24%`, `212%`, `<1%`
  when a real budget rounds away, and **empty** when there is no budget to measure. Those last
  two are deliberately different: "used almost none of it" and "has none of it" are opposite
  facts. The bar caps at 100%, the number does not, and the colour comes from the status — so the
  most useful thing it says is *96%, and still PASS*. Only a value exactly on the line reads
  `100%`; one a hair off it reads `100.001%` or `99.998%`, on its own side. It describes the rule's
  worst match — the most severe status first, then the one furthest past the band that status was
  decided against — so a corridor rule (`warn < 10 · fail > 100`) with a WARN at 5 reads `5%`,
  though a PASS at 60 came nearer the fail line. Recomputed in the page, so it follows a
  dragged threshold instead of going stale
- **Broken-rule banner** — every rule the file got wrong, at the top of the tab, not
  dismissible, each with the sentence naming the problem and a **Fix** button. A broken rule
  produces this banner, never a verdict
- **Sampler table** — the worst verdict of the rules judging each sampler, clickable for detail;
  a per-metric verdict marker on every cell a rule judges; ⊕ on every metric cell to seed a rule
  from that number
- **Summary cards** — beside the whole-run 95% Line and 99% Line cards, the worst verdict of the rules on the
  whole run (`scope: "overall"`) that judge that metric; a rule on a sampler never moves it
- **Chart threshold lines** — every rule on the charted metric, labelled by rule id, draggable
  to retune, with the run aggregate marked beside them. A line is drawn only when the chart is
  showing a sampler the rule judges — a limit on a sampler the filter bar has hidden is a limit
  over a series it does not judge. A `scope: overall` rule always draws: it applies to the whole
  chart whatever is on it.

### Authoring — six ways in
- **Asserts tab** — `+ Add assert` opens the editor on a blank rule.
- **⊕ on a metric cell** — seeds the editor from the number you are looking at, with bands
  already placed around it. A cell that is already judged shows its verdict marker beside the ⊕,
  and clicking the marker edits the existing rule rather than starting a duplicate.
- **`Generate from run…`** — the wizard: pick samplers × metrics, set tolerance and where warn
  sits, and it writes a starter gate that passes as written. It states how many rules a
  selection makes, because samplers × metrics is a multiplication people do not do in their
  heads.
- **`+ Assert from chart`** — on the Summary tab's response time chart or the Timeline tab's
  Response Time, Throughput and Error Rate charts, click a level and the rule is seeded from
  it. Clicking a series line targets that sampler; clicking empty grid targets the whole run.
  The direction comes from the metric, not the gesture: throughput and apdex seed as *fail
  below*, everything else as *fail above*. Available whether or not any rule exists yet, so the
  chart can be the way in on a report that declared nothing.

- **`Edit document…`** — the whole `report-annotations.json` as JSON, validated as you type.
  Reaches every block the rules table does not own: `samplerNotes`, `timelineMarkers`,
  `comparisonThresholds`, `version`, and any key this build does not model.
- **`Open file…`** — load a `report-annotations.json` from disk and evaluate it against the run
  already on screen, without running JMeter again. A strip names what you are
  looking at. With unsaved changes the file is held back rather than applied, naming what is at
  stake: *would replace 3 unsaved changes you have not downloaded*, with **Discard my drafts and
  load the file** and **Keep my drafts**.

Every one of these produces a **draft**. The header badge and gate strip keep showing the verdict
the run was actually gated on; the tab shows what it *would* be if the drafts were saved and the
test re-run, labelled as such. Nothing changes on disk until you download
`report-annotations.json`.

**Two files, when the run read two.** A run given a server asserts file
(`webinsight.report.serverasserts`) gets a report where each tab saves its own file: the Asserts
tab, its *Download to apply*, *Copy file* and the Notes tab's *Save Annotations* write
`report-annotations.json` without the `serverMetrics` block; the Server tab's Download writes
`server-asserts.json`, the server file's own keys and the block. Each tab's unsaved pill counts its
own file, **Open file…** takes an opened file's client part only, and the message after a save names
the file the run read. A Download is off, with the reason, where the run could not read the server
file (the Server tab's), or where the annotations file still holds a `serverMetrics` block the run did
not read because a server asserts file was given (the Asserts tab's: saving would drop that block). A run given one file saves one file, as below.

**One file, two slices.** Client rules and server asserts live in the same annotations file, and
every way of saving it — the Asserts tab's save menu, the Notes tab's *Save Annotations* — writes
**both**: the rules, the `serverMetrics` block, and everything else in the file. The Server tab's
*Download* and *Edit document…* are the same file and the same editor. Drafts persist per run
(and, for server asserts, per collection), one record holding both slices, and **Discard drafts**
drops both of this page's slices; server edits held for another collection stay saved. A refresh
that restores server edits says so on the Server tab, with that Discard; one that cannot restore
them, because they were made against another collection (the interim report's, say), says how many
were not restored, on both tabs; the first server edit on this page replaces them, and when that
edit is a Delete (or a component left empty) its Undo saves them again. An Undo is offered only until the next change to the document, on either tab,
since it would take that change back too. The unsaved-changes pill counts both, on both tabs, a note included. When
server asserts have unsaved changes the draft banner says so — `· server asserts: K changed — see
the Server tab` — and its verdict reads *Client verdict if saved and re-run*: a server edit cannot
move the client verdict, and the banner does not fold a server verdict into it. The Server tab's
component badges keep the verdict the run was gated on and add `→ … if saved` where an edit would
change it.

### Apdex Score

Apdex (Application Performance Index) is computed per sampler and overall, as JMeter's HTML report computes it:

**Apdex = (Satisfied + Tolerating/2) / Total**, per sampler, shown to three decimals (a rule judges the score
itself); the overall score
is the same formula over every row of the results file, as JMeter's HTML report counts them
- Satisfied: a successful sample with response time <= T, JMeter's *toleration threshold*
- Tolerating: a successful sample with response time > T and <= F, JMeter's *frustration threshold*
- Frustrated: response time > F, or a failed sample whatever its time
- Left out: a transaction with no request inside it (all skipped by an If Controller, say), as JMeter leaves it
  out. A transaction that never had one reads N/A

The overall score therefore counts the requests inside a **Generate parent sample** transaction as well as the
transaction, and a request's redirects and embedded resources as well as the request, where every other whole-run
figure counts each once ([Which samplers the headline numbers cover](#which-samplers-the-headline-numbers-cover)). On
such a run the page says so, with the number of samples the score is over: in a sentence above the card, and on
hovering the card or the Σ Total row's Apdex.

F is a setting of its own, as in JMeter, and not 4 x T.

Score from 0 to 1, color-coded:
- \> 0.94 = Excellent (green)
- \> 0.85 = Good (blue)
- \> 0.70 = Fair (amber)
- \> 0.50 = Poor (orange)
- <= 0.50 = Unacceptable (red)

**Configuration:** the two properties JMeter's HTML report reads, so one setting gives both reports the same scores
on every way a report is made:

| | Property | Default |
|---|---|---|
| T | `jmeter.reportgenerator.apdex_satisfied_threshold` | `500` (ms) |
| F | `jmeter.reportgenerator.apdex_tolerated_threshold` | `1500` (ms) |
| T, for this report alone | `webinsight.apdex.threshold` | none: JMeter's T |

A value that cannot be used is ignored, with a warning (on the console with `jmeter -g` and `build-report`, in
`jmeter.log` on a listener run) that names it and says which T and F are used:
- not a number above 0: the next one in line is used (JMeter's T for `webinsight.apdex.threshold`, the default for
  one of JMeter's)
- a T above F, which leaves no tolerating band: `webinsight.apdex.threshold` gives way to JMeter's T, and JMeter's own
  pair to 500 and 1500. For a T above 1500, set F too:
  `-Jwebinsight.apdex.threshold=2000 -Jjmeter.reportgenerator.apdex_tolerated_threshold=8000`

T and F are the same for every sampler. JMeter's `jmeter.reportgenerator.apdex_per_transaction`, which gives single
samplers limits of their own, is not read: with it set, those samplers' scores differ from JMeter's HTML report.

**Display:** Apdex card in Summary tab, with T and F under the score + Apdex column in Samplers table, whose title
explains both + `apdex` field in CI/CD JSON.

---

## Server asserts — the server side of the gate

You write what you **expect** from the servers; the report is fed what they **actually** did; the
two are compared. Expected is a `serverMetrics` block in the same `report-annotations.json`;
actual is a payload fetched after the run by `wir-collect`, from Prometheus, from recorded
Prometheus range-query responses, or from a CSV export.

```json
{
  "serverMetrics": {
    "components": {
      "orders-db": { "type": "postgres", "description": "Orders DB", "match": "instance=\"orders-db:5432\"" },
      "kafka":     { "type": "kafka",    "description": "Kafka" }
    },
    "asserts": [
      { "id": "db-connections", "component": "orders-db", "metric": "connections.used.pct",
        "warn": { "gt": 70 }, "fail": { "gt": 90 } },
      { "id": "consumer-lag", "component": "kafka", "metric": "consumer.lag.max",
        "warn": { "gt": 1000 }, "fail": { "gt": 5000 } }
    ]
  }
}
```

The file says **what** is expected of **which component** — never where the metrics come from;
that is a `wir-collect` flag.

**Three steps**, because the metrics can only be fetched once the run's window is known:

```bash
jmeter -n -t plan.jmx -l results.jtl                       # 1. the run (an interim report)
./wir-collect.sh --jtl results.jtl \
    --annotations report-annotations.json --out server-metrics.json \
    --prometheus-url https://prometheus.example/api/v1    # 2. fetch the actual values
jmeter -g results.jtl -o report \
    -Jwebinsight.report.annotations=report-annotations.json \
    -Jwebinsight.report.servermetrics=server-metrics.json  # 3. the report that judges and gates
```

`wir-collect.sh` and `wir-collect.bat` are attached to every release beside the plugin JAR (in a
checkout they are under `scripts/`). `wir-collect.sh` finds JMeter through `JMETER_HOME` or
`jmeter` on the `PATH`; `wir-collect.bat` runs the plugin JAR beside itself, else in `..\lib\ext`
(the `.bat` in `$JMETER_HOME\bin`), else in `%JMETER_HOME%\lib\ext`.

Step 3 is the report that judges the server asserts and decides the exit code. `wir-collect` is
a class inside the plugin JAR, and the JAR runs it: the same command on every OS, no wrapper script
needed:

```
java -jar <JMETER_HOME>/lib/ext/jmeter-web-insight-report-X.Y.Z.jar --jtl results.jtl ...
```

`wir-collect --help` prints the line with the real JAR name, the options and the exit codes. If
step 3 sets `-Jwebinsight.report.title`, step 2 must pass the same text as `--test-name`: the
title is hashed into the run's identity, and a payload collected for another identity is refused.
A ramp-up is given to both the same way, in milliseconds: `--rampup` and
`-Jwebinsight.report.rampup`. It is cut from the window the server asserts are judged over
(`serverMetrics.collection.excludeRampUp`, on by default), and the report says so in a finding
when the two disagree.

- **Where the metrics come from — exactly one `wir-collect` flag.** `--prometheus-url URL`
  (with `--prometheus-token-env NAME` for a bearer token), `--recording DIR` (recorded Prometheus
  range-query responses, one `<first 16 hex of sha256(query)>.json` per query), or
  `--csv FILE [--from TOOL] [--layout wide [--columns MAP]] [--csv-columns SPEC] [--component ID]
  [--time-zone ZONE]` (a CSV export, one row per point: `time,component,metric,instance,value`;
  `--from` reads a Telegraf, Datadog, OTel or CloudWatch export by that tool's names and converts it
  to the catalogue's unit, `--layout wide` reads Grafana's CSV download, a time column and one
  column per series (`--columns` maps a column by its exact header), `--csv-columns` and
  `--component` read a long export whose columns have other names and no component — InfluxDB 2's
  annotated CSV, blocks and all, InfluxDB 3 and Dynatrace — and `--time-zone` names the zone of a
  time written with none). `--step` sets the resolution, and when given the spacing every series' points are counted on (default: a CSV's own
  spacing, read from its rows as the report reads them, from three points up, and printed; with `--prometheus-url`, the scrape
  interval its targets report; else `15s`; a Grafana `Time,component/metric,…` header is likewise read as wide
  without `--layout`), and
  `--clock-offset` shifts every timestamp for servers whose clocks are known to be off. Every catalogue rate reads
  `[${rateWindow}]`, four scrape intervals or one step and one scrape when that is wider (Grafana's `$__rate_interval`):
  `[1m]` at 15 s, `[4m]` at 1 m, at the interval most of Prometheus's targets report or as given by
  `--scrape-interval` or `--rate-window`, and filled the same way in an assert's own
  query; the payload records it as `rateWindow` when it is not `1m`, and the report and the page fill from it. The
  catalogue's counts in `/min` (restarts, deadlocks, GC pauses) are divided back to one minute,
  `increase(x[4m]) * 60 / 240`, and never taken over less than one; from another tool's export they are the events
  its rows hold in the 60 seconds before each. `--env NAME`
  picks the `serverMetrics.environments` entry `${env.*}` placeholders are resolved from (default:
  the file's `defaultEnv`), `--max-wait` sets how long a source may take to settle (default `10m`),
  and `--no-wait` takes what the sources hold now. Connection details are never in the file.
- **Components.** `serverMetrics.components` names what is being measured: a `type` from the
  built-in catalogue (`postgres`, `kafka`, `redis`, `host-linux`, `aws-ec2`, `oracle`, `influxdb2`,
  `influxdb3`, `jvm`, `http-service`, `kubernetes-pod`, `mysql`) or `custom`, a
  `description` used as its label, and an optional `match` — a PromQL label selector the
  catalogue's queries are narrowed by. Each
  component is one badge, one verdict and one JUnit suite, and **every component can fail the
  build**: to only watch a metric, give its assert a warn band and no fail band.
- **Catalogue metric or own query.** A server assert names its `component` and either a catalogue
  `metric` — whose query, unit, reducer and `across` come from the catalogue, and a `unit`,
  `reduce` or `across` the assert writes overrides the catalogue's — or its own `query`, the
  escape hatch and the only way on a `custom` component. Both, or neither, is `INVALID_RULE`.
- **Reducing a series to one number.** `reduce.kind` is `max`, `min`, `avg`, `last`, `pN`
  (0 < N < 100, e.g. `p95`, `p99.9`; the point JMeter's Aggregate Report would take, as for the response
  times) or `slope` (least squares, in units per minute); a `reduce`
  written on an assert replaces the catalogue's whole, so it always names `kind`. On `max` and
  `min`, `reduce.over` takes one of `sustainedFor` (the highest, or lowest, level held for at least
  that long: `30s`) or `breachBudget` (the level exceeded at most that fraction of the window:
  `0.02`). `across` (`max`, `min`, `avg`) folds the instances into one number.
- **The rest of the block.** `environments` names sets of variables for `${env.NAME}` in queries,
  and `defaultEnv` the one used when `wir-collect` is given no `--env`. `collection.coverageFloor`
  (no default: left out, an assert is judged on whatever points it has) is the share of the judged time a series must
  cover, counted on its own spacing when the report judges, below which its assert is `LOW_COVERAGE`; `collection.excludeRampUp` (default `true`) leaves the ramp-up out of the
  judged window. `requiresLoad` (on the block, as a default, or on an assert) states the load the
  assert is judged under, `{"target": {…}, "metric": "throughput", "gte": 0.8}` (or `gt`): a target
  of this run and the throughput it must reach there. Not reached, the assert is `LOAD_NOT_ACHIEVED`.
  It is optional and names no client rule (spec 006); `divideBy` is retired, refused with a sentence
  saying to divide inside the query.
- **The catalogue's types.** `postgres` (postgres_exporter), `kafka` (kafka_exporter and the JMX
  exporter with Strimzi's rules; its request latencies, request-handler idle and lag in seconds have
  no Prometheus query under those, so they are collected from a `--csv` export), `redis` (redis_exporter), `host-linux` (node_exporter: CPU busy
  and steal, memory, swap, OOM kills, disk latency, filesystems, network), `aws-ec2` (CloudWatch
  `AWS/EC2` and `AWS/EBS`, and the CloudWatch agent's `ethtool` for ENA: CPU credits, EBS burst
  balance, IOPS, throughput and limits, ENA network allowances, status checks; no Prometheus query, so collected from a `--csv` export, and four of
  them computed with CloudWatch metric math as their descriptions say), `oracle` (the Oracle Database Metrics Exporter 2.x: sessions and
  processes against their limits, CPU, wait classes, locks, tablespaces; five metrics need the
  custom metrics file in the Server tab tutorial), `influxdb2` / `influxdb3` (InfluxDB's own
  `/metrics`: write and query latency and errors, rejected points, and each engine's own health
  signals, under one set of ids for the metrics both share), `jvm` (Micrometer through Spring Boot
  Actuator: heap against its maximum, live heap growth, GC pauses, threads, process CPU),
  `http-service` (Micrometer's `http.server.requests`: request rate, 5xx share, mean, slowest and —
  with the request histogram switched on — p95 response time), `kubernetes-pod` (cAdvisor and
  kube-state-metrics, per container: CPU and memory against their limits, CPU throttling, restarts,
  OOM-kill restarts) and `mysql` (mysqld_exporter, MariaDB included: connections against
  `max_connections`, refused connections, threads running, row lock waits, slow queries, buffer
  pool hits, replica lag). Each metric says what it means, its unit, how it is reduced,
  which way is worse and, per tool (Telegraf, Datadog, OpenTelemetry, CloudWatch), the tool's name
  for it, its kind of number, a scale and a note on which series to export — or `null` where the
  tool has no single metric, and the computed series goes in the file under the catalogue's name.
- **The CSV format.** One row per point under a header, columns found by name in any order:
  `time,component,metric,instance,value`. `time` is ISO 8601 with an offset or `Z`, or epoch
  milliseconds — a time with no zone is refused, never guessed, unless `--time-zone` names the
  zone. `metric` is a catalogue metric's name or a custom assert's `query` text; `instance` may be
  empty; an empty or `NaN` value is a gap, not zero. A bad row fails only the series it belongs
  to, naming the line, and the collection reads `PARTIAL`. Full rules: [Server tab](Tutorial/13-Server-Tab.md).
- **Keys this format does not take are refused, not ignored.** `sources`, `gates`, `kpis` and
  `packs` in the block, `source`, `gate`, `onMissing`, `required` and the rest of the
  [refused assert keys](Tutorial/16-Server-Reference.md#retired-and-refused-keys) on an assert (and
  `sustainedFor`, `breachBudget` or `over` written at its top level instead of under
  `reduce.over`), and `failsBuild` on a component are each refused with a sentence naming what to
  write instead, so a file carrying one cannot quietly judge less than it says.
- **Statuses.** The same four as the client side, and the same reasons, plus four that belong to
  server asserts only: `SOURCE_FAILED`, `LOW_COVERAGE`, `LOAD_NOT_ACHIEVED` and `TOO_FEW_POINTS`. Coverage is
  of the **judged time**, on the data's own spacing, so complete data reads 100% (spec 007).
- **Every verdict says how many points it was taken on** (spec 006): the times of the data's own grid in
  the judged window holding a value from any instance, written under the board's Actual (`on 48 points`), as the CI/CD
  JSON's `serverAsserts[].pointsJudged` and as the JUnit body's `points:` line, with the spacing, the coverage and the
  longest hole beside it (`on 9 points · one point every 5 min · coverage 75% (9 of 12) · no point between 10:20:00
  and 10:40:00`, spec 007). A not-judged assert whose series had points keeps the number it measured. The run's
  `webinsight.report.server.minimumpoints` sets the fewest an assert is judged on; under it the assert is
  `TOO_FEW_POINTS`, which never fails a build. Absent, there is no minimum.
- **Separate from the client verdict, everywhere.** The Server tab, the header chip, the Summary
  tab's server card and `serverStatus` in the CI/CD JSON. The client badge never moves for a
  server assert.
- **Authored in the report.** *+ Add server assert*, *+ Add component*, and on a catalogue
  component *+ metric*, a picker that proposes thresholds from the catalogue's default or this run;
  an editor that shows the verdict a Save would make as you type (the board's own answer: never
  an estimate on a capped series), a *Validate query* status line under the query field (an exact
  lookup against what was collected, never an estimate), *Generate from this run*, drag-to-retune on the
  charts, and a component's description and match edited, or the component deleted with its
  asserts, from its card's **⋯** — all drafts with an Undo where they remove something. On a run
  with one annotations file they are saved with the client rules in that file; on a run given a
  server asserts file (`webinsight.report.serverasserts`) the Server tab's **Download** saves them
  to `server-asserts.json`, the server file's own keys and the `serverMetrics` block, apart from the
  client file.

Full walkthrough: [Server tab](Tutorial/13-Server-Tab.md).

---

## Annotations & Notes

### Setup
Place a `report-annotations.json` file in the **report output directory** — the only location
auto-detection searches — or pass `-Jwebinsight.report.annotations=<path>` to use one from
anywhere:

```json
{
  "version": "1.0",
  "testNotes": "## Test Objective\nValidate checkout under 500 users...",
  "timelineMarkers": [
    { "timestamp": 1773702727000, "label": "Test Start", "type": "info", "description": "Ramp-up begins" },
    { "timestamp": 1773702740000, "label": "DB Failover", "type": "warning", "description": "Primary DB switched" }
  ],
  "samplerNotes": {
    "POST /api/checkout": "Includes 2s payment processing delay"
  },
  "assertions": [ ... ]
}
```

### Features
- **Test Notes** — rendered as Markdown (headers, bold, italic, lists, code blocks)
- **Timeline markers** — vertical dashed lines at annotated timestamps on the Summary tab's response time chart and the Timeline tab's Response Time, Throughput and Error Rate charts; color-coded by type (info=blue, warning=amber, error=red, deployment=blue, custom=purple)
- **Sampler notes** — info icon next to sampler names in the table, tooltip on hover
- **In-browser editor** — the Notes tab's notes are always editable, with a Preview toggle and a "Save Annotations" button that downloads the whole annotations file, rules and server asserts included, for future runs

---

## Run Comparison

### Setup
Place a previous run's JTL as `baseline.jtl` in the output directory. The plugin auto-detects it on the next run. Or point `-Jwebinsight.report.baseline` at a JTL anywhere — the way to give `jmeter -g … -o` a baseline, since `-o` takes an empty directory. The Compare tab appears only when a baseline was loaded.

A baseline is a JMeter results file or run data of any tool (`.jsonl` / `.jsonl.gz`), told apart by its content, never
by its name; a file that is neither gets no Compare tab and one WARNING line. It works on a run of any tool, including
`build-report --baseline` ([Compare](Tutorial/06-Compare-Tab.md#what-a-baseline-can-be)).

### Two tools
A pair of two tools (JMeter against k6, either way round) is compared without judging, as perf hub's Compare reads it:
the table is titled "JMeter against k6", each cell reads "baseline → this run" with the difference in grey under it, a
request only one run has reads "only in the baseline" or "only in this run", and one line says JMeter's times include
opening a connection and k6's do not. No badge, no green or red, no threshold controls; the chart series are named by
their tool; What Changed lists each request's change with no regressed or improved list. A pair of one tool (k6
against k6) is the Compare tab below, in that tool's words.

### Comparison Charts
- **Response Time Comparison** — per-sampler current (solid) vs baseline (dashed) lines, aligned by elapsed time starting at 0. Respects sampler filter and metric selector (Average/P50/P90/P95/P99/Max).
- **Throughput Comparison** — same per-sampler current vs baseline layout for throughput.
- Both charts support fullscreen, hide/show, zoom, cross-chart sync, and dark mode.

### Custom Regression Thresholds
Regression detection thresholds are configurable. Default: 95% Line increase >10% or error rate increase >2 percentage points.

**Configuration via `report-annotations.json`:**
```json
{
  "comparisonThresholds": {
    "p95PctChange": 15,
    "errorRateChange": 3,
    "meanPctChange": 20,
    "p99PctChange": -1,
    "throughputPctChange": -1
  }
}
```

**Configuration via JMeter properties:**
```bash
-Jwebinsight.compare.p95.threshold=15
-Jwebinsight.compare.errorrate.threshold=3
-Jwebinsight.compare.mean.threshold=20
```

**Supported metrics** (set to -1 to disable):
- `p95PctChange` — 95% Line % increase (default: 10)
- `errorRateChange` — absolute error rate increase, in percentage points (default: 2)
- `meanPctChange` — Average % increase (default: disabled)
- `p99PctChange` — 99% Line % increase (default: disabled)
- `throughputPctChange` — throughput % decrease (default: disabled)

**Live UI controls** in the Compare tab — adjust thresholds and click "Apply" to re-evaluate regression flags client-side without regenerating the report. Useful for exploring what thresholds make sense for your application.

### Sampler Comparison Table
- All sampler statistics columns: # Samples, Errors, Error %, Average, Median, 90% Line, 95% Line, 99% Line, Min, Max, Throughput, Received KB/sec
- Current values with inline superscript deltas (red/green, or blue/orange in colorblind mode), each
  written as the Samplers table writes it, rounded once from the figure as measured; a throughput's delta is in the unit of the larger of its two
  rates, per second, minute or hour (13.2/min → 13.8/min is `+0.6/min`)
- A Σ Total row first when Σ Total is ticked (see Virtual "Σ Total" Sampler)
- Sortable columns, drag-to-reorder, column toggle, row hide, search filter
- Status badges, outlined so they read as a comparison rather than an assert verdict: OK, REGRESSION
  (any enabled threshold crossed), NEW (not in the baseline), and REMOVED (ran in the baseline but
  not in this run; its row shows dashes, and it counts as a regression)

### "What Changed" Summary
Auto-generated summary in the **Notes tab** when baseline comparison exists. Shows:
- Overall: the two runs' Σ Total rows, the baseline's and this run's, each counted per sample over its
  whole run and written as that run's own Samplers Σ Total row
- List of regressed samplers, each with the change that made it one ("+6.7 points Error %"): every figure that
  crossed its threshold, by the Compare tab's own verdict
- List of improved samplers: 95% Line down by more than 5 %, and no threshold crossed. A sampler is in one list, never both
- New samplers not in baseline

Updates live when regression thresholds are adjusted via the Compare tab controls.

---

## Other load tools: k6 and run data

The same report, numbers, asserts and Server tab for a run of any load tool, built with no JMeter
([k6 and other load tools](Tutorial/17-Other-Load-Tools.md), [Run data](Tutorial/18-Run-Data.md)).

- **`build-report`**: `java -jar jmeter-web-insight-report-<version>.jar build-report` builds the report from run data
  (`--run-data`) or from k6's own files (`--from k6 --k6-results ... --k6-summary ...`). It runs from the standalone
  bundle on a machine with no JMeter.
- **`print-asserts`**: `java -jar jmeter-web-insight-report-<version>.jar print-asserts --annotations FILE
  [--serverasserts FILE] ...` prints the asserts a test's files declare as JSON (`type: asserts`, format 2.0: each
  input a `client` part and a `server` part that share nothing, each with its own file, problem, list and findings),
  each entry in the report JSON's own keys and numbers, with `idDerived`, `enabled`, the bands and `criteria`; an assert the file alone
  makes unjudgeable says why. Exit 0 when printed, 1 when nothing could be. perf hub keeps it as a test's current
  asserts ([Printing the asserts a test declares](Tutorial/12-Asserts-Tab.md#printing-the-asserts-a-test-declares)).
- **Run data**: the common format, JSON Lines, version 1.0, with a published JSON Schema
  (`schema/run-data.schema.json`). A JMeter run writes it with `-Jwebinsight.report.rundata=true`; a report rebuilt
  from it equals the original.
- **The tool's words**: a k6 run's report says Requests, VU, Max VUs and Group, and names k6 in its header; another
  tool's uses neutral words and its own name. A JMeter run's report is word for word as before.
- **The tool's tab**: on a k6 run, a k6 tab after Server with k6's thresholds and checks (as k6 judged them, never the
  verdict), group durations, the six HTTP timing parts, iterations, dropped iterations and `vus_max`, in k6's summary
  columns. Another tool's run gets a tab named after it when it carries its own records. A strip at the top names each
  failed threshold with what k6 measured and how far past its limit (a rate's in points: `17.18 points over`); each
  section is a table with the report's one toolbar (thresholds grouped by metric, timings under their group, the
  statistic chosen), and the filter bar's request checkboxes narrow every section.
- **Over time**: a k6 request's detail panel on the Requests tab charts its six timing parts at the report's time
  buckets, and a k6 threshold on its duration is a dashed line at the limit on its response time and percentiles
  charts, labelled as k6's and never draggable.
- **Not measured**: a measure the tool does not record (k6: bytes, latency and connect time per request) reads "not
  measured", never 0, and can't be asserted on.
- **Compare**: a run of any tool takes a baseline, a JMeter results file or run data of any tool. A k6 run against a
  k6 run is judged as a JMeter pair is; a JMeter run and a k6 run are compared without judging (see Run Comparison,
  Two tools).

## Smart Defaults

The report auto-detects and handles common patterns:
- **Auto-hide utility samplers** — samplers matching JSR223*, Debug*, BeanShell*, __* are unchecked in the filter bar by default, so they are off the charts; the Samplers table still lists them (tick them to chart them)
- **Auto-hide empty samplers** — samplers with 0 requests are unchecked the same way
- **Transaction Controller detection** — parent/child relationships taken from the sample tree the listener receives, or rebuilt from the JTL's transaction rows on `-g`; children collapsed by default
- **Ramp-up period marking** — when configured, a semi-transparent overlay marks the ramp-up phase on the time-axis charts of the Summary, Timeline and Errors tabs (not the heatmap or the percentile bars)

---

## CI/CD Integration

### Machine-Readable JSON Output
Every report generation produces a `web-insight-report.json` alongside the web report:

```json
{
  "runId": "3f2a7c19b40de85a",
  "testName": "Checkout Flow Load Test",
  "status": "FAIL",
  "assertsEvaluated": true,
  "duration": 75000,
  "totalSamples": 847293,
  "totalErrors": 1017,
  "errorRate": 0.12,
  "samplers": [
    { "name": "POST /checkout", "sampleCount": 42364, "mean": 891, "p95": 2340,
      "p99": 3980, "errorRate": 0.8, "throughput": 564.9, "apdex": 0.82, "assertStatus": "FAIL",
      "errorCount": 339, "min": 41, "median": 702, "p90": 1812, "max": 6110 }
  ],
  "total": { "sampleCount": 847293, "errorCount": 1017, "errorRate": 0.12, "mean": 212.4, "min": 3,
             "median": 96, "p90": 512, "p95": 905, "p99": 2210, "max": 9020, "throughput": 11297.24 },
  "assertViolations": [
    { "sampler": "POST /checkout", "status": "FAIL" },
    { "sampler": "Whole run", "scope": "overall", "status": "WARN" }
  ],
  "gate": {
    "status": "FAIL", "declared": 13, "evaluated": 12,
    "passed": 8, "warned": 1, "failed": 1,
    "notJudged": { "total": 3, "disabled": 1, "noMatch": 1, "noValue": 0, "invalidRule": 1,
                   "sourceFailed": 0, "lowCoverage": 0, "loadNotAchieved": 0, "tooFewPoints": 0 }
  },
  "assertions": [
    { "id": "checkout-p95", "target": "POST /checkout", "targetKind": "sampler",
      "metric": "p95", "unit": "ms", "status": "FAIL", "matched": 1,
      "attainment": { "actual": 2340, "failThreshold": 800, "consumed": 2.925, "breached": true },
      "results": [ { "sampler": "POST /checkout", "actual": 2340, "status": "FAIL",
                     "predicate": "gt", "threshold": 800 } ],
      "warn": { "gt": 600.0 }, "fail": { "gt": 800.0 }, "criteria": "warn > 600 ms · fail > 800 ms" },
    { "id": "search-tail", "target": "GET /search*", "targetKind": "match",
      "metric": "p99.99.9", "unit": "", "status": "NOT_JUDGED",
      "notJudged": "INVALID_RULE", "reason": "unknown metric 'p99.99.9'", "matched": 0,
      "results": [], "fail": { "gt": 3000.0 }, "criteria": "fail > 3000" }
  ],
  "findings": [
    { "severity": "error", "ruleId": "search-tail",
      "message": "unknown metric 'p99.99.9'. Valid here: sampleCount, errorCount, … p99, p99.9" }
  ],
  "generatedAt": "2026-08-10 09:14:22 UTC",
  "artifacts": {
    "outputDirectory": "/out",
    "html": { "path": "/out/web-insight-report.html", "outcome": "WRITTEN" },
    "json": { "path": "/out/web-insight-report.json", "outcome": "WRITTEN" },
    "data": { "path": "/out/web-insight-data.js", "outcome": "SKIPPED", "detail": "inline" }
  }
}
```

From 4.7.0 each `samplers[]` entry also carries `errorCount`, `min`, `median`, `p90` and `max` (after
its older keys), and `total` is the whole run's row, the report's Σ Total row: together they are the
whole Aggregate Report table.
From 5.2.0 each `samplers[]` entry and `total` add `receivedKbPerSec` and `sentKbPerSec` (the KB/sec columns, `null`
where the tool does not measure bytes), a row adds `isTransactionController`, `parent`, `children` and `alsoInside`
(where it ran), each ends with `exact` where rounding to 2 decimals changed a figure, and the file ends with
`generator`, the plugin and version that wrote it (Tutorial 11).

`gate`, `assertions` and `assertViolations` appear only when a client rule was declared, and
`findings` only when there is something to report — but `findings` appears even with no `gate`
block, which is the case that most needs it. The keys above are real and in the order written; the
two arrays are abridged here.

Each `assertions[]` entry ends with what the rule is judged against, whatever it decided: `warn`
and `fail` in the server asserts' `{"gt": 800.0}` form, and `criteria`, the text of the Asserts
tab's Criteria column and of JUnit's `criteria:` line (`warn > 600 ms · fail > 800 ms`, one space each
side of the dot). A band the run could not read is absent, and so is `criteria` when no band is
readable; the entry's `reason` then says why. Compare bands as numbers: the file writes `800`, the
JSON `800.0`.

**On a run with server asserts**, three more keys, written only once the server asserts were
evaluated (so not on the interim report, and not when the payload was refused):

```json
{
  "status": "FAIL",
  "serverStatus": "FAIL",
  "serverComponents": [
    { "id": "kafka", "label": "Kafka", "type": "custom", "collectionId": "df8778b7fa474d95",
      "status": "FAIL", "declared": 4, "evaluated": 3, "passed": 1, "warned": 0, "failed": 1,
      "notJudged": { "total": 2, "disabled": 1, "noMatch": 0, "noValue": 0, "invalidRule": 0,
                     "sourceFailed": 0, "lowCoverage": 0, "loadNotAchieved": 1, "tooFewPoints": 0 } }
  ],
  "serverAsserts": [
    { "id": "up-fails", "component": "kafka", "query": "up", "unit": "msgs",
      "reduce": { "kind": "max" }, "across": "max", "status": "FAIL", "actual": 49.0,
      "coverage": 1.0, "pointsJudged": 48, "instances": 1, "warn": { "gt": 10.0 }, "fail": { "gt": 20.0 },
      "breached": { "gt": 20.0 }, "criteria": "warn > 10 msgs · fail > 20 msgs" }
  ]
}
```

- **`serverStatus`** sits beside the client `status`, which it never changes: the worst status
  over **all** components, ranked `FAIL`, then `NOT_EVALUATED` (a component that judged nothing),
  then `WARN`, then `PASS`. Present exactly when `serverComponents` is.
- **`serverComponents[]`** carries the same block of counts as `gate`, from the same arithmetic,
  plus the component's `id`, `label` (its `description`), `type` and the payload's `collectionId`.
  Asserts that named no declared component are reported under a reserved `"(no gate)"` entry,
  which has no `type` and whose `label` is `"(no component)"`, the name the header chip, the
  console and the Server tab give it.
- **`serverAsserts[]`** — one entry per server assert: what it asked (`component`, `metric` when
  it names a catalogue metric, `query`, `reduce`, `across`, bands), what was measured
  (`actual`, `coverage` of the judged time, `pointsJudged`, `instances`) and its status, with `notJudged` and
  a `reason` when it decided nothing; then `criteria`, the Server tab's Criteria text in the
  verdict's unit (`B/min` for a slope); last, what the verdict stands on (spec 007): `firstPointTime`,
  `lastPointTime` (ISO, UTC), `pointSpacingSeconds` and `dataGap` `{from, to}`, the longest hole. A not-judged assert
  whose series had points keeps its measured `actual`, so read `actual` with `status`.

The example above is abridged.

### Gating a pipeline with jq

Two lines. Both are tested on every build, and both hold on a client-only, a server-only and a
mixed run.

**DEFAULT** — the verdicts. A run that declared no client rule passes the client half; the server
half refuses only `serverStatus` `FAIL`. A component that judged nothing (`NOT_EVALUATED`)
is not refused here. When it judged nothing because a check could not run — `INVALID_RULE`,
`SOURCE_FAILED`, `LOW_COVERAGE`, or a refused payload an enabled server assert needed — this line
lets it pass, and the exit code is what stops it: `failonerror` (on by default) for the client side,
`server.failonerror` (off by default) for the server side. Pair this line with both, or use STRICT. A
query that matched nothing (`NO_MATCH`), a parked assert (`DISABLED`), a value that could not be
measured (`NO_VALUE`), a load that was not established (`LOAD_NOT_ACHIEVED`), a window with fewer
points than the run's minimum (`TOO_FEW_POINTS`) and a component with
no asserts exit 0, and neither line refuses them. The five not-judged reasons are counted in
`serverComponents[].notJudged`; a component with no asserts is counted in none of them — it reads
`NOT_EVALUATED` with `declared` 0.

```bash
jq -e '(.gate.failed // 0) == 0 and (.serverStatus // "PASS") != "FAIL"' web-insight-report.json
```

**STRICT** — DEFAULT, and also no check the file asked for that never ran, as far as the JSON can
show it: `INVALID_RULE` on the client gate or any server component; `SOURCE_FAILED` or
`LOW_COVERAGE` on any server component (every one builds, so none is exempt); and any ERROR
finding (an annotations file that could not be read, a refused payload a server assert needed, an `id`
written on two rules or on two server asserts).
Meant for `failonerror=false`. What it cannot see is an artifact that failed to be written — the
exit code reports that, and no JSON can.

```bash
jq -e '(.gate.failed // 0) == 0 and (.serverStatus // "PASS") != "FAIL" and (.gate.notJudged.invalidRule // 0) == 0 and ([.serverComponents[]? | .notJudged.invalidRule + .notJudged.sourceFailed + .notJudged.lowCoverage] | add // 0) == 0 and ([.findings[]? | select(.severity == "error")] | length) == 0' web-insight-report.json
```

`serverStatus` is the verdict, not the health of the check: a component whose judged asserts
PASS while another of its asserts is `LOW_COVERAGE` reads `PASS`, on a run that prints
`SERVER NOT JUDGED` and exits 1 under `server.failonerror=true`. The status is the verdict, a
configuration or collection error is the console line and the exit code, and STRICT is the line that
refuses both.

Use this JSON in Jenkins/GitLab/GitHub Actions pipelines for automated pass/fail decisions.

### Run Identity

`runId` is 16 hex characters — SHA-256 over the run's own fingerprint (test name, start time,
duration, top-level sample and error counts), taken over the UTF-8 bytes so a Linux container
re-exporting a JTL captured on a Windows workstation derives the same value.

**Every artifact carries it:** the HTML, `web-insight-data.js`, the `.json` (as its first key)
and the JUnit XML (as a `<property>` in every testsuite).

The contract is **same JTL and same title ⇒ same runId; distinct executions ⇒ distinct runId**. The
test name in the fingerprint is the report's title, which the JTL does not hold: when the listener's
**Report Title** field or `-Jwebinsight.report.title` set one, give `jmeter -g` the same title. A results
file that hides a request's own sub-results ([the cases](#transaction-controller-hierarchy)) gives `-g`
more samples than the listener counted, and so another id. One that leaves open what ran inside a transaction,
which a note in the report says, can give another id too. Two things depend on the contract:

- **The report refuses a foreign chart payload.** See [External Data Mode](#external-data-mode).
- **Both ingestion paths decide "is the report already here mine?" by identity**, not by
  filename, so the listener and the `-g -o` exporter give the same answer in the same directory.
  A filename cannot tell "the listener in this very run already wrote this" from "somebody else's
  report is in the way". The name is how candidates are *found*, not how the decision is *made*.
  Anything that cannot say which run produced it — no `.json`, a truncated one, one with no
  `runId` — counts as not ours and is overwritten (with a log line naming it, whenever a `.json`
  was there to ask), because an overwrite is a far better failure than a run that produces
  nothing and says nothing.

### Exit Codes and Console Markers

`failonerror` covers everything the plugin was told to do and could not:

- an incomplete artifact set — the report written but its `.json` or `.xml` missing — and, on a
  listener run, a total failure to produce anything, whatever stopped it: a folder that cannot be
  written, a page or a chart data file that cannot be put in place (nothing of the run is published
  then, and an earlier report in the folder stays whole), a JMeter that ran out of memory building the
  report, a missing class, a test that JMeter breaks off ([below](#a-test-that-jmeter-breaks-off));
- **a gate that could not be built from what the file declared** — a rule naming an unknown
  metric, an unreadable target, no bands at all, or an annotations file that would not load.

The server side has a switch of its own, `webinsight.report.server.failonerror`, **off by default**: a
server assert that could not run (`INVALID_RULE` — a defect in the file), a collection that failed
(`SOURCE_FAILED`, `LOW_COVERAGE`), or a payload that was missing or refused (another run's, unreadable)
while an enabled server assert is declared prints `SERVER NOT JUDGED` and leaves the exit code alone,
whatever `failonerror` says. With `server.failonerror=true` the same problem is a `CONFIG ERROR` and
exits 1, also under `failonerror=false`.

**`failonerror` is on by default**; `-Jwebinsight.report.failonerror=false` makes its cases exit 0. The
opt-out buys back the exit code and nothing else — every marker still prints. One exception: on
`jmeter -g … -o`, a report that could not be written at all exits 1 whatever `failonerror` says,
because JMeter itself fails the report-generation step.

It does **not** cover the verdict. A FAIL gate is a working gate returning an answer, and exits 0
unless `failonassert` asks otherwise, also when the report then could not be drawn or published: a
listener run that was judged prints its verdict line and honours the flag. The line is between "the plugin did not check what you
asked" and "the plugin checked, and here is the answer".

The table names the exit code of JMeter itself. On Windows, PowerShell gets 0 from `jmeter.bat` (and so from `jmeter`)
even when JMeter ended with 1. A cmd script sees the 1 only when it starts it with `call` and checks `errorlevel` right
after. For the real code everywhere start `java -jar <jmeter>/bin/ApacheJMeter.jar`
([Exit codes on Windows](Tutorial/14-Server-Data.md#by-hand-from-a-terminal-windows-macos-linux)).

| What happened | Exit, by default | The flag that changes it |
|---|---|---|
| Client gate FAIL, or FAIL on any server component | 0 | `failonassert=true` → 1 |
| WARN, or `NOT_JUDGED` as `DISABLED`, `NO_MATCH`, `NO_VALUE`, `LOAD_NOT_ACHIEVED` or `TOO_FEW_POINTS` | 0 | none |
| `INVALID_RULE` on a client rule, or an annotations file that is not JSON | 1 | `failonerror=false` → 0 |
| `INVALID_RULE` on a server assert, `SOURCE_FAILED` / `LOW_COVERAGE`, a `serverMetrics` block that does not read, or a missing or refused payload while a server assert is declared | 0, said as `SERVER NOT JUDGED` | `webinsight.report.server.failonerror=true` → 1 |
| An unquoted `-Jwebinsight.report.x=y` split by PowerShell into a property named `webinsight` | 1 | `failonerror=false` → 0 |
| `webinsight.*` settings lost to their properties file's encoding: UTF-16 (also where the file is gone or changed when the report is made, so nobody can tell what it held), or the first one of a file in UTF-8 with a byte order mark | 1, also where the run has another value for it from elsewhere (on `jmeter` that includes `-J`); 0 and a `WARNING` where it has the same value, or `build-report`'s command line gave one | `failonerror=false` → 0 (given outside that file) |
| A refused payload with no enabled server assert declared | 0 (a WARNING finding, and the `WARNING` marker) | none |
| The report written but its `.json` or `.xml` not | 1 | `failonerror=false` → 0 |
| No report written at all, also when JMeter broke the test off | 1 | listener run: `failonerror=false` → 0; `-g -o`: none |

There is no observe-only component: a metric you only want to watch gets a warn band and no fail
band, and WARN never moves the exit code.

`wir-collect`, the step that fetches the server metrics, has its own rule: it exits **0 whenever
it wrote the payload**, whatever each series' status, and 1 only for a usage, input or
environment fault. The payload records what failed; the report decides what that means.

It is on by default because, off, a pipeline shaped `jmeter -n -t … && publish-report` stays
green when the report it publishes was never written.

The greppable markers, one line each:

| Marker | Stream | Means |
|---|---|---|
| `WEB-INSIGHT-REPORT: OK <path>` | stdout | the report was published |
| `WEB-INSIGHT-REPORT: INCOMPLETE - <reason>` | stderr | the report exists, a sibling does not; the reason names the artifact |
| `WEB-INSIGHT-REPORT: FAILED <reason>` | stderr | no report was published; the reason names what stopped it (an out of memory with the heap setting to raise), the line under it the exception class |
| `WEB-INSIGHT-REPORT: CONFIG ERROR - <reason>` | stderr | every artifact is there, but the client gate is not the one the file declared, or nobody can tell whether it is (or, under `webinsight.report.server.failonerror=true`, a server check never ran). The client side exits 1 unless `failonerror=false`; the server side, under its switch, always exits 1 |
| `WEB-INSIGHT-REPORT: NEXT - <what to do>` | stdout | enabled server asserts are declared and no server data was given: the window to export, the names, the command that adds it. The Server tab shows the same, with a CSV template, and the CI/CD JSON carries `window` and `serverData` |
| `WEB-INSIGHT-REPORT: SKIPPED - <reason>` | stdout | `-n -t … -e -o` with the listener writing into the same `-o` folder: the run's report is already there, so JMeter's report step wrote no second one |
| `WEB-INSIGHT-REPORT: SERVER NOT JUDGED - <reason>` | stderr | server checks the file asked for never ran (a failed collection, coverage under the floor, a server assert that cannot run, a refused payload). The report and the client verdict are complete; the exit code is unchanged unless `webinsight.report.server.failonerror=true`, which prints this as `CONFIG ERROR` instead |
| `WEB-INSIGHT-REPORT: WARNING - <reason>` | stderr | a `webinsight.*` property nothing reads (with the nearest known name), a setting whose value is ignored, a baseline that is missing or cannot be read, server data that cannot be read and that no assert needs, chart data longer than Chrome and Edge run (a listener run writes most of these to `jmeter.log`), a path mangled by single backslashes in a properties file, or a properties file that holds text saved as UTF-16 and no setting of this report in it, a setting lost to its file's encoding that the run has with the same value, or [two copies of the plugin](#two-copies-of-the-plugin) |
| `WEB-INSIGHT-REPORT: ASSERT FAIL - <verdict line>` | stderr | `failonassert=true` and a gate said FAIL; `-g -o` only (a listener run logs `webinsight.report.failonassert=true and a gate said FAIL — this run will exit 1` to `jmeter.log` instead) |
| `WEB-INSIGHT-REPORT: exiting 1 because <flag>=true` | stderr | printed as the process exits 1 over a flag, naming `webinsight.report.failonerror`, `webinsight.report.server.failonerror` or `webinsight.report.failonassert`. Not printed when a `-g -o` run exits 1 over an artifact that was not written: JMeter reports that step's failure itself |

A `WARNING` also says that a results file seems to hold more than one run, one written behind the other, and what shows it
([when](#transaction-controller-hierarchy)). The report and the exit code stay as they are. A listener run says it of its
baseline only, in `jmeter.log`.

A `WARNING` also says for how many transactions and requests the results file leaves open what ran inside them, in this
run or in the baseline ([known gaps](#transaction-controller-hierarchy)). Another one names the transactions for which
JMeter wrote a huge negative time because users were stopped at their start: the average is wrong then, an assert on it
can pass that should fail, and the warning does not change the exit code. A listener run has that one on the console too, but
the baseline's only in `jmeter.log`.

`CONFIG ERROR` deliberately arrives with a complete report rather than instead of one — the
report is where you diagnose the config, and its Asserts tab opens on a banner naming each rule
that could not run. Both ingestion paths raise it the same way, without a stack trace: a typo'd
metric name is the user's input, not the plugin crashing.

### A test that JMeter breaks off

JMeter ends some tests without telling every listener, writes no word of it on the console, and exits 0. It does so when an
Open Model Thread Group has a schedule it cannot read (`random_arrivals(10 sek)`, or `rate(${rps}/sec)` with a variable
nobody filled), and when a listener fails at the start, such as a Backend Listener with an address it cannot use. In a
`jmeter -n` run the report's listener notices it:

```
WEB-INSIGHT-REPORT: FAILED JMeter broke this test off and did not tell this report's listener that it ended, so there is no report. …
WEB-INSIGHT-REPORT: exiting 1 because webinsight.report.failonerror=true
```

A Thread Group that already runs goes on to its end first, and JMeter saves the results file (`-l`), so
`jmeter -g results.jtl -o dir` still makes a report of what ran. With `failonerror=false` the run exits 0 and the `FAILED`
line stays. Ctrl+C and a killed JMeter keep their own exit codes, as does JMeter's own exit when it cannot stop a test.

The listener does not notice a test that never gets as far as its listeners (a plan JMeter cannot load), one with
remote engines (`-r`, `-R`), or one started in JMeter's window. In a plan where it is disabled, or lies in a disabled Thread
Group, there is nobody to notice.

### Two copies of the plugin

JMeter loads the plugins of `lib/ext` in the order of their file names and takes each class from the first JAR that has it.
With `jmeter-web-insight-report-5.2.1.jar` left beside a newer one, the 5.2.1 runs, and a setting or a check only the newer
one knows is not used. A listener run and `jmeter -g` say so on the console when they start, and in `jmeter.log`:

```
WEB-INSIGHT-REPORT: WARNING - more than one copy of this plugin is in JMeter. This run uses <the JAR that runs> (version X.Y.Z); also there: <the others>. Remove the copies you do not want and start JMeter again
```

They look at everything JMeter loads, so a copy with another file name or in another folder (`search_paths`,
`user.classpath`) is found too. The exit code does not change. **Releases up to 5.2.1 cannot say it**: when one of them is
the JAR that runs, only the version tells. `jq -r '.generator.version' web-insight-report.json` names it since 5.2.0, as the
page's footer does; an older release writes none. `wir-collect` and `build-report` refuse to start with two JARs in `lib/ext`.

### JUnit XML Output

Optional JUnit XML report for native CI/CD test result integration. Disabled by default.

**Enable via:**
- GUI checkbox: "Generate JUnit XML" in listener settings
- CLI property: `-Jwebinsight.report.junit=true`

**Output:** `web-insight-report.xml` (or matching the HTML filename). Each top-level sampler = test case, assert breaches = test failures with metric details. If nothing was declared, all test cases pass.

The failure message text is `ASSERT FAIL: …`, and CI jobs grep it. It names every failing metric:
p95, p99, mean and errorRate in a fixed wording, `P95 611ms exceeds threshold` for an upper limit (`gt`, `gte`)
and `P95 120ms is below threshold` for a lower one (`lt`, `lte`, since 5.2.0), any other
by its measurement and the band it breached (`p50 119.361 ms breached > 119.36 ms`).

**The suites.** The sampler suite, then the client-rule suite and one suite per server component:

| `<testsuite name=…>` | When | One testcase per |
|---|---|---|
| `<testName>` | always | top-level sampler |
| `<testName> - assertions` | a client rule was declared | client rule |
| `<testName> - <componentId>` | server asserts were evaluated, one suite per component | server assert |
| `<testName> - (no gate)` | a server assert named no declared component | server assert |
| `<testName> - serverMetrics` | server asserts were declared and nothing was judged (the interim report, or a refused payload) | the payload's state (`serverMetrics.payload`: a `<failure>` when a refused payload was needed, else `<skipped>`), plus a `<failure>` per server assert the file makes unrunnable |

The root `<testsuites>` `tests`/`failures` counts are the **sampler suite's only**; each other
suite carries its own counts. In a server suite a FAIL, and a check that could not
run — `SOURCE_FAILED`, `INVALID_RULE` — is a `<failure>`; a `LOW_COVERAGE`, not enough data to judge,
is a `<skipped>` naming the reason (since 2026-12-09, so a short run lists no failed test in Jenkins,
and a `junit` step does not mark the build UNSTABLE over it; STRICT and `server.failonerror` still count it), and so are the other `NOT_JUDGED`
reasons, and a WARN is a `<system-out>`. Each testcase body names the assert's
`component:`, its `metric:` when it names a catalogue metric, then `query:`, `reduce:` (when the reducer could be read)
and `criteria:`. Numbers are in the unit the verdict compares: `B/min` for a `slope`.

Every testsuite opens with the run identity:

```xml
<testsuite name="Load Test" tests="5" failures="1" time="75.0">
  <properties>
    <property name="webinsight.runId" value="3f2a7c19b40de85a"/>
  </properties>
  <testcase .../>
```

**Placement is load-bearing, not cosmetic.** Surefire's `surefire-test-report.xsd` and the
Windyroad `JUnit.xsd` that Azure DevOps names as its JUnit schema both model `testsuite` as an
`xs:sequence` with `properties` *ahead of* `testcase`, and Jenkins' xUnit plugin validates
against an XSD from 2.0.0 on — so a block in the wrong place is a rejected file, which means a
silently missing quality gate. It is written into *every* suite because Windyroad's schema omits
`minOccurs` on `properties`, making it effectively required in every one. And it is a
`<property>` rather than an attribute on `<testsuite>`, because no JUnit schema declares
`xs:anyAttribute` there.

Works with Jenkins, GitHub Actions, Azure DevOps, GitLab CI, and any tool that consumes JUnit XML.

### Table CSV Export

Every data table has a **CSV** button in its toolbar (the Top 5 its ↓ icon):

| Table | Tab | CSV Filename |
|-------|-----|-------------|
| Top 5 Slowest Samplers (by 95% Line) | Summary | `top5-slowest-samplers.csv` |
| Sampler Statistics | Samplers | `sampler-statistics.csv` (`request-statistics.csv` on a k6 run) |
| Error Summary | Errors | `error-summary.csv` |
| Error Details | Errors | `error-details.csv` |
| Sampler Comparison | Compare | `comparison.csv` |
| Assertion Rules | Asserts | `asserts.csv` |
| Thresholds, HTTP timings, checks, group duration | k6 | `k6-thresholds.csv`, `k6-http-timings.csv`, `k6-checks.csv`, `k6-group-duration.csv` |

**Key behavior:**
- Exports **the rows and columns shown** (spec 002, FR-066): what the search, the chips, the filter bar's checkboxes
  and × left, the visible columns, in the shown order and the table's own number format. Until 4.6.0 the Samplers
  export carried every sampler and four columns the table does not show; the CI/CD JSON still carries every sampler's
  numbers
- CSV files include UTF-8 BOM for correct Excel handling
- Hover tooltip: "Download as CSV"
- Icon styled for both light and dark modes

### Copy Summary for Confluence/SharePoint
The "Copy Summary" button on the Summary tab copies a clean HTML table to your clipboard, formatted for pasting into:
- Confluence pages
- SharePoint documents
- Email reports
- Wiki pages

It holds the summary cards and the top 5 slowest samplers, and no verdict. **Copy Verdict**, beside
it, copies the verdict as a few plain lines for a chat or an email: the test name and generation
time, the Asserts verdict with its counts, the server chip's word when server asserts are declared,
and the report's file name.

---

## External Data Mode

For very large tests (data exceeding ~10MB), the report automatically switches to external data mode. Past
that size the data is never held as one text, so the switch costs no more memory than
`externaldata=true` does:
- Chart data is written to a separate `.js` file, named after the report:
  `<report-basename>-data.js`, or `web-insight-data.js` when the report keeps its default
  name. Derived rather than fixed, so two reports in one directory cannot share one payload.
- The report loads it with a `<script src>` tag, which sets `window.__WIR_DATA__`. A
  `fetch()` would be blocked by CORS on `file://` and would force you to serve the report
  over HTTP; the script tag works when the file is simply opened.
- Both the report and the payload carry a run id, and **a mismatch is fatal to the charts**. The
  report names both runs, replaces every chart pane with "Chart withheld", and draws nothing.
  The summary, sampler and error tables are server-rendered from this run's own data, so they
  stay and are correct.

  Withholding is deliberate: a chart from another run is *wrong output*, and a banner above a
  plausible-looking chart is read by nobody once the numbers below it look reasonable. A
  **missing** payload is a different case and has its own message — nothing is wrong there, only
  absent, so the page still renders what it has.
- **Chrome and Edge run no `.js` file of 512 MB or more** (536,870,888 characters), and say nothing about it. That is
  8 hours of 221 requests (measured), or about 24 hours of 70: the file grows by about 2.4 MB a request over 8 hours.
  Firefox and Safari open such a report. Building one says so, with the file's length:
  `WEB-INSIGHT-REPORT: WARNING - web-insight-data.js is 606,972,361 characters long, …` on the console of `jmeter -g`
  and `build-report`, and in `jmeter.log` on a run with the listener. The page then says that this browser could not run
  the file, not that the file is missing; it says the same of a file that was cut short while it was copied.
- Missing, not run or foreign, the rules, the server asserts and their verdicts travelled in that file, so
  the Asserts and Server tabs and both Summary cards say **UNAVAILABLE** and why (the Summary
  server card only when the header carries a server chip), and the header's verdicts — rendered
  from the run itself — stand. The page then offers **no Download** of `report-annotations.json`:
  it never received the annotations, and a file saved from it would replace yours with an empty
  one. Drafts are kept per run (by the page's own run id), never under a shared key.
- The page and its chart data are published together or not at all: when either cannot be put in place,
  nothing of the run is published, an earlier report in the folder stays whole (its chart data is put
  back when it is the page that cannot be replaced), and the run says `WEB-INSIGHT-REPORT: FAILED` with
  the file and the reason. Not covered are a JMeter killed between the two moves, and a chart data
  file that cannot be put back, or could not be copied first on a full disk: the line then names it
- This keeps the HTML file lightweight while preserving all interactivity
- Configurable via `-Jwebinsight.report.externaldata=true` (force) and
  `-Jwebinsight.report.externaldata.threshold=<chars>` (auto-switch point, default
  10000000; values ≤ 0 are rejected with a warning and the default kept)

### Long and heavy runs, measured

Measured on 2026-12-23 (the test mission M-WIR-COST-01) with files written by
`test-plans/scripts/generate-large-jtl.py` (seed 42, 50 threads, 3 % errors), each built with
`jmeter -g <file> -o <dir>` in JMeter 5.6.3 on Temurin 21, on a 24-thread Windows PC. "Heap after GC"
is the most heap the JVM still held after a collection (`-Xlog:gc`). JMeter's own dashboard is the
same file through a JMeter with no WIR. "Opens" is Chromium (Playwright's), over `file://`.

The chart data grows with the seconds that have samples times the samplers, and hardly with the rows:
3,000,000 rows over 8 hours make about the same sidecar as 1,000,000.

The "automatic mode" column is of WIR 5.2.1, which wrote all of the chart data into one text to learn that it is too
long for the page, and so needed about twice the memory of `externaldata=true`. Since then the automatic mode writes the
file the same way as `externaldata=true`, so read that column for both. With `jmeter -g` an 8-hour run of 100 samplers and
a 24-hour run of 10 then build at JMeter's default 1 GB, with the heap full, and a 48-hour run of 10 does not. A run with
the listener needs more: see below the table.

| Run (rows) | JMeter's own dashboard, heap after GC | WIR, automatic mode | WIR, `externaldata=true` | Sidecar | Opens |
|---|---|---|---|---|---|
| 8 h, 10 samplers (1,000,000) | 135 MB | builds at 1 GB (451 MB after GC, 21.7 s) | builds at 1 GB | 30.7 MB | first chart 0.7 s |
| 8 h, 10 samplers (3,000,000) | 192 MB | builds at 1 GB (544 MB, 58.0 s) | | 32.0 MB | 0.7 s |
| 24 h, 10 samplers (1,000,000) | | builds at 1 GB (913 MB) | builds at 1 GB (903 MB) | 88.4 MB | 1.5 s |
| 24 h, 10 samplers (3,000,000) | 224 MB | out of memory at 1 GB; builds at 2 GB (1,177 MB) | builds at 1 GB, the heap full | 91.5 MB | 1.5 s |
| 8 h, 100 samplers (1,000,000) | 271 MB | out of memory at 1 GB; builds at 2 GB (1,833 MB) | builds at 1 GB, the heap full | 247.5 MB | 3.7 s |
| 48 h, 10 samplers (6,000,000) | 378 MB | out of memory at 1 and 2 GB; builds at 4 GB (2,344 MB, 123 s) | out of memory at 1 GB | 182.7 MB | 2.6 s |
| 8 h, 200 samplers (1,000,000) | | | builds at 4 GB | 487.2 MB | draws |
| 8 h, 250 samplers (1,000,000) | | | builds at 4 GB | 607.0 MB | no chart: Chrome and Edge do not run a file that long (the build and the page say so; WebKit and Firefox draw it) |
| 8 h, 500 samplers (1,000,000) | 813 MB | out of memory at 1, 2, 4 and 6 GB | builds at 4 GB (2,673 MB) | 1,205.8 MB | the page crashes |
| 48 h, 100 samplers (6,000,000) | 904 MB | out of memory at 1, 2, 4 and 6 GB | builds at 6 GB, the heap full | 1,481.2 MB | no chart in 300 s |

JMeter's default heap is `-Xms1g -Xmx1g` (`bin/jmeter`, `bin/jmeter.bat`); set more with the `HEAP`
environment variable, for example `HEAP="-Xms1g -Xmx4g -XX:MaxMetaspaceSize=256m" jmeter -g ...`.
WIR's part of a build, against JMeter's own dashboard on the same file, was 0.13 to 0.33 of it for 10
to 100 samplers and 0.58 for 500.

The listener builds the same report at the test's end, in the JVM that ran the test, and needs more
memory for it than `jmeter -g`. An 8-hour, 100-sampler run replayed through it needed about 1.3 GB with
`externaldata=true`, more than JMeter's default 1 GB (and between 2 and 2.5 GB in the automatic mode of
5.2.1); an 8-hour, 10-sampler run built at 1 GB.
While the test runs, at 200 samples a second (10 threads, 30 s) the listener changed nothing JMeter's
summariser counts (5,970 to 5,973 samples and a mean of 20 ms, with it and without it) and added 1.4 s
of CPU and about 0.5 s at the test's end; one thread with no wait kept 0.81 to 0.93 of its throughput
with it (under a microsecond a sample).

The release tier holds the 8-hour, 10-sampler build and the listener's overhead to these figures:
`test-plans/scripts/run-cost-tests.sh` (L01-L07), phase 3 of `run-release.sh`.

---

## Dark Mode

Toggle via the crescent/sun icon in the header. Full dark theme for all components:
- Charts reinitialize with ECharts dark theme, drawn on the card's own background
- A palette colour under 3:1 on the dark card is swapped for a lighter one of its hue (High Contrast
  and Okabe-Ito), as one under 3:1 on the light card is for a darker one; assert lines, drag-handle
  borders and the Server tab's band labels keep 3:1 and 4.5:1 in both themes
- All UI elements, tables, cards, badges, detail panels adapt
- Assert badges and per-cell verdict markers use dark-appropriate colors, and the cell markers
  carry a glyph as well as a colour so they survive the colourblind palettes and print
- Persists in localStorage, for every report opened in the browser

---

## Colorblind Mode

Toggle via the eye icon in the header. Swaps all semantic colors from green/red to blue/orange:
- Pass/OK badges → blue, Fail/Regression badges → orange
- Comparison table deltas → blue (improvement) / orange (regression)
- Error cards, error codes → orange tones
- Assert fail lines and their drag handles on the charts, client and server → orange; warn lines
  and handles → fuchsia, so warn and fail stay apart for a red-green colour-blind reader
- Works independently with dark mode (4 combinations: light, dark, light+cb, dark+cb)
- Persists in localStorage, for every report opened in the browser
- Chart line palettes not affected (use Okabe-Ito palette option separately for colorblind-friendly chart colors)

---

## JMeter Integration

### Two Report Generation Paths

| Path | How | JMX change? | Error bodies? |
|------|-----|-------------|---------------|
| **Listener** | Add Web Insight Report listener to JMX | Yes (one-time) | Full (response body, URL) |
| **CLI `-g -o`** | `jmeter -g results.jtl -o report/` | None | Partial (no response body — not in JTL CSV) |

Both paths produce the same interactive Web Insight Report. The listener path captures richer error detail because it has access to the live `SampleResult` object during test execution. The CLI path is ideal for CI/CD pipelines and Docker environments where you can't or don't want to modify the test plan.

### CLI Report Generation (`-g -o`)

Generate a Web Insight Report from an existing JTL file — no test plan changes required:

```bash
jmeter -g results.jtl -o report-dir/
```

The JTL must be in JMeter's CSV format (the default); an XML-format JTL is refused, and an XML
`baseline.jtl` is skipped with a warning on the console (no comparison).

A JTL saved with other settings than JMeter's defaults is read as JMeter's own HTML report reads it, by the settings of
the JMeter that runs `-g` (or the panel's **Rebuild** button), so give `-g` the settings the run had:

- **Encoding**: `_file_encoding` of JMeter's `saveservice.properties` (UTF-8 unless changed).
- **Delimiter**: `jmeter.save.saveservice.default_delimiter`. A header row that shows another one wins, and `jmeter.log`
  says so.
- **No header row** (`jmeter.save.saveservice.print_field_names=false`): the columns are the ones this JMeter saves, by
  its `jmeter.save.saveservice.*` settings and `sample_variables`. The first sample counts too (JMeter's own HTML report
  leaves it out). Rows with another number of fields are refused, with both numbers.

A baseline JTL is read in the same encoding and with the same delimiter. It needs its header row: it may be another
JMeter's. `build-report` and `wir-collect`, which run without JMeter, read UTF-8 with a header row.

**Setup:** Add one line to `$JMETER_HOME/bin/reportgenerator.properties`:
```properties
jmeter.reportgenerator.exporter.webinsight.classname=com.jmeterwebinsightreport.report.exporter.WebInsightDataExporter
```

The Web Insight Report will be generated alongside JMeter's built-in HTML dashboard in the same output directory. Our report is named `web-insight-report.html` (distinct from JMeter's `index.html`).

**With `-J` properties** (in bash or zsh; [the other shells](https://github.com/aharon890/JmeterWebInsightReport#timestamp-in-filename)):
```bash
jmeter -g results.jtl -o report-dir/ \
  -Jwebinsight.report.title="My Load Test" \
  -Jwebinsight.report.filename='report_${timestamp}.html' \
  -Jwebinsight.report.baseline=/path/to/baseline.jtl \
  -Jwebinsight.report.annotations=/path/to/report-annotations.json \
  -Jwebinsight.report.rampup=30000
```

**Collision detection:** The CLI exporter skips generation only when the report already in the
output directory is **provably this same run's** — its `.json` sibling declares a matching
`runId`, which happens when the listener wrote it during the same execution. Anything else,
including a report that cannot say which run produced it, is overwritten; when its `.json` is
there but names another run, or none, `jmeter.log` says so. Skipping on a name match alone would
let a run produce no report at all and still exit 0.

**Note on error details:** When generating from JTL, error records carry the response code, message, thread, and URL — but not the response body, because JTL CSV does not store it. The report shows an informational message when expanding error details that lack this data.

**Request headers are not captured in either mode.**

### As a Listener
Add **Web Insight Report** listener to your test plan (GUI or non-GUI mode). Auto-detects `report-annotations.json` and `baseline.jtl` in the output directory. Works with `-n` (non-GUI) mode for CI/CD — the listener fires at test end and generates the full report with complete error details.

### GUI Configuration

**Results file (JTL) field:** where the run's samples are written, through JMeter's own results
writer (the listener is one), so a GUI run leaves the JTL that adding server data needs. Empty
writes none. When the file exists, JMeter asks to append, overwrite or not start.

**Server data (CSV) field and the Rebuild report with server data button:** after the run, name the
CSV exported from your monitoring tool (or a `server-metrics.json` payload) and click the button. It
runs the same rebuild `jmeter -g` runs, over the run's own Results file, and writes the report over
the one the run wrote, under the same name in the same folder. The rebuilt report is built from the
JTL, so its error details carry no response bodies. A dialog shows the verdict, the collector's own
lines (each series, its coverage, rows outside the run, near-miss names, the measured step) and every
problem or warning, with **Open report** and **Copy**.

- The results file, output folder, report name and title are the ones the last run in this JMeter
  session used; after a restart, the fields as they read now, and the dialog says so.
- `webinsight.report.servermetrics`, when JMeter was started with it, wins over the field, and the
  line under the field reads `Overridden by webinsight.report.servermetrics = X - this is the file
  Rebuild reads`. Otherwise that line reads `Resolves to <path> · found, 2.1 MB`, or why it cannot.
- A Server data or Annotations field unchanged since the run reads as the run read it, test-plan
  variables included. An edited one is evaluated at the click, with JMeter functions and properties
  (`${__P(runs.dir)}/server.csv`); a `${name}` it cannot resolve is refused, naming it.
- Refused while a test is running. A CSV saved before the run ended is warned about as probably the
  previous run's export. The reader options (`webinsight.report.servermetrics.*`) come from JMeter's
  properties, as for `jmeter -g`.
- The field is read only by the button. At the end of a run the listener never collects server data,
  and the `WEB-INSIGHT-REPORT: NEXT` console line names the file the button would read
  (`webinsight.report.servermetrics`, else the Server data (CSV) field) and, in the GUI, the button.

**Output Directory field:**

| Value | Resolves to |
|-------|-------------|
| *(empty)* | The first of these it can actually write to (each is probed with a real write, and the log names the one chosen): the directory of the listener's own results file — its **Results file (JTL)** field, which `-l` does not set — then the working directory, then the test plan's directory, then `~/.jmeter-web-insight-report`, then a `web-insight-report` folder in the system temp directory |
| `/var/reports` or `D:\reports` | That path (absolute) |
| `reports` | `{working dir}/reports` (relative) |
| `../reports` | `{working dir}/../reports` (relative) |

A `jmeter -g … -o DIR` run writes to `DIR`. `report-annotations.json` and `baseline.jtl` are
auto-detected in that output directory only; with `-g -o` (which needs an empty directory) pass
them with `-Jwebinsight.report.annotations` / `-Jwebinsight.report.baseline`.

The chain applies to the **default only**. An explicitly configured directory is never
relocated — it hard-fails, because a report that is silently not where you put it is its own
bug. Each candidate is tested with a real create-and-delete probe, not `File.canWrite()`, which
on Windows reflects only the DOS read-only attribute and returns true for an ACL-denied
directory.

The working directory alone would be a poor default. In GUI mode it is normally
`$JMETER_HOME/bin`, read-only on most managed installs; in a container it may not be writable by
the run user. A default that commonly fails is not a default.

The working directory sits between the results file and the `.jmx` rather than at either end. A
results filename is a statement of intent — you named a directory and put this run's output in it
— so it outranks wherever the JVM happened to be launched. The `.jmx`'s directory is not a
statement of anything, and ranking it higher would move reports next to the test plans.

**Report Filename field:**

| Value | Produces |
|-------|---------|
| *(empty)* | `web-insight-report.html` + `.json` |
| `my-report.html` | `my-report.html` + `my-report.json` |
| `report_${timestamp}.html` | `report_20260324_185043.html` + `.json` |
| `my-report` | `my-report.html` + `my-report.json` (`.html` is appended when missing) |

A name must be a plain file name: letters, digits, dot, underscore, hyphen and space only, no
path separators, not ending in a dot or a space, and at most 180 characters (not counting
`${timestamp}`). `index` and `statistics` (the names JMeter's own dashboard writes) and Windows
device names (`CON`, `NUL`, `COM1` …) are refused too. A name that breaks a rule is ignored with
a warning (on the console with `jmeter -g` and `build-report`, in `jmeter.log` on a listener run), and the
default `web-insight-report.html` is used.

**Report Title field:**

| Value | Result |
|-------|--------|
| *(empty)* | `JMeter Web Insight Report` (default) |
| `Checkout Load Test` | Custom title in report header |

### CLI Properties

All settings can be overridden via JMeter `-J` properties. CLI properties take precedence over GUI fields.

**Report output:**

| Property | Default |
|----------|---------|
| `webinsight.report.output` | Resolved through the chain above (listener runs only; `-g -o` writes to `-o`'s directory) |
| `webinsight.report.filename` | `web-insight-report.html` |
| `webinsight.report.title` | `JMeter Web Insight Report` |
| `webinsight.report.baseline` | Auto-detect `baseline.jtl` |
| `webinsight.report.annotations` | Auto-detect `report-annotations.json` (at WARN — someone else's rules in a shared directory would otherwise decide your gate verdict silently) |
| `webinsight.report.serverasserts` | none, never auto-detected — a file holding the `serverMetrics` block, judged as if it were in the annotations file but read on its own, so a file that cannot be read costs only its own side; a `serverMetrics` block left in the annotations file is then not read (the listener's **Server Asserts File** field, `build-report --serverasserts`). A warning then names both files |
| `webinsight.report.rampup` | `0` (ms) — the overlay on the charts, and the start of the run the server asserts leave out of the time they judge (unless the file sets `collection.excludeRampUp` to `false`) |
| `webinsight.report.junit` | `false` |
| `webinsight.report.rundata` | `false` — only `true` turns it on: also writes the run's samples as [run data](Tutorial/18-Run-Data.md) beside the report, in `<name>-run-data.jsonl.gz` |
| `webinsight.report.failonerror` | `true` — an incomplete artifact set, or a client gate that could not be built from the file, exits non-zero |
| `webinsight.report.server.failonerror` | `false` — `true` exits non-zero when a server check the file asked for never ran |
| `webinsight.report.failonassert` | `false` — `true` exits non-zero on a client FAIL or a FAIL on any server component |
| `webinsight.report.server.minimumpoints` | none — the fewest points (times of the data's own grid in the judged window holding a value) a server assert is judged on; under it the assert is `TOO_FEW_POINTS`, never a failure. Not a whole number of 1 or more: warned about and ignored |
| `webinsight.report.servermetrics.*` | none — for a CSV given to `-g` or to the listener's Rebuild button: `step`, `clockoffset`, `timezone`, `from`, `layout`, `columns`, `csvcolumns`, `component`, `env`, `scrapeinterval`, `ratewindow`, each the collector's flag of the same name |
| `webinsight.report.servermetrics` | none, never auto-detected — a CSV exported from a monitoring tool, which `jmeter -g` collects in-process, or the `server-metrics.json` payload `wir-collect` wrote for this run. Read by the `-g -o` step and by the listener's **Rebuild report with server data** button, where it wins over the **Server data (CSV)** field. At the end of a run the listener writes its report before the server data exists and ignores the property, so one `run.properties` serves both commands |
| `webinsight.report.externaldata` | `false` — `true` always writes the chart data to a sibling `-data.js` (see [External Data Mode](#external-data-mode)) |
| `webinsight.report.externaldata.threshold` | `10000000` (characters) — the size above which the chart data goes to the sibling file |

`junit`, `externaldata`, `rundata`, `failonerror`, `server.failonerror` and `failonassert` accept only `true` or
`false`, case-insensitively. Anything else warns and is treated as **unset**: on a listener run `junit`
then falls back to the GUI checkbox, so `-Jwebinsight.report.junit=yes` warns rather than
silently voiding a ticked box, and on `-g -o`, which has no checkbox, it is off; the others fall
back to their defaults — `failonerror=0` leaves the default `true` in force.

**Metrics & thresholds:**

| Property | Default |
|----------|---------|
| `webinsight.apdex.threshold` | JMeter's T, `500` (ms): see [Apdex Score](#apdex-score) |
| `webinsight.error.body.maxsize` | `16384` (characters) |

**Comparison thresholds** (set to -1 to disable):

| Property | Default |
|----------|---------|
| `webinsight.compare.p95.threshold` | `10` (%) |
| `webinsight.compare.errorrate.threshold` | `2` (percentage points) |
| `webinsight.compare.mean.threshold` | `-1` (disabled) |
| `webinsight.compare.p99.threshold` | `-1` (disabled) |
| `webinsight.compare.throughput.threshold` | `-1` (disabled) |

**Full CLI example** (in bash or zsh; [the other shells](https://github.com/aharon890/JmeterWebInsightReport#timestamp-in-filename)):
```bash
jmeter -n -t test.jmx \
  -Jwebinsight.report.output=/results/reports \
  -Jwebinsight.report.filename='report_${timestamp}.html' \
  -Jwebinsight.report.title=CheckoutLoadTest \
  -Jwebinsight.apdex.threshold=300 \
  -Jwebinsight.report.junit=true \
  -Jwebinsight.compare.p95.threshold=15
```

**Path resolution** follows JMeter conventions: relative paths resolve from the working directory (where `jmeter` was launched from), not from the JMX file location. Directories are auto-created if they don't exist.

### Data Captured in Listener Mode
Connect time, latency and the request URL come from the sample in listener mode, and from the
JTL's `Connect`, `Latency` and `URL` columns under `-g` when the file has them. One thing only
the listener captures:
- **Response body** — for error records (truncated to 16,384 characters by default, configurable via `webinsight.error.body.maxsize`)

### Distributed Testing

The listener supports distributed runs started as one test — `jmeter -r`, `-R host1,host2`,
or **Remote Start All** in the GUI. JMeter's controller gives every engine its own copy of the
test plan, the listener included. The copies of one run work together: the run is **one report**
over the samples of every engine, written on the controller after the last engine ends, and one
recorded run data file (`webinsight.report.rundata=true`). It has the same totals and, given the same
title, the same [`runId`](#run-identity) as `jmeter -g` over the controller's results file (`-l`).

**Threads of a distributed run.** JMeter counts the active threads (`allThreads`) inside each engine, so Max Threads,
the Max Active Threads line and a `maxThreads` assert add the engines up: engines of 3 and 4 threads that run together
are 7. An engine counts from the start of its first sample to the end of its last one. The engines' samples carry the
times of their own computers, so keep those clocks in step. A clock that is set back between two runs in one file can
make them look like one distributed run.

- **The listener's report** knows which engine ran each sample, and so does the run data it records. A run on one JMeter
  is one engine there, whatever a script calls its threads.
- **A results file** (`jmeter -g`, the Rebuild button, a baseline) says it only with the `Hostname` column
  (`jmeter.save.saveservice.hostname=true`). Save it for a distributed run. Two host names are added up when they ran
  together, which their samples show: one of each less than about a second apart, or the two in turn, ten times or more
  and each time within a minute (eleven or more short runs under two names in turn look the same). Other host names are
  taken for runs one after the other, as on a laptop that has another name in the office, and the busiest one counts. A
  note under the summary and a line on the console say so, because the count is too low if it was one distributed run
  after all: one with few or very rare requests, or with only long requests on one engine and only quick ones on another.
  After a minute without any sample, each computer counts again from its next row; in runs closer together, a computer
  that is missing in one of them still counts in it. Engines on one computer share one host name, and are told apart as in
  a file without the column.
- **A results file without the column** is one engine until its samples prove more, because a thread's name can be
  anything. The proof is what one JMeter cannot do: thread `1-3` runs two requests side by side under two names, or more
  requests run at once than any of their rows counts threads, again and again. The engines are then told apart by the
  host JMeter puts before a remote thread's name (`10.0.0.1:1099-Users 1-1`), and added up. A file that has
  `grpThreads` and no `allThreads` proves it by the names alone (`jmeter -g` stops at such a file; a baseline and the
  Rebuild button read it).
- **A script that makes up numbers in JMeter's form** (`north-Shop 1-4`, `south-Shop 1-4`) can make one JMeter look like
  several engines. The count is then too high, twice for two such names and three times for three, or N/A, and a
  `maxThreads` assert goes by that. The listener's report has the right count.
- **Several engines that cannot be told apart** have no count: each engine runs a thread group of its own, a script
  renames the threads on every engine, the threads live for one short session each (an open model), or the file is two
  test plans' results put together. Max Threads reads N/A with a note, the line is left out, and a `maxThreads` assert is
  not judged; the terminal, the log and the JUnit report say why. An assert that is not judged does not stop a build.
- **Without the proof** the count is the busiest engine's, with no note. That happens in a run of a few seconds, where
  requests are so rare and quick that those of two engines hardly ever overlap, and where each engine runs a thread group
  of its own and pauses between its requests.
- **The sum can be a few threads too high** while an engine starts slowly, as its first row's count holds from the start of
  its first sample, and while threads end on one engine and start on another, as an engine's count holds until its next row.

**Use Remote Start All, not per-host Remote Start.** An engine started individually from the
GUI is a run of its own to JMeter, and gets a report covering only its own host; two such runs
overwrite each other at the same output path, leaving a report that silently contains a fraction
of the load. Give each run a distinct output directory if you must start them separately.

If a worker dies without reporting `testEnded` — a crashed JVM, a dropped RMI connection —
the controller keeps waiting for it and **no report is generated**, because one without that
worker's samples would read as the whole run. The first time a host ends while others are still
running, the listener logs a WARN with how many it is still waiting on and their names, so this
shows up in `jmeter.log` rather than looking like a hang; each host that ends after it logs who is
still running, so the last such line names the one that died. JMeter's results file (`-l`) holds every
sample that reached the controller: `jmeter -g` makes a report of those.

An engine that never started is another matter. **Remote Start All** gives a busy engine the test,
shows JMeter's own error for it, and runs on the others. The report is over the engines that ran. It
waits up to 30 seconds after JMeter gave an engine the test for it to start, and then logs a WARN that
it did not. Start another run in that time, on any engine or on this computer, and the first run's report is
written at once, before the new run begins (which can take a few seconds), with a WARN that says so. So the
newer run's report comes after the older one's and stays, and the Rebuild button takes the newer run. One case is
left: an engine of the first run that was slow, not busy, and starts that run after all, when the second one has
begun. It makes a report of its own part of the first run when it ends, and with the same output path that report
replaces the newer one. Two runs with the same output path always share it: the later report replaces the earlier
one, and a second WARN names the file. When JMeter is closed in that time, the report is written then.

### Which samplers the headline numbers cover

The summary tiles and the merged percentiles are computed over **top-level
samplers**: transaction-controller children are excluded, and so are a request's own redirects and
embedded resources, because their time is already counted inside their parent.

That is how JMeter's Aggregate Report in the test plan counts a transaction with **Generate parent sample** ticked, and a
request with redirects. JMeter's HTML report counts what is inside them as well, so on such a run its Total row is over
more samples than this report's.

The [Apdex score](#apdex-score) is the one exception. JMeter has an Apdex in its HTML report only, so the run's Apdex counts
what that report counts, the requests inside a transaction or another request too, and is the same score.

Auto-hidden utility samplers (names starting `JSR223`, `Debug` or `BeanShell`, case-insensitively,
and JMeter internals starting `__`) are
*not* excluded — they are unchecked in the filter bar but still counted in the tiles, so a
slow setup sampler does move the headline 95% Line. They are, however, excluded from any blanket
pattern rule, so they cannot fail a build on their own; a rule that names them explicitly still
applies.

### Output Files

Names shown for the default report filename. Set `-Jwebinsight.report.filename=myreport.html`
and every sibling follows it: `myreport.json`, `myreport.xml`, `myreport-data.js`.

| File | Description |
|------|-------------|
| `web-insight-report.html` | Self-contained interactive Web Insight Report |
| `web-insight-report.json` | CI/CD machine-readable summary, including an `artifacts` manifest of every path written |
| `web-insight-report.xml` | JUnit XML, when `-Jwebinsight.report.junit=true` |
| `web-insight-data.js` | External chart data (only in external data mode) |
| `.web-insight-publish.lock` | Empty dotfile, always present after a run; `rm -rf dir/*` does not remove it. See below |

### How the artifacts land

All four are written to per-process staging files named `.<target>.<owner>-<pid>-<nonce>.tmp`
beside their target, where the owner is the host's (or container's) name, and only then renamed
into place — payload first, then the HTML that loads it, so
a reader opening the directory mid-publish never finds a page whose `<script src>` points at a
file that is not there yet.

This does **not** make the set atomic; no filesystem replaces N files at once. It shrinks the
window from "the whole render" — seconds to minutes on a large run — to four renames. Run
identity covers the residue: a set that does get mixed says so instead of being believed.

The four renames are taken under a lock on `.web-insight-publish.lock` in the output directory,
so two runs sharing one directory cannot interleave. If the lock cannot be taken — an
unsupported filesystem, a holder past the ten-second timeout — publishing proceeds anyway and
logs a WARN saying the guard was not in force. A lock that silently does nothing would be worse
than no lock.

**The lock file is deliberately never deleted.** Removing the name while another process holds a
lock on that inode lets a third process create a fresh file and lock *that* instead — two
holders, the one outcome the lock exists to prevent. It is an empty dotfile in a directory that
already contains the report.

Because it is a dotfile, `rm -rf dir/*` leaves it behind, and `jmeter -g … -o dir` — which needs
an empty directory — then refuses a directory that looks empty. Clear an output directory with
`rm -rf dir` instead.

Staging debris left by a killed writer is swept on the next run by **process liveness**, not by
age: an age predicate would delete a live writer's staging file on a slow disk. A staging file
whose pid still resolves to a running process is only removed after six hours, as a backstop
against pid reuse. So is one another host or container wrote: its pid means nothing here, so
only age can speak for it.

---

## Technology

| Component | Technology |
|-----------|-----------|
| Plugin | Java (JMeter listener) |
| Percentiles | Exact counts per millisecond, ranked as JMeter's Aggregate Report ranks them |
| Charts | Apache ECharts 5.5.0 |
| Templating | Apache Thymeleaf |
| Annotations | Jackson JSON |
| Output | Self-contained HTML |
