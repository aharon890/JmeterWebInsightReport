#!/usr/bin/env node
// A planted fault for R09 (test-plans/scripts/check-display-against-jmeter.sh): a copy of a report page with one thing wrong, so
// the display check and the JMeter comparison are shown to fail on it before they are believed when they pass
// (M-WIR-DISPLAY-02).
//
//   node plant.mjs <fault> <report.html> <out.html>
//
// Faults:
//   granularity-has-no-effect   no effect: the Granularity selector changes nothing, every view stays at 1 s
//                               (report.js changeGranularity keeps the granularity it had)
//   windows-half-as-wide        a wrong time step: a view above 1 s puts its points every G/2, each over half a window
//                               (report.js aggregateTimeSeries keys a second by G/2)
//   codes-tooltip-whole-numbers a wrong number format: the Response Codes tooltip rounds its rate per second to a whole
//                               number (report.js plainTooltipValue); at 1 s every rate is one, so only a wider view shows it
//   seconds-a-second-late       a wrong time step in the data: every second of chartData one second late, the values
//                               kept (chartData.timestamps + 1000). The page draws what chartData says, so only the
//                               comparison with JMeter can see it
// A page plant replaces one line of the inlined report.js, which must occur exactly once. Exit 0 written, 2 could not.
import fs from 'node:fs';

const PAGE_PLANTS = {
  'granularity-has-no-effect': ['chartGranularity = parseInt(value, 10) || 1000;', 'chartGranularity = chartGranularity || 1000;'],
  'windows-half-as-wide': ['var key = Math.floor(timestamps[i] / granularityMs) * granularityMs;',
    'var key = Math.floor(timestamps[i] / (granularityMs / 2)) * (granularityMs / 2);'],
  'codes-tooltip-whole-numbers': ["if (typeof v === 'number') return isFinite(v) ? String(v) : '-';",
    "if (typeof v === 'number') return isFinite(v) ? String(Math.round(v)) : '-';"],
};

const [fault, input, output] = process.argv.slice(2);
const fail = message => { console.error('plant: ' + message); process.exit(2); };
if (!fault || !input || !output) fail('usage: node plant.mjs <fault> <report.html> <out.html>');
let html;
try { html = fs.readFileSync(input, 'utf8'); } catch (e) { fail('cannot read ' + input + ': ' + e.message); }

if (PAGE_PLANTS[fault]) {
  const [anchor, replacement] = PAGE_PLANTS[fault];
  const count = html.split(anchor).length - 1;
  if (count !== 1) fail(`${fault}: the line to plant occurs ${count} times in ${input}, not once: ${anchor}`);
  html = html.replace(anchor, () => replacement);
} else if (fault === 'seconds-a-second-late') {
  // Inline chartData, as the template writes it: var chartData = "<the JSON as a JS string literal>";
  const marker = 'var chartData = ';
  const at = html.indexOf(marker);
  if (at < 0 || html.indexOf(marker, at + 1) >= 0) fail('seconds-a-second-late: not one inline chartData in ' + input);
  const from = at + marker.length, to = html.indexOf(';\n', from);
  let literal = JSON.parse(html.slice(from, to));
  const asString = typeof literal === 'string';
  const data = asString ? JSON.parse(literal) : literal;
  if (!Array.isArray(data.timestamps) || data.timestamps.length === 0) fail('seconds-a-second-late: chartData has no timestamps');
  data.timestamps = data.timestamps.map(t => t + 1000);
  literal = asString ? JSON.stringify(JSON.stringify(data)) : JSON.stringify(data);
  // The page parses it with JSON.parse; keep "</" out of a script element as the template does.
  html = html.slice(0, from) + literal.replace(/<\//g, '<\\/') + html.slice(to);
} else {
  fail('unknown fault ' + fault + ' (known: ' + [...Object.keys(PAGE_PLANTS), 'seconds-a-second-late'].join(', ') + ')');
}
fs.writeFileSync(output, html);
console.log(`plant: ${fault} -> ${output}`);
