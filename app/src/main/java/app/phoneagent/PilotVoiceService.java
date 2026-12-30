package app.phoneagent;

import android.content.Intent;
import android.os.Bundle;
import android.service.voice.VoiceInteractionService;
import android.service.voice.VoiceInteractionSession;
import android.service.voice.VoiceInteractionSessionService;
import android.speech.RecognitionService;
import android.speech.SpeechRecognizer;

/**
 * Makes Pilot a full "digital assistant app", so phones that only list assistants with a voice service (Pixel,
 * Samsung's side key) offer it, and a long-press of the side button reaches Pilot. The session shows nothing itself:
 * it opens the same invisible screen as the assist gesture, which starts the dot listening (also over the lock screen).
 */
public class PilotVoiceService extends VoiceInteractionService {
    @Override public void onReady() { super.onReady(); AgentLog.add("Side button: Pilot's assistant service is ready"); }

    /** Starts a session when the side button is held or the assistant gesture is used. */
    public static class SessionService extends VoiceInteractionSessionService {
        @Override public VoiceInteractionSession onNewSession(Bundle args) { return new Session(this); }
    }

    static class Session extends VoiceInteractionSession {
        Session(android.content.Context c) { super(c); }
        @Override public void onShow(Bundle args, int flags) {
            super.onShow(args, flags);
            AgentLog.add("Side button: assistant session opened");
            try {
                startAssistantActivity(new Intent(getContext(), AssistActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception e) {
                AgentService s = AgentService.get();
                if (s != null && Prefs.sideButton(getContext())) s.onAssist();
            }
            hide();
        }
    }

    /**
     * Android needs an assistant to name a speech recognizer, and makes it the phone's default one. Pilot's own
     * listening runs in the dot, so this passes every request on to the phone's usual recognizer (Google's when there),
     * so other apps' voice typing keeps working.
     */
    public static class Recognizer extends RecognitionService {
        private SpeechRecognizer other;

        private android.content.ComponentName pick() {
            java.util.List<android.content.pm.ResolveInfo> l = getPackageManager().queryIntentServices(
                    new Intent(RecognitionService.SERVICE_INTERFACE), 0);
            android.content.ComponentName best = null;
            for (android.content.pm.ResolveInfo r : l) {
                if (r.serviceInfo == null || getPackageName().equals(r.serviceInfo.packageName)) continue;
                android.content.ComponentName c = new android.content.ComponentName(r.serviceInfo.packageName, r.serviceInfo.name);
                if (best == null || r.serviceInfo.packageName.startsWith("com.google")) best = c;
            }
            return best;
        }

        @Override protected void onStartListening(Intent i, final Callback cb) {
            android.content.ComponentName c = pick();
            if (c == null) { try { cb.error(SpeechRecognizer.ERROR_CLIENT); } catch (Exception ignored) { } return; }
            if (other != null) other.destroy();
            other = SpeechRecognizer.createSpeechRecognizer(this, c);
            other.setRecognitionListener(new android.speech.RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle b) { try { cb.readyForSpeech(b); } catch (Exception ignored) { } }
                @Override public void onBeginningOfSpeech() { try { cb.beginningOfSpeech(); } catch (Exception ignored) { } }
                @Override public void onRmsChanged(float v) { try { cb.rmsChanged(v); } catch (Exception ignored) { } }
                @Override public void onBufferReceived(byte[] b) { try { cb.bufferReceived(b); } catch (Exception ignored) { } }
                @Override public void onEndOfSpeech() { try { cb.endOfSpeech(); } catch (Exception ignored) { } }
                @Override public void onError(int e) { try { cb.error(e); } catch (Exception ignored) { } }
                @Override public void onResults(Bundle b) { try { cb.results(b); } catch (Exception ignored) { } }
                @Override public void onPartialResults(Bundle b) { try { cb.partialResults(b); } catch (Exception ignored) { } }
                @Override public void onEvent(int t, Bundle b) { }
            });
            other.startListening(i);
        }
        @Override protected void onCancel(Callback cb) { if (other != null) other.cancel(); }
        @Override protected void onStopListening(Callback cb) { if (other != null) other.stopListening(); }
        @Override public void onDestroy() { if (other != null) other.destroy(); other = null; super.onDestroy(); }
    }
}
