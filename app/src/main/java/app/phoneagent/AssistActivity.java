package app.phoneagent;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.lang.ref.WeakReference;

/**
 * Opens when Pilot is the phone's default assistant and the person long-presses the side button (or uses the
 * assistant gesture). It shows nothing itself. The dot starts listening at once, also over the lock screen, so
 * the request is taken straight away. If the phone is locked, this invisible screen stays up over the lock screen
 * (that keeps the microphone allowed) until the request needs the phone: then Android's unlock prompt shows, and
 * the task carries on the moment the phone is unlocked. A question Pilot can answer without the phone needs no unlock.
 */
public class AssistActivity extends Activity {
    private static WeakReference<AssistActivity> shown = new WeakReference<AssistActivity>(null);
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setShowWhenLocked(true);
        setTurnScreenOn(true);
        // Invisible and touch-through: the lock screen and Pilot's dot keep working while this sits on top.
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        KeyguardManager km = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
        boolean locked = km != null && km.isKeyguardLocked();
        boolean unlockOnly = getIntent() != null && getIntent().getBooleanExtra("unlock_only", false);
        if (unlockOnly) {   // a running task needs the phone: just bring up the unlock prompt
            if (!locked) { finish(); return; }
            shown = new WeakReference<AssistActivity>(this);
            askUnlock();
            main.postDelayed(new Runnable() { @Override public void run() { finish(); } }, 120000);
            return;
        }
        // "talk to pilot" itself always works (it's in the app list only while the side button is on).
        boolean talkEntry = getIntent() != null && getIntent().getComponent() != null
                && getIntent().getComponent().getClassName().endsWith("TalkToPilot");
        if (!Prefs.sideButton(this) && !talkEntry) {
            // Turned off in Settings: the side button doesn't call Pilot.
            AgentLog.add("Side button: off in settings, so I'm not listening");
            finish();
            return;
        }
        AgentLog.add("Side button: Pilot called up" + (locked ? " on the lock screen" : ""));
        AgentService s = AgentService.get();
        if (s == null) {
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            finish();
            return;
        }
        s.onAssist();
        if (!locked) { finish(); overridePendingTransition(0, 0); return; }
        shown = new WeakReference<AssistActivity>(this);
        // Nothing asked for the phone within 2 minutes: step aside.
        main.postDelayed(new Runnable() { @Override public void run() { finish(); } }, 120000);
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        if (shown.get() == this) shown = new WeakReference<AssistActivity>(null);
        super.onDestroy();
    }

    /** Shows Android's unlock prompt (PIN, pattern or fingerprint). Returns false if no Pilot screen is up to ask from. */
    static boolean askUnlock() {
        final AssistActivity a = shown.get();
        if (a == null || a.isFinishing()) return false;
        a.main.post(new Runnable() {
            @Override public void run() {
                KeyguardManager km = (KeyguardManager) a.getSystemService(KEYGUARD_SERVICE);
                if (km == null || !km.isKeyguardLocked()) { a.finish(); return; }
                km.requestDismissKeyguard(a, new KeyguardManager.KeyguardDismissCallback() {
                    @Override public void onDismissSucceeded() { AgentLog.add("Phone unlocked"); a.finish(); }
                    @Override public void onDismissCancelled() { AgentLog.add("Unlock cancelled"); }
                    @Override public void onDismissError() { AgentLog.add("Unlock prompt failed"); }
                });
            }
        });
        return true;
    }

    /** Done with the lock screen (the request finished without needing the phone). */
    static void release() {
        final AssistActivity a = shown.get();
        if (a != null) a.main.post(new Runnable() { @Override public void run() { a.finish(); } });
    }
}
