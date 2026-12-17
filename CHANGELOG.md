# Changelog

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
