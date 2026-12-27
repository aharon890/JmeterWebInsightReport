# Run data fixtures (spec 001)

Committed inputs for the report's tool-neutral path: k6 runs read by `build-report --from k6`, and later run data
files written by hand. No load tool except JMeter runs in the suites (constitution III), so every k6 fixture is
committed data. Each one also carries a JMeter-format copy of its samples, so R07 holds it to JMeter's Aggregate
Report exactly as it holds a JMeter fixture.

| Id | What | Inputs | JMeter-format copy |
|---|---|---|---|
| K1 | Every shape a k6 run writes: a nested group, a 500, a refused connection (status 0), `http.batch`, a redirect, a second pass of a group, an unnamed request, setup and teardown, passing and failing checks, passing and failing thresholds, and one group pass cut off by the test's end | `results.csv.gz`, `summary.json` | `results.jtl`, `in-test-plan.jtl` |
| K2 | petstore-checkout SMOKE, recorded with perf hub's two k6 settings, at the smallest load and on the owner's yes. A report fixture since spec 002: 50 thresholds, one failed (Login `p(95)<=600` at 779.72 ms), and the HTTP timing parts of 12 requests | `results.csv.gz`, `summary.json` | `results.jtl`, `in-test-plan.jtl` |
| S1 | The goldens' `plain.jtl` as run data under a k6 run record: the same samples another tool's producer would write. Golden G13 builds it with `build-report` over G10's inputs and holds it to G10 (spec 001, US1) | `k6-run-data.jsonl` | `../../goldens/plain.jtl` |
| D1 | A run of an imaginary tool, `demo`, written by hand from `docs/Tutorial/18-Run-Data.md` alone: a transaction of two requests passed twice (one `Pay` fails), two standalone requests, checks, a threshold and a counter (US4) | `run-data.jsonl` | `results.jtl`, `in-test-plan.jtl`, written by hand |
| K3 | An older k6 file: whole-second times and no vu/iter (perf hub run #66, petstore-browse SMOKE). It gives request rows only | `results.csv.gz`, `summary.json` | `results.jtl`, `in-test-plan.jtl` |

## How they were made

- **S1** is `jmeter -g plain.jtl -Jwebinsight.report.rundata=true`'s run data with its run record's tool set
  to k6 2.4.0, uncompressed.

- **K1** is recorded in perf hub's k6 image against local stub servers. No test bed is involved.

  ```bash
  MSYS_NO_PATHCONV=1 docker run --rm -v "<abs>/K1/record:/w" -v "<abs>/K1:/out" --entrypoint bash \
      perf-hub-k6:2.4.0 /w/record.sh
  ```

  k6 exits 99, because a threshold fails on purpose.
- **The JMeter-format copies** are written by `tools/k6_to_jtl.py`, the converter from perf hub's research. It matched
  JMeter's Aggregate Report in 198 of 198 referee checks. It is kept only to write these copies: an independent
  translation that the report's own k6 adapter must agree with.

  ```bash
  python -I tools/k6_to_jtl.py K1/results.csv.gz K1/results.jtl K1/in-test-plan.jtl
  ```

  `results.jtl` holds every row (the referee's per-request reference), and `in-test-plan.jtl` the top-level rows (its
  whole-run reference, what a listener in the plan receives).

## The pre-change baseline

`jmeter-web-insight-report/src/test/resources/rundata/baseline-4.4.1/` holds the report data both JMeter paths built
before spec 001: twelve inputs, including the listener with response bodies, sub-results and a transaction.
`PreChangeBaselineTest` holds every later build to them. Re-write them only for a change that is meant to move JMeter
users' numbers, which spec 001 is not, and read the difference line by line: so far only the Apdex moved. `-am` builds
the core of this tree too; without it Maven takes the last one installed on the computer:

```bash
mvn -q test -pl jmeter-web-insight-report -am -Dtest=PreChangeBaselineTest -Dsurefire.failIfNoSpecifiedTests=false \
    -Dwir.baseline.write=true
```
