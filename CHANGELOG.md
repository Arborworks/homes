# Changelog

## Unreleased

- `/delhome` and `/sethome` on an existing home ask first: the reply has a clickable [Confirm] (or the command to type) that runs the same command with `confirm`, valid for 30 seconds per player and home. `confirm` without a request does nothing.
- The question names the spot: a confirm only counts if the home is still where the question said and (for `/sethome`) you still stand where you stood then; otherwise nothing changes. The Homes screen asks too: Set home here on an existing name shows a Move it / Keep it step, and Delete confirms against the same spot.
- A home whose stored value cannot be read counts as existing: `/sethome` asks before replacing it (the only way to repair it), `/homes rename` will not overwrite it.
- Scripts, command blocks or macros that ran `/sethome <name>` on an existing home or `/delhome` as a player now get the question and must send the same command with `confirm` as well.

## 0.2.1 (2026-12-16)

- Fixed: when the server cannot save (a full disk), setting or deleting a home and `/homes respawn` now tell the player that nothing was changed.
- Requires Arbor 0.8.0: older versions treated an unreadable homes file as empty, so the next save could overwrite it.

## 0.2.0 (2026-12-15)

- Fixed: a saved home with a non-finite or absurd coordinate is ignored instead of teleporting a player there.
- `/homes respawn on|off`: opt in to respawning at your home after a death (`Events.onPlayerRespawn`, Arbor 0.7.0, so `requires-arbor` is unchanged). Off by default; the safety check of `/home` applies.
- Named homes: `/sethome [name]`, `/home [name]`, `/delhome <name>`, up to 5 per player. The old single home is the one named `home`; existing data loads unchanged.
- `/homes` opens a server screen (Arbor 0.7.0) listing homes with Go and Delete buttons (delete asks to confirm) and a Set home here field; chat list for clients without Arbor. `/homes list|rename|help`.
- Clearer messages: no homes, unknown name (lists your homes), limit reached, bad name.
- Requires Arbor 0.7.0.
