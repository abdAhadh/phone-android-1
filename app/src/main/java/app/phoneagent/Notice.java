package app.phoneagent;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

/**
 * A notice the person sees even when Pilot isn't the app in front. Android drops a toast from an app that isn't in
 * front (every test run logged "Suppressing toast from package app.phoneagent"), so Pilot's note that it turned itself
 * off for a payment app goes out as a notification. It names the shortcut that brings Pilot back, if the person set
 * one; tapping it opens Pilot's switch in accessibility settings.
 * From Android 13 a notification needs the person's permission; Pilot asks once, on its home screen.
 */
final class Notice {
    private static final String CHANNEL = "pilot_status";
    private static final int PAYMENT_OFF_ID = 41;

    private Notice() { }

    static boolean allowed(Context c) {
        if (android.os.Build.VERSION.SDK_INT < 33) return true;
        return c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    /** Pilot is back on: the "i turned myself off" notice has done its job. */
    static void cancelPaymentOff(Context ctx) {
        try {
            ((NotificationManager) ctx.getApplicationContext().getSystemService(Context.NOTIFICATION_SERVICE)).cancel(PAYMENT_OFF_ID);
        } catch (Exception ignored) { }
    }

    /** Pilot turned itself off so a payment app can take a payment. Any thread. */
    static void paymentOff(Context ctx, String appName) {
        Context c = ctx.getApplicationContext();
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm.getNotificationChannel(CHANNEL) == null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL, Style.low("When I turn myself off"), NotificationManager.IMPORTANCE_HIGH);
                ch.setDescription(Style.low("Tells you when I turned myself off for a payment app, and how to turn me back on."));
                ch.setSound(null, null);
                nm.createNotificationChannel(ch);
            }
            // A tap goes straight to Pilot's switch, not through Pilot's own screens.
            Intent open = new Intent(c, BackOnActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_HISTORY);
            PendingIntent pi = PendingIntent.getActivity(c, PAYMENT_OFF_ID, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            String title = Style.low("I turned myself off for " + appName);
            // With a shortcut set, one press brings Pilot back and the notice says which; without one, the tap does.
            String body = Style.low(BackOn.hint(c));
            Notification n = new Notification.Builder(c, CHANNEL)
                    .setSmallIcon(R.drawable.ic_launcher_monochrome)
                    .setContentTitle(title)
                    .setContentText(body)
                    .setStyle(new Notification.BigTextStyle().bigText(body))
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setCategory(Notification.CATEGORY_STATUS)
                    .build();
            nm.notify(PAYMENT_OFF_ID, n);
            AgentLog.add("Notice shown: " + title + (allowed(c) ? "" : " (notifications not allowed, so Android may hide it)"));
            if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST notice posted: " + title + " | allowed " + allowed(c) + " | way back " + BackOn.shortcut(c) + " | " + body);
        } catch (Exception e) {
            AgentLog.add("Notice: couldn't show it (" + e.getMessage() + ")");
        }
    }
}
