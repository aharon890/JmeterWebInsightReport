# CMPH: a comparison with known answers

Two hand-made results files whose comparison is worked out by hand, so the Compare tab, Apply and the Notes
tab's What Changed are held to answers no part of the plugin computed. `generate-cmp-fixture.sh` with `CMP_ID=CMPH`
reads them with `jmeter -g` (no JMeter run) into `test-results/CMPH/`.

| File | What it is |
|---|---|
| `make-files.js` | writes `baseline.jtl` and `current.jtl`: 19 samplers, each one designed change. Change the design here and run `node make-files.js`; never edit the two files by hand |
| `baseline.jtl`, `current.jtl` | the two runs, JMeter's CSV format, one thread, 1024 bytes received and 512 sent a sample, the current run a day after the baseline |
| `expected.json` | the answers: each sampler's figures on both sides, its status under the documented defaults and under the fixture's five thresholds, every cell and change the Compare tab writes, the Σ Total row, what Apply gives under eight sets of thresholds, and What Changed's lines. `known` lists where the page differs from them, naming the candidate that reports it |

## The samplers

A sampler of 100 samples has six levels (min, median, P90, P95, P99, max) placed so that JMeter's percentile rule
reads each one off; the comment at the top of `make-files.js` gives the layout. Every limit is met exactly by one sampler
and passed just over by another, because a regression is a change **greater** than its threshold:

| Changes | Samplers |
|---|---|
| P95 (10 %) | up 10 % (OK), up 10.1 % (REGRESSION), down 10 % (an improvement in What Changed) |
| Error rate (2 points) | up 2 points (OK), up 2.04 and up 2.004 points (REGRESSION) |
| Mean (10 %) | up 10 % (OK), up 10.03 % (REGRESSION) |
| P99 (10 %) | up 10 % (OK), up 10.3 % (REGRESSION) |
| Throughput (10 % down) | 10/s to 9/s and 5.556/s to 5.0/s, both down 10 % (OK), down 10.7 % (REGRESSION) |
| Presence | `gone` (REMOVED, a regression), `new` (NEW, never one) |
| A baseline of 0 | `baseline of 0` (P95 0 to 5 ms: +100 %, a REGRESSION), `0 and 0` (no change) |
| Rounding | `rounded twice`: a mean of 100.495 ms and 19.950/s, where rounding twice reads otherwise than once |
| Control | `unchanged` |

## Who reads them

- `jmeter-report-core`'s `CompareKnownAnswersTest`: the Java comparison of the two files, figure by figure and status by
  status, under both sets of thresholds.
- `compare-known-answers.spec.ts`: the page, Apply and What Changed, against `expected.json`; and each check shown
  failing on a planted fault.
- `chart-values.spec.ts` (both Compare charts' series) and `whole-run-totals.spec.ts` (each tab's counts and the two
  runs' Σ Total rows), as for the other comparison fixtures.
- `run-family-fh-tests.sh` H11-H13: `baseline.jtl` found by itself in the output directory (the listener and `-g`), and
  eight baselines that cannot be read.
- R07 holds both runs to JMeter's Aggregate Report.

The answers were worked out by hand, and a second time by a separate script with its own reader (mission
M-WIR-BEHAVIOUR-03, 2026-12-21).
