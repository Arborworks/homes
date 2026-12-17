package dev.danielstephenson.arbor.homes;

import dev.danielstephenson.arbor.api.ArgType;
import dev.danielstephenson.arbor.api.CommandSender;
import dev.danielstephenson.arbor.api.Node;
import dev.danielstephenson.arbor.api.ScreenEvents;
import dev.danielstephenson.arbor.api.ScreenSession;
import dev.danielstephenson.arbor.api.Ui;
import dev.danielstephenson.arbor.api.UiScreen;
import dev.danielstephenson.arbor.api.DataStore;
import dev.danielstephenson.arbor.api.ArborMod;
import dev.danielstephenson.arbor.api.Location;
import dev.danielstephenson.arbor.api.ModContext;
import dev.danielstephenson.arbor.api.ModLogger;
import dev.danielstephenson.arbor.api.Player;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * {@code /sethome} saves where you stand (dimension, position, facing); {@code /home} takes you
 * back, across dimensions too. Homes are arbor per-player data in a side file
 * ({@code arbor-data/homes/players/<uuid>.properties}), never in the world save, so they
 * survive restarts and removing the mod leaves the world as it was.
 *
 * <p>If the home is no longer safe (something solid where you would stand, or nothing to stand
 * on), {@code /home} says so and does not teleport. It never changes the world to "fix" it.
 *
 * <p>Uses only arbor's public API: commands, per-player data, teleport, messages, block lookup.
 */
public final class Homes implements ArborMod {
    /** Blocks a player can stand in. Anything else at the feet or head counts as blocked. */
    static final Set<String> PASSABLE = Set.of("minecraft:air", "minecraft:cave_air", "minecraft:void_air");
    /** Blocks that are no floor: falling or burning. */
    static final Set<String> NO_FLOOR = Set.of("minecraft:air", "minecraft:cave_air", "minecraft:void_air",
            "minecraft:lava", "minecraft:fire", "minecraft:soul_fire");

    /** The default home keeps its original key, so data saved before named homes loads unchanged. */
    static final String DEFAULT = "home";
    static final String PREFIX = "home.";
    static final int MAX_HOMES = 5;
    static final Pattern NAME = Pattern.compile("[a-z0-9_.-]{1,24}");

    private ModContext context;
    private ModLogger log;

    @Override
    public String id() {
        return "homes";
    }

    @Override
    public void onLoad(ModContext context) {
        this.context = context;
        this.log = context.logger();
        context.commands().command("sethome").optionalArgument("name", ArgType.WORD)
                .optionalArgument("confirm", ArgType.WORD).executes(this::setHome);
        context.commands().command("home").optionalArgument("name", ArgType.WORD)
                .executes(s -> withPlayer(s, p -> go(p, s::reply, nameArg(s))));
        context.commands().command("delhome").argument("name", ArgType.WORD)
                .optionalArgument("confirm", ArgType.WORD).executes(s -> withPlayer(s, p -> {
            String name = nameArg(s);
            if (!exists(p, name)) {
                s.reply(unknown(p, name));
                return;
            }
            // the question names the home AND where it is: a home moved or renamed in between is a different question
            String target = "delhome " + name + "|" + describe(location(p, name));
            if (!confirming(s)) {
                confirm.ask(p.uuid(), target);
                Confirm.prompt(p, "Delete home '" + name + "' (" + describe(location(p, name)) + ")? This cannot be undone.",
                        "delhome " + name + " confirm");
            } else if (confirm.take(p.uuid(), target)) {
                s.reply(delete(p, name));
            } else {
                s.reply(nothingPending("/delhome " + name) + " (A request is void when the home was moved or changed.)");
            }
        }));
        context.commands().command("homes")
                .literal("list", c -> c.executes(s -> withPlayer(s, p -> s.reply(listText(p)))))
                .literal("help", c -> c.executes(s -> s.reply(HELP)))
                .literal("rename", c -> c.argument("old", ArgType.WORD).argument("new", ArgType.WORD)
                        .executes(s -> withPlayer(s, p -> s.reply(rename(p, norm(s.args().string("old")),
                                norm(s.args().string("new")))))))
                .literal("respawn", c -> c
                        .literal("on", on -> on.executes(s -> withPlayer(s, p -> setRespawn(s, p, true))))
                        .literal("off", off -> off.executes(s -> withPlayer(s, p -> setRespawn(s, p, false))))
                        .executes(s -> withPlayer(s, p -> s.reply("Respawn at home is " + (respawnAtHome(p) ? "on" : "off")
                                + ". /homes respawn on|off changes it."))))
                .executes(s -> withPlayer(s, this::openScreen));
        // Events.onPlayerRespawn (Arbor 0.7.0): the new player object after a death. Opt-in per player; the home is
        // checked for safety exactly as /home does, and nothing else about the respawn is changed.
        context.events().onPlayerRespawn(p -> {
            if (respawnAtHome(p) && exists(p, DEFAULT)) {
                log.info(p.name() + " respawned: going to home");
                go(p, p::sendMessage, DEFAULT);
            }
        });
        log.info("loaded: /sethome, /home, /delhome, /homes (game " + context.gameVersion() + ")");
    }

    static final String HELP = "Homes: /sethome [name] saves where you stand (no name = 'home'; moving an existing home asks you to confirm); /home [name] takes you "
            + "there; /homes opens your list (/homes list prints it); /homes rename <old> <new>; /delhome <name> (asks you to confirm). "
            + "Up to " + MAX_HOMES + " homes. Names: letters, digits, _ - .";

    private interface PlayerAction {
        void run(Player p);
    }

    private static void withPlayer(CommandSender sender, PlayerAction action) {
        Optional<Player> who = sender.player();
        if (who.isEmpty()) {
            sender.reply("Only players have homes: this needs a player in the game, not the console.");
            return;
        }
        action.run(who.get());
    }

    private final Confirm confirm = new Confirm();

    /** True when the player typed the {@code confirm} word after the command. */
    private static boolean confirming(CommandSender s) {
        return s.args().has("confirm") && norm(s.args().string("confirm")).equals("confirm");
    }

    private static String nothingPending(String command) {
        return "Nothing to confirm: run " + command + " first (a request lasts " + Confirm.TTL_SECONDS
                + " seconds). Nothing was changed.";
    }

    private Location location(Player p, String name) {
        return data(p).get(key(name)).flatMap(Homes::decode).get();
    }

    private static String nameArg(CommandSender s) {
        return s.args().has("name") ? norm(s.args().string("name")) : DEFAULT;
    }

    static String norm(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    static String key(String name) {
        return name.equals(DEFAULT) ? DEFAULT : PREFIX + name;
    }

    static final String RESPAWN_KEY = "respawn.at.home";

    private boolean respawnAtHome(Player p) {
        return data(p).get(RESPAWN_KEY).filter("on"::equals).isPresent();
    }

    void setRespawn(CommandSender s, Player p, boolean on) {
        try {
            if (on) {
                data(p).set(RESPAWN_KEY, "on");
            } else {
                data(p).remove(RESPAWN_KEY);
            }
        } catch (java.io.UncheckedIOException e) {
            s.reply(saveFailed(p, "change respawn at home", e));
            return;
        }
        log.info(p.name() + " turned respawn at home " + (on ? "on" : "off"));
        s.reply(on ? "After you die you will respawn at your home (the one named 'home'), if it is safe. This replaces a bed respawn. /homes respawn off undoes it."
                : "Respawn at home is off: you respawn where the game puts you.");
    }

    private DataStore data(Player p) {
        return context.playerData(p.uuid());
    }

    /** True when a value is stored under the name, even one that cannot be read: an unreadable home is never silently replaced. */
    private boolean present(Player p, String name) {
        return data(p).get(key(name)).isPresent();
    }

    /** The spot of the home for a question, or a note when the stored value cannot be read. */
    private String shownOld(Player p, String name) {
        return data(p).get(key(name)).flatMap(Homes::decode).map(Homes::describe)
                .map(d -> "at " + d).orElse("stored but unreadable (moving it replaces what is stored)");
    }

    private boolean exists(Player p, String name) {
        return data(p).get(key(name)).flatMap(Homes::decode).isPresent();
    }

    /** Deletes the home and says so, or says the save failed (nothing changed: a failed save leaves the file as it was). */
    String delete(Player p, String name) {
        if (!exists(p, name)) {
            return unknown(p, name);
        }
        try {
            data(p).remove(key(name));
        } catch (java.io.UncheckedIOException e) {
            return saveFailed(p, "delete home '" + name + "'", e);
        }
        log.info("home '" + name + "' of " + p.name() + " deleted");
        return "Deleted home '" + name + "'." + left(p);
    }

    /** What the player is told when the disk refused a change. The store throws before it changes anything. */
    private String saveFailed(Player p, String what, java.io.UncheckedIOException e) {
        log.warn("could not " + what + " for " + p.name() + ": " + e.getMessage() + " (nothing was changed)");
        return "Could not " + what + ": the server could not write your data (disk full or not writable?). Nothing was changed; "
                + "tell a server admin.";
    }

    /** Saved home names, the default first, then alphabetical. Entries that do not decode are ignored. */
    List<String> names(Player p) {
        DataStore d = data(p);
        List<String> out = new ArrayList<>();
        for (String k : new TreeSet<>(d.keys())) {
            String name = k.equals(DEFAULT) ? DEFAULT : k.startsWith(PREFIX) ? k.substring(PREFIX.length()) : null;
            if (name != null && NAME.matcher(name).matches() && d.get(k).flatMap(Homes::decode).isPresent()) {
                out.add(name);
            }
        }
        out.sort((a, b) -> a.equals(DEFAULT) ? -1 : b.equals(DEFAULT) ? 1 : a.compareTo(b));
        return out;
    }

    private String left(Player p) {
        int n = names(p).size();
        return n == 0 ? " You have no homes now." : " You have " + n + " of " + MAX_HOMES + " homes.";
    }

    private String unknown(Player p, String name) {
        List<String> all = names(p);
        return all.isEmpty()
                ? "You have no home named '" + name + "' (you have none yet). Stand where you want one and use /sethome."
                : "You have no home named '" + name + "'. Your homes: " + String.join(", ", all) + ".";
    }

    private String listText(Player p) {
        List<String> all = names(p);
        if (all.isEmpty()) {
            return "You have no homes yet. Stand where you want one and use /sethome [name].";
        }
        StringBuilder sb = new StringBuilder("Your homes (" + all.size() + " of " + MAX_HOMES + "):");
        for (String n : all) {
            sb.append("\n  ").append(n).append(" - ").append(describe(data(p).get(key(n)).flatMap(Homes::decode).get()));
        }
        return sb.append("\nUse /home <name> to go, /delhome <name> to delete, /homes rename <old> <new>, /homes help for all.")
                .toString();
    }

    private static String describe(Location l) {
        return l.dimension().replace("minecraft:", "") + " " + Math.round(l.x()) + " " + Math.round(l.y()) + " "
                + Math.round(l.z());
    }

    private void setHome(CommandSender sender) {
        withPlayer(sender, p -> {
            String name = nameArg(sender);
            if (!NAME.matcher(name).matches()) {
                sender.reply(badName(name));
                return;
            }
            if (!present(p, name)) {
                sender.reply(save(p, name));
                return;
            }
            // The question shows the old spot and the spot you stand on; the answer only counts if both are still true.
            String target = "sethome " + name + "|" + shownOld(p, name) + "|" + describe(p.location());
            if (!confirming(sender)) {
                confirm.ask(p.uuid(), target);
                Confirm.prompt(p, "Home '" + name + "' is " + shownOld(p, name) + ". Move it to where you stand ("
                        + describe(p.location()) + ")? The old spot is forgotten.", "sethome " + name + " confirm");
            } else if (confirm.take(p.uuid(), target)) {
                sender.reply(save(p, name));
            } else {
                sender.reply(nothingPending("/sethome " + name) + " (A request is void when you moved or the home changed: ask again where you want it.)");
            }
        });
    }

    /** Says which rule a rejected home name broke, so the player knows what to change. */
    static String badName(String name) {
        return name.length() > 24
                ? "'" + name.substring(0, 24) + "...' is too long: a home name has at most 24 characters (it has " + name.length() + ")."
                : "'" + name + "' has characters a home name cannot contain. Use only letters, digits, _ - . (no spaces).";
    }

    String save(Player p, String name) {
        boolean replacing = present(p, name);
        if (!replacing && names(p).size() >= MAX_HOMES) {
            return "You already have " + MAX_HOMES + " homes (" + String.join(", ", names(p))
                    + "). Use /delhome <name> to free one, or /sethome <one of these> to move it.";
        }
        String before = replacing ? data(p).get(key(name)).flatMap(Homes::decode).map(Homes::describe).orElse("") : "";
        Location here = p.location();
        try {
            data(p).set(key(name), encode(here));
        } catch (java.io.UncheckedIOException e) {
            return saveFailed(p, "save home '" + name + "'", e);
        }
        log.info("home '" + name + "' of " + p.name() + " set at " + here);
        return (replacing ? "Moved home '" : "Home '") + name + (replacing ? "' to " : "' set at ") + describe(here)
                + (before.isEmpty() ? "" : " (it was at " + before + ")")
                + ". Use /home" + (name.equals(DEFAULT) ? "" : " " + name) + " to come back.";
    }

    String rename(Player p, String from, String to) {
        if (!exists(p, from)) {
            return unknown(p, from);
        }
        if (!NAME.matcher(to).matches()) {
            return badName(to);
        }
        if (present(p, to)) {
            return "You already have a home named '" + to + "'.";
        }
        String value = data(p).get(key(from)).get();
        Map<String, String> changes = new java.util.HashMap<>();
        changes.put(key(to), value);
        changes.put(key(from), null);
        try {
            data(p).setAll(changes);
        } catch (java.io.UncheckedIOException e) {
            return saveFailed(p, "rename home '" + from + "'", e);
        }
        log.info("home '" + from + "' of " + p.name() + " renamed to '" + to + "'");
        return "Renamed home '" + from + "' to '" + to + "'.";
    }

    /** Teleports {@code p} to the named home; every outcome is said through {@code say}. */
    private void go(Player p, java.util.function.Consumer<String> say, String name) {
        Optional<Location> home = data(p).get(key(name)).flatMap(Homes::decode);
        if (home.isEmpty()) {
            say.accept(name.equals(DEFAULT) && names(p).isEmpty()
                    ? "You have no home yet. Stand where you want it and use /sethome."
                    : name.equals(DEFAULT) && !names(p).isEmpty()
                    ? "You have no default home. Your homes: " + String.join(", ", names(p)) + ". Use /home <name>."
                    : unknown(p, name));
            log.info(p.name() + " has no home " + name);
            return;
        }
        Location to = home.get();
        List<String> problems = problems(context, to);
        if (!problems.isEmpty()) {
            String why = String.join("; ", problems);
            say.accept("Your home '" + name + "' (" + describe(to) + ") is not safe right now: " + why
                    + ". You were not moved and nothing was changed. Walk to a safe spot and use /sethome"
                    + (name.equals(DEFAULT) ? "" : " " + name) + " to replace it.");
            log.info("home of " + p.name() + " is not safe (" + why + "), not teleported");
            return;
        }
        Location from = p.location();
        if (!p.teleport(to)) {
            say.accept("Could not take you to home '" + name + "': the game refused the teleport or its dimension ("
                    + to.dimension().replace("minecraft:", "") + ") is gone. You were not moved and the home is kept.");
            log.info("teleport of " + p.name() + " to " + to + " failed");
            return;
        }
        p.sendActionBar("Welcome home" + (name.equals(DEFAULT) ? "" : " (" + name + ")") + ", " + p.name());
        log.info("teleported " + p.name() + " home from " + from + " to " + to + "; now at " + p.location());
    }

    // ---- the /homes screen (Arbor 0.7.0 server screens); players without Arbor get the chat list ----

    private void openScreen(Player p) {
        ScreenSession session;
        try {
            session = p.openScreen(listScreen(p, ""), events(p));
        } catch (UnsupportedOperationException | IllegalArgumentException e) {
            p.sendMessage(listText(p));
            return;
        }
        if (!session.isOpen()) {
            p.sendMessage(listText(p));
        }
    }

    UiScreen listScreen(Player p, String note) {
        List<String> all = names(p);
        List<Node> rows = new ArrayList<>();
        rows.add(Ui.label(all.isEmpty() ? "You have no homes yet." : "Your homes (" + all.size() + " of " + MAX_HOMES + ")"));
        if (!note.isEmpty()) {
            rows.add(Ui.label(note));
        }
        if (all.isEmpty()) {
            rows.add(Ui.label("Stand where you want a home, type a name below (or leave it blank), then press Set home here."));
        }
        for (String n : all) {
            Location l = data(p).get(key(n)).flatMap(Homes::decode).get();
            rows.add(Ui.row(Ui.label(n + "  " + describe(l)), Ui.button("go-" + n, "Go"), Ui.button("del-" + n, "Delete")));
        }
        rows.add(Ui.row(Ui.textField("name", "name (blank = home)", ""), Ui.button("save", "Set home here")));
        rows.add(Ui.button("close", "Done"));
        return UiScreen.builder("Homes").root(Ui.frame(Ui.column(rows.toArray(Node[]::new)))).build();
    }

    private UiScreen confirmScreen(Player p, String name) {
        String where = data(p).get(key(name)).flatMap(Homes::decode).map(l -> " (" + describe(l) + ")").orElse("");
        return UiScreen.builder("Delete home?").root(Ui.frame(Ui.column(
                Ui.label("Delete home '" + name + "'" + where + "? This cannot be undone."),
                Ui.row(Ui.button("yes", "Yes, delete"), Ui.button("no", "Keep it"))))).build();
    }

    private ScreenEvents events(Player p) {
        return new ScreenEvents() {
            @Override
            public void onSubmit(ScreenSession s, String id, Map<String, String> fields) {
                String name = fields.getOrDefault("name", "").trim();
                if (id.equals("save")) {
                    String n = name.isEmpty() ? DEFAULT : norm(name);
                    trySave(s, n);
                } else {
                    onClick(s, id);
                }
            }

            @Override
            public void onClick(ScreenSession s, String id) {
                if (id.equals("close")) {
                    s.close();
                } else if (id.startsWith("go-")) {
                    s.close();
                    go(p, p::sendMessage, id.substring(3));
                } else if (id.startsWith("del-")) {
                    String n = id.substring(4);
                    pendingDelete = n;
                    pendingDeleteAt = exists(p, n) ? describe(location(p, n)) : "";
                    s.replace(confirmScreen(p, n));
                } else if (id.equals("yes") && pendingDelete != null) {
                    String n = pendingDelete;
                    pendingDelete = null;
                    refresh(s, exists(p, n) && describe(location(p, n)).equals(pendingDeleteAt) ? delete(p, n)
                            : "That home changed since the question; nothing was deleted.");
                } else if (id.equals("no")) {
                    pendingDelete = null;
                    refresh(s, "");
                } else if (id.equals("save")) {
                    trySave(s, DEFAULT);
                } else if (id.equals("yes-move") && pendingMove != null) {
                    String[] m = pendingMove;
                    pendingMove = null;
                    // only if the home and the spot are still what the question showed
                    refresh(s, present(p, m[0]) && shownOld(p, m[0]).equals(m[1]) && describe(p.location()).equals(m[2])
                            ? save(p, m[0]) : "You moved or the home changed since the question; nothing was changed. Press Set home here again.");
                } else if (id.equals("no-move")) {
                    pendingMove = null;
                    refresh(s, "");
                }
            }

            private String pendingDelete;
            private String pendingDeleteAt = "";
            private String[] pendingMove;

            /** Set home here: a new name saves at once; an existing home asks first (the screen has no command to confirm). */
            private void trySave(ScreenSession s, String n) {
                if (!NAME.matcher(n).matches()) {
                    refresh(s, badName(n));
                } else if (!present(p, n)) {
                    refresh(s, save(p, n));
                } else {
                    pendingMove = new String[] {n, shownOld(p, n), describe(p.location())};
                    s.replace(UiScreen.builder("Move home?").root(Ui.frame(Ui.column(
                            Ui.label("Home '" + n + "' is " + pendingMove[1] + ". Move it to where you stand (" + pendingMove[2] + ")? The old spot is forgotten."),
                            Ui.row(Ui.button("yes-move", "Yes, move it"), Ui.button("no-move", "Keep it"))))).build());
                }
            }

            private void refresh(ScreenSession s, String note) {
                s.replace(listScreen(p, note));
            }
        };
    }

    /** What is wrong with standing at {@code at} now; empty if it looks safe. */
    static List<String> problems(ModContext context, Location at) {
        List<String> problems = new ArrayList<>();
        Optional<String> feet = context.server().blockAt(at);
        if (feet.isEmpty()) {
            problems.add("the dimension " + at.dimension() + " does not exist");
            return problems;
        }
        if (!PASSABLE.contains(feet.get())) {
            problems.add(plain(feet.get()) + " where your feet go");
        }
        String head = context.server().blockAt(offset(at, 1)).orElse("?");
        if (!PASSABLE.contains(head)) {
            problems.add(plain(head) + " where your head goes");
        }
        String floor = context.server().blockAt(offset(at, -1)).orElse("?");
        if (NO_FLOOR.contains(floor)) {
            problems.add(plain(floor) + " below you");
        }
        return problems;
    }

    /** {@code minecraft:oak_log} as {@code oak log}, for messages players read. */
    static String plain(String id) {
        return id.replace("minecraft:", "").replace('_', ' ');
    }

    private static Location offset(Location l, int dy) {
        return new Location(l.dimension(), l.x(), l.y() + dy, l.z(), l.yaw(), l.pitch());
    }

    /** {@code dimension|x|y|z|yaw|pitch}, numbers with a dot (Locale.ROOT). */
    static String encode(Location l) {
        return String.join("|", l.dimension(), num(l.x()), num(l.y()), num(l.z()), num(l.yaw()), num(l.pitch()));
    }

    static Optional<Location> decode(String s) {
        String[] f = s.split("\\|");
        if (f.length != 6) {
            return Optional.empty();
        }
        try {
            double x = Double.parseDouble(f[1]);
            double y = Double.parseDouble(f[2]);
            double z = Double.parseDouble(f[3]);
            float yaw = Float.parseFloat(f[4]);
            float pitch = Float.parseFloat(f[5]);
            // NaN, infinity or a number far outside any world (a damaged or hand-edited file) is no home: it is never
            // handed to the game's teleport
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z) || !Float.isFinite(yaw)
                    || !Float.isFinite(pitch) || Math.abs(x) > LIMIT || Math.abs(y) > LIMIT || Math.abs(z) > LIMIT) {
                return Optional.empty();
            }
            return Optional.of(new Location(f[0], x, y, z, yaw, pitch));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    /** No real coordinate is beyond this (the world border stops at about 3.0e7). */
    private static final double LIMIT = 3.0e7;

    private static String num(double d) {
        return String.format(Locale.ROOT, "%s", d);
    }
}
