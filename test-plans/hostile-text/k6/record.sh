#!/usr/bin/env bash
# Records the k6 run of M-WIR-SECURITY-01 (run-error-tests.sh N32): hostile text in a k6 run's request name, group
# and check, from hostile.js (written by test-plans/scripts/hostile-text.py k6-script, its names the generator's
# K01-K03 markers). It runs INSIDE perf hub's k6 image (k6 2.4.0 plus bash and socat), with no network, this folder
# mounted at /w:
#   docker run --rm --network none --memory 512m -v "<this folder>:/w" --entrypoint bash perf-hub-k6:2.4.0 /w/record.sh
# Two stub servers answer on the container's own 127.0.0.1: 8080 OK, 8081 a 500.
set -u
printf 'HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok' > /tmp/ok.txt
printf 'HTTP/1.1 500 Internal Server Error\r\nContent-Length: 4\r\nConnection: close\r\n\r\nfail' > /tmp/err.txt
socat TCP-LISTEN:8080,fork,reuseaddr SYSTEM:'cat /tmp/ok.txt' 2>/dev/null &
socat TCP-LISTEN:8081,fork,reuseaddr SYSTEM:'cat /tmp/err.txt' 2>/dev/null &
sleep 0.5
# The two settings perf hub gives every k6 run (perf hub spec 010, FR-002)
export K6_CSV_TIME_FORMAT=unix_milli
export K6_SYSTEM_TAGS=proto,subproto,status,method,url,name,group,check,error,error_code,tls_version,scenario,service,expected_response,vu,iter
k6 run -q --out csv=/w/results.csv.gz /w/hostile.js > /tmp/k6-console.txt 2>&1
rc=$?
echo "k6 exit $rc"
