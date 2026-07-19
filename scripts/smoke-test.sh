#!/usr/bin/env bash
#
# End-to-end smoke test for cohiradia-server: starts the uber-jar against synthetic test data in a
# temp directory and verifies the file endpoints (HEAD/GET headers, delivered bytes, 404s), the
# download-stats recording and the stats API (time buckets, gap filling, timezone edge case).
#
# Usage: scripts/smoke-test.sh
#   - builds the runner jar first if it is missing (needs JAVA_HOME on macOS)
#   - SMOKE_PORT overrides the HTTP port (default 8199)
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PORT="${SMOKE_PORT:-8199}"
JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"

JAR="$(ls "$ROOT"/cohiradia-server/target/cohiradia-server-*-runner.jar 2>/dev/null | head -1)"
if [ -z "$JAR" ]; then
    echo "Runner jar missing, building ..."
    (cd "$ROOT" && ./mvnw -pl cohiradia-server -am package -DskipTests -q) || exit 1
    JAR="$(ls "$ROOT"/cohiradia-server/target/cohiradia-server-*-runner.jar | head -1)"
fi

# ---------- Synthetic test data ----------
T="$(mktemp -d)"
SERVER_PID=""
trap '[ -n "$SERVER_PID" ] && kill "$SERVER_PID" 2>/dev/null; rm -rf "$T"' EXIT

mkdir -p "$T/meta" "$T/desc/rec100" "$T/data" "$T/store"
head -c 1000 /dev/urandom > "$T/data/part0.wav"
head -c 1000 /dev/urandom > "$T/data/part1.wav"

cat > "$T/desc/rec100/descriptor.yaml" <<EOF
id: 100
name: "TESTREC"
center-frequency: 1000000
sample-rate: 2000000
base-path: "$T/data"
parts:
  - name: "part0.wav"
    size: 1000
    duration: 1000
  - name: "part1.wav"
    size: 1000
    duration: 1000
EOF

# Fixed download events for the stats checks: 2025-10 has none (gap fill) and the last-of-October
# UTC event must land in November/W44 when bucketed in Europe/Zurich.
cat > "$T/download-stats.jsonl" <<'EOF'
{"timestamp":"2025-08-15T10:00:00+02:00","id":1,"format":"zip","part":-1,"bytes":1000}
{"timestamp":"2025-09-02T10:00:00+02:00","id":1,"format":"dat","part":-1,"bytes":2000}
{"timestamp":"2025-09-10T10:00:00+02:00","id":2,"format":"wav","part":0,"bytes":3000}
{"timestamp":"2025-10-31T23:30:00Z","id":2,"format":"zip","part":-1,"bytes":4000}
{"timestamp":"2025-11-05T09:00:00+01:00","id":1,"format":"zip","part":-1,"bytes":5000}
EOF

# ---------- Start server ----------
"$JAVA" \
    -Drmorg.meta.base="$T/meta" -Drmorg.descriptor.base="$T/desc" -Drmorg.storage.base="$T/store" \
    -Drmorg.stats.log="$T/download-stats.jsonl" -Dquarkus.http.port="$PORT" \
    -jar "$JAR" > "$T/server.log" 2>&1 &
SERVER_PID=$!

BASE="http://localhost:$PORT"
for _ in $(seq 1 60); do
    curl -sf "$BASE/api/stats/overview" > /dev/null 2>&1 && break
    kill -0 "$SERVER_PID" 2>/dev/null || { echo "Server died during startup:"; tail -20 "$T/server.log"; exit 1; }
    sleep 0.5
done
curl -sf "$BASE/api/stats/overview" > /dev/null || { echo "Server not ready:"; tail -20 "$T/server.log"; exit 1; }

# ---------- Check helpers ----------
pass=0; fail=0
check() { # name expected actual
    if [ "$2" = "$3" ]; then
        pass=$((pass + 1)); echo "PASS  $1"
    else
        fail=$((fail + 1)); echo "FAIL  $1 — expected [$2], got [$3]"
    fi
}
header() { # url header-name
    curl -sI "$1" | tr -d '\r' | awk -F': ' -v h="$(echo "$2" | tr 'A-Z' 'a-z')" 'tolower($1)==h{print $2}'
}
status() { curl -s -o /dev/null -w "%{http_code}" -I "$1"; }

# ---------- File endpoints: HEAD ----------
check "HEAD wav Content-Length"        "1000" "$(header "$BASE/files/wav/100?part=0" Content-Length)"
check "HEAD wav Last-Modified present" "yes"  "$([ -n "$(header "$BASE/files/wav/100?part=0" Last-Modified)" ] && echo yes)"
check "HEAD dat Content-Length"        "1568" "$(header "$BASE/files/dat/100" Content-Length)"
check "HEAD zip has no Content-Length" ""     "$(header "$BASE/files/wavzip/100" Content-Length)"
check "HEAD zip Last-Modified present" "yes"  "$([ -n "$(header "$BASE/files/wavzip/100" Last-Modified)" ] && echo yes)"
check "HEAD unknown id -> 404"         "404"  "$(status "$BASE/files/wav/999?part=0")"
check "HEAD bad part -> 404"           "404"  "$(status "$BASE/files/wav/100?part=7")"

# ---------- File endpoints: GET (declared length must match delivered bytes) ----------
check "GET wav delivered bytes" "1000" "$(curl -s "$BASE/files/wav/100?part=0" | wc -c | tr -d ' ')"
check "GET dat delivered bytes" "1568" "$(curl -s "$BASE/files/dat/100" | wc -c | tr -d ' ')"
if command -v unzip > /dev/null; then
    curl -s -o "$T/dl.zip" "$BASE/files/wavzip/100"
    check "GET zip is a valid archive" "0" "$(unzip -tqq "$T/dl.zip" > /dev/null 2>&1; echo $?)"
fi

# ---------- Stats recording (the three GETs above must have been recorded, HEADs must not) ----------
check "stats: wav GET recorded" "1" "$(grep -c '"id":100,"format":"wav"' "$T/download-stats.jsonl")"
check "stats: dat GET recorded" "1" "$(grep -c '"id":100,"format":"dat"' "$T/download-stats.jsonl")"
check "stats: zip GET recorded" "1" "$(grep -c '"id":100,"format":"zip"' "$T/download-stats.jsonl")"

# ---------- Stats API ----------
monthly="$(curl -s "$BASE/api/stats/downloads/series?granularity=month&from=2025-08-01&to=2025-11-30")"
check "series: gap month filled with 0" "yes" "$(echo "$monthly" | grep -q '{"bucket":"2025-10","count":0}' && echo yes)"
check "series: UTC event lands in Nov (Europe/Zurich)" "yes" "$(echo "$monthly" | grep -q '{"bucket":"2025-11","count":2}' && echo yes)"
weekly="$(curl -s "$BASE/api/stats/downloads/series?granularity=week&from=2025-11-01&to=2025-11-30")"
check "series: weekly W44 has the TZ edge event" "yes" "$(echo "$weekly" | grep -q '{"bucket":"2025-W44","count":1}' && echo yes)"
check "series: bad granularity -> 400" "400" "$(curl -s -o /dev/null -w "%{http_code}" "$BASE/api/stats/downloads/series?granularity=quarter")"

# ---------- Views ----------
check "stats page"      "200" "$(curl -s -o /dev/null -w "%{http_code}" "$BASE/view2/stats")"
check "stylesheet"      "200" "$(curl -s -o /dev/null -w "%{http_code}" "$BASE/view2/css/app.css")"
check "recordings page" "200" "$(curl -s -o /dev/null -w "%{http_code}" "$BASE/view2/recordings/")"

echo
echo "$pass passed, $fail failed"
[ "$fail" -eq 0 ]
