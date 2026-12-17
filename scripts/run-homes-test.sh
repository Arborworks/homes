#!/usr/bin/env bash
# Proves homes on a real 26.3 server with the arbor agent, a fresh flat world and arbor's
# scripted client (scripts/join_bot.py there), using arbor's own test-server helpers.
#
#   JAVA_HOME=<jdk 25> MC_SERVER_JAR=<official server.jar> ARBOR_REPO=<arbor checkout> \
#     ARBOR_SERVER_DIR=<empty folder with the accepted eula.txt> scripts/run-homes-test.sh
#
# 1. The bot joins, runs /home (no home yet: the mod says so) and /sethome. The console moves it to
#    the Nether; the bot runs /home and is back in the Overworld. It leaves; the server stops.
# 2. Same world again: the bot is moved 20 blocks away and /home takes it back from the saved data
#    (the player was offline when the server stopped). The console then puts stone where it stands
#    and /home refuses ("not safe right now"), changing nothing.
# 3. Deleting or overwriting asks first: /delhome confirm with no request does nothing; /sethome on an
#    existing home and /delhome reply with a question; the same command plus "confirm" does it.
# Loopback only (127.0.0.1), offline mode; the server is stopped by its own PID every time.
set -euo pipefail
HERE="$(cd "$(dirname "$0")/.." && pwd)"
: "${JAVA_HOME:?set JAVA_HOME to a JDK 25}"
: "${MC_SERVER_JAR:?set MC_SERVER_JAR to the official server jar}"
: "${ARBOR_SERVER_DIR:?set ARBOR_SERVER_DIR to the test server folder}"
if [ -z "${ARBOR_REPO:-}" ]; then ARBOR_REPO="$HERE/../arbor"; [ -d "$ARBOR_REPO" ] || ARBOR_REPO="$HERE/../mc-arbor"; fi
ARBOR_REPO="$(cd "$ARBOR_REPO" && pwd)"
DIR="$ARBOR_SERVER_DIR"
PORT="${ARBOR_PORT:-25591}"
source "$ARBOR_REPO/scripts/test-server-lib.sh"

arbor_port_free "$PORT" || { echo "port $PORT is in use; set ARBOR_PORT" >&2; exit 1; }
arbor_prepare_dir "$DIR" "$PORT" 1
rm -f "$DIR"/mods/*.jar
cp "$HERE/build/libs/homes.jar" "$DIR/mods/"
export ARBOR_AGENT="$ARBOR_REPO/build/jars/arbor-agent.jar"
BOT=(python3 -I "$ARBOR_REPO/scripts/join_bot.py" "$PORT" HomeBot)
CMDS=(--set-cmd=sethome --back-cmd=home)
cd "$DIR"
trap arbor_cleanup EXIT

start_server console.log
wait_for '1 mod(s) loaded' 60
wait_for 'loaded: /sethome, /home, /delhome, /homes (game 26.3)' 60
wait_for 'Done (' 240
"${BOT[@]}" 30 --mark --back --run="home nowhere" "${CMDS[@]}" > bot.log 2>&1 &
BOT_PID=$!
wait_for 'HomeBot has no home' 30
wait_for "home 'home' of HomeBot set at minecraft:overworld" 30
echo "execute in minecraft:the_nether run tp HomeBot 8 100 8" >&3
wait_for 'teleported HomeBot home from minecraft:the_nether .* to minecraft:overworld .*; now at minecraft:overworld' 30
wait_for 'HomeBot left the game' 40      # offline before the server stops
wait "$BOT_PID" || true
cat bot.log
expect 'got reply: .*You have no home yet' bot.log "the no-home reply"
expect "got reply: .*Home 'home' set at" bot.log "the home-set reply"
expect "got reply: .*no home named 'nowhere'" bot.log "the unknown-home reply (lists your homes)"
expect 'respawn packet' bot.log "the dimension change"
expect 'back at the saved spot' bot.log "the bot coming home"
stop_server
grep -E 'arbor' console.log | grep -v hooked

start_server console2.log
wait_for 'Done (' 240
"${BOT[@]}" 20 --back --run="homes" "${CMDS[@]}" > bot2.log 2>&1 &
BOT_PID=$!
wait_for 'HomeBot joined the game' 30
sleep 2
echo "tp HomeBot ~20 ~ ~" >&3            # away from home; the bot then runs /home
wait_for 'teleported HomeBot home from minecraft:overworld' 30
echo "execute at HomeBot run setblock ~ ~ ~ minecraft:stone" >&3
wait_for 'home of HomeBot is not safe (stone where your feet go' 30
wait "$BOT_PID" || true
cat bot2.log
expect 'got reply: .*is not safe right now' bot2.log "the unsafe-home reply"
expect 'got reply: .*Your homes \(1 of 5\)' bot2.log "the /homes chat fallback (the bot has no Arbor client, so no screen opens)"
# Destructive commands ask first: each step is one bot run, well inside the 30 s the request lasts.
step() { # log command: the bot joins, runs one command, leaves
  "${BOT[@]}" 6 --run="$2" > "$1" 2>&1 || true
  cat "$1"
}
sleep 3
step bot3.log "delhome home confirm"
expect 'got reply: .*Nothing to confirm' bot3.log "confirm without a request does nothing"
sleep 3
step bot4.log "sethome home"
expect 'got reply: .*Move it to where you stand' bot4.log "sethome on an existing home asks first"
sleep 3
step bot5.log "sethome home confirm"
expect "got reply: .*Moved home 'home'" bot5.log "sethome confirm moves the home"
sleep 3
step bot6.log "delhome home"
expect 'got reply: .*Delete home .home.*This cannot be undone' bot6.log "delhome asks first"
if grep -q 'deleted$' console2.log; then echo "delhome deleted without confirm" >&2; exit 1; fi
sleep 3
step bot7.log "delhome home confirm"
expect "got reply: .*Deleted home 'home'" bot7.log "delhome confirm deletes"
wait_for "home 'home' of HomeBot deleted" 10
stop_server
grep -E 'arbor' console2.log | grep -v hooked

# 3. Respawn at home (Events.onPlayerRespawn, Arbor 0.7.0): the bot, in survival, sets its home 20 blocks from the
#    spawn, turns /homes respawn on, is killed and respawns: the mod takes it to the home. With the option off
#    (the default) a death moves nobody.
start_server console3.log
wait_for 'Done (' 240
HomeBot3=(python3 -I "$ARBOR_REPO/scripts/join_bot.py" "$PORT" HomeBot --events)
"${HomeBot3[@]}" 70 > bot3.log 2>&1 &
BOT_PID=$!
wait_for 'HomeBot joined the game' 30
echo "gamemode survival HomeBot" >&3
echo "tp HomeBot ~20 ~ ~" >&3
sleep 1
echo "execute as HomeBot run sethome" >&3
wait_for "home 'home' of HomeBot set at" 30
echo "kill HomeBot" >&3
sleep 2
echo 'tellraw HomeBot "arbor-cue respawn"' >&3
sleep 4
[ "$(grep -c 'respawned: going to home' console3.log)" = 0 ] || { echo "respawn at home ran while off" >&2; exit 1; }
echo "execute as HomeBot run homes respawn on" >&3
wait_for 'HomeBot turned respawn at home on' 30
echo "kill HomeBot" >&3
sleep 2
echo 'tellraw HomeBot "arbor-cue respawn"' >&3
wait_for 'HomeBot respawned: going to home' 30
wait_for 'teleported HomeBot home from .* to minecraft:overworld' 30
echo 'tellraw HomeBot "arbor-cue leave"' >&3
wait "$BOT_PID" || true
stop_server
grep -q 'respawn.at.home=on' arbor-data/homes/players/*.properties || { echo "the option is not in the player data" >&2; exit 1; }
grep -rIl 'respawn.at.home' world* 2>/dev/null && { echo "the option leaked into the world" >&2; exit 1; }
trap - EXIT
