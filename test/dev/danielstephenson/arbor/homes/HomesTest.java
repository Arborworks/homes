package dev.danielstephenson.arbor.homes;

import java.util.Optional;

/** Plain checks (no game): what a saved home may decode to. */
public final class HomesTest {
    static int failures;

    static void check(boolean ok, String what) {
        System.out.println((ok ? "ok   " : "FAIL ") + what);
        if (!ok) {
            failures++;
        }
    }

    public static void main(String[] args) {
        check(Homes.decode("minecraft:overworld|1.5|64.0|-2.5|90.0|0.0").isPresent(), "a normal record decodes");
        check(Homes.decode(Homes.encode(new dev.danielstephenson.arbor.api.Location("minecraft:the_nether", -1e5, 70, 3e6, 12.5f, -3f))).isPresent(), "encode then decode");
        for (String bad : new String[] {"minecraft:overworld|NaN|64|0|0|0", "minecraft:overworld|0|Infinity|0|0|0",
                "minecraft:overworld|0|64|-Infinity|0|0", "minecraft:overworld|0|64|0|NaN|0", "minecraft:overworld|1e300|64|0|0|0"}) {
            Optional<?> d = Homes.decode(bad);
            check(d.isEmpty(), "a record with a non-finite or absurd number is not a home: " + bad);
        }
        if (failures > 0) {
            System.out.println(failures + " failure(s)");
            System.exit(1);
        }
        System.out.println("HomesTest: PASS");
    }
}
