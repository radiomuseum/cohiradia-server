#!/usr/bin/env bash
#
# End-to-end smoke test for cohiradia-server: starts the uber-jar against synthetic test data in a
# temp directory and verifies the file endpoints (HEAD/GET headers, delivered bytes, 404s), the
# access control, download-stats recording and the stats API (time buckets, gap filling, timezone edge case).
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

# ---------- Access: session cookie and signed links of the initial admin (user id 1) ----------
SECRET="smoke-test-secret"
EXPIRES=$(($(date +%s) + 3600))
hmac() { printf '%s' "$1" | openssl dgst -sha256 -hmac "$SECRET" | awk '{print $NF}'; }
signed() { # path [part] -> signed download URL
    echo "$BASE$1?${2:+part=$2&}u=1&exp=$EXPIRES&sig=$(hmac "download|$1|${2:-}|1|$EXPIRES")"
}
COOKIE="cohiradia_session=1.$EXPIRES.magic-link.$(hmac "session|1|$EXPIRES|magic-link")"

# ---------- Start server ----------
"$JAVA" \
    -Drmorg.meta.base="$T/meta" -Drmorg.descriptor.base="$T/desc" -Drmorg.storage.base="$T/store" \
    -Drmorg.stats.log="$T/download-stats.jsonl" -Drmorg.auth.db="$T/auth.db" \
    -Drmorg.auth.secret="$SECRET" -Drmorg.auth.initial-admin="admin@example.org" -Dquarkus.http.port="$PORT" \
    -jar "$JAR" > "$T/server.log" 2>&1 &
SERVER_PID=$!

BASE="http://localhost:$PORT"
for _ in $(seq 1 60); do
    curl -sf "$BASE/api/metadata" > /dev/null 2>&1 && break
    kill -0 "$SERVER_PID" 2>/dev/null || { echo "Server died during startup:"; tail -20 "$T/server.log"; exit 1; }
    sleep 0.5
done
curl -sf "$BASE/api/metadata" > /dev/null || { echo "Server not ready:"; tail -20 "$T/server.log"; exit 1; }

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

WAV="$(signed /files/wav/100 0)"
DAT="$(signed /files/dat/100)"
ZIP="$(signed /files/wavzip/100)"

# ---------- Access control ----------
code() { curl -s -o /dev/null -w "%{http_code}" "$@"; }
check "anonymous download -> 401"      "401" "$(code "$BASE/files/wav/100?part=0")"
check "anonymous view -> 401"          "401" "$(code "$BASE/view/recordings")"
check "browser is sent to the login"   "303" "$(code -H "Accept: text/html" "$BASE/view/recordings")"
check "session gets a signed link"     "302" "$(code -b "$COOKIE" "$BASE/files/wav/100?part=0")"
check "tampered link -> 401"           "401" "$(code "${WAV/part=0/part=1}")"
check "userinfo without session"       '{"authenticated":false}' "$(curl -s "$BASE/api/userinfo")"
check "torrent disabled -> 404"        "404" "$(code -b "$COOKIE" "$BASE/files/torrent/100")"

# ---------- File endpoints: HEAD ----------
check "HEAD wav Content-Length"        "1000"  "$(header "$WAV" Content-Length)"
check "HEAD wav Last-Modified present" "yes"   "$([ -n "$(header "$WAV" Last-Modified)" ] && echo yes)"
check "HEAD wav Accept-Ranges"         "bytes" "$(header "$WAV" Accept-Ranges)"
check "HEAD dat Content-Length"        "1568"  "$(header "$DAT" Content-Length)"
check "HEAD zip has no Content-Length" ""      "$(header "$ZIP" Content-Length)"
check "HEAD zip Last-Modified present" "yes"   "$([ -n "$(header "$ZIP" Last-Modified)" ] && echo yes)"
check "HEAD zip Accept-Ranges none"    "none"  "$(header "$ZIP" Accept-Ranges)"
check "HEAD unknown id -> 404"         "404"   "$(status "$(signed /files/wav/999 0)")"
check "HEAD bad part -> 404"           "404"   "$(status "$(signed /files/wav/100 7)")"

# ---------- File endpoints: GET (declared length must match delivered bytes) ----------
curl -s -o "$T/full.wav" "$WAV"
curl -s -o "$T/full.dat" "$DAT"
check "GET wav delivered bytes" "1000" "$(wc -c < "$T/full.wav" | tr -d ' ')"
check "GET dat delivered bytes" "1568" "$(wc -c < "$T/full.dat" | tr -d ' ')"
check "GET dat matches source"  "yes"  "$(cmp -s "$T/full.dat" <(tail -c +217 "$T/data/part0.wav"; tail -c +217 "$T/data/part1.wav") && echo yes)"
if command -v unzip > /dev/null; then
    curl -s -o "$T/dl.zip" "$ZIP"
    check "GET zip is a valid archive" "0" "$(unzip -tqq "$T/dl.zip" > /dev/null 2>&1; echo $?)"
fi

# ---------- Range requests / resume ----------
get_range() { # url range-header -> status + body in $T/range.bin + headers in $T/range.hdr
    curl -s -D "$T/range.hdr" -o "$T/range.bin" -w "%{http_code}" -H "Range: $2" "$1"
}
range_header() { tr -d '\r' < "$T/range.hdr" | awk -F': ' -v h="$(echo "$1" | tr 'A-Z' 'a-z')" 'tolower($1)==h{print $2}'; }

check "wav mid-range -> 206"        "206"                "$(get_range "$WAV" "bytes=200-499")"
check "wav mid-range Content-Range" "bytes 200-499/1000" "$(range_header Content-Range)"
check "wav mid-range bytes"         "300"                "$(wc -c < "$T/range.bin" | tr -d ' ')"
check "wav mid-range content"       "yes"                "$(cmp -s "$T/range.bin" <(tail -c +201 "$T/full.wav" | head -c 300) && echo yes)"
check "wav suffix range -> 206"     "206"                "$(get_range "$WAV" "bytes=-100")"
check "wav suffix Content-Range"    "bytes 900-999/1000" "$(range_header Content-Range)"
check "wav suffix content"          "yes"                "$(cmp -s "$T/range.bin" <(tail -c 100 "$T/full.wav") && echo yes)"
check "wav open-ended -> 206"       "206"                "$(get_range "$WAV" "bytes=500-")"
check "wav open-ended bytes"        "500"                "$(wc -c < "$T/range.bin" | tr -d ' ')"
check "wav range out of bounds -> 416" "416"             "$(get_range "$WAV" "bytes=9999-")"
check "wav 416 Content-Range"       "bytes */1000"       "$(range_header Content-Range)"
check "wav invalid range -> full 200" "200"              "$(get_range "$WAV" "bytes=500-200")"

check "dat range across part boundary -> 206" "206"      "$(get_range "$DAT" "bytes=700-899")"
check "dat boundary Content-Range"  "bytes 700-899/1568" "$(range_header Content-Range)"
check "dat boundary content"        "yes"                "$(cmp -s "$T/range.bin" <(tail -c +701 "$T/full.dat" | head -c 200) && echo yes)"

# Real resume: keep the first 500 bytes, let curl -C - fetch the rest, result must match the original.
head -c 500 "$T/full.wav" > "$T/resume.wav"
curl -s -C - -o "$T/resume.wav" "$WAV"
check "curl -C - resume completes file" "yes" "$(cmp -s "$T/resume.wav" "$T/full.wav" && echo yes)"

# ---------- Stats recording ----------
# Counted: the plain wav GET, the ignored invalid range answered with a full 200, and the two
# resumes that ran to the end of the file. HEADs and ranges ending earlier or suffix probes never count.
check "stats: full wav deliveries and completed resumes counted" "4" "$(grep -c '"id":100,"format":"wav"' "$T/download-stats.jsonl")"
check "stats: dat GET recorded, ranges not"            "1" "$(grep -c '"id":100,"format":"dat"' "$T/download-stats.jsonl")"
check "stats: zip GET recorded"                        "1" "$(grep -c '"id":100,"format":"zip"' "$T/download-stats.jsonl")"

# ---------- Stats API ----------
monthly="$(curl -s -b "$COOKIE" "$BASE/api/stats/downloads/series?granularity=month&from=2025-08-01&to=2025-11-30")"
check "series: gap month filled with 0" "yes" "$(echo "$monthly" | grep -q '{"bucket":"2025-10","count":0}' && echo yes)"
check "series: UTC event lands in Nov (Europe/Zurich)" "yes" "$(echo "$monthly" | grep -q '{"bucket":"2025-11","count":2}' && echo yes)"
weekly="$(curl -s -b "$COOKIE" "$BASE/api/stats/downloads/series?granularity=week&from=2025-11-01&to=2025-11-30")"
check "series: weekly W44 has the TZ edge event" "yes" "$(echo "$weekly" | grep -q '{"bucket":"2025-W44","count":1}' && echo yes)"
check "series: bad granularity -> 400" "400" "$(curl -s -b "$COOKIE" -o /dev/null -w "%{http_code}" "$BASE/api/stats/downloads/series?granularity=quarter")"

# ---------- Views ----------
check "stats page"      "200" "$(curl -s -b "$COOKIE" -o /dev/null -w "%{http_code}" "$BASE/view/stats")"
check "stylesheet"      "200" "$(curl -s -o /dev/null -w "%{http_code}" "$BASE/view/css/app.css")"
check "recordings page" "200" "$(curl -s -b "$COOKIE" -o /dev/null -w "%{http_code}" "$BASE/view/recordings/")"

echo
echo "$pass passed, $fail failed"
[ "$fail" -eq 0 ]
