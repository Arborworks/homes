#!/usr/bin/env bash
# Real-server proof that a kill -9 never costs a player a home: bots run /sethome, /homes rename and /delhome, the
# server is killed at several moments (straight after a success message, in the middle of a burst), restarted on the
# same world, and the saved homes are compared with what the log says was done. Modelled on the economy crash test.
#
#   JAVA_HOME=<jdk 25> MC_SERVER_JAR=<official server.jar> ARBOR_REPO=<arbor checkout, built: ./gradlew jars> \
#     ARBOR_SERVER_DIR=<empty folder with the accepted eula.txt> /root/scratch/heavy-run.sh scripts/run-homes-crash-test.sh
#   (build/libs/homes.jar must exist: ./gradlew -ParborRepo=<arbor> jar)
#
# Rounds, each its own bot (so its own file arbor-data/homes/players/<uuid>.properties) and its own kill:
#  A. three /sethome, the kill comes the moment the third success line is in the log
#  B. a burst without waiting (5 sets, rename, delete, set), kill after 0.2 s: the file is the state after SOME prefix of the
#     burst, never anything else, and never fewer ops than the log acknowledged
#  C. rename acknowledged, kill at once     D. delete acknowledged, kill at once
#  E. after all restarts: a new /sethome works beside any leftover .tmp file, and the server log has no read errors.
# Loopback only (127.0.0.1), offline mode, our own server PID only. Needs ~2 GB RAM; takes some minutes.
set -euo pipefail
HERE="$(cd "$(dirname "$0")/.." && pwd)"
: "${JAVA_HOME:?set JAVA_HOME to a JDK 25}"
: "${MC_SERVER_JAR:?set MC_SERVER_JAR to the official server jar}"
: "${ARBOR_SERVER_DIR:?set ARBOR_SERVER_DIR to the test server folder}"
if [ -z "${ARBOR_REPO:-}" ]; then ARBOR_REPO="$HERE/../arbor"; [ -d "$ARBOR_REPO" ] || ARBOR_REPO="$HERE/../mc-arbor"; fi
ARBOR_REPO="$(cd "$ARBOR_REPO" && pwd)"
DIR="$ARBOR_SERVER_DIR"
PORT="${ARBOR_PORT:-25651}"
source "$ARBOR_REPO/scripts/test-server-lib.sh"

[ -f "$HERE/build/libs/homes.jar" ] || { echo "no $HERE/build/libs/homes.jar: build it first" >&2; exit 1; }
[ -f "$ARBOR_REPO/build/jars/arbor-agent.jar" ] || { echo "no arbor agent jar: run ./gradlew jars in $ARBOR_REPO" >&2; exit 1; }
arbor_port_free "$PORT" || { echo "port $PORT is in use; set ARBOR_PORT" >&2; exit 1; }
arbor_prepare_dir "$DIR" "$PORT" 1
rm -f "$DIR"/mods/*.jar
cp "$HERE/build/libs/homes.jar" "$DIR/mods/"
export ARBOR_AGENT="$ARBOR_REPO/build/jars/arbor-agent.jar"
BOT_PY="$ARBOR_REPO/scripts/join_bot.py"
cd "$DIR"
trap 'arbor_cleanup; [ -n "${BOT_PID:-}" ] && kill "$BOT_PID" 2>/dev/null || true' EXIT

BOT_PID=""
join_bot() { # name  (the bot only joins and then waits; commands come from the console: execute as <name> run ...)
  python3 -I "$BOT_PY" "$PORT" "$1" "$(bot_stay 300)" --events > "bot_$1_$2.log" 2>&1 &
  BOT_PID=$!
  wait_for "$1 joined the game" 60
  sleep 3
}
as() { echo "execute as $1 run ${*:2}" >&3; }
put() { # bot name x z: stand at x,z then /sethome name
  echo "tp $1 $3 -60 $4" >&3
  as "$1" sethome "$2"
}
kill_hard() { # kill -9 our own server PID: no save, no shutdown hook; then the bot's own PID
  kill -9 "$PID"; wait "$PID" 2>/dev/null || true; exec 3>&-; rm -f console.in; PID=""
  if [ -n "$BOT_PID" ]; then kill "$BOT_PID" 2>/dev/null || true; wait "$BOT_PID" 2>/dev/null || true; BOT_PID=""; fi
}
restart() { # log
  start_server "$1"
  wait_for 'loaded: /sethome, /home, /delhome, /homes' 60
  wait_for 'Done (' 240
}

# /tp to whole-number x z puts the player at the block centre (x.5, z.5): that is the position /sethome stores, so the replay adds 0.5.
# Compares the player's file with what the log acknowledged. ops: set:name:x:z | rename:a:b | del:name, in the order issued.
# The file must equal the state after the first j ops for some j from (acknowledged ops) to (all issued ops): a kill may
# lose or keep only ops that were never acknowledged, and never reorder or half-apply one.
check_homes() { # bot server-log ops...
  local bot=$1 log=$2; shift 2
  python3 -I - "$bot" "$log" "$@" <<'PY'
import hashlib, os, re, sys, uuid
bot, log, ops = sys.argv[1], sys.argv[2], [o.split(":") for o in sys.argv[3:]]
h = bytearray(hashlib.md5(b"OfflinePlayer:" + bot.encode()).digest())
h[6] = (h[6] & 0x0F) | 0x30
h[8] = (h[8] & 0x3F) | 0x80
path = f"arbor-data/homes/players/{uuid.UUID(bytes=bytes(h))}.properties"
text = open(log, errors="replace").read()

def pattern(op):
    if op[0] == "set": return f"home '{op[1]}' of {bot} set at"
    if op[0] == "rename": return f"home '{op[1]}' of {bot} renamed to '{op[2]}'"
    return f"home '{op[1]}' of {bot} deleted"

seen = {}
acked = 0
for op in ops:
    p = pattern(op)
    seen[p] = seen.get(p, 0) + 1
    if text.count(p) >= seen[p]:
        acked += 1
    else:
        break

def replay(n):
    st = {}
    for op in ops[:n]:
        if op[0] == "set": st[op[1]] = (float(op[2]) + 0.5, float(op[3]) + 0.5)
        elif op[0] == "rename": st[op[2]] = st.pop(op[1])
        else: st.pop(op[1], None)
    return st

def unesc(s): return re.sub(r"\\(.)", r"\1", s)
disk = {}
if os.path.exists(path):
    for line in open(path, encoding="utf-8"):
        if not line.strip() or line.startswith("#"): continue
        k, _, v = line.rstrip("\n").partition("=")
        k, v = unesc(k), unesc(v)
        f = v.split("|")
        assert k.startswith("home."), f"unexpected key {k!r} in {path}"
        assert len(f) == 6, f"damaged value {v!r}"
        disk[k[5:]] = (float(f[1]), float(f[3]))
for j in range(acked, len(ops) + 1):
    if replay(j) == disk:
        print(f"{bot}: {acked} of {len(ops)} ops acknowledged; the file is the state after {j}: {sorted(disk)}")
        sys.exit(0)
print(f"{bot}: FAIL file {sorted(disk.items())} matches no state after {acked}..{len(ops)} ops; acknowledged state {sorted(replay(acked).items())}", file=sys.stderr)
sys.exit(1)
PY
}

echo "== round A: kill the moment the third /sethome is acknowledged"
start_server a1.log
wait_for 'loaded: /sethome, /home, /delhome, /homes' 60
wait_for 'Done (' 240
join_bot HomeA a1
put HomeA a1 10 10; wait_for "home 'a1' of HomeA set at" 20
put HomeA a2 20 20; wait_for "home 'a2' of HomeA set at" 20
put HomeA a3 30 30; wait_for "home 'a3' of HomeA set at" 20
kill_hard
restart a2.log
check_homes HomeA a1.log set:a1:10:10 set:a2:20:20 set:a3:30:30
expect 'home .a3. of HomeA' a1.log "a3 was acknowledged"

echo "== round B: a burst without waiting, kill after 0.2 s"
join_bot HomeB b2
put HomeB b1 1 1; put HomeB b2 2 2; put HomeB b3 3 3; put HomeB b4 4 4; put HomeB b5 5 5
as HomeB homes rename b1 x1
as HomeB delhome b2
put HomeB b6 6 6
sleep 0.2
kill_hard
restart b3.log
check_homes HomeB a2.log set:b1:1:1 set:b2:2:2 set:b3:3:3 set:b4:4:4 set:b5:5:5 rename:b1:x1 del:b2 set:b6:6:6

echo "== round C: rename acknowledged, kill at once"
join_bot HomeC c3
put HomeC c1 7 7; wait_for "home 'c1' of HomeC set at" 20
put HomeC c2 8 8; wait_for "home 'c2' of HomeC set at" 20
as HomeC homes rename c1 c9; wait_for "home 'c1' of HomeC renamed to 'c9'" 20
kill_hard
restart c4.log
check_homes HomeC b3.log set:c1:7:7 set:c2:8:8 rename:c1:c9

echo "== round D: delete acknowledged, kill at once"
join_bot HomeD d4
put HomeD d1 11 11; wait_for "home 'd1' of HomeD set at" 20
put HomeD d2 12 12; wait_for "home 'd2' of HomeD set at" 20
as HomeD delhome d1; wait_for "home 'd1' of HomeD deleted" 20
kill_hard
restart d5.log
check_homes HomeD c4.log set:d1:11:11 set:d2:12:12 del:d1

echo "== round E: after the restarts everything still works, and the earlier players are intact"
join_bot HomeA e5
put HomeA a4 40 40; wait_for "home 'a4' of HomeA set at" 20
stop_server
if [ -n "$BOT_PID" ]; then kill "$BOT_PID" 2>/dev/null || true; BOT_PID=""; fi
cat a1.log d5.log > ae.log
check_homes HomeA ae.log set:a1:10:10 set:a2:20:20 set:a3:30:30 set:a4:40:40
for log in a2.log b3.log c4.log d5.log; do
  if grep -E 'could not read|UncheckedIOException|damaged' "$log" | grep -i homes; then echo "restart log $log reports a read error" >&2; exit 1; fi
done
for f in arbor-data/homes/players/*.tmp; do
  [ -e "$f" ] && echo "note: a leftover temp file survived (harmless): $f"
done
trap - EXIT
echo "homes crash test: PASS"
