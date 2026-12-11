# Feature Specification: What "no data" means, per server assert (`whenNoData`)

**Feature Branch**: `feat/009-when-no-data` (stacked on `feat/008-three-words-for-not-judged`)

**Created**: 2026-12-11

**Status**: built 2026-12-11, iteration 17 addition 1 of the workspace's one-convention plan, Part 2
(`tmp/project-convention/plan.md` in the jPlugins workbook, "Iteration 17"). The owner, 2026-12-11: "just return to
original plan, finish it, get it done" and "obviously, rigorous testing is required". The plan's recommended name is
used; a different name is a rename.

## Why

Some server asserts are about something that should not happen: "the errors counter stays at zero", "no request is
rejected". When the thing never happened, many exporters publish no series at all, and the assert reads NO DATA: it
decides nothing, while the run did exactly what the assert hoped for. Grafana's alert rules ("If no data: OK, Alerting,
No Data") and Datadog's monitors ("Notify if data is missing") let each rule say what no data means. The test bed's
`orders-requests-stay-at-zero` assert is that shape: it reads NO DATA on every healthy run.

## The key

`serverMetrics.asserts[].whenNoData`, one of `notJudged` (the default, today's behaviour), `pass`, `fail`. Server
asserts only; the client rules are not changed.

- It applies to a result in the **NO DATA** group of spec 008 only: `NO_MATCH` (nothing in the data answers for the
  assert) and `NO_VALUE` (no point, or no complete window, in the judged time).
- It never applies to ERROR (`INVALID_RULE`, `SOURCE_FAILED`: a broken file or a failed source is not "no data"),
  SKIPPED (`LOAD_NOT_ACHIEVED`, `LOW_COVERAGE`, `TOO_FEW_POINTS`: the tester asked for a minimum, and that minimum
  decides) or DISABLED.
- `pass` makes such a result PASS, `fail` makes it FAIL. The verdict has no number (`actual` null) and names no band.
  Its points, coverage and instances are what the series had.
- The verdict says where it came from, in one sentence on the page and in JUnit:
  `no data, read as PASS (whenNoData: pass): <the no-data sentence>`.
- A value that is not one of the three is `INVALID_RULE`: `whenNoData '<value>' is not one of notJudged, pass, fail`
  (read as `across` is read: trimmed, any case; a number or `true` is read by its text, as Jackson binds a string).
- The retired `onMissing` keeps being refused; its sentence now names `whenNoData`.

## Surfaces

| Surface | What changes |
|---|---|
| Java judge (`ServerKpiEvaluator`) and the page's mirror (`WIR.serverKpis`) | the NO DATA arms read the key; one parity vector set holds both |
| `KpiResult` | `decidedBy()`: the sentence, null on every other result |
| CI/CD JSON `serverAsserts[]` and `print-asserts` | the declaration key `whenNoData` when it is `pass` or `fail` (written by `putServerDeclaration`); the judged entry has `status` PASS/FAIL, `actual` null, no `notJudged`, no `reason` |
| The page's chart data (`serverKpis[]`) | `decidedBy`, so a baked row says the sentence |
| JUnit | PASS: a passed testcase. FAIL: a `<failure>` whose message is the sentence, and a `verdict:` line in the body |
| The Server tab | the row's verdict chip is PASS or FAIL; the reason line under it is the sentence; the actual cell is a dash |
| Schema (both copies), the bean `ServerMetricsJson.KpiJson` | the key, with its three values |
| The editor | no control: the key is file-only and rides every Save as the file wrote it |
| Docs | 16-Server-Reference (the key), 13-Server-Tab (the row), CLAUDE.md (the vectors' new expect key) |

## Not changed

- The default. A file without the key judges exactly as before; no golden moves.
- Exit codes: a `fail` verdict is a FAIL like any other (`failonassert`), never a config error.
- The client side.
