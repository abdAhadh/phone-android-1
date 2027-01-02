package app.phoneagent;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Lets automated tests drive the app over adb. Only in the test build (src/ci), never in the release APK. Protected by android.permission.DUMP, which only the
 * system and the adb shell hold, so other apps on the phone can't use it.
 *   adb shell am broadcast -a app.phoneagent.TEST -n app.phoneagent/.TestReceiver --es cmd run --es task "..."
 * cmd: run (task), stop, confirm (answer: allow|deny|ask), voice (text: fake transcript, for the dot's UI),
 *      voicefile (path: 16 kHz mono PCM or WAV, streamed through Gemini live transcription), engine (value),
 *      dot (state: on|off), reply (text: a typed chat message), endsession, guide (state), assist (side button),
 *      memwipe, memdump, signin (the test build's anonymous account, for runs that skip the setup tour)
 */
public class TestReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context c, Intent i) {
        String cmd = i.getStringExtra("cmd");
        AgentService s = AgentService.get();
        AgentLog.add("Test command: " + cmd);
        MainWatch.start();   // logs a busy main thread from the first test command on
        if ("confirm".equals(cmd)) {
            String a = i.getStringExtra("answer");
            Tests.autoConfirm = a;   // "ask": tests stay on, but the person (or a spoken answer) answers
            return;
        }
        if ("payapp".equals(cmd)) { PaymentApps.testPackage = i.getStringExtra("text"); return; }
        if ("openaccess".equals(cmd)) {
            // The same call the "fix it" button makes: Pilot's own switch, or the accessibility list.
            Setup.INSTANCE.openAccessibility(c);
            android.util.Log.i("PhoneAgent", "TEST openaccess called");
            return;
        }
        if ("openshortcut".equals(cmd)) {
            // Is there a page an app may open that sets its own accessibility shortcut? (Not in the public SDK; tried as-is.)
            String cn = new android.content.ComponentName(c, AgentService.class).flattenToString();
            for (String act : new String[] {"android.settings.ACCESSIBILITY_SHORTCUT_SETTINGS", "android.settings.ACCESSIBILITY_DETAILS_SETTINGS"}) {
                String out;
                try {
                    Intent in = new Intent(act).putExtra(Intent.EXTRA_COMPONENT_NAME, cn).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    if ("shortcutpkg".equals(i.getStringExtra("text"))) in.setData(android.net.Uri.parse("package:" + c.getPackageName()));
                    out = String.valueOf(in.resolveActivity(c.getPackageManager()));
                    if (act.equals(i.getStringExtra("value"))) { c.startActivity(in); out += " started"; }
                } catch (Throwable t) { out = "ERR " + t.getClass().getSimpleName() + ": " + t.getMessage(); }
                android.util.Log.i("PhoneAgent", "TEST " + act + " -> " + out);
            }
            return;
        }
        if ("shortcut".equals(cmd)) {
            // What an app may read about its own accessibility shortcut (so the notice can name the right press).
            StringBuilder sb = new StringBuilder();
            for (String k : new String[] {"accessibility_shortcut_target_service", "accessibility_button_targets", "accessibility_qs_targets", "accessibility_button_mode"}) {
                String v;
                try { v = String.valueOf(android.provider.Settings.Secure.getString(c.getContentResolver(), k)); }
                catch (Throwable t) { v = "ERR " + t.getClass().getSimpleName() + ": " + t.getMessage(); }
                sb.append(k).append('=').append(v).append(" | ");
            }
            android.util.Log.i("PhoneAgent", "TEST shortcut as the app reads it: " + sb);
            return;
        }
        if ("servermodel".equals(cmd)) { Prefs.setServerModel(c, i.getStringExtra("value")); return; }
        if ("server".equals(cmd)) { Prefs.setServerOverride(c, String.valueOf(i.getStringExtra("value"))); return; }
        if ("signin".equals(cmd)) { Account.signInForTest(c); return; }
        if ("dump".equals(cmd)) { Prefs.setDumpSteps(c, !"off".equals(i.getStringExtra("state"))); return; }
        if (s == null) { AgentLog.add("TEST: accessibility service not connected"); return; }
        if ("run".equals(cmd)) {
            String task = i.getStringExtra("task");
            if (task == null || task.trim().isEmpty()) return;
            s.startTask(task.trim(), "typed", false);
        } else if ("ears".equals(cmd)) {
            // v0.11: turn the ears off (or on) to test the fallback to the running words.
            Prefs.setEars(s, !"off".equals(i.getStringExtra("text")));
            s.earsSettingChanged();
            android.util.Log.i("PhoneAgent", "TEST ears " + (Prefs.ears(s) ? "on" : "off"));
        } else if ("earsheard".equals(cmd)) {
            // What happens when the voice heard an app that the words don't name: the agent gets the note and judges.
            String task = i.getStringExtra("task"), app = i.getStringExtra("app");
            if (task == null || app == null) return;
            s.noteHeadStart(RealtimeEars.heardAppNote(app, task));
            s.startTask(task.trim(), "voice", false);
        } else if ("openapp".equals(cmd)) {
            String name = i.getStringExtra("text");
            if (name != null) android.util.Log.i("PhoneAgent", "TEST open_app " + name + " -> " + s.openApp(name));
        } else if ("note".equals(cmd)) {
            String text = i.getStringExtra("text");
            if (text != null) s.chatNote(text, 20000);
        } else if ("voice".equals(cmd)) {
            String text = i.getStringExtra("text");
            long pace = i.getLongExtra("pace", 250L);
            if (text != null && !text.trim().isEmpty()) s.simulateVoice(text, pace);
        } else if ("voiceframes".equals(cmd)) {
            String text = i.getStringExtra("text");
            if (text != null) s.simulateFrames(text, i.getLongExtra("pace", 300L));
        } else if ("memwrite".equals(cmd)) {
            // A note as the agent would keep it (file and text from the test).
            AgentLog.add("TEST memory write: " + Memory.write(c, i.getStringExtra("file"), i.getStringExtra("text").replace(" | ", "\n"), false));
        } else if ("sideon".equals(cmd)) {
            // The side button turned on in settings, as after the side button setup (for tests that press it).
            Prefs.setSideButton(c, true);
            AgentLog.add("TEST side button pref on");
        } else if ("setupdone".equals(cmd)) {
            // Setup finished, without the side button question (the @sidebutton test asks it on purpose).
            Prefs.setSideOffered(c, true);
            Prefs.setSetupDone(c, true);
        } else if ("sideoffer".equals(cmd)) {
            // The side button offer again, as right after setup (it's asked only once otherwise).
            Prefs.setSideOffered(c, false);
            Prefs.setSetupDone(c, true);
        } else if ("talkentry".equals(cmd)) {
            AgentLog.add("TEST talk to pilot entry " + c.getPackageManager().getComponentEnabledSetting(
                    new android.content.ComponentName(c, "app.phoneagent.TalkToPilot")));
        } else if ("selftap".equals(cmd)) {
            // Pilot taps where its own dot is (as a model might, for a button behind it): the tap must reach the app.
            final AgentService svc = s;
            new Thread() { @Override public void run() { svc.testSelfTapOnDot(); } }.start();
        } else if ("where".equals(cmd)) {
            s.testWhereDot();
        } else if ("tapdot".equals(cmd)) {
            android.util.Log.i("PhoneAgent", "TEST tap on the dot (test command)");
            s.testTapDot();
        } else if ("voicefile".equals(cmd)) {
            String path = i.getStringExtra("path");
            if (path != null) s.simulateVoiceFile(path, i.getBooleanExtra("tap", false));
        } else if ("voicemode".equals(cmd)) {
            String m = i.getStringExtra("value");
            LiveTranscriber.testMode = m == null || m.isEmpty() ? null : m;
            LiveTranscriber.testDropWarm();   // the next connection asks for it
        } else if ("refusevoice".equals(cmd)) {
            VoiceDot.testRefuse = Math.max(1, i.getIntExtra("n", 1));
        } else if ("dropwarm".equals(cmd)) {
            // As after a long idle: the connections kept ready are gone (Gemini closes idle ones).
            LiveTranscriber.testDropWarm(); RealtimeEars.testDropWarm();
        } else if ("engine".equals(cmd)) {
            // Only Gemini voice is left (v0.7); kept so older test scripts still run.
        } else if ("facelook".equals(cmd)) {
            s.testFaceLook(i.getStringExtra("text"));
        } else if ("glance".equals(cmd)) {
            s.testGlance(!"blink".equals(i.getStringExtra("text")));
        } else if ("dot".equals(cmd)) {
            Prefs.setVoiceDot(c, !"off".equals(i.getStringExtra("state")));
            s.refreshDot();
        } else if ("reply".equals(cmd)) {
            s.userMessage(i.getStringExtra("text"), "typed");
        } else if ("endsession".equals(cmd)) {
            s.endSession();
        } else if ("guide".equals(cmd)) {
            s.session().guideOnly = !"off".equals(i.getStringExtra("state"));
        } else if ("assist".equals(cmd)) {
            s.onAssist(false);
        } else if ("memwipe".equals(cmd)) {
            Memory.wipe(c);
        } else if ("memdump".equals(cmd)) {
            for (String f : Memory.list(c)) AgentLog.add("TEST memory " + f + ": " + String.valueOf(Memory.read(c, f)).replace("\n", " | "));
        } else if ("stopuser".equals(cmd)) {
            s.stopByUser();
        } else if ("stop".equals(cmd)) {
            s.stopTask("the test asked to stop.");
        }
    }
}
