# Samplers Tab

Detailed per-sampler statistics table with sorting, filtering, column control, and inline chart expansion.

![Samplers Overview](images/10-samplers-overview.png)

## Statistics Table

### Columns (14 total, all visible by default)

| Column | Description | Format |
|--------|-------------|--------|
| **Sampler** | Request label name | Text (truncated with ellipsis, hover for full name) |
| **# Samples** | Total request count | Whole number, no thousands separator (1200), as JMeter writes it |
| **Errors** | Failed request count | Whole number, no thousands separator |
| **Error %** | Error rate | Percentage (e.g., "4.05%") |
| **Average (ms)** | Average response time | Whole milliseconds, rounded to the nearest: JMeter's Aggregate Report cuts the decimals off (4.86 ms reads 4 there, 5 here), its HTML report shows two (4.86) — the same average. Minus some billion ms is JMeter's own doing, and a note under the summary says so ([when](../FEATURES.md#transaction-controller-hierarchy)) |
| **Median (ms)** | P50 response time | Whole milliseconds |
| **90% Line (ms)** | 90th percentile | Whole milliseconds |
| **95% Line (ms)** | 95th percentile | Whole milliseconds |
| **99% Line (ms)** | 99th percentile | Whole milliseconds |
| **Min (ms)** | Minimum response time | Whole milliseconds |
| **Max (ms)** | Maximum response time | Whole milliseconds |
| **Throughput** | Requests per second | As JMeter's Aggregate Report writes it: one decimal, per second, and per minute or per hour when fewer than one a second or a minute (e.g., "15.2/s", "20.7/min") |
| **Received KB/sec** | Received kilobytes per second | Two decimals (e.g., "0.60") |
| **Sent KB/sec** | Sent kilobytes per second | Two decimals (e.g., "0.60") |
| **Apdex** | Application Performance Index | 0 to 1 with three decimals, as JMeter's HTML report writes it (e.g., "0.948", "1.000"), coloured as on the [Apdex card](02-Summary-Tab.md#apdex-card). Hover the header for the T and F it was counted against |

The table fits the page from a 1366 px wide screen, with no sideways scroll. The longer headings
take two lines ("95% Line" over "(ms)"), and a long sampler name ends in an ellipsis: hover it for the whole
name, or double-click the column's right edge to widen the column to fit it.

![Table Header](images/10b-table-header.png)

### Σ Total Row

A virtual aggregate row that always appears at the top of the table:
- **Default state:** Hidden (Σ Total checkbox is unchecked in the filter bar)
- **Enable:** Check the "Σ Total" checkbox in the sampler filter bar
- **Values:** The whole run, counted per sample as JMeter's Aggregate Report counts its TOTAL:
  every sample a listener in the test plan received, a transaction's requests inside it. Not the sum
  of the rows shown: a name that also ran inside a transaction counts those runs in its own row too
- **Apdex:** the score of the [Apdex card](02-Summary-Tab.md#apdex-card), whatever is ticked or hidden. It counts the
  requests inside a transaction too, so it can be over more samples than the row's # Samples; hover it for the number
- **Chart behavior:** When enabled, appears as a dashed line in time-series charts

### Assert badges on the row

When the run declared a quality gate (via `report-annotations.json`):

- Each sampler row a rule judges shows a badge next to its name — the **worst verdict of the
  rules judging that sampler**, not a single threshold comparison. A sampler no rule judges has
  no badge: it is reported, not judged.
- Badge colours: green (PASS), amber (WARN), red (FAIL).
- **Click a badge** to open the judging-rules row under the sampler: one line per rule that
  judged it — its verdict, the rule id, the measured number and the band it was decided against.
  Click the badge again to close it. The row travels with its sampler through sorting, searching
  and hiding, and can be open together with the chart panel.
- The badge follows a draft. Relax a rule in the [Asserts tab](12-Asserts-Tab.md) and the
  badge here changes with it, before anything is saved.

### Assert markers — the cell

The row badge answers *"is anything unhappy about this sampler"*. It does not tell you **which
metrics are gated at all** — and that is the question you need before adding a rule.

So every metric cell a rule judges carries its own marker: `✓` pass, `!` warn, `✕` fail, `?` the
run could not produce the value. A glyph as well as a colour, because the report ships colourblind
and high-contrast palettes precisely because hue is not a channel this audience can rely on.

- **Hover** names the rule, the measured value and the limit — `p95 FAIL · checkout-p95 ·
  2340 ms vs > 2000 ms · click to edit`.
- **Click** switches to the Asserts tab and opens the editor on the rule that decided the cell.
  Where several rules judge one cell, the worst decides and the tooltip says how many there are.
- Read down a column and you see coverage: which samplers are gated on p95 and which are not.
  Nothing else in the report shows that.
- Markers follow drafts, so a rule seeded from a cell marks that cell immediately.

### Asserting a number you are looking at

Every metric cell — all thirteen columns after Sampler — has a small grey **⊕** at its right edge, in the
cell's padding, so it never widens a column or covers a number. Click it and the
Asserts tab opens with the assert editor targeting that sampler and metric, bands already seeded
from the observed value: fail at +20 % rounded to a number a person would pick, warn at 80 % of
fail or 16 % above today's value, whichever is higher. For throughput, Received KB/sec and apdex the
direction flips automatically, because worse means smaller there.

Where a rule already exists the ⊕'s tooltip reads **"Add another assert on …"** rather than plain
"Assert …", and the cell's marker is the shorter path: editing the existing rule is almost
always what was meant, and a second rule for the same sampler and metric means two rules and two
JUnit testcases for one intention.

See [Asserts](12-Asserts-Tab.md).

### Sampler Notes

When sampler notes are configured in annotations:
- A blue (i) icon appears next to the sampler name
- Hover to see the note text as a tooltip; click the icon to keep it open. The keyboard shows it by being on the icon

## Table Interactions

**Controls:** the toolbar every table of the report has (spec 002): search, Group by, Expand all /
Collapse all, Columns, "Show N hidden" and CSV, with the table's own Reset Widths and + Add Chart on
the same line.

### Sorting

- A **column header** is a button: click it, or press Enter on it, to sort ascending; again for
  descending. The arrow beside the name (▲/▼) shows the sort, ↕ an unsorted column
- Every column sorts by the run's own number, never by the text in the cell, so 20.7/min sorts
  below 8.3/s
- The sort orders each transaction's rows among themselves: a request never leaves its
  transaction. The sort, the grouping, the open transactions and the hidden rows and columns are
  remembered for this report; the search is not

### Search / Filter

![Search Input](images/10c-search-input.png)

- A **text input** in the toolbar filters rows by sampler name, case-insensitive
- A matching request is shown with its transaction above it; a transaction that is closed stands
  for its request, so open it (▸) or tick Expand all to see the request itself
- The Σ Total row is the whole run's: it shows while the search names it or is empty

### Group by

- **Transaction** (the default): the table is a tree, each transaction's requests under it
- **Assert status**: FAIL, WARN, PASS, then the rows no rule judges
- **Apdex rating**: Excellent down to Unacceptable, then the rows with no rating
- A group's header counts its rows; it never sums or averages their numbers

### Column Visibility

- Click **Columns** to open the list of the 14 columns, all ticked by default
- **Untick** a column: it disappears from the header and every row; tick it again to bring it back
  where it was

### Column Order and Width

- **Drag a header** onto another to reorder the columns; the order is remembered for this report
- **Drag a header's right edge** to resize that column; **double-click** the edge to fit it to its
  contents. Widths are remembered for this report, and **Reset Widths** (shown once a width is set) returns every column
  to its automatic width
- **With the keyboard:** on a header, **Alt** with **←** and **→** moves its column, and **Alt+Shift** with them makes it
  narrower or wider, as in JMeter's own tables

### Row Hiding

- Each data row has an **× (hide) button** at the right of the Sampler cell, shown on hover
- Click × → the row and anything open under it (its chart panel, the rules judging it) leave the table
- **"Show N hidden"** in the toolbar brings back what × hid and nothing else; the search keeps its
  rows. A request comes back under its transaction, closed or open as that transaction is
- Hiding a transaction hides the rows inside it too, and they stay hidden until "Show N hidden",
  whatever Expand all, the switch and the search do

### CSV Export

- **CSV** in the toolbar downloads `sampler-statistics.csv` with the rows and columns shown, in the
  order shown (FR-066): what the search, × and Columns left, the numbers as the table writes them.
  Until 4.6.0 it exported every sampler and four columns the table does not show (Std Dev, Sent B/s,
  Avg Connect, Avg Latency); the CI/CD JSON still carries every sampler's numbers

## Click-to-Expand Detail View

![Sampler Detail Expanded](images/11-samplers-detail.png)

Click any sampler row to expand an inline detail panel:

### Expand/Collapse

- **Click row** → detail panel appears below the row
- **Chevron** changes from ▼ (grey) to ▲ (blue)
- **Click row again** → panel collapses, chevron reverts
- **With the keyboard:** Tab to the first row's ▼, **↑** and **↓** go from row to row, **Enter** opens and closes the panel.
  A name the column cuts is shown whole while the keyboard is on its ▼

### Chart Slots

The detail panel has **3 chart slots** by default:

| Slot | Default Chart | Description |
|------|---------------|-------------|
| 1 | Response Time Distribution | Histogram of response time bins |
| 2 | Response Time Over Time | Line chart for this sampler only |
| 3 | Bytes (Received / Sent) | Received and sent bytes over time |

On a k6 run the third slot is **HTTP Timing Parts Over Time** instead: k6 measures no bytes per request.

### Chart Slot Controls

- **Dropdown selector** on each slot — change the chart type:
  - Response Time Distribution (histogram)
  - Response Time Over Time
  - Bytes (Received / Sent)
  - Throughput Over Time
  - Error Rate Over Time
  - Connect Time & Latency
  - Percentiles Over Time (P50/P90/P95/P99)
  - HTTP Timing Parts Over Time, on a run another tool recorded with its timing parts (k6): blocked, connecting,
    TLS, sending, waiting and receiving, each the mean over the requests that ended in that second, at the
    report's own time buckets (spec 002)
- A chart's tooltip writes its values in the chart's unit: a time (`320 ms`, `1.20 s`), a rate (`0.13/s`) or a percent
  (`12.5%`), these two with at most two decimals and never `0` when they are not zero
- A k6 threshold on the request's duration (`p(95)<=600` on Login) is a dashed line at its limit on the
  Response Time and Percentiles charts, labelled `k6 threshold: p(95)<=600`. It is k6's, judged by k6: not an
  assert, and not draggable
- **"+ Add Chart"** button in the table toolbar, shown while a row is expanded — adds a 4th slot,
  starting as Throughput Over Time (max 4)
- **"× Remove Chart"** button, shown while there are 4 slots — removes the 4th (min 3)
- Changes apply to **all currently expanded rows** (global sync)
- The charts chosen are remembered for this report, in this browser

The chart panel and the [judging-rules row](#assert-badges-on-the-row) are separate: either can be
open without the other, and both follow their sampler when the table is sorted or filtered.

## Transaction Controller Hierarchy

When the test has Transaction Controllers (parent/child sampler hierarchy):

### Default Behavior

- Only **transactions** and **samplers a listener in the test plan received on their own** are shown;
  a name that runs both on its own and inside a transaction is shown, its row counting every run of it
- Child samplers are hidden from the table, filter bar, charts and the Errors tab's tables
- This matches an Aggregate Report in the test plan
- **No double-counting:** Parents aggregate their children
- A parent that came from a Transaction Controller carries a ▶ icon before its name

### Show Transaction Details

- A **"Show transaction details"** checkbox appears in the filter bar's Samplers row, after All /
  None, when the run has transactions. It is the one switch for every tab: the charts, the chips and
  the Errors tab's sampler filter follow it too
- The table's **Expand all** and **Collapse all** are the same switch: they open or close every
  transaction and tick or untick the checkbox. A transaction's own **▸** opens that one transaction in
  the table only, leaving the switch, the chips and the charts as they are
- **Default:** OFF (children hidden); the choice is remembered for every report opened in the browser
- **Ticked:**
  - Child samplers appear under their own transaction, a level deeper each time, in the order the
    run first saw them; a sort orders each transaction's rows among themselves
  - Children show full statistics and expand to their own charts like any row
  - Children also appear in the filter bar with checkboxes, in the same order
  - A search shows a matching request with its transaction above it
- **Unticked:**
  - Children hidden again
  - Σ Total values unchanged (never double-counted)

### Detection

The hierarchy comes from the result tree the listener receives, never from sampler names: a
sample's sub-results are its children — a Transaction Controller's parent sample, and also embedded
resources and redirect hops. Only a parent that came from a Transaction Controller gets the ▶ icon.
A report generated from a JTL with `jmeter -g` rebuilds that tree from the file, so both reports count
the same totals. The row of a transaction with **Generate parent sample** is written first and its requests right after
it, on its thread. Where a file does not show which transactions had it, a note under the summary says for how many.
Embedded resources and redirect hops come right after their request, named after it (`Login-0`,
`Login-1`), with times inside the request's own. JMeter leaves those names out when
`subresults.disable_renaming=true` is set; `-g` then lists each as a sampler of its own and counts it.

> **From 5.2.1 or earlier:** a `-g` report counted the embedded resources and redirect hops outside a
> transaction as samples of the run, where the report made during the run did not. It now counts what JMeter's
> Aggregate Report in the test plan counts, so on such a run its totals, error rate and run id move, a rule on
> the whole run can turn, and a baseline is read the same way.
