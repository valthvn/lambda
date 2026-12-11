#!/usr/bin/env bash
# Ticket 22 coordinator runner: ONE Baritone benchmark scenario per invocation.
#
#   ./run-scenario.sh <scenario-id> <repeats> <log-path>
#
# Encapsulates the proven local setup: starts Xvfb (:99) and the local
# Paper 1.21.11 + GrimAC 2.3.75 test server (superflat world, offline mode,
# bench accounts pre-OP'd), runs the Fabric dev client headlessly with the
# pathbench auto-driver configured for exactly this scenario, waits for the
# harness report (hard timeout), then shuts client and server down cleanly
# and appends EXIT:<code> to the scenario log. Exit code 0 iff the harness
# wrote a report for this scenario in run/lambda/path-bench/.
#
# Optional env: RESET_WORLD=1 wipes the generated world before starting
# (server stopped state only). TIMEOUT_S overrides the 900s client timeout.

set -u

SCENARIO="${1:?usage: run-scenario.sh <scenario-id> <repeats> <log-path>}"
REPEATS="${2:?usage: run-scenario.sh <scenario-id> <repeats> <log-path>}"
LOG="${3:?usage: run-scenario.sh <scenario-id> <repeats> <log-path>}"
TIMEOUT_S="${TIMEOUT_S:-900}"

# Paths default to the local coordinator setup; CI overrides them via env.
WORKTREE="${WORKTREE:-/tmp/opencode/vendetta-22}"
SERVER_DIR="${SERVER_DIR:-/tmp/opencode/vendetta-22-server}"
XVFB_BIN="${XVFB_BIN:-/tmp/opencode/xvfb-pkg/usr/bin/Xvfb}"
DISPLAY_NUM="${DISPLAY_NUM:-:99}"
SERVER_LOG="${LOG%.log}-server.log"
REPORT_DIR="$WORKTREE/run/lambda/path-bench"
RCON_PY="${RCON_PY:-/tmp/opencode/vendetta-22-rcon.py}"

CLIENT_PID=""
SERVER_PID=""

log() { echo "[run-scenario] $*"; }
die() { echo "[run-scenario] ERROR: $*" >&2; cleanup; exit 1; }

rcon() {
    # Best effort: bundled RCON helper, password vendetta19 (see server.properties).
    if [ -f "$RCON_PY" ]; then
        python3 "$RCON_PY" "$*" >/dev/null 2>&1 || true
    fi
}

cleanup() {
    # Client: stop the game JVM (and its Gradle wrapper) without touching Paper.
    if [ -n "$CLIENT_PID" ]; then
        kill "$CLIENT_PID" 2>/dev/null || true
    fi
    pkill -f KnotClient 2>/dev/null || true
    sleep 2
    pkill -9 -f KnotClient 2>/dev/null || true

    # Server: graceful stop over RCON so the world saves; fall back to TERM.
    if pgrep -f "paper.jar nogui" >/dev/null 2>&1; then
        rcon stop
        for _ in 1 2 3 4 5 6 7 8 9 10; do
            pgrep -f "paper.jar nogui" >/dev/null 2>&1 || break
            sleep 2
        done
        pkill -f "paper.jar nogui" 2>/dev/null || true
        sleep 3
        pkill -9 -f "paper.jar nogui" 2>/dev/null || true
    fi
}

trap cleanup EXIT INT TERM

# --- preflight ------------------------------------------------------------
[ -e "$WORKTREE/.git" ] || die "worktree not found: $WORKTREE"
[ -f "$SERVER_DIR/paper.jar" ] || die "paper.jar missing in $SERVER_DIR"
[ -f "$SERVER_DIR/plugins/grimac.jar" ] || die "grimac.jar missing in $SERVER_DIR/plugins"
[ -x "$XVFB_BIN" ] || die "Xvfb binary missing: $XVFB_BIN"
mkdir -p "$(dirname "$LOG")" "$REPORT_DIR"

# --- pre-OP bench names (dev bootstrap may join as Steve or LambdaBench) --
python3 - "$SERVER_DIR/ops.json" <<'PYEOF' || die "ops.json preparation failed"
import hashlib, json, sys, uuid
path = sys.argv[1]
def offline_uuid(name):
    d = bytearray(hashlib.md5(("OfflinePlayer:" + name).encode()).digest())
    d[6] = (d[6] & 0x0F) | 0x30
    d[8] = (d[8] & 0x3F) | 0x80
    return str(uuid.UUID(bytes=bytes(d)))
try:
    ops = json.load(open(path))
except Exception:
    ops = []
names = {op.get("name") for op in ops}
for name in ("LambdaBench", "Steve"):
    if name not in names:
        ops.append({"uuid": offline_uuid(name), "name": name,
                    "level": 4, "bypassesPlayerLimit": True})
json.dump(ops, open(path, "w"))
print("ops prepared:", ", ".join(sorted(names | {"LambdaBench", "Steve"})))
PYEOF

# --- optional world reset (only ever with the server stopped) -------------
if [ "${RESET_WORLD:-0}" = "1" ]; then
    if pgrep -f "paper.jar nogui" >/dev/null 2>&1; then
        die "RESET_WORLD=1 refused while a Paper server is running"
    fi
    rm -rf "$SERVER_DIR/world" "$SERVER_DIR/world_nether" "$SERVER_DIR/world_the_end"
    log "world reset done"
fi

# --- Xvfb ------------------------------------------------------------------
# Readiness via the X socket (xdpyinfo is absent on bare CI runners).
x_ready() {
    [ -S "/tmp/.X11-unix/X${DISPLAY_NUM#:}" ] && return 0
    command -v xdpyinfo >/dev/null 2>&1 && DISPLAY=$DISPLAY_NUM xdpyinfo >/dev/null 2>&1
}
XVFB_LOG="${TMPDIR:-/tmp}/vendetta22-xvfb.log"
if ! x_ready; then
    mkdir -p "$(dirname "$XVFB_LOG")"
    setsid bash -c "exec '$XVFB_BIN' $DISPLAY_NUM -screen 0 1280x720x24 > '$XVFB_LOG' 2>&1" \
        < /dev/null > /dev/null 2>&1 &
    for _ in 1 2 3 4 5 6 7 8 9 10; do
        x_ready && break
        sleep 1
    done
    if ! x_ready; then
        echo "[run-scenario] Xvfb log tail:" >&2
        tail -n 10 "$XVFB_LOG" >&2 2>/dev/null || true
        die "Xvfb $DISPLAY_NUM did not come up"
    fi
    log "Xvfb started on $DISPLAY_NUM"
fi

# --- Paper + GrimAC server --------------------------------------------------
if pgrep -f "paper.jar nogui" >/dev/null 2>&1; then
    log "reusing already-running Paper server"
else
    (cd "$SERVER_DIR" && setsid bash -c "exec java -Xms256M -Xmx768M -jar paper.jar nogui < /dev/null > '$SERVER_LOG' 2>&1" \
        < /dev/null > /dev/null 2>&1 &)
    log "Paper starting, log: $SERVER_LOG"
    server_ready=0
    for _ in $(seq 1 90); do
        if grep -aq "Done (" "$SERVER_LOG" 2>/dev/null; then
            server_ready=1
            break
        fi
        sleep 2
    done
    [ "$server_ready" = "1" ] || die "Paper did not reach Done within 180s (see $SERVER_LOG)"
    log "Paper ready"
fi

# --- client (single scenario, repeats from argv) ----------------------------
before_reports="$(ls "$REPORT_DIR" 2>/dev/null | sort)"
log "launching client: scenario=$SCENARIO repeats=$REPEATS log=$LOG"
(
    cd "$WORKTREE" || exit 99
    export DISPLAY=$DISPLAY_NUM
    export VENDETTA_PATHBENCH_AUTO="$SCENARIO"
    export VENDETTA_PATHBENCH_REPEATS="$REPEATS"
    export VENDETTA_PATHBENCH_GRIMFILE="$SERVER_DIR/logs/latest.log"
    export VENDETTA_PATHBENCH_SERVER="127.0.0.1:25565"
    ./gradlew --no-daemon -Dorg.gradle.jvmargs=-Xmx1024M runClient \
        --args="--username LambdaBench" > "$LOG" 2>&1
    echo "EXIT:$?" >> "$LOG"
) &
CLIENT_PID=$!

# --- wait: report file, driver-finished line, client death, or timeout -----
deadline=$((SECONDS + TIMEOUT_S))
result=""
new_report=""
while [ "$SECONDS" -lt "$deadline" ]; do
    for f in "$REPORT_DIR"/"$SCENARIO"-baritone-*.txt; do
        [ -e "$f" ] || continue
        base="$(basename "$f")"
        if ! printf '%s\n' "$before_reports" | grep -qx "$base"; then
            new_report="$f"
            break
        fi
    done
    [ -n "$new_report" ] && { result="report"; break; }
    if grep -aq "Pathbench auto-run finished" "$LOG" 2>/dev/null; then
        result="driver-finished"
        break
    fi
    kill -0 "$CLIENT_PID" 2>/dev/null || { result="client-exited"; break; }
    sleep 5
done
[ -n "$result" ] || result="timeout"

# The harness writes the report exactly when a session finishes; give the
# client a few seconds to flush, then re-check once for late reports.
sleep 5
if [ -z "$new_report" ]; then
    for f in "$REPORT_DIR"/"$SCENARIO"-baritone-*.txt; do
        [ -e "$f" ] || continue
        base="$(basename "$f")"
        printf '%s\n' "$before_reports" | grep -qx "$base" || new_report="$f"
    done
fi

# --- verdict ----------------------------------------------------------------
# Ensure the client log carries an EXIT line even when we had to kill it.
if ! grep -aq "^EXIT:" "$LOG" 2>/dev/null; then
    echo "EXIT:script-killed ($result)" >> "$LOG"
fi

if [ -n "$new_report" ]; then
    log "SUCCESS ($result): report=$new_report"
    echo "$new_report" > "${LOG%.log}.report-path"
    trap - EXIT
    cleanup
    exit 0
fi

log "FAILURE ($result): no new report for $SCENARIO (see $LOG and $SERVER_LOG)"
trap - EXIT
cleanup
exit 1
