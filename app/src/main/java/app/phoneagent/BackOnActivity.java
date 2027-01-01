package app.phoneagent;

import android.app.Activity;
import android.os.Bundle;

/**
 * Where the "i turned myself off" notice leads: straight to Pilot's switch in accessibility settings (or the
 * accessibility list on phones that keep that page to themselves), with no stop in Pilot's own screens. Shows
 * nothing itself.
 */
public final class BackOnActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (AgentService.get() != null) {
            AgentLog.add("Notice tapped: Pilot is already back on");
            Notice.cancelPaymentOff(this);
        } else {
            AgentLog.add("Notice tapped: opening Pilot's switch in accessibility settings");
            Setup.INSTANCE.openAccessibility(this);
        }
        finish();
    }
}
