#!/usr/bin/env python3
"""
Generate a large JTL (JMeter's CSV results format) for the Web Insight Report's tests.

With no option it writes the file E20 reads: 210,000 rows of 10 samplers over 10 minutes,
3 % errors, 50 threads, seed 42. The options set the size of a long or heavy run instead
(the cost check, run-cost-tests.sh, check family W29):

  generate-large-jtl.py OUT [--rows N] [--samplers K] [--hours H | --minutes M]
                            [--threads T] [--seed S] [--start 2026-01-05T00:00:00Z]
                            [--summary FILE.json]

Samplers 1 to 10 keep E20's names; from the eleventh on they are "GET /api/endpoint-NNN".
Each row picks a sampler at random, so each has about N / K rows. Timestamps are epoch
milliseconds from --start, a time in UTC (default 2026-01-05T00:00:00Z, so the file is
byte-identical every run), spread evenly over the duration with up to 500 ms of jitter.

--summary writes the generator's own list of what it wrote: rows, samplers, the first and
last timeStamp, the span in hours, errors, the file's bytes and SHA-256. That list is the
answer a check holds a report's counts to, never the report itself.
"""

import argparse
import csv
import datetime
import hashlib
import json
import os
import random

SAMPLER_NAMES = [
    "GET /api/users",
    "GET /api/orders",
    "POST /api/checkout",
    "GET /api/products",
    "GET /api/search",
    "PUT /api/cart",
    "DELETE /api/cart/item",
    "GET /api/categories",
    "POST /api/login",
    "GET /api/dashboard",
]

HEADER = [
    "timeStamp", "elapsed", "label", "responseCode", "responseMessage",
    "threadName", "dataType", "success", "failureMessage", "bytes",
    "sentBytes", "grpThreads", "allThreads", "URL", "Latency", "IdleTime", "Connect"
]

ERROR_RATE = 0.03  # 3% errors
MESSAGES = {
    "500": "Internal Server Error",
    "502": "Bad Gateway",
    "503": "Service Unavailable",
    "400": "Bad Request",
    "404": "Not Found",
    "429": "Too Many Requests",
}


def sampler_names(count):
    names = list(SAMPLER_NAMES[:count])
    for n in range(len(names) + 1, count + 1):
        names.append(f"GET /api/endpoint-{n:03d}")
    return names


def epoch_ms(text):
    if not text.endswith("Z"):
        raise SystemExit(f"--start must be a time in UTC ending in Z, not {text!r}")
    moment = datetime.datetime.strptime(text, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=datetime.timezone.utc)
    return int(moment.timestamp() * 1000)


def generate_jtl(output_path, rows, samplers, duration_ms, threads, seed, start_ms):
    random.seed(seed)  # reproducible
    names = sampler_names(samplers)
    used = set()
    errors = 0
    first_ts = None
    last_ts = None

    with open(output_path, "w", newline="", encoding="utf-8") as f:
        writer = csv.writer(f)
        writer.writerow(HEADER)

        for i in range(rows):
            ts = start_ms + int((i / rows) * duration_ms) + random.randint(-500, 500)
            label = random.choice(names)

            is_error = random.random() < ERROR_RATE
            if is_error:
                code = random.choice(["500", "502", "503", "400", "404", "429"])
                message = MESSAGES.get(code, "Error")
                success = "false"
                failure_msg = f"Response code {code}"
                errors += 1
            else:
                code = "200"
                message = "OK"
                success = "true"
                failure_msg = ""

            # Response time distribution: mostly 50-300ms, some slow (up to 2000ms)
            if random.random() < 0.05:
                elapsed = random.randint(500, 2000)
            else:
                elapsed = random.randint(30, 350)

            latency = max(1, elapsed - random.randint(0, 20))
            connect = random.randint(1, 15)
            idle_time = 0
            resp_bytes = random.randint(200, 15000)
            sent_bytes = random.randint(50, 500)

            thread_num = (i % threads) + 1
            thread_name = f"Thread Group 1-{thread_num}"
            active_threads = min(threads, max(1, int(threads * min(1.0, (i / rows) * 3))))

            url = f"http://localhost:8080{label.split(' ', 1)[1]}"

            writer.writerow([
                ts, elapsed, label, code, message,
                thread_name, "text", success, failure_msg,
                resp_bytes, sent_bytes, active_threads, active_threads,
                url, latency, idle_time, connect
            ])
            used.add(label)
            first_ts = ts if first_ts is None else min(first_ts, ts)
            last_ts = ts if last_ts is None else max(last_ts, ts)

    digest = hashlib.sha256()
    with open(output_path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            digest.update(block)
    return {
        "rows": rows,
        "samplers": len(used),
        "firstTimeStamp": first_ts,
        "lastTimeStamp": last_ts,
        "spanHours": round((last_ts - first_ts) / 3_600_000, 4) if rows else 0,
        "errors": errors,
        "threads": threads,
        "seed": seed,
        "bytes": os.path.getsize(output_path),
        "sha256": digest.hexdigest(),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("output", nargs="?", default="large-test-data.jtl")
    parser.add_argument("--rows", type=int, default=210_000)
    parser.add_argument("--samplers", type=int, default=10)
    length = parser.add_mutually_exclusive_group()
    length.add_argument("--hours", type=float)
    length.add_argument("--minutes", type=float)
    parser.add_argument("--threads", type=int, default=50)
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument("--start", default="2026-01-05T00:00:00Z")
    parser.add_argument("--summary")
    args = parser.parse_args()
    if args.rows < 1 or args.samplers < 1 or args.threads < 1:
        raise SystemExit("--rows, --samplers and --threads must be 1 or more")
    if args.hours is not None:
        duration_ms = int(args.hours * 3_600_000)
    elif args.minutes is not None:
        duration_ms = int(args.minutes * 60_000)
    else:
        duration_ms = 10 * 60 * 1000  # 10 minutes, E20's
    summary = generate_jtl(args.output, args.rows, args.samplers, duration_ms, args.threads, args.seed,
                           epoch_ms(args.start))
    if args.summary:
        with open(args.summary, "w", encoding="utf-8", newline="\n") as f:
            json.dump(summary, f, indent=1)
            f.write("\n")
    print(f"Generated {summary['rows']} rows of {summary['samplers']} samplers over {summary['spanHours']} h"
          f" -> {args.output} ({summary['bytes'] / (1024 * 1024):.1f} MB)")


if __name__ == "__main__":
    main()
