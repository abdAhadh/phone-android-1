package app.phoneagent;

/** Payment apps that stop a payment while another app has accessibility on. */
final class PaymentApps {
    private PaymentApps() { }
    private static final String[][] APPS = {
            {"com.google.android.apps.nbu.paisa.user", "Google Pay"},
            {"com.phonepe.app", "PhonePe"},
            {"net.one97.paytm", "Paytm"},
            {"in.org.npci.upiapp", "BHIM"},
            {"com.dreamplug.androidapp", "CRED"},
    };
    static boolean blocksAccessibility(String pkg) { return name(pkg) != null && !name(pkg).isEmpty(); }
    static String name(String pkg) {
        for (String[] a : APPS) if (a[0].equals(pkg)) return a[1];
        return null;
    }
}
