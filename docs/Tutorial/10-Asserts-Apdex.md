# Asserts & Apdex Score

![Failing report](images/15-asserts-fail.png)

A JMeter run tells you what happened. A **quality gate** tells you whether that was acceptable —
and that is a question only you can answer, so you declare it.

```json
{
  "assertions": [
    {
      "id": "checkout-p95",
      "description": "Payment gateway budget, contract §4.2",
      "target": { "sampler": "POST /api/checkout" },
      "metric": "p95",
      "warn": { "gt": 650 },
      "fail": { "gt": 800 }
    }
  ]
}
```

Save that as `report-annotations.json`, point the run at it with
`-Jwebinsight.report.annotations=<path>`, and the run is judged by it. With no path given, a file
of that name in the report's output directory is picked up too, and the log says so at WARN,
because a file nobody named is deciding the verdict. A `jmeter -g … -o DIR` run always needs the
property: `-o` requires an empty directory, so there is nothing there to pick up.

A path that names no file, or a file that is not valid JSON, is a configuration error: nothing is
judged, the console prints a `CONFIG ERROR` line, and the run exits non-zero under `failonerror`.

## Four principles

**Declared ≡ judged.** Only rules you wrote decide the verdict. Everything else in the report is
data. One rule on one metric of one sampler is a complete, valid gate.

**Assertable ≡ displayed.** Every number the report shows can be asserted — any metric, any
percentile (`p50`, `p99.9`, `p99.99`, any `pN` above 0 and below 100), per sampler, per group, or
for the whole run.

**You write the direction.** Bands are explicit comparisons: `fail: {"gt": 800}` for latency,
`fail: {"lt": 30}` for throughput. There is no per-metric table of which way is bad, which is
why latency, throughput and apdex share one rule shape.

**Mistakes are loud.** A JSON Schema drives editor completion: make
`"$schema": "https://aharon890.github.io/JmeterWebInsightReport/schema/report-annotations.schema.json"`
the file's first key, and an editor that reads JSON Schema (VS Code, IntelliJ IDEA) completes keys
and flags typos as you write. The plugin ignores the key and keeps it when the report saves the
file. Load-time validation names the
rule and the fix. A rule the *file* got wrong is `NOT_JUDGED / INVALID_RULE` and exits the run
non-zero under `failonerror`. A rule that merely matched nothing is `NOT_JUDGED / NO_MATCH` —
reported on every surface, never hidden, but not fatal on its own, because a plan running a
subset is legitimate.

---

## The rule

| Field | Required | Notes |
|---|---|---|
| `id` | no | Unique. Names the JUnit testcase and appears in every failure message. Left out, the rule gets [a name of its own](#a-rule-without-an-id) from its target and metric. |
| `target` | **yes** | Exactly one form — see below. |
| `metric` | **yes** | Case-insensitive. `p95` ≡ `p95.0`, `median` ≡ `p50`. What follows the `p` is read as Java reads a double, so `p95d`, `p+95` and `p9.5e1` are p95 too; the rule is reported under the canonical name, and a percentile below 0.001 is named in E notation: `p0.0001` is reported as `p1.0E-4`. |
| `fail`, `warn` | **at least one** | Predicates. `fail` is tested first. A rule with neither cannot decide anything and is `NOT_JUDGED / INVALID_RULE`. |
| `enabled` | no | `false` parks a rule without deleting it. |
| `description` | no | Carried into failure messages and shown in the report. |

### Targets

A rule's `target` takes exactly one of these forms:

| Selects | `target` |
|---|---|
| one sampler | `{ "sampler": "POST /api/checkout" }` |
| several samplers | `{ "samplers": ["GET /a", "GET /b"] }` |
| a pattern, minus exceptions | `{ "match": "POST /api/*", "exclude": ["POST /api/health"] }` |
| the whole run | `{ "scope": "overall" }` |

**Reach matters.** Naming a sampler reaches it whatever it is — a transaction-controller child,
a hidden utility sampler, a row the report does not display by default. Naming is an unambiguous
request.

A `match` pattern reaches only **top-level, non-hidden** samplers. If patterns reached children,
a blanket rule would start failing on rows whose time is already counted inside their parent.

**Patterns are globs.** `*` is the only special character; everything else is literal, because
sampler names are full of `{id}`, `?`, `+` and query strings of `&`, and you mean them. A glob,
like a regex, must match the **whole** name. Prefix with `regex:` for a full Java regular
expression: `regex:GET /(search|browse).*` selects every search and browse request, while
`regex:^GET /(search|browse)` selects only samplers named exactly `GET /search` or `GET /browse`.

### Predicates

Exactly one operator per band.

| | |
|---|---|
| `gt` / `gte` | breach above — latency, error rate |
| `lt` / `lte` | breach below — throughput, apdex, sample count |

Comparisons are strict where they say so: `{"gt": 800}` does not fire at exactly 800.

There is no corridor operator. A range is **two rules** — `{"lt": 40}` and `{"gt": 80}` — and
written that way each one says which end was missed, and each can show how far past its own
limit the run was. A single `outside: [40, 80]` band could do neither: two thresholds have no
one number to measure against. A band written with `outside` is refused, and the message names
the two rules to write instead.

### Metrics

> ### What `errorRate` counts — read this if you have an error threshold
>
> **`errorRate` and `errorCount` include samples that returned HTTP 200.**
>
> An error, to this report, is any sample JMeter marked `success = false`. That is JMeter's own
> failure signal, and it includes a sample failed by a **Response Assertion**, a JSON Assertion,
> a Duration Assertion, or a JSR223 calling `setSuccessful(false)` — none of which need an HTTP
> error to fire. A checkout that returns `200 OK` with the wrong body is an error here.
>
> This is the right behaviour: a gate that ignored assertion failures would pass a run where
> every response was wrong. But it is easy to miss, so a threshold written as "fail above 2%
> errors" can be read by its author as "2% HTTP failures" while meaning something broader. The
> report *shows* you the split, via
> [error classes](05-Errors-Tab.md#error-classes-where-a-failure-was-decided).
>
> If you want a threshold on one kind, say which:
> `errorRate:class=protocol` for HTTP failures (a status outside 2xx),
> `errorRate:class=transport` for samples that got no HTTP status at all (connection refused, a
> timeout, a failed TLS handshake), and `errorRate:class=nonProtocol` for samples that got a 2xx
> and were failed anyway, by an assertion or a script.

**Per sampler:** `sampleCount` · `errorCount` · `errorRate` (%) · `mean` · `median` · `min` ·
`max` · `stdDev` (ms) · `latency` (ms) · `connectTime` (ms) · `throughput` (/s) ·
`receivedKbPerSec` · `sentKbPerSec` (KB/s) · `apdex` · **any `pN`, 0 < N < 100** (ms)

`latency` is JMeter's Latency field — time to first byte — and `connectTime` its Connect time.
Both are means, as `mean` is. They matter because `elapsed` cannot see them: a connect-time
regression is the signature of a TLS, DNS or connection-pool problem while the total response
time barely moves.

The two byte rates are named in **kilobytes**, matching the `Received KB/sec` column they sit under in
the samplers table. What a rule judges is the number the report shows — otherwise the ⊕ beside
that cell would seed a threshold three orders of magnitude off.

### Gating one kind of error

`errorRate` and `errorCount` accept a selector, so a rule can name a slice of the errors instead
of all of them:

```json
{
  "assertions": [
    { "target": { "sampler": "POST /checkout" },
      "metric": "errorRate:class=nonProtocol", "fail": { "gt": 0 } },

    { "target": { "scope": "overall" },
      "metric": "errorRate:class=transport", "fail": { "gt": 0 } },

    { "target": { "sampler": "POST /checkout" },
      "metric": "errorRate:code=5*", "fail": { "gt": 1 }, "warn": { "gt": 0.2 } }
  ]
}
```

| Selector | Values |
|---|---|
| `class=` | `protocol`, `nonProtocol`, `transport` — see [error classes](05-Errors-Tab.md#error-classes-where-a-failure-was-decided) |
| `code=` | A glob over the response code as JMeter wrote it. `404`, `5*`, `Non HTTP*`. |

A 2% error rate that is all 404s from a stale data file is not the same run as 2% connection
resets under load. One number covered both, so the gate either fired on noise or was set loose
enough to miss a real failure.

**`code=` is a glob and nothing cleverer.** `errorType` *is* the response code, and JMeter writes
`Non HTTP response code: java.net.ConnectException` into that field verbatim. A glob over the
string is the honest expression; a richer taxonomy would be the plugin inventing one JMeter does
not provide. `*` is the only special character; prefix with `regex:` for a full expression
(`code=regex:5[0-9]{2}`). Either way it must match the whole code. A pattern that will not compile makes the rule INVALID at load time,
with the reason, rather than failing later.

**`code=` is case-sensitive; `class=` is not.** `class=NONPROTOCOL` and `class=nonProtocol` are
the same selector, because that vocabulary is closed and there is exactly one thing the writer
can have meant. `code=` is a glob over free text, so it matches literally: `code=non http*`
finds nothing against `Non HTTP response code: …`, and matching nothing is a legitimate answer
for a code glob, so it will not look like a mistake. Use `class=transport` — that is what it is
for, and it is the reason the glob is rarely the right tool for these.

**Seeding one without typing it.** The Errors tab's Class column carries a ⊕ on every row: it
opens the editor with `errorRate:class=…` for that sampler, already filled in. That is the
intended way to reach a class-qualified rule — the metric dropdown lists the plain metrics
only, so a qualified one is written in the file or seeded from a row you are already reading.
It seeds `class=`, never `code=`: a class is a closed vocabulary of three and keeps its meaning
next run, whereas a seeded `code=503` pins one literal string, and 503 is not the failure mode,
it is this run's spelling of it.

Three things worth knowing:

- **A mistyped selector is INVALID, never a silent match.** `errorRate:clss=nonProtocol` and
  `class=funcional` both fail the rule and say what is wrong. Neither falls back to "all errors",
  because a typo that quietly widened a gate is the failure this whole feature exists to prevent.
- **No matching error is zero, and passes.** `errorRate:code=404` on a run with no 404s is `0` —
  the question was asked and answered "none". That is different from a malformed selector, and
  different again from a sampler that recorded nothing, which is `NOT_JUDGED / NO_MATCH`.
- **A qualified metric inherits its base's scope.** `errorRate:…` works whole-run and per sampler;
  `errorCount:…` is per-sampler only, exactly as the plain metrics are.

> The editor's metric dropdown offers the plain names, and an existing qualified rule keeps its
> own entry when you open it — a new one is seeded from an Errors-tab row, as above, or written in
> the file by hand.

**Whole run:** `totalSamples` · `errorRate` (%) · `duration` (s) · `maxThreads` · `mean` ·
`median` · `throughput` (/s) · `apdex` · **any `pN`, 0 < N < 100** (ms)

Arbitrary percentiles come from the exact response-time counts the report already keeps, ranked
as JMeter's Aggregate Report ranks them — nothing extra is calculated to be displayed, but any
quantile can be asserted. The whole-run figures come from
one shared resolver, so the number in a verdict is the number in the header tile.

---

## Examples

```json
{
  "assertions": [
    { "id": "checkout-p95",
      "target": { "sampler": "POST /api/checkout" },
      "metric": "p95", "warn": { "gt": 650 }, "fail": { "gt": 800 } },

    { "id": "api-errors",
      "target": { "match": "POST /api/*", "exclude": ["POST /api/health-probe"] },
      "metric": "errorRate", "fail": { "gt": 5 } },

    { "id": "run-throughput",
      "target": { "scope": "overall" },
      "metric": "throughput", "fail": { "lt": 30 } },

    { "id": "search-tail",
      "target": { "match": "GET /search*" },
      "metric": "p99.9", "fail": { "gt": 4000 } },

    { "id": "rate-floor",
      "target": { "scope": "overall" },
      "metric": "throughput", "fail": { "lt": 40 } }
  ]
}
```

---

## The statuses

**There are four, and no more.** Every rule ends in exactly one of them, and the counts in the
`gate` block add up to the number declared — `passed + warned + failed + notJudged.total ==
declared`, and `disabled + noMatch + noValue + invalidRule + sourceFailed + lowCoverage +
loadNotAchieved + tooFewPoints == notJudged.total` — so a pipeline can check its own arithmetic instead of
trusting that nothing fell between the buckets. The last four reasons belong to server
asserts and are always zero on a client rule; they are in the block so it has one shape.

| Status | Gates? | What it means | Typical fix |
|---|---|---|---|
| **PASS** | ✅ yes | Measured; nothing breached. | — |
| **WARN** | ✅ yes | Measured. The `warn` band breached, the `fail` band did not. | Watch it, or tighten. |
| **FAIL** | ✅ yes | Measured. The `fail` band breached. Tested before `warn`, so a value past both is a failure, not a warning. | The system, or the budget. |
| **NOT_JUDGED** | ❌ **never, in either direction** | Nothing was compared to anything. Carries a `reason` — see below. | Depends entirely on the reason. |

Only a comparison makes a status. That is the whole model: three verdicts, and one value for
every way of not reaching one.

### Why a rule was not judged

**One word for "no verdict".** The page, the console and the header do not show the reason itself:
a rule or server assert that decided nothing reads `NOT JUDGED`, and one switched off on purpose
reads `DISABLED` (5.1.0; before it, three words, ERROR, NO DATA and SKIPPED, split NOT JUDGED by
cause). The reason is the sentence under the row, which says what to fix.

| Word | Reasons | Means |
|---|---|---|
| `NOT JUDGED` | `INVALID_RULE`, `SOURCE_FAILED`, `NO_MATCH`, `NO_VALUE`, `LOW_COVERAGE`, `TOO_FEW_POINTS`, `LOAD_NOT_ACHIEVED` | The check decided nothing on this run: the file is wrong, the data could not be read, nothing answered it, or a condition the file or the run sets said not to judge |
| `DISABLED` | `DISABLED` | Switched off on purpose |

Worst first, the words sort FAIL, WARN, NOT JUDGED, PASS, DISABLED: a check that decided nothing is more
interesting than one that passed.

The reason is unchanged on the wire: `notJudged.reason` in the CI/CD JSON, the JUnit message, and
the console's CONFIG ERROR line. The JSON also keeps the reason's group as `notJudgedGroup`
(`ERROR`, `NO_DATA`, `SKIPPED` or `DISABLED`), the last key of the entry, for a pipeline that wants
it; the page no longer shows the group. Neither decides anything: `LOW_COVERAGE` is still a
configuration error for the STRICT jq line and `webinsight.report.server.failonerror`, as below.

The first column is the reason as the CI/CD JSON and JUnit write it; the second is the word the
report's tables, chips and filters show for it, and the sentence under the row is the reason's.

| reason | Page reads | Cause | Fix |
|---|---|---|---|
| `DISABLED` | `DISABLED` | `enabled: false`. | Nothing; it was parked on purpose. |
| `NO_MATCH` | `NOT JUDGED` | The target selected nothing — no sampler matched, or every match recorded no samples. | Usually the target: check it against the sampler names the run produced. The report offers a did-you-mean. |
| `NO_VALUE` | `NOT JUDGED` | The metric is real but this run cannot produce it — an off-grid percentile with no retained distribution, a JTL column the test did not write. On a server assert: no point fell inside the judged window. | **The run**, not the file. The rule would work against a run carrying the data. |
| `INVALID_RULE` | `NOT JUDGED` | The file is wrong: unknown metric, a metric that does not exist in the rule's scope, an unparseable pattern, no bands, an unreadable target. A server assert has causes of its own (an unknown component, a `requiresLoad` that cannot be read, a `sustainedFor` the collection's step cannot hold, …), listed on the [Server tab](13-Server-Tab.md#why-a-server-assert-was-not-judged). | The rule. The message names what is wrong and suggests the nearest valid name. |
| `SOURCE_FAILED` | `NOT JUDGED` | *Server asserts only.* The series could not be collected — the metric source refused it or never answered (authentication, timeout, DNS, a 5xx), a placeholder the collector could not resolve, a catalogue metric with no Prometheus query asked of Prometheus or a recording, or a `--csv` export, or a row of it, that could not be read. The reason quotes the collector's error, and the rest of the source may still have answered (`PARTIAL`). | What the reason names: credentials or the endpoint, usually DevOps, not the test author; or, for a CSV, the file that was exported. |
| `LOW_COVERAGE` | `NOT JUDGED` | *Server asserts only.* Data arrived, but covered less of the judged time than the `collection.coverageFloor` the file sets (no floor, no `LOW_COVERAGE`). The reason names the coverage, the spacing and the longest hole. | The collector's wait, the data's spacing, or the floor. |
| `TOO_FEW_POINTS` | `NOT JUDGED` | *Server asserts only.* The judged window held fewer points than the run's `webinsight.report.server.minimumpoints` asks for. The reason names both: `3 points; webinsight.report.server.minimumpoints asks for 10`. | The run: a longer run, a finer `--step`, or a lower minimum. |
| `LOAD_NOT_ACHIEVED` | `NOT JUDGED` | *Server asserts only.* The run did not reach the load the assert's `requiresLoad` asks for (a target of this run and the throughput it must reach there), or that target matched no sampler, so the load was never measured — so a band written for the target load says nothing about this run. The reason names the throughput measured. | The run: re-run the test at the load the assert was written for, or lower the `requiresLoad` the assert states. |

The four server-only reasons are counted on every gate and are always zero on a client rule; they
are in the vocabulary so a server assert and a client rule that matched nothing say the same word.
`SOURCE_FAILED` and `LOW_COVERAGE` are configuration errors like `INVALID_RULE` — checks the file
asked for that never ran. On the server side none of them changes the exit code by default
(the server tab is a bonus on the client report); `webinsight.report.server.failonerror=true` makes
them fatal, on every server component. `LOAD_NOT_ACHIEVED` and `TOO_FEW_POINTS` are neither: the server
assert stands down without failing the build, and a `requiresLoad` that cannot be read is `INVALID_RULE`, refused when the
file is read. Server asserts have their own tab and are grouped by component:
see [Server tab](13-Server-Tab.md).

**`INVALID_RULE` is not a verdict, and it still fails the run.** Those are two different
statements and both are true.

It is not a verdict. A broken rule contributes nothing to `gate.status`, and a run whose only
problem is a broken rule does not report `FAIL`: a red gate there would be a judgement about
performance from a rule that measured no performance. Beside a genuine breach the run reports
`FAIL`, because the verdict is the worst rule that decided something.

It still fails the run, because the *gate was not built from what the file declared*. Your file
asked for six checks and five of them never ran. That is the plugin failing to do what it was
told — the same category as an output directory it could not write to — and it exits non-zero
under the same flag:

```bash
# a rule the file got wrong: exit 1, and a CONFIG ERROR line on stderr
jmeter -n -t plan.jmx -l results.jtl

# report it and carry on: exit 0, marker still printed
jmeter -n -t plan.jmx -l results.jtl -Jwebinsight.report.failonerror=false
```

The distinction that matters: **a breached threshold is yours to act on, a file the plugin could
not honour is not.** One is the answer you asked for; the other is the plugin telling you it never
asked the question.

The report is still written, on both settings. Failing a build must not cost you the artifact that
explains why — and it is reported on every channel that exists: the finding, `jmeter.log`, the
`CONFIG ERROR` console line, the JUnit `<failure>`, the red banner at the top of the Asserts tab,
and `gate.notJudged.invalidRule` in the CI/CD JSON.

**And if you want the verdict itself to fail the run**, there is a flag for that too:

```bash
jmeter -n -t plan.jmx -l results.jtl -Jwebinsight.report.failonassert=true
```

Default off, and it will stay off. It fires on `FAIL` only — not on `WARN`, because a warn band
exists to say "look at this" without stopping anything, and not on `NOT_JUDGED` for any reason.
The FAIL it folds is the client gate's **or that of any server component**. There is no
observe-only component: a server metric you only want to watch gets a warn band and no fail band.

So, by default: a `FAIL` verdict exits 0, and exits non-zero only under `failonassert=true`; a
rule the file got wrong is `NOT_JUDGED / INVALID_RULE`, moves the verdict in neither direction,
and exits non-zero under `failonerror`, which is on unless you set it to `false`. Both flags are
read the same way by the listener (`-n -t`) and by `jmeter -g … -o`. See
[Export & CI/CD](11-Export-Integration.md#gating-on-the-gate).

Plus one state that belongs to the run rather than to a rule:

| | |
|---|---|
| **NOT JUDGED** | No rule gated. Either nothing was declared, or every declared rule is `NOT_JUDGED`. **This is not a pass.** A run with no gate has not passed one — it was reported, not judged. With no client rule declared the CI/CD JSON's `status` is `UNKNOWN`, there is no `gate` block, and `"assertsEvaluated"` is `false` unless server asserts were judged; with rules declared and none judged, `status` and `gate.status` are both `NOT_EVALUATED`. With no client verdict, the header badge reads one of three things: `NO ASSERTS DECLARED` when the file declares neither client rules nor server asserts, `SERVER ASSERTS ONLY` when it declares server asserts and no client rule and the server asserts were judged (their verdict is the server chip beside it), and `ASSERTS NOT JUDGED` otherwise. |

> **Why there is no "inconclusive".** In CI such a status has to resolve to pass or fail anyway:
> if it fails the build it is FAIL with extra vocabulary, and if it passes it is a silent green —
> the one outcome this whole feature exists to prevent. Where the honest answer is "the question
> was wrong rather than the system", the report says so as a **fact about the run** — a number, a
> target and a shortfall — not as a verdict that withholds judgement. And where a rule genuinely
> cannot be answered, it is `NOT_JUDGED`, and its reason says which of the cases above applies.

## How a verdict is reached

1. Rules that are `enabled: false` are **DISABLED** and never affect anything.
2. A rule that cannot run is **`NOT_JUDGED / INVALID_RULE`**. It counts as a *configuration
   error*, not a failure: it moves `gate.status` in neither direction, and it exits the run
   non-zero under `failonerror`. A typo'd metric name silently passing is precisely the failure
   a gate exists to prevent — and so is a metric that does not exist at the scope it was asked
   for, such as `stdDev` on a whole-run rule or `maxThreads` on a per-sampler one. So are a band
   with two operators (`{"gt": 100, "lt": 50}`) even beside a readable sibling band, a band
   nothing can breach (`{"lt": -19}` — no metric here is ever negative, but for the average of a run that
   JMeter wrote [a huge negative time](../FEATURES.md#transaction-controller-hierarchy) for, which passes
   every upper limit), a threshold that is not
   a finite number (`{"gt": 1e400}` is past the largest double, so it reads as Infinity), and a
   rule carrying the key `observe` or `onMissing`, which is refused rather than ignored. All are
   rejected before anything is resolved.
3. The target resolves to matched samplers. **Nothing matched — or every matched row recorded
   zero samples** — is **`NOT_JUDGED / NO_MATCH`**, which gates in neither direction: the rule was not
   evaluated, so there is no performance verdict to report. What there *is* is a configuration
   problem, and the report says so as a finding and an unmatched count rather than as a
   verdict — a renamed sampler is not a slow one. A row
   that never ran has undefined latency stored as zero, so judging it would make every "under X"
   threshold pass. The report distinguishes the two cases, because the fixes differ: a name that
   matches nothing is a typo, a name that matches an empty row is a thread group that never
   started or a run that stopped early.
4. Per match: `fail` first, then `warn`, else PASS. A match this run cannot measure (an off-grid
   percentile with no retained distribution, say) is `NOT_JUDGED / NO_VALUE` and decides nothing.
   The rule takes the **worst** match that was judged, and is `NO_VALUE` only when none was. Every
   match is kept, passing ones included.
5. **The run verdict is the worst status across rules that decided something.** `NOT_JUDGED` is
   neutral whatever its reason — it never moves the verdict in either direction. A gate of
   nothing but `NOT_JUDGED` rules reports **NOT JUDGED** (`gate.status` `NOT_EVALUATED`), which is not a pass.

Declaring nothing is not the same as passing. A run with no gate, and no server asserts judged,
reports `"assertsEvaluated": false`; it was reported, not judged.

---

## Load validity: was the run even valid?

Ask for 5 requests a second, achieve 3, and every latency threshold in the file passes
comfortably: the system was never put under the load those thresholds were written for. The run
reports success and means nothing.

JMeter records what was *achieved* and never what was *intended*, so the target has to be
declared — as an ordinary whole-run rule with a floor below the load you asked for:

```json
{
  "assertions": [
    {
      "id": "load:throughput",
      "description": "Asked for 5 requests a second",
      "target": { "scope": "overall" },
      "metric": "throughput",
      "warn": { "lt": 4.75 },
      "fail": { "lt": 4.0 }
    }
  ]
}
```

That is 5/s with 5 % slack before a warning and 20 % before a failure. Being an ordinary rule,
both evaluators judge it, the editor previews it, the charts draw it, and the CI/CD JSON and JUnit
XML carry it. **There is no special status for it**: a shortfall is a fact about the run, and the
rule row already shows the number, the limit and the gap between them.

`throughput` or `maxThreads` are the honest answers to "did we apply the load we asked for", and
any whole-run metric works. The bands are the policy, and you choose it:

- Declare only `warn` and **this rule cannot fail a build**.
- Declare only `fail` and there is no warning stage.
- Declare **both** and you get the policy people usually want — warn when slightly short, fail
  when badly short.

A server assert states its own load with `requiresLoad` (`{"target": {"scope": "overall"}, "metric":
"throughput", "gte": 40}`), so that a server band written for the target load stands down on a run that
never reached it — see `LOAD_NOT_ACHIEVED` above. It names no client rule: this rule is the client's
verdict on the load, and the server assert's condition is its own.

A file that carries a `loadValidity` block (`metric`, `target`, and `warn` / `fail` each with a
`tolerance` fraction) is still read: at load it becomes exactly this rule, with the id
`load:<metric>` and each band at `lt target × (1 − tolerance)`, and every run reports a WARNING
finding naming the rule until the file is saved from the Asserts tab, which writes the rule and
drops the block. A `tolerance` of 1 or more puts the band at or below zero, which nothing can
breach, so the rule is `NOT_JUDGED / INVALID_RULE` — write a fraction, `0.2`, not `20`. A `target`
or `tolerance` that is not a finite number is refused the same way, in a sentence naming the
field: `loadValidity.target must be a finite number, not NaN`.

---

## Apdex

Apdex scores each sample against two thresholds, **T** and **F**: satisfied at or under T, tolerating at or
under F, frustrated beyond — and a failed sample is frustrated whatever its time. A sampler's
score is `(satisfied + tolerating / 2) / samples`; the whole run's is the same
over every row of the results file, the requests inside a **Generate parent sample** transaction as well as the
transaction, as JMeter's HTML report counts them. The tables show it with three decimals, as JMeter's HTML report
does; a rule is judged on the score itself. A score of 0.949541 reads 0.950 in the table and fails `"lt": 0.95`,
and the assert names enough digits to show why (`0.9495`).

T and F are JMeter's own, the ones its HTML report uses: `jmeter.reportgenerator.apdex_satisfied_threshold` (500 ms)
and `jmeter.reportgenerator.apdex_tolerated_threshold` (1500 ms). `-Jwebinsight.apdex.threshold` sets T for this report
alone; one above F is ignored, with a warning on the console (on a listener run, in `jmeter.log`). Every sampler is scored by this one pair: limits for single
samplers (JMeter's `jmeter.reportgenerator.apdex_per_transaction`) are not read.

An apdex assertion therefore asserts that configuration as much as the score — "apdex fell below
0.8" means nothing without knowing T and F. The Apdex card on the Summary tab names both, so keep them the same for every
run a rule judges.

> **From 5.2.1 or earlier:** F was 4 × T, 2000 ms at the default T. It is now JMeter's 1500 ms, so a sampler with
> successes between 1500 and 2000 ms scores lower than it did, and a rule on its apdex can turn. To keep the old limit,
> set `-Jjmeter.reportgenerator.apdex_tolerated_threshold=2000` (4 times the T you use).
>
> The whole run's Apdex also left out what ran inside a transaction or another request. It now counts it, so on a run
> with **Generate parent sample** ticked, on a listener's report of requests with redirects or embedded resources, and
> on a k6 run with groups the overall score moves, up or down, and a whole-run rule on `apdex` can turn. Each sampler's
> own score does not move for this.

| Score | Reading |
|---|---|
| 0.95 – 1.00 | Excellent |
| 0.86 – 0.94 | Good |
| 0.71 – 0.85 | Fair |
| 0.51 – 0.70 | Poor |
| 0.50 or below | Unacceptable |

---

## Validation

Every finding lands in three places — the JMeter log, the CI/CD JSON, and a notice in the
report — and names the rule and the fix:

- unknown metric, with the nearest valid name
- **target matched nothing, listing the samplers the run actually contained**
- an invalid glob or regex, with the position
- a band with several operators or one that is not `gt`, `gte`, `lt` or `lte`; a rule with no
  band at all; a non-numeric threshold
- an **unreachable warn band** — `warn > 500` beside `fail > 400` can never fire, because
  `fail` is tested first. Verdicts stay correct, so the loader warns; the report's editor says
  so under the form and still saves the rule.
- **an `id` written twice** — an ERROR finding, because ids name JUnit testcases and CI/CD entries and two
  rules sharing one make those ambiguous. Both rules are still judged and the run does not exit
  non-zero over it (the [STRICT line](11-Export-Integration.md) refuses it), so rename one. Only a written
  `id` can repeat: a rule without one never gets a name another rule has.

#### A rule without an id

Such a rule is named after its target and metric: a p95 limit on `GET /api/v1/orders` is
`api-v1-orders-p95`. No two rules of a file get the same name:

- the first rule in the file that fits the short name gets it. The short name is the last three words of the
  request, 28 characters at most, so the method is not in it here;
- the next one gets the name of its whole request, the method included: `post-api-v1-orders-p95`, up to
  80 characters;
- when that is taken too, as with two limits on one request, a number follows the short name:
  `api-v1-orders-p95-2`.

A name you wrote yourself always stays with its rule. The report's page, the console, JUnit and the CI/CD
JSON all use the same names. The page leaves the rule without an `id` in your file as long as you don't edit
that rule: a rule you add, copy or edit there is saved with the name it shows. A name nobody wrote can move to
another rule when you add, remove or reorder rules, or when you give that name to another rule as its `id`. So
give a rule an `id` when a pipeline or a dashboard looks for it by name.

**An unrecognised key is not one of them.** This plugin parses one specific shape, and a key
outside it — a field from a newer version, a note you added by hand, something another tool
writes — is not a defect in your file. It is ignored, in silence, and preserved when the report
saves the file back.

That is affordable because an unknown key cannot change a verdict by definition, and because a
key *mistyped* from one of ours still surfaces through what it costs rather than how it is
spelt: `"faill": {"gt": 800}` on its own leaves the rule with no band at all, which is
`INVALID_RULE`, which is loud. The gap is a mistyped band **beside a valid one**: `"warnn"` beside
a valid `fail` runs without a warn band, and `"faill"` beside a valid `warn` runs warn-only and
can never FAIL — both without a word. If a rule never warns, or never fails, when it should, check
the spelling of its band keys first.

**The report is always written.** A rule that cannot run reports `NOT_JUDGED / INVALID_RULE`, and
an annotations file that is missing or will not parse is reported as a finding naming the path
(and the parser's line and column), and either way you still get the HTML, the JSON and the JUnit XML — they are the artifacts you need in order to
fix the config, so producing them is not conditional on the config being right.

**The verdict does not go red, but the run does.** `gate.status` stays clean: a FAIL comes from a
declared assert measured against a real number, and from nothing else. The process exits non-zero
anyway, because a rule the file got wrong means the gate is not checking what its author believes
it is checking. Silence there is how a typo'd metric name goes green for six months.
`-Jwebinsight.report.failonerror=false` buys back the exit code and nothing else — the marker,
the finding and the banner all still appear.

---

## Where to go next

- [Asserts tab](12-Asserts-Tab.md) — reading, tuning and saving rules in the report
- [Server tab](13-Server-Tab.md) — server asserts: the expected server metrics, compared with what
  was collected for the run
- [Export & CI/CD](11-Export-Integration.md) — the `gate` block and the JUnit testcases
