# Summary Tab

The default view when opening the report. Provides at-a-glance test metrics.

## Quality gate strip

When the run declared a gate, the Summary tab opens with it: the verdict, its make-up as counts
that add up to the number of rules declared, and the three worst entries — a breach with the rule
id, the measured number **and the limit that rejected it**, or a rule that could not run with the
reason it could not.

The actual-versus-limit is the point: a one-word verdict says something is wrong and leaves you
to find out what. **Open Asserts →** leads to the full table. See [Asserts](12-Asserts-Tab.md).

The counts and the worst entries are the gated run's — the rules this report shipped with and the
verdicts the run gave them — and a draft never moves them: when the page's rule edits would change
the file a Download writes, the strip adds one line, **Draft differs — see Asserts**, and leaves
judging the draft to that tab.

The mini badges beside *95% Line, whole run* and *99% Line, whole run* are the verdict on the figure beside
them: the worst verdict of the rules on the whole run (`scope: "overall"`) that judge that metric. A rule
on a sampler never moves them, so a PASS there, or no badge, does not mean every sampler passed: look at
the strip above and at the badges on the Samplers tab. A metric no whole-run rule judges gets no badge —
nothing judged it, so nothing is claimed — and neither does one whose every such rule decided nothing. The
badges are the gated run's and do not follow a draft.

## Server card

When the run declares server asserts, a second card sits under the strip, in the same shape: the
server verdict (as the header chip says it), one line counting every server assert in the
console's words — `12 server asserts: 4 passed, 1 warned, 1 failed, 5 not judged, 1 disabled` —
the three server asserts that most need looking at with actual against limit, and **Open Server →**.
The card names no component in its counts; the Server tab's component cards do. On the interim
report and over a refused payload it says NOT JUDGED, and a sentence says which. See
[Server tab](13-Server-Tab.md).

## Metric Cards

![Summary Cards](images/03-summary-cards.png)

### Row 1 — Primary Metrics (always visible)

| Card | Value | Behavior |
|------|-------|----------|
| **Total Samples** | Integer count of all requests | Whole number, no thousands separator (6654), as JMeter writes it |
| **Error Rate** | Percentage of failed requests | Card background turns red when errors > 0 |
| **Duration** | Test execution time | Human-readable: "150ms" under a second, "32.6s" under a minute, then "2m 11s", "1h 5m 30s" |
| **Max Threads** | Peak concurrent threads | Maximum active thread count during test, every [engine of a distributed run](../FEATURES.md#distributed-testing) together. N/A, with a note under the cards, when the run has several engines that the data does not tell apart |

Total Samples and Error Rate count the whole run per sample, as JMeter's Aggregate Report in the
test plan counts its TOTAL: a Transaction Controller's children are inside it, so they are left out,
and a name that also runs inside a transaction counts its runs on its own.

### Row 2 — Statistical Metrics (visible when data available)

| Card | Value | Behavior |
|------|-------|----------|
| **95% Line, whole run** | The 95th percentile of every sample, all samplers together (not an average of per-sampler P95s) | Shows an assert mini-badge (PASS/WARN/FAIL) when a whole-run rule judges p95 |
| **99% Line, whole run** | The 99th percentile of every sample, all samplers together | Shows an assert mini-badge when a whole-run rule judges p99 |
| **Throughput** | Overall requests per second | Up to 2 decimals (e.g., "49.8/s", "54.32/s") |
| **Apdex Score** | The overall Apdex | Coloured by band — see [Apdex Card](#apdex-card) below |

### Apdex Card

![Apdex Card](images/03b-apdex-card.png)

Displays the overall Apdex (Application Performance Index) score:

- **Score range:** 0 to 1, shown with three decimals, as JMeter's HTML report writes it (e.g., `0.900`, `0.948`)
- **T and F** under the score: the two limits it was counted against, e.g. `T 500 ms, F 1500 ms`. Hover the card
  for what they are
- **Color coding:**
  - Excellent (> 0.94) — green
  - Good (0.85–0.94) — blue
  - Fair (0.70–0.85) — amber
  - Poor (0.50–0.70) — orange
  - Unacceptable (≤ 0.50) — red
- **Setting them:** they are JMeter's own, the ones its HTML report uses:
  `-Jjmeter.reportgenerator.apdex_satisfied_threshold` (T, default 500 ms) and
  `-Jjmeter.reportgenerator.apdex_tolerated_threshold` (F, default 1500 ms). `-Jwebinsight.apdex.threshold` sets T
  for this report alone. A T above F is ignored, with a warning on the console (on a listener run, in `jmeter.log`)
- **Calculation:** `Apdex = (Satisfied + Tolerating/2) / Total` where Satisfied = a successful
  sample at or under T, Tolerating = a successful sample over T and at or under F; a failed sample
  is frustrated whatever its time
- **What it counts:** every row of the results file, as JMeter's HTML report does. The other cards count a transaction
  with **Generate parent sample** ticked once, with its requests inside it; the Apdex counts the transaction and each
  of its requests. On such a run a sentence above the cards says so and gives the number, e.g. *The Apdex also counts
  the requests inside a transaction or another request, as JMeter's HTML report does: 23 samples.*

## Response Time Over Time Chart

A line chart showing response time trends per sampler during the test.

**Default metric:** Average response time (configurable via the Metric toggle in the filter bar).

**Controls:**
- **Fullscreen** — button expands chart to full viewport; **Exit Fullscreen** returns it
- **Chart legend** — click a sampler name to hide/show its line
- **Zoom** — scroll the mouse wheel over the chart
- **Pan** — click-drag while zoomed
- **Time range slider** — draggable slider at bottom of chart
- **PNG/SVG export** — the two icons in the chart toolbox (top-right)
- **+ Assert from chart** — and the rule lines drawn on it, as on the Timeline tab's response
  time chart (see [Timeline](03-Timeline-Tab.md#threshold-lines-are-rules))

**Max Active Threads overlay:** A dashed line showing the most threads running in each window, all
thread groups and engines together (right Y-axis), as the Max Threads tile counts them; above 1 s a window takes
its seconds' maximum. JMeter's Active Threads Over Time draws one line per thread group, each its mean
over the window — it has no all-groups line, so this one is named for what it shows.

## Top 5 Slowest Samplers (by 95% Line)

A ranked list of the 5 samplers with the highest 95% Line.

Each row shows:
- **Rank** — number 1-5
- **Sampler name** — the request label
- **95% Line** — "95% Line: 1234 ms"
- **Average** — "average: 567 ms"
- **Error rate** — shown only when errors > 0 (e.g., "4.05% errors")

The list ranks top-level samplers: a Transaction Controller's children are left out.

**CSV download:** Click the ↓ icon to download as `top5-slowest-samplers.csv`. The file adds
99% Line (ms), # Samples and Error % columns, and ranks every sampler, Transaction Controller children
included — so on a run with Transaction Controllers it can name samplers the list above does not.

## Copy Summary

![Copy Summary Button](images/05b-copy-summary-btn.png)

The **"Copy Summary"** button copies the metric cards and the Top 5 Slowest list to the clipboard as HTML tables, suitable for pasting into:
- Confluence pages
- SharePoint documents
- Email reports

**"Copy Verdict"**, beside it, copies the verdict as a few plain-text lines for a chat or an email — the test name and the time the header shows, the client verdict in the header badge's word with the gate strip's counts (the word alone when the page could not load its rules, "Asserts: none declared" when the run declared none), the server chip's verdict when server asserts are declared, "Draft differs — see Asserts" when the strip says so, and the report's file name — read from what the page shows and never judged again.
