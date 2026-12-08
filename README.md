# mc-arbor-homes: /sethome and /home for Arbor

`/sethome` saves where you stand (dimension, position, facing); `/home` takes you back, across
dimensions too. A mod for [Arbor](https://github.com/dmccoystephenson/mc-arbor) (private repo `mc-arbor`), the
clean-room Minecraft 26.3 mod loader, built on its public API only.

- Homes are Arbor per-player data in a side file next to the server
  (`arbor-data/homes/players/<uuid>.properties`), never in the world save: they survive restarts,
  and removing the mod leaves the world as it was.
- If the home is no longer safe (something solid where your feet or head go, or nothing solid to
  stand on), `/home` says so and does not teleport. It never changes the world to "fix" it.
- Console and command blocks: "Only players have homes."

Until 12-07 this lived in Arbor (then called mc-lathe) as `mods/homes`; it moved here with the code unchanged apart from the package rename.

## Build and check

Needs a JDK 25 and a checkout of Arbor (default `../mc-arbor`; `ARBOR_REPO=PATH` or
`-ParborRepo=PATH` changes it). Gradle builds the mod against that checkout's `api` (a composite build:
`includeBuild` in `settings.gradle.kts`, `compileOnly("dev.danielstephenson.arbor:api")`), so
nothing has to be published.

```sh
JAVA_HOME=/path/to/jdk-25 ./gradlew jar        # build/libs/homes.jar
JAVA_HOME=/path/to/jdk-25 ./check.sh           # the gate: build + a real 26.3 server, pass or fail
```

`./check.sh` builds `homes.jar` and Arbor's agent, then runs `scripts/run-homes-test.sh` on a fresh
flat world in a temporary folder (deleted afterwards), with Arbor's test-server helpers
(`scripts/test-server-lib.sh` there) and scripted client (`scripts/join_bot.py` there,
`--set-cmd=sethome --back-cmd=home`). Proof lines it waits for:
1. **First run.** The bot joins and runs `/home` ("You have no home yet") and `/sethome`. The console
   moves it to the Nether; the bot runs `/home` and is back in the Overworld. It leaves; the server stops.
2. **Second run, same world.** The bot is moved 20 blocks away and `/home` takes it back from the saved
   data (it was offline when the server stopped). The console puts stone where it stands; `/home`
   refuses ("not safe right now") and changes nothing.

Game files are never in this repo: `MC_SERVER_JAR` (default `$ARBOR_DL/jar/server.jar`). The server
only starts if the Minecraft EULA was accepted (`ARBOR_EULA_FILE`, see the top of `check.sh`). The
test server is bound to 127.0.0.1 and runs in offline mode.

On pull requests `check.sh` runs through localci on the owner's machine
(`.github/workflows/check.yml`; on GitHub the job is skipped by its `if`, so no hosted runner starts). The job builds against the machine's mc-arbor checkout at its last-fetched `origin/main` (localci jobs have no GitHub credentials).

## Install

Put `homes.jar` in the server's `mods/` folder next to the Arbor agent (see Arbor's README).

## License

MIT, see `LICENSE`.
