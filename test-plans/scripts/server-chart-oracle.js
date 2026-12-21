'use strict';
/*
 * What the Server tab's "Value over time" chart must draw, worked out from the server data's own CSV, the annotations
 * file and the results file, and nothing the report wrote: not report.js, not the payload wir-collect made, not the
 * chart data (M-WIR-DISPLAY-02). Read by test-plans/playwright/tests/server-chart-values.spec.ts.
 *
 * The rules, each from the docs:
 *   - the window is the results file's first sample to its last sample's end (13-Server-Tab.md, Limits: "The window is
 *     the JTL's first to last sample"); a CSV row more than one step outside it is dropped (the CSV backend: "Rows
 *     more than one step outside the run window are dropped"); a row whose time has no zone fails its whole series
 *     ("a time with no zone is refused, never guessed"; "A bad row fails only the series it belongs to"), and so does
 *     a row with more cells than the header ("a row with more cells than the header (an unquoted 90,9) ... refused by
 *     line"); a series none of whose rows is inside the window draws nothing; an empty,
 *     NaN or infinite value is a gap, not a point ("empty, NaN and +Inf/-Inf/Infinity are a gap, not zero");
 *   - the step is the collection's, one for every series, when none is given: each instance's most common gap between
 *     consecutive rows inside the window, taken when at least two gaps are equal and it is at least half the gaps;
 *     within a series the finest of its instances, then the widest over the series the asserts read (decision 12,
 *     spec 007 FR-003, 5.9); a series too sparse to measure sets nothing;
 *   - at the collection step, the default, the chart draws every collected point, one line per instance, and draws a
 *     gap as a gap, not a straight line (13-Server-Tab.md, "Value over time"): here a [t, null] one step after the
 *     last point before a stretch of more than one step and a half with no point;
 *   - a coarser rung buckets the series: a max or min assert's bucket holds its extreme point, every other reducer's
 *     the average of its points (same section), and a bucket with no point is a gap; a bucket is drawn at its start;
 *   - at most 20 instances are drawn, and the page says how many more were not (Limits: "Up to 20 instances per
 *     series"); no instance here is over 4000 points, so none is thinned.
 *
 * Where a bucket starts is not written anywhere: the page counts buckets from the judged window's start (the
 * originMs argument). The spec passes it and says so; C-0169 asks whether it should be the rung's multiples, as the
 * Timeline (JMeter's TimeStampKeysSelector) and Grafana count them.
 */
const fs = require('fs');

function splitCsvLine(line) {
  const out = [];
  let cur = '', quoted = false;
  for (let i = 0; i < line.length; i++) {
    const ch = line[i];
    if (quoted) {
      if (ch === '"' && line[i + 1] === '"') { cur += '"'; i++; } else if (ch === '"') quoted = false; else cur += ch;
    } else if (ch === '"') quoted = true;
    else if (ch === ',') { out.push(cur); cur = ''; } else cur += ch;
  }
  out.push(cur);
  return out;
}

/** A time cell as epoch ms, or null when it names no zone (refused) or is not a time. */
function readTime(cell) {
  const s = cell.trim();
  if (/^\d+$/.test(s)) return Number(s);
  if (!/(Z|[+-]\d\d:?\d\d)$/i.test(s)) return null;
  const t = Date.parse(s);
  return Number.isFinite(t) ? t : null;
}

/** The long CSV: component -> metric -> { failed, instances: instance -> [[t, value], ...] by time }. */
function readServerCsv(file) {
  const lines = fs.readFileSync(file, 'utf8').replace(/^\uFEFF/, '').split(/\r?\n/).filter((l) => l.trim() !== '');
  const head = splitCsvLine(lines[0]).map((h) => h.trim());
  const col = (n) => head.indexOf(n);
  const [ti, ci, mi, ii, vi] = ['time', 'component', 'metric', 'instance', 'value'].map(col);
  const series = new Map();
  for (const line of lines.slice(1)) {
    const c = splitCsvLine(line);
    const key = c[ci].trim() + '\u0000' + c[mi].trim();
    if (!series.has(key)) series.set(key, { failed: false, instances: new Map() });
    const s = series.get(key);
    const t = readTime(c[ti]);
    // A row with more cells than the header (an unquoted "90,9") is refused, failing its series, as a zone-less time is
    if (t === null || c.length > head.length) { s.failed = true; continue; }
    const instance = ii >= 0 ? (c[ii] || '').trim() : '';
    if (!s.instances.has(instance)) s.instances.set(instance, []);
    const raw = (c[vi] || '').trim();
    const v = raw === '' ? NaN : Number(raw);
    s.instances.get(instance).push([t, Number.isFinite(v) ? v : null]);
  }
  for (const s of series.values()) for (const pts of s.instances.values()) pts.sort((a, b) => a[0] - b[0]);
  return {
    get(component, metric) { return series.get(component + '\u0000' + metric) || null; },
  };
}

/** The results file's window: its first sample's start to its last sample's end (timeStamp is the start). */
function runWindow(jtl) {
  const lines = fs.readFileSync(jtl, 'utf8').split(/\r?\n/).filter(Boolean);
  const head = splitCsvLine(lines[0]);
  const ts = head.indexOf('timeStamp'), el = head.indexOf('elapsed');
  let start = Infinity, end = -Infinity;
  for (const line of lines.slice(1)) {
    const c = splitCsvLine(line);
    const t = Number(c[ts]), e = Number(c[el]);
    if (!Number.isFinite(t)) continue;
    start = Math.min(start, t);
    end = Math.max(end, t + e);
  }
  return { start, end };
}

/** An instance's spacing: its most common gap, when at least two gaps are equal and it is at least half of them. */
function spacingOf(points) {
  const gaps = new Map();
  let n = 0;
  for (let i = 1; i < points.length; i++) {
    const g = points[i][0] - points[i - 1][0];
    if (g <= 0) continue;
    gaps.set(g, (gaps.get(g) || 0) + 1);
    n++;
  }
  let best = null, count = 0;
  for (const [g, c] of gaps) if (c > count || (c === count && g < best)) { best = g; count = c; }
  return count >= 2 && count * 2 >= n ? best : null;
}

/** A series' spacing: the finest of its instances', over the rows inside the window with a value; null when none measures. */
function seriesSpacing(series, window) {
  let step = null;
  for (const pts of series.instances.values()) {
    const s = spacingOf(pts.filter((p) => p[1] !== null && p[0] >= window.start && p[0] <= window.end));
    if (s !== null && (step === null || s < step)) step = s;
  }
  return step;
}

/** The collection's step: the one given, else the widest spacing over the series the asserts read. */
function collectionStep(seriesList, window, givenMs) {
  if (givenMs) return givenMs;
  let step = null;
  for (const s of seriesList) {
    if (!s || s.failed) continue;
    const g = seriesSpacing(s, window);
    if (g !== null && (step === null || g > step)) step = g;
  }
  return step;
}

/** The points of one instance the page holds: inside the window give or take one step, with a value. */
function collected(points, window, stepMs) {
  return points.filter((p) => p[1] !== null && p[0] >= window.start - stepMs && p[0] <= window.end + stepMs);
}

/** The drawing mode the docs give a reducer: the extreme point for max and min, the average for every other. */
function modeOf(reduceKind) {
  return reduceKind === 'max' || reduceKind === 'min' ? reduceKind : 'avg';
}

/**
 * What one instance's line must hold: at granularityMs 0 every point with a gap marker one step after a point
 * followed by more than 1.5 steps of nothing; above it one point per bucket of granularityMs counted from originMs,
 * reduced by mode, with a gap marker at the start of the first empty bucket after a drawn one.
 */
function expectedLine(points, stepMs, granularityMs, mode, originMs) {
  const out = [];
  if (!granularityMs) {
    points.forEach((p, i) => {
      out.push([p[0], p[1]]);
      if (i < points.length - 1 && points[i + 1][0] - p[0] > 1.5 * stepMs) out.push([p[0] + stepMs, null]);
    });
    return out;
  }
  const buckets = new Map();
  for (const [t, v] of points) {
    const b = originMs + Math.floor((t - originMs) / granularityMs) * granularityMs;
    if (!buckets.has(b)) buckets.set(b, []);
    buckets.get(b).push(v);
  }
  const starts = [...buckets.keys()].sort((a, b) => a - b);
  starts.forEach((b, i) => {
    const vs = buckets.get(b);
    const value = mode === 'max' ? Math.max(...vs) : mode === 'min' ? Math.min(...vs) : vs.reduce((a, x) => a + x, 0) / vs.length;
    out.push([b, value]);
    if (i < starts.length - 1 && starts[i + 1] > b + granularityMs) out.push([b + granularityMs, null]);
  });
  return out;
}

/** The rungs the selector offers: the ladder's, above the step and shorter than the judged window. */
function rungsFor(stepMs, window) {
  return [1000, 5000, 10000, 30000, 60000, 300000, 600000].filter((g) => g > stepMs && g < window.end - window.start);
}

module.exports = { readServerCsv, runWindow, collectionStep, seriesSpacing, collected, modeOf, expectedLine, rungsFor, spacingOf };
