package dev.danielstephenson.arbor.homes;

import dev.danielstephenson.arbor.api.CommandSender;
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
import java.util.Set;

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
    static final String KEY = "home";
    /** Blocks a player can stand in. Anything else at the feet or head counts as blocked. */
    static final Set<String> PASSABLE = Set.of("minecraft:air", "minecraft:cave_air", "minecraft:void_air");
    /** Blocks that are no floor: falling or burning. */
    static final Set<String> NO_FLOOR = Set.of("minecraft:air", "minecraft:cave_air", "minecraft:void_air",
            "minecraft:lava", "minecraft:fire", "minecraft:soul_fire");

    @Override
    public String id() {
        return "homes";
    }

    @Override
    public void onLoad(ModContext context) {
        ModLogger log = context.logger();
        context.commands().command("sethome").executes(sender -> {
            Optional<Player> who = sender.player();
            if (who.isEmpty()) {
                sender.reply("Only players have homes.");
                return;
            }
            Player p = who.get();
            Location here = p.location();
            context.playerData(p.uuid()).set(KEY, encode(here));
            sender.reply("Home set: " + here);
            log.info("home of " + p.name() + " set at " + here);
        });
        context.commands().command("home").executes(sender -> home(context, log, sender));
        log.info("loaded: /sethome, /home (game " + context.gameVersion() + ")");
    }

    private static void home(ModContext context, ModLogger log, CommandSender sender) {
        Optional<Player> who = sender.player();
        if (who.isEmpty()) {
            sender.reply("Only players have homes.");
            return;
        }
        Player p = who.get();
        DataStore data = context.playerData(p.uuid());
        Optional<Location> home = data.get(KEY).flatMap(Homes::decode);
        if (home.isEmpty()) {
            sender.reply("You have no home yet. Stand where you want it and use /sethome.");
            log.info(p.name() + " has no home");
            return;
        }
        Location to = home.get();
        List<String> problems = problems(context, to);
        if (!problems.isEmpty()) {
            String why = String.join("; ", problems);
            sender.reply("Your home at " + to + " is not safe right now (" + why
                    + "). Not teleporting; nothing was changed. Use /sethome somewhere safe.");
            log.info("home of " + p.name() + " is not safe (" + why + "), not teleported");
            return;
        }
        Location from = p.location();
        if (!p.teleport(to)) {
            sender.reply("Could not take you home: the game refused or the dimension " + to.dimension() + " is gone.");
            log.info("teleport of " + p.name() + " to " + to + " failed");
            return;
        }
        p.sendActionBar("Welcome home, " + p.name());
        log.info("teleported " + p.name() + " home from " + from + " to " + to + "; now at " + p.location());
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
            problems.add(feet.get() + " where your feet go");
        }
        String head = context.server().blockAt(offset(at, 1)).orElse("?");
        if (!PASSABLE.contains(head)) {
            problems.add(head + " where your head goes");
        }
        String floor = context.server().blockAt(offset(at, -1)).orElse("?");
        if (NO_FLOOR.contains(floor)) {
            problems.add(floor + " below you");
        }
        return problems;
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
            return Optional.of(new Location(f[0], Double.parseDouble(f[1]), Double.parseDouble(f[2]),
                    Double.parseDouble(f[3]), Float.parseFloat(f[4]), Float.parseFloat(f[5])));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static String num(double d) {
        return String.format(Locale.ROOT, "%s", d);
    }
}
