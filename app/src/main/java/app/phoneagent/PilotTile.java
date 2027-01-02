package app.phoneagent;

import android.accessibilityservice.AccessibilityService;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** A Quick Settings tile: one tap closes the panel and Pilot starts listening, like the side button. */
public final class PilotTile extends TileService {
    @Override public void onStartListening() {
        Tile t = getQsTile();
        if (t == null) return;
        t.setState(AgentService.get() != null ? Tile.STATE_INACTIVE : Tile.STATE_UNAVAILABLE);
        t.setLabel("pilot");
        t.setSubtitle("Tap and talk");
        t.updateTile();
    }

    @Override public void onClick() {
        AgentService s = AgentService.get();
        AgentLog.add("Quick Settings tile: Pilot called up");
        if (s == null) {
            // Screen access is off: open Pilot to fix it.
            // Off for a payment app: straight to Pilot's switch, as the notice does. Otherwise Pilot's own setup.
            Class<?> to = Prefs.steppedAside(this) ? BackOnActivity.class : MainActivity.class;
            android.content.Intent i = new android.content.Intent(this, to).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(android.app.PendingIntent.getActivity(this, 0, i, android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT));
            } else {
                startActivityAndCollapse(i);
            }
            return;
        }
        s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE);
        s.onAssist(true);   // the Quick Settings tile is its own way in, apart from the side button
    }
}
