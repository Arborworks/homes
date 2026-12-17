package dev.danielstephenson.arbor.homes;

import dev.danielstephenson.arbor.api.CommandSender;
import dev.danielstephenson.arbor.api.DataStore;
import dev.danielstephenson.arbor.api.Location;
import dev.danielstephenson.arbor.api.ModContext;
import dev.danielstephenson.arbor.api.Player;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BiFunction;

/**
 * Kill harness for the homes mod, on arbor's REAL FileDataStore (temp folder): every action of a scripted session is
 * stopped at its Nth store write, for every N, in three ways, and the folder is then reloaded by a fresh mod instance.
 * <ul>
 * <li>KILL_BEFORE: the process dies just before write N reaches the file (disk = before it).</li>
 * <li>KILL_AFTER: it dies just after write N is on disk, before the player is told (disk = after it).</li>
 * <li>THROW: write N fails (full disk) and the mod KEEPS RUNNING and carries on with the other actions.</li>
 * </ul>
 * Invariant: the disk is exactly the state after action k-1 or after action k (never anything else), and a failed
 * action tells the player so. What it does NOT prove: a real kill -9 of a real server, or an OS crash between the
 * rename and the folder sync (see scripts/run-homes-crash-test.sh for the real kill).
 * Plain main(); needs arbor's agent classes on the class path (FileDataStore is reached by reflection).
 */
public final class HomesCrashTest {
    static int failures;
    static int checks;

    static void check(boolean ok, String what) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + what);
        }
    }

    /** Thrown to model the process dying: an Error, so no catch in the mod can swallow it. */
    static final class Killed extends Error {
        Killed(String m) { super(m); }
    }

    enum Mode { KILL_BEFORE, KILL_AFTER, THROW }

    /** Counts writes over all stores of one scenario and dies/throws at write number {@code at}. */
    static final class Fault {
        final Mode mode;
        final int at;
        int writes;
        boolean fired;
        Fault(Mode mode, int at) { this.mode = mode; this.at = at; }
        void write(Runnable real) {
            writes++;
            if (writes == at) {
                fired = true;
                switch (mode) {
                    case KILL_BEFORE -> throw new Killed("killed before write " + at);
                    case THROW -> throw new UncheckedIOException("injected: disk full", new IOException("No space left on device"));
                    case KILL_AFTER -> {
                        real.run();
                        throw new Killed("killed after write " + at);
                    }
                }
            }
            real.run();
        }
    }

    static final class FaultStore implements DataStore {
        final DataStore real;
        final Fault fault;
        FaultStore(DataStore real, Fault fault) { this.real = real; this.fault = fault; }
        public Optional<String> get(String key) { return real.get(key); }
        public Set<String> keys() { return real.keys(); }
        public void set(String key, String value) { fault.write(() -> real.set(key, value)); }
        public void remove(String key) { fault.write(() -> real.remove(key)); }
        public void setAll(Map<String, String> changes) { fault.write(() -> real.setAll(changes)); }
        public void removeAll(Collection<String> keys) { fault.write(() -> real.removeAll(keys)); }
    }

    // ---- fakes -------------------------------------------------------------------------------------------------

    /** A proxy that accepts every call: interface results are more such proxies, the rest empty. */
    @SuppressWarnings("unchecked")
    static <T> T swallow(Class<T> type) {
        InvocationHandler h = (proxy, m, args) -> {
            Class<?> r = m.getReturnType();
            if (m.getName().equals("toString")) return type.getSimpleName();
            if (m.getName().equals("hashCode")) return 1;
            if (m.getName().equals("equals")) return proxy == args[0];
            if (r == void.class) return null;
            if (r == boolean.class) return false;
            if (r == int.class) return 0;
            if (r == long.class) return 0L;
            if (r == double.class) return 0.0;
            if (r == float.class) return 0f;
            if (r == String.class) return "";
            if (r == Optional.class) return Optional.empty();
            if (r == List.class) return List.of();
            if (r == Set.class) return Set.of();
            if (r.isInterface()) return swallow(r);
            return null;
        };
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, h);
    }

    static final Location SPAWN = new Location("minecraft:overworld", 0, 64, 0, 0, 0);

    static final class World {
        final Path dir;
        final Fault fault;
        final Map<UUID, DataStore> stores = new HashMap<>();
        final List<String> chat = new ArrayList<>();
        Location at = SPAWN;
        World(Path dir, Fault fault) { this.dir = dir; this.fault = fault; }

        DataStore store(UUID id) {
            return stores.computeIfAbsent(id, u -> new FaultStore(realStore(dir.resolve("players").resolve(u + ".properties")), fault));
        }
    }

    static DataStore realStore(Path file) {
        try {
            Class<?> c = Class.forName("dev.danielstephenson.arbor.agent.FileDataStore");
            Constructor<?> k = c.getDeclaredConstructor(Path.class);
            k.setAccessible(true);
            return (DataStore) k.newInstance(file);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("arbor agent classes are not on the class path", e);
        }
    }

    static ModContext context(World w) {
        InvocationHandler h = (proxy, m, args) -> switch (m.getName()) {
            case "playerData" -> w.store((UUID) args[0]);
            case "server" -> server();
            case "gameVersion" -> "test";
            case "logger" -> swallow(dev.danielstephenson.arbor.api.ModLogger.class);
            case "commands" -> swallow(dev.danielstephenson.arbor.api.Commands.class);
            case "events" -> swallow(dev.danielstephenson.arbor.api.Events.class);
            default -> m.isDefault() ? null : swallow(m.getReturnType());
        };
        return (ModContext) Proxy.newProxyInstance(ModContext.class.getClassLoader(), new Class<?>[] {ModContext.class}, h);
    }

    static dev.danielstephenson.arbor.api.Server server() {
        InvocationHandler h = (proxy, m, args) -> m.getName().equals("blockAt") ? Optional.of("minecraft:air") : defaultFor(m.getReturnType());
        return (dev.danielstephenson.arbor.api.Server) Proxy.newProxyInstance(dev.danielstephenson.arbor.api.Server.class.getClassLoader(),
                new Class<?>[] {dev.danielstephenson.arbor.api.Server.class}, h);
    }

    static Object defaultFor(Class<?> r) {
        if (r == void.class) return null;
        if (r == boolean.class) return false;
        if (r == int.class) return 0;
        if (r == long.class) return 0L;
        if (r == Optional.class) return Optional.empty();
        if (r == List.class) return List.of();
        if (r == Set.class) return Set.of();
        if (r == String.class) return "";
        if (r.isInterface()) return swallow(r);
        return null;
    }

    static Player player(World w, UUID id, String name) {
        InvocationHandler h = (proxy, m, args) -> switch (m.getName()) {
            case "uuid" -> id;
            case "name" -> name;
            case "location" -> w.at;
            case "teleport" -> { w.at = (Location) args[0]; yield true; }
            case "sendMessage" -> { w.chat.add((String) args[0]); yield null; }
            case "hashCode" -> id.hashCode();
            case "equals" -> proxy == args[0];
            case "toString" -> name;
            default -> defaultFor(m.getReturnType());
        };
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[] {Player.class}, h);
    }

    static CommandSender sender(List<String> replies) {
        InvocationHandler h = (proxy, m, args) -> {
            if (m.getName().equals("reply")) { replies.add((String) args[0]); return null; }
            return defaultFor(m.getReturnType());
        };
        return (CommandSender) Proxy.newProxyInstance(CommandSender.class.getClassLoader(), new Class<?>[] {CommandSender.class}, h);
    }

    // ---- the scripted session ----------------------------------------------------------------------------------

    static final UUID ALICE = UUID.nameUUIDFromBytes("alice".getBytes());
    static final UUID BOB = UUID.nameUUIDFromBytes("bob".getBytes());

    /** One player action: runs against the mod and returns the reply the player would see. */
    record Step(String label, BiFunction<Homes, World, String> run) {}

    static Location at(double x, double y, double z) { return new Location("minecraft:overworld", x, y, z, 0, 0); }

    static List<Step> script() {
        List<Step> s = new ArrayList<>();
        Player[] a = new Player[1];
        s.add(new Step("sethome (default)", (h, w) -> { w.at = at(10, 64, 10); return h.save(player(w, ALICE, "Alice"), "home"); }));
        s.add(new Step("sethome farm", (h, w) -> { w.at = at(20, 64, 20); return h.save(player(w, ALICE, "Alice"), "farm"); }));
        s.add(new Step("sethome farm again (move)", (h, w) -> { w.at = at(21, 70, 21); return h.save(player(w, ALICE, "Alice"), "farm"); }));
        s.add(new Step("rename farm -> field", (h, w) -> h.rename(player(w, ALICE, "Alice"), "farm", "field")));
        s.add(new Step("bob sethome", (h, w) -> { w.at = at(-5, 64, -5); return h.save(player(w, BOB, "Bob"), "home"); }));
        s.add(new Step("respawn on", (h, w) -> { List<String> r = new ArrayList<>(); h.setRespawn(sender(r), player(w, ALICE, "Alice"), true); return String.join("|", r); }));
        s.add(new Step("sethome mine", (h, w) -> { w.at = at(30, 12, 30); return h.save(player(w, ALICE, "Alice"), "mine"); }));
        s.add(new Step("delhome field", (h, w) -> h.delete(player(w, ALICE, "Alice"), "field")));
        s.add(new Step("respawn off", (h, w) -> { List<String> r = new ArrayList<>(); h.setRespawn(sender(r), player(w, ALICE, "Alice"), false); return String.join("|", r); }));
        s.add(new Step("delhome home", (h, w) -> h.delete(player(w, ALICE, "Alice"), "home")));
        return s;
    }

    /** Every players/*.properties file as name -> (key -> value). The folder listing is the "state of the disk". */
    static Map<String, Map<String, String>> snapshot(Path dir) throws IOException {
        Map<String, Map<String, String>> out = new TreeMap<>();
        Path players = dir.resolve("players");
        if (!Files.isDirectory(players)) return out;
        try (var files = Files.list(players)) {
            for (Path f : (Iterable<Path>) files.sorted()::iterator) {
                String n = f.getFileName().toString();
                if (n.endsWith(".tmp")) { out.put(n, Map.of("<tmp>", "leftover")); continue; }
                Map<String, String> m = new TreeMap<>();
                java.util.Properties p = new java.util.Properties();
                try (var r = Files.newBufferedReader(f)) { p.load(r); }
                p.stringPropertyNames().forEach(k -> m.put(k, p.getProperty(k)));
                out.put(n, m);
            }
        }
        return out;
    }

    static Homes start(World w) {
        Homes h = new Homes();
        h.onLoad(context(w));
        return h;
    }

    static void deleteTree(Path p) throws IOException {
        if (!Files.exists(p)) return;
        try (var s = Files.walk(p)) { s.sorted(java.util.Comparator.reverseOrder()).forEach(f -> f.toFile().delete()); }
    }

    /** Snapshots after step 0..n of an unfaulted run; skipped steps are left out when {@code skip} >= 0. */
    static List<Map<String, Map<String, String>>> clean(List<Step> steps, int skip, int[] writesPerStep) throws IOException {
        Path dir = Files.createTempDirectory("homes-clean");
        try {
            Fault never = new Fault(Mode.THROW, Integer.MAX_VALUE);
            World w = new World(dir, never);
            Homes h = start(w);
            List<Map<String, Map<String, String>>> snaps = new ArrayList<>();
            snaps.add(snapshot(dir));
            for (int i = 0; i < steps.size(); i++) {
                int before = never.writes;
                if (i != skip) steps.get(i).run().apply(h, w);
                if (writesPerStep != null) writesPerStep[i] = never.writes - before;
                snaps.add(snapshot(dir));
            }
            return snaps;
        } finally {
            deleteTree(dir);
        }
    }

    public static void main(String[] args) throws Exception {
        List<Step> steps = script();
        int[] per = new int[steps.size()];
        List<Map<String, Map<String, String>>> good = clean(steps, -1, per);
        int total = 0;
        for (int n : per) total += n;
        System.out.println("script: " + steps.size() + " actions, " + total + " store writes");
        check(total >= steps.size() - 2, "the clean run really writes");

        // KILL modes: for every write N, the folder after the kill is the state before or after the action it hit.
        for (Mode mode : new Mode[] {Mode.KILL_BEFORE, Mode.KILL_AFTER}) {
            for (int n = 1; n <= total; n++) {
                Path dir = Files.createTempDirectory("homes-kill");
                try {
                    Fault f = new Fault(mode, n);
                    World w = new World(dir, f);
                    Homes h = start(w);
                    int died = -1;
                    for (int i = 0; i < steps.size() && died < 0; i++) {
                        try {
                            steps.get(i).run().apply(h, w);
                        } catch (Killed k) {
                            died = i;
                        }
                    }
                    check(died >= 0, mode + " " + n + ": the kill fired");
                    if (died < 0) continue;
                    var disk = snapshot(dir);
                    boolean ok = disk.equals(good.get(died)) || disk.equals(good.get(died + 1));
                    check(ok, mode + " write " + n + " during '" + steps.get(died).label() + "': disk is neither the before nor the after state: " + disk);
                    // Reload as a restarted server would: the mod must read every home without error
                    World w2 = new World(dir, new Fault(Mode.THROW, Integer.MAX_VALUE));
                    Homes h2 = start(w2);
                    for (UUID u : new UUID[] {ALICE, BOB}) {
                        h2.names(player(w2, u, "x"));
                    }
                    check(snapshot(dir).equals(disk), mode + " write " + n + ": merely loading changed the files");
                } finally {
                    deleteTree(dir);
                }
            }
        }

        // THROW mode: write N fails, the mod keeps running with the same instance and does the remaining actions.
        for (int n = 1; n <= total; n++) {
            Path dir = Files.createTempDirectory("homes-throw");
            try {
                Fault f = new Fault(Mode.THROW, n);
                World w = new World(dir, f);
                Homes h = start(w);
                int failed = -1;
                String reply = null;
                for (int i = 0; i < steps.size(); i++) {
                    String r;
                    try {
                        r = steps.get(i).run().apply(h, w);
                    } catch (RuntimeException e) {
                        r = "EXCEPTION " + e;
                    }
                    if (f.fired && failed < 0) {
                        failed = i;
                        reply = r;
                        var disk = snapshot(dir);
                        check(disk.equals(good.get(i)), "THROW write " + n + " in '" + steps.get(i).label() + "': the failed action changed the disk: " + disk);
                        check(r != null && r.startsWith("Could not"), "THROW write " + n + " in '" + steps.get(i).label() + "': player was told '" + r + "'");
                    }
                }
                check(failed >= 0, "THROW " + n + ": the failure fired");
                // later actions behave exactly as if the failed one had never been typed
                if (failed >= 0) {
                    var expected = clean(steps, failed, null).get(steps.size());
                    check(snapshot(dir).equals(expected), "THROW write " + n + " ('" + steps.get(failed).label() + "' failed, reply '" + reply
                            + "'): the rest of the session did not end where a session without that action ends: " + snapshot(dir) + " vs " + expected);
                }
            } finally {
                deleteTree(dir);
            }
        }

        damagedFiles();

        System.out.println(checks + " checks, " + failures + " failure(s)");
        if (failures > 0) System.exit(1);
        System.out.println("HomesCrashTest: PASS");
    }

    /** Damaged, truncated, leftover and newer-version files, read by the real store. */
    static void damagedFiles() throws IOException {
        // 1. a leftover .tmp (a kill between write and rename) beside a good file: ignored, good file untouched
        Path dir = Files.createTempDirectory("homes-damage");
        try {
            World w = new World(dir, new Fault(Mode.THROW, Integer.MAX_VALUE));
            Homes h = start(w);
            Player a = player(w, ALICE, "Alice");
            w.at = at(1, 64, 1);
            h.save(a, "home");
            Path file = dir.resolve("players").resolve(ALICE + ".properties");
            Files.writeString(dir.resolve("players").resolve(ALICE + ".properties.tmp"), "home=garbage that was never renamed\n");
            World w2 = new World(dir, new Fault(Mode.THROW, Integer.MAX_VALUE));
            Homes h2 = start(w2);
            check(h2.names(player(w2, ALICE, "Alice")).equals(List.of("home")), "a leftover .tmp does not change what is read");
            w2.at = at(2, 64, 2);
            check(h2.save(player(w2, ALICE, "Alice"), "base").startsWith("Home 'base' set"), "saving beside a leftover .tmp works");
            check(Files.exists(file), "the real file is still there");

            // 2. an unreadable file (invalid UTF-8 \\u escape): reads fail, a save must not replace the file
            Files.writeString(file, "home=minecraft:overworld|1|64|1|0|0\nbad=\\uZZZZ\n");
            String before = Files.readString(file);
            World w3 = new World(dir, new Fault(Mode.THROW, Integer.MAX_VALUE));
            Homes h3 = start(w3);
            String reply;
            try {
                reply = h3.save(player(w3, ALICE, "Alice"), "new");
            } catch (RuntimeException e) {
                reply = "EXC " + e;
            }
            check(Files.readString(file).equals(before), "an unreadable file is never overwritten by a save (reply: " + reply + ")");

            // 3. a file from a newer version: unknown keys and homes with extra fields survive a save of another home
            Files.writeString(file, "home=minecraft:overworld|1.0|64.0|1.0|0.0|0.0\nhome.future=minecraft:overworld|1|64|1|0|0|extra\nfuture.setting=abc\n");
            World w4 = new World(dir, new Fault(Mode.THROW, Integer.MAX_VALUE));
            Homes h4 = start(w4);
            w4.at = at(5, 64, 5);
            h4.save(player(w4, ALICE, "Alice"), "camp");
            var disk = snapshot(dir).get(ALICE + ".properties");
            check(disk.containsKey("future.setting") && disk.containsKey("home.future") && disk.containsKey("home.camp") && disk.containsKey("home"),
                    "unknown keys and undecodable homes survive other changes: " + disk);
            check(h4.names(player(w4, ALICE, "Alice")).equals(List.of("home", "camp")), "undecodable home is ignored in the list: " + h4.names(player(w4, ALICE, "Alice")));
            // renaming over / deleting an undecodable entry: delete says unknown, file untouched
            String r = h4.delete(player(w4, ALICE, "Alice"), "future");
            check(snapshot(dir).get(ALICE + ".properties").containsKey("home.future"), "an undecodable home is not deleted by /delhome (reply: " + r + ")");
        } finally {
            deleteTree(dir);
        }
    }
}
