# Filter Bar

A persistent control bar below the tabs that affects the charts and the tables on every tab. It is hidden
on the Server tab, whose charts and board it does not affect. On a k6 run's k6 tab only its Samplers row
shows: the request ticks narrow that tab's sections, and the chart controls and time range narrow no k6
number.

![Filter Bar](images/06-filter-bar.png)

## Collapsible Rows

The filter bar has 3 rows, each independently collapsible:

| Row | Contents | Default |
|-----|----------|---------|
| **Row 1** | Palette, Line thickness, Metric toggle, Granularity | Visible |
| **Row 2** | Time Range display, Timer/Clock toggle, Presets | Visible |
| **Row 3** | Sampler checkboxes, All/None buttons, color dots | Visible |

**Toggle visibility:** Click **"Filters ▾"** in the tab navigation → dropdown with 3 checkboxes (*Palette / Line / Metric*, *Time Range / Presets*, *Samplers*). Uncheck a row to hide it. Hiding a row does NOT reset its settings — all filters remain active.

**Persistence:** the rows shown are remembered in localStorage, for every report opened in the browser.

![Filter Menu Expanded](images/06b-filter-menu-expanded.png)

## Row 1: Palette / Line / Metric / Granularity

### Palette Selection

Three built-in color palettes for chart lines:

| Palette | Description | Default |
|---------|-------------|---------|
| **Default** | Standard ECharts palette (blue, green, gold, red, ...) | Yes |
| **Okabe-Ito** | Colorblind-friendly (deuteranopia/protanopia safe) | No |
| **High Contrast** | Maximum visual separation between series | No |

**Behavior:** Click a button → all chart lines update to the new palette colors. Sampler color dots in the filter bar also update, and any per-sampler colour override is cleared. A colour too pale for the theme that is on is drawn in a darker (light mode) or lighter (dark mode) shade of it: see [Color Palettes](09-Dark-Mode-Accessibility.md#color-palettes). Remembered for every report opened in the browser.

![Palette Toggle](images/06c-palette-toggle.png)

### Line Thickness

| Option | Width | Default |
|--------|-------|---------|
| **Thin** | 1px | No |
| **Medium** | 2px | Yes |
| **Thick** | 3px | No |

**Behavior:** Click a button → all chart line widths update. Remembered for every report opened in the browser.

### Metric Toggle

| Option | Data Shown | Default |
|--------|------------|---------|
| **Average** | Average response time | Yes |
| **P50** | 50th percentile (median) | No |
| **P90** | 90th percentile | No |
| **P95** | 95th percentile | No |
| **P99** | 99th percentile | No |
| **Max** | Maximum response time | No |

**Behavior:** Affects the Response Time Over Time chart on both Summary and Timeline tabs — and which rules draw their threshold lines there — and the Compare tab's Response Time Comparison. Other charts (Throughput, Error Rate, etc.) are unaffected.

![Metric Toggle](images/06d-metric-toggle.png)

### Granularity

Dropdown controlling time-series aggregation level:

| Option | Bucket Size |
|--------|-------------|
| **1s** | Raw 1-second data |
| **5s** | 5-second buckets |
| **10s** | 10-second buckets |
| **30s** | 30-second buckets |
| **1min** | 1-minute buckets |
| **5min** | 5-minute buckets |
| **10min** | 10-minute buckets |

Each bucket holds a sample-weighted average for response times, percentiles and error rates, the
bucket's rate for throughput and bytes, and the maximum for Max.

**Default:** Auto-detected from the test duration:

| Test duration | Default granularity |
|---------------|---------------------|
| Up to 5 minutes | 1s |
| Over 5 minutes | 10s |
| Over 15 minutes | 30s |
| Over 30 minutes | 1min |
| Over 1 hour | 5min |
| Over 2 hours | 10min |

![Granularity](images/06e-granularity.png)

**Behavior:** Changing granularity instantly re-renders the time-series charts. Underlying data stays at 1-second resolution — only the display aggregation changes. Does NOT affect the Samplers table values, the heatmap, the percentile bars or the Compare tab's
charts, which always draw 1-second data.

## Row 2: Time Range / Presets

### Time Range Display

![Time Range & Presets](images/06g-time-presets.png)

- **Start/End inputs** — read-only, show the current visible time range as date and wall-clock time
- **Syncs with chart zoom** — when you zoom into a chart, these update, and every chart over time shows this part of the
  run, one drawn later included. Changing a filter, the granularity or the colours keeps it. At a granularity above 1s
  the chart you turn yourself shows exactly what you turned it to, and the others and these inputs show the whole buckets
  around the part: 10:00:20 to 10:01:10 at 1min is 10:00:00 to 10:02:00. So they can begin or end a bucket or two away from
  the chart you turn. A part inside the run's last bucket is shown with the bucket before it. Back at 1s it is 10:00:20 to
  10:01:10 again. If you zoomed on one chart and then on another, it can begin and end up to two buckets inside what the
  second one showed. The heatmap and the Compare tab's charts are drawn by the second and show the part itself
- **Reset button** — restores all charts to full time range

### Timer/Clock Toggle

- **Default:** Wall-clock time (e.g., "14:30:50"), clock icon
- **Click toggle** → switches to elapsed time (e.g., "1:20:15"), stopwatch icon
- **Click again** → back to wall-clock
- Affects the X-axis labels of the charts with a time axis, the heatmap included

### Filter Presets

Save and restore complete filter configurations:

| Action | Behavior |
|--------|----------|
| **Save** | Asks for a name, then saves: sampler visibility, metric, palette, line thickness, the Samplers table's hidden columns |
| **Load** | Select from dropdown → all saved settings restored |
| **Delete** | Select preset → click Delete → removed |
| **Default** | Always-present option that restores what a preset saves to its defaults: every regular sampler checked (Σ Total, utility samplers and samplers with no samples unchecked), Average, the Default palette (custom sampler colours cleared), Medium lines, and every Samplers table column shown. Granularity, chart zoom, the Timer/Clock mode and which filter rows are shown are left as they are |

A preset names this run's samplers and columns, so it is kept with this report, in this browser: another report has its own
list, and a rebuild of the same run has the same one. Up to 5.2.1 the presets were one list for every report (localStorage
key `wir_filterPresets`); a newer report does not take that list over, and a report made by 5.2.1 or earlier still shows it.
See [What a browser remembers](../FEATURES.md#what-a-browser-remembers).

## Row 3: Samplers

### Sampler Checkboxes

![Sampler Checkboxes](images/06f-sampler-checkboxes.png)

- One checkbox per sampler, labeled with the sampler name; transaction children follow their
  transaction, indented a step per level, and are listed only while **Show transaction details**
  (after All / None) is ticked. That checkbox shows only on a run with transactions, and the charts,
  the Errors tab's sampler filter and the Samplers table follow it on every tab
- **Default:** All regular samplers checked. Σ Total unchecked. Utility samplers (JSR223*, Debug*, BeanShell*, names starting `__`) and samplers with no samples unchecked.
- **Uncheck** a sampler → its data disappears from:
  - The charts on the Summary, Timeline and Compare tabs (line removed), along with the
    threshold lines of the rules about it
  - Error tab charts (errors hidden)
  - Every table (spec 002): its rows leave the Samplers table, both Errors tables, the Compare table, the
    Asserts tab's rules on that one sampler, and the k6 tab's thresholds, timings, checks and groups.
    The CSV of a table leaves them out too
- What belongs to no single sampler stays: the Σ Total row, a whole-run rule or threshold, the header
  cards and the k6 counters
- While **Show transaction details** is off, a request inside a transaction follows its transaction's
  checkbox, as its row stands for it there (the Errors charts' rule)
- A sampler the bar unchecks **by default** (a utility sampler, or one with no samples) still shows in the
  tables, as JMeter's Aggregate Report lists every sampler; unchecking it keeps it off the charts
- A sampler only the baseline ran (a REMOVED row on the Compare tab) has no checkbox, so it stays
- The checkboxes are one choice for the page: set on one tab, they hold on the next
- **Re-check** → everything restored

### With the keyboard

The whole list is one stop of the Tab key, however many samplers there are. **←** and **→** go from checkbox to colour dot
to the next checkbox, **Home** and **End** to the first and the last. **Space** checks and unchecks; **Enter** on a dot opens
the colour picker, whose colours the arrow keys go over, and **Esc** closes it. A long name is shown whole while the
keyboard is on it.

### All / None Buttons

- **All** — checks every checkbox
- **None** — unchecks every checkbox

### Σ Total Checkbox

- The first, bold entry in the list
- **Default:** Unchecked (Total not shown)
- **Check:** Adds a virtual aggregate row to the Samplers table and a thicker, dashed total
  line to charts; on the Compare tab that line is solid for the current run and dashed for the baseline,
  and follows the Metric toggle like the per-sampler lines
- Values: see *Σ Total Row* on the [Samplers tab](04-Samplers-Tab.md). The chart line counts the same
  samples per second: every top-level sampler pooled, a transaction once with its requests inside it, so
  the throughput line adds up to the Total Samples tile, and a percentile line is the percentile of the
  second's samples, not a mean of the samplers' percentiles

### Per-Sampler Color Override

- Each sampler has a **color dot** next to its name
- **Click the dot** → color picker popup opens:
  - Grid of swatches from all palettes, the current colour marked
  - Native `<input type="color">` (**Custom...**) for any other colour
- **Select a color** → dot updates, chart line color updates
- **Persistence:** Custom colors are remembered for this report, in this browser; choosing a palette clears them
- The Server tab opens the same picker from its **Line colour** dot, for the first line of every
  server chart (see [Server tab](13-Server-Tab.md#the-header-and-filters)), and from the dot on each
  entry of a chart's legend, for that instance; choosing a palette clears those too
