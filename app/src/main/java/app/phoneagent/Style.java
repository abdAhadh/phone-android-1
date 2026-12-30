package app.phoneagent;

import java.util.Locale;

/**
 * Pilot's writing style (his rule): no capital letters anywhere a person reads Pilot's words, in the app, the
 * bubble, the pill and toasts. Only what Pilot shows is changed; what it types or sends for the person never is.
 */
final class Style {
    private Style() {}
    static String low(String s) { return s == null ? null : s.toLowerCase(Locale.ROOT); }
}
