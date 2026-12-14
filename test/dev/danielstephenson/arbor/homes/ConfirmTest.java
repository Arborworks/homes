package dev.danielstephenson.arbor.homes;

import java.util.UUID;

/** Plain-main checks of the confirm step (no game). */
public final class ConfirmTest {
    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError("FAIL: " + what);
        }
        System.out.println("ok   " + what);
    }

    public static void main(String[] args) {
        long[] now = {1000};
        Confirm c = new Confirm(() -> now[0]);
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        check(!c.take(a, "delhome a|at x"), "confirm without a question does nothing");
        c.ask(a, "delhome a|at x");
        check(!c.take(b, "delhome a|at x"), "another player cannot take it");
        check(!c.take(a, "delhome a|at y"), "the home moved meanwhile cannot take it");
        check(c.take(a, "delhome a|at x"), "the asked player takes it");
        check(!c.take(a, "delhome a|at x"), "it works once");
        c.ask(a, "sethome a|x|y");
        now[0] += Confirm.TTL_SECONDS * 1000L;
        check(!c.take(a, "sethome a|x|y"), "it expires");
        System.out.println("ConfirmTest: PASS");
    }
}
