#!/usr/bin/env python3
"""
Derive Cohiradia download-stats events from an Apache access log.

The server counts a recording download only when the whole file was streamed. Apache,
however, logs *every* transfer as HTTP 200 — including aborted ones — with the field after
the status being the number of bytes actually sent. So the same resource shows up with wildly
different byte counts (e.g. 114 KB vs 250 MB for the same /files/dat/102): only the large ones
are complete downloads.

This script reconstructs the completed downloads and emits them as JSON-Lines matching the
server's DownloadEvent schema, ready to seed download-stats.jsonl:

    {"timestamp":"2025-10-31T08:21:30+01:00","id":102,"format":"dat","part":-1,"bytes":262389503}

Completeness heuristic (log-only, no disk access): for each distinct resource — keyed by
(id, format, part) so that individual wav parts are sized separately — the true file size is
taken to be the largest byte count observed. A request counts as complete when its bytes-sent
is at least THRESHOLD (default 99%) of that maximum.

Limitations:
  * A resource seen only once is assumed complete (no larger reference to compare against).
  * If a resource was never fully downloaded in the log, its largest partial transfer is
    mistaken for the full size. Pass --min-bytes to drop implausibly small "maxima".
  * HTTP range/resume requests (multiple partial 200/206 for one logical download) are not
    stitched together; each log line is judged on its own.

Usage:
    python3 scripts/backfill_download_stats.py dwl2.log > download-stats.jsonl
    python3 scripts/backfill_download_stats.py dwl2.log -o download-stats.jsonl --threshold 0.98
"""

import argparse
import json
import re
import sys
from datetime import datetime

# Combined log: host ident authuser [time] "METHOD url proto" status bytes ...
LINE_RE = re.compile(
    r'^(?P<host>\S+) \S+ \S+ \[(?P<time>[^\]]+)\] '
    r'"(?P<method>[A-Z]+) (?P<url>\S+) [^"]*" '
    r'(?P<status>\d{3}) (?P<bytes>\d+|-)'
)
PATH_RE = re.compile(r'^/files/(?P<endpoint>wav|wavzip|dat)/(?P<id>\d+)$')
PART_RE = re.compile(r'(?:^|&)part=(\d+)')

# Apache month abbreviations -> number (locale-independent parsing).
MONTHS = {m: i + 1 for i, m in enumerate(
    ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"])}

ENDPOINT_FORMAT = {"wav": "wav", "wavzip": "zip", "dat": "dat"}

APACHE_TIME_RE = re.compile(
    r'^(\d{2})/(\w{3})/(\d{4}):(\d{2}):(\d{2}):(\d{2}) ([+-]\d{4})$')


def parse_time(raw):
    """Parse '31/Oct/2025:08:21:30 +0100' -> ISO 8601 '2025-10-31T08:21:30+01:00'."""
    m = APACHE_TIME_RE.match(raw)
    if not m:
        return None
    day, mon, year, hh, mm, ss, tz = m.groups()
    month = MONTHS.get(mon)
    if month is None:
        return None
    iso_tz = tz[:3] + ":" + tz[3:]  # +0100 -> +01:00
    return f"{year}-{month:02d}-{int(day):02d}T{hh}:{mm}:{ss}{iso_tz}"


def parse_line(line):
    """Return a request dict for a download line, else None."""
    m = LINE_RE.match(line)
    if not m or m.group("method") != "GET" or m.group("status") != "200":
        return None

    url = m.group("url")
    path, _, query = url.partition("?")
    pm = PATH_RE.match(path)
    if not pm:
        return None

    endpoint = pm.group("endpoint")
    if endpoint == "wav":
        part_match = PART_RE.search(query)
        part = int(part_match.group(1)) if part_match else 0
    else:
        part = -1

    raw_bytes = m.group("bytes")
    ts = parse_time(m.group("time"))
    if ts is None:
        return None

    return {
        "timestamp": ts,
        "raw_time": m.group("time"),
        "id": int(pm.group("id")),
        "format": ENDPOINT_FORMAT[endpoint],
        "part": part,
        "bytes": 0 if raw_bytes == "-" else int(raw_bytes),
    }


def main():
    ap = argparse.ArgumentParser(description="Derive download-stats events from an Apache access log.")
    ap.add_argument("logfile", help="Apache access log (combined format)")
    ap.add_argument("-o", "--output", help="output JSONL file (default: stdout)")
    ap.add_argument("--threshold", type=float, default=0.99,
                    help="fraction of the per-resource max bytes required to count as complete (default 0.99)")
    ap.add_argument("--min-bytes", type=int, default=0,
                    help="ignore resources whose maximum observed size is below this (drops noise)")
    args = ap.parse_args()

    with open(args.logfile, encoding="utf-8", errors="replace") as fh:
        requests = [r for r in (parse_line(line) for line in fh) if r]

    # Pass 1: true size per (id, format, part) = largest transfer observed.
    max_bytes = {}
    for r in requests:
        key = (r["id"], r["format"], r["part"])
        if r["bytes"] > max_bytes.get(key, 0):
            max_bytes[key] = r["bytes"]

    # Pass 2: keep transfers reaching the completeness threshold.
    complete = []
    for r in requests:
        key = (r["id"], r["format"], r["part"])
        full = max_bytes[key]
        if full < args.min_bytes:
            continue
        if full > 0 and r["bytes"] >= args.threshold * full:
            complete.append(r)

    complete.sort(key=lambda r: datetime.fromisoformat(r["timestamp"]))

    out = open(args.output, "w", encoding="utf-8") if args.output else sys.stdout
    try:
        for r in complete:
            out.write(json.dumps({
                "timestamp": r["timestamp"],
                "id": r["id"],
                "format": r["format"],
                "part": r["part"],
                "bytes": r["bytes"],
            }, ensure_ascii=False) + "\n")
    finally:
        if args.output:
            out.close()

    # Summary to stderr.
    single = sum(1 for k, v in max_bytes.items()
                 if sum(1 for r in requests if (r["id"], r["format"], r["part"]) == k) == 1)
    ids = {r["id"] for r in complete}
    by_format = {}
    for r in complete:
        by_format[r["format"]] = by_format.get(r["format"], 0) + 1
    print(f"parsed download requests : {len(requests)}", file=sys.stderr)
    print(f"distinct resources       : {len(max_bytes)} ({single} seen only once)", file=sys.stderr)
    print(f"complete downloads       : {len(complete)}  " +
          "  ".join(f"{k}={v}" for k, v in sorted(by_format.items())), file=sys.stderr)
    print(f"dropped (partial)        : {len(requests) - len(complete)}", file=sys.stderr)
    print(f"recordings downloaded    : {len(ids)}", file=sys.stderr)


if __name__ == "__main__":
    main()
