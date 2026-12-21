# homes: /sethome and /home for Arbor

`/sethome` saves where you stand (dimension, position, facing); `/home` takes you back, across
dimensions too. A mod for [Arbor](https://github.com/Arborworks/arbor), the
clean-room Minecraft 26.3 mod loader, built on its public API only.

## Commands

| Command | What it does |
| --- | --- |
| `/sethome [name]` | Save where you stand. No name = `home`. Same name again moves it, after asking you to confirm. Up to 5 homes. |
| `/home [name]` | Go there (action-bar "Welcome home"). Unknown names list your homes. |
| `/delhome <name>` | Delete a home, after asking: the reply has a clickable **[Confirm]** (it runs `/delhome <name> confirm`, valid for 30 seconds). |
| `/homes` | A screen with every home: Go / Delete (asks to confirm) buttons and a "Set home here" field. Without Arbor on the client, the list prints in chat. |
| `/homes respawn [on\|off]` | Opt in to respawning at your default home (`home`) after a death, if it is safe; replaces a bed respawn while on. Off by default, per player. |
| `/homes list`, `/homes rename <old> <new>`, `/homes help` | Chat list, rename, help. |

### In the game

`/sethome` saves where you stand. With no name the home is called `home`; the reply gives the dimension and position:

![The chat reply "Home 'home' set at overworld -1 -60 2. Use /home to come back."](docs/media/homes-sethome.png)

`/homes list` prints every home in chat (here three of the five allowed), with the position of each:

![/homes list in the chat: home, farm and mine with their dimensions and positions, and the hint to use /home <name> and /delhome <name>](docs/media/homes-list-chat.png)

`/homes` on a client with Arbor opens the screen: one row per home with Go and Delete, a name field with "Set home here" (blank means `home`), and Done:

![The Homes screen: "Your homes (3 of 5)" with rows for home, farm and mine, each with Go and Delete buttons, a name field, Set home here and Done](docs/media/homes-screen.png)

Delete asks first, because it cannot be undone:

![The confirmation "Delete home 'mine'? This cannot be undone." with the buttons Yes, delete and Keep it](docs/media/homes-delete-confirm.png)

Go (or `/home farm`) takes you there and says so above the hotbar:

![The action-bar text "Welcome home (farm), ArborDev" after going to the home farm](docs/media/homes-go-home.png)

Names: up to 24 of `a-z 0-9 _ - .` (case is ignored). Needs Arbor 0.8.0 (it never overwrites a data file it cannot read). Homes saved by
the single-home version load unchanged as the home named `home`.

- Homes are Arbor per-player data in a side file next to the server
  (`arbor-data/homes/players/<uuid>.properties`), never in the world save: they survive restarts,
  and removing the mod leaves the world as it was.
- If the home is no longer safe (something solid where your feet or head go, or nothing solid to
  stand on), `/home` says so and does not teleport. It never changes the world to "fix" it.
- Console and command blocks: "Only players have homes."

Until 12-07 this lived in Arbor (then called mc-lathe) as `mods/homes`; it moved here with the code unchanged apart from the package rename.

## Respawn at home

`/homes respawn on` makes the mod take you to your `home` right after you respawn from a death (Arbor's `Events.onPlayerRespawn`,
available since Arbor 0.7.0). It is per player and off by default; the same safety check as `/home` applies, so an unsafe home
leaves you where the game put you, with the reason. A vanilla client needs nothing: the teleport is an ordinary one.
*Removing the mod:* the setting lives in the player's file under `arbor-data/homes/players/`, never in the world save; without
the mod you simply respawn where the game puts you.

## Build and check

Needs a JDK 25 and a checkout of Arbor (default `../arbor`, else the older `../mc-arbor`; `ARBOR_REPO=PATH` or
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
3. **Confirmations.** `/delhome home confirm` with no request says "Nothing to confirm"; `/sethome home` on an
   existing home and `/delhome home` ask first and change nothing; the `confirm` form moves and deletes it.
4. **Respawn at home.** In survival, the bot sets its home 20 blocks from the spawn and is killed: with the
   option off (the default) the respawn moves nobody. After `/homes respawn on` it is killed again and the mod
   takes it to the home; the setting is in the player's file under `arbor-data/homes/players/` and not in the world.

Game files are never in this repo: `MC_SERVER_JAR` (default `$ARBOR_DL/jar/server.jar`). The server
only starts if the Minecraft EULA was accepted (`ARBOR_EULA_FILE`, see the top of `check.sh`). The
test server is bound to 127.0.0.1 and runs in offline mode.

`check.sh` needs the official 26.3 server jar, a JDK 25, an eula.txt you accepted, and an Arbor checkout
(`ARBOR_REPO`, default `../arbor`, else `../mc-arbor`). On pull requests the maintainer's own runner runs it and posts the
`localci` check (`.github/workflows/check.yml`; on GitHub that job is skipped, so no hosted runner starts).

## Install

Put `homes.jar` in the server's `mods/` folder next to the Arbor agent (see Arbor's README).

## License

MIT, see `LICENSE`.
