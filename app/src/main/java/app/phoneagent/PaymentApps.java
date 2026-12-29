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
    static volatile String testPackage;   // tests only: an app that stands in for a payment app
    static boolean blocksAccessibility(String pkg) { return name(pkg) != null; }
    static String name(String pkg) {
        if (pkg != null && pkg.equals(testPackage)) return "the payment app";
        for (String[] a : APPS) if (a[0].equals(pkg)) return a[1];
        return null;
    }
}
