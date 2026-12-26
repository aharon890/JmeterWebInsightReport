# Server recordings: what a real Prometheus answered

Each folder is one **set**: what a real Prometheus answered to every catalogue query of its components over one window,
and Prometheus' own numbers over the same window. `run-config-tests.sh` C54 collects each set twice, from a stand-in that
answers only the questions the set holds (`wir-collect --prometheus-url`) and from its files (`--recording`), builds the
report with `jmeter -g`, and holds every number, verdict, point count, coverage, instance count and hole to the set. It
needs Python 3, a JDK and JMeter; no Docker and no Prometheus.

```bash
./test-plans/scripts/run-config-tests.sh --stages C54-C54
WIR_SERVER_PLANT=value ./test-plans/scripts/run-config-tests.sh --stages C54-C54      # must go red; the others: lost-points, lost-instance, rate-window, lost-row
```

## Hand-made sets

Runs of ten minutes whose answers can be worked out by hand. The samples are in `server-recordings.py` (`hand_sets`); a
real Prometheus 3.12.0 took them in and answered. `record-hand-made.sh` records them again, in a throwaway container, and
refuses to write a set where the numbers by hand, the documented rule of `rate()` written out, and Prometheus differ.

| Set | What happens in it |
|---|---|
| `counter-reset` | the process restarts at the same address at minute 5; its counters start again |
| `restarted-pod` | a pod is replaced at minute 5 by one at another address, with 45 s that belong to neither; a container killed for its memory restarts in place |
| `kafka-first-failures` | five writes to a topic fail between two scrapes, the topic's first: its counter begins at 5, the broker's total goes from 2 to 7 |
| `interval-slower` | scraped every 15 s, then every 60 s from minute 5; the targets report `1m` at the end |
| `interval-faster` | scraped every 60 s, then every 15 s from minute 5; the targets report `15s`, so the first half holds no rate |
| `interval-faster-given` | the same samples, collected with `--scrape-interval 60s` |
| `interval-short` | scraped every 5 s: a rate reads 20 s, a count per minute the whole minute |

## Recorded off real exporters

Taken off the Prometheus of a test bed, every target of it `up`. `set.json` names each exporter and its version.

| Set | What happens in it |
|---|---|
| `petstore-containers-restart` | Spring Boot services, PostgreSQL, Kafka, a Linux node and Kubernetes' own metrics while the bed came up; four containers restart in place, so counters start again and Prometheus' `increase()` of one restart is not a whole number |
| `petstore-pod-replaced` | the same bed with one request every two seconds: the catalog pod is deleted at minute 5 and another starts at another address 33 s later. The gateway in front answers 500 meanwhile (up to 66 % of a minute's requests), and the service itself counts none |
| `tails-read-load` | Spring Boot services, PostgreSQL, Kafka with its consumer groups' lag, Redis, a Linux node and Kubernetes' own metrics with one minute of a read plan in the middle; a series that begins with the first request or the first commit has points for part of the window only |

## What a set holds

- `set.json`: where it came from, Prometheus' version, the window, step, scrape interval and rate window, what the
  targets reported, the components, and for a hand-made set the numbers by hand with their working.
- `<type>.json`: one line a catalogue metric, with the query, the answer to it, and `prometheus`: Prometheus' own
  `max`, `min`, `avg`, `last`, `slope` (per minute) and `sustained` (60 s) over the window, folded across the instances
  as the catalogue folds them, the count of points and instances, and `interpolated95`.

A percentile is the one number the check takes itself, over Prometheus' points: the one JMeter's Aggregate Report takes, as
Tutorial 16 states it.
`interpolated95` is `quantile_over_time`'s, which interpolates between two points: recorded beside it, not compared.

A metric with an empty answer stays in the set: WIR must say it is not judged, never a number.

## Recording another set

`server-recordings.py record` asks a Prometheus two questions a metric (plain GETs, about two seconds a set) and records
nothing unless every target of `--jobs` is `up` and the window is over. Its first lines show the options. Give `http://127.0.0.1:<port>` rather
than `localhost` on Windows, where each request otherwise waits two seconds for IPv6. Read the files before committing
them: this repository is public, and label values can name machines and people. To try a set first, put it in a folder of
its own and name that folder in `WIR_SERVER_RECORDINGS`.
