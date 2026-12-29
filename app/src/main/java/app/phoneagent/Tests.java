package app.phoneagent;

/**
 * Switches that only the test build's TestReceiver sets (src/ci). In the release build nothing sets them, so the
 * extra test log lines stay off and every Allow is asked on screen.
 */
final class Tests {
    private Tests() {}
    /** null: ask on screen; "allow" or "deny" while tests run. */
    static volatile String autoConfirm = null;
    /** True while automated tests run (they read extra log lines). */
    static boolean on() { return autoConfirm != null; }
}
