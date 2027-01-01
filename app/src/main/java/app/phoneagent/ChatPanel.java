package app.phoneagent;

import android.animation.ValueAnimator;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * The one bubble beside the voice dot. It shows exactly one thing at a time: your words while you talk, the step
 * Pilot is on, a question with answers to tap, an Allow step, or a reply. Each change crossfades and the bubble
 * springs to its new size. Replies arrive word by word. Main thread only.
 */
final class ChatPanel {
    interface Actions {
        void onReply(String text, String how);   // how: "chip"
        void onClose();
        void onGuideToggle();
    }

    // Dark black-blue glass
    // The light look: raised white (opaque, so icons behind never show through), a 1 dp line, ink words.
    static final int TEXT = Tokens.TEXT, MUTED = Tokens.TEXT3, SOFT = Tokens.TEXT2;
    /** The words' inset in the card: 14 dp at the sides, 12 at the top and bottom (the design's bubble). */
    private static final float PAD_X = 14, PAD_Y = 12;
    private static final long AUTO_HIDE_MS = 12000;

    private final AgentService svc;
    private final WindowManager wm;
    private final Actions actions;
    private final Handler main = new Handler(Looper.getMainLooper());

    private FrameLayout root;      // the window: wraps the card
    private FrameLayout card;      // the bubble shape; its size is animated
    private View content;          // what's showing now
    private String contentKey = "";
    private WindowManager.LayoutParams lp;
    private ValueAnimator sizeAnim;
    private int curW, curH;

    private Session session;
    private String live;
    private boolean liveEmpty;
    private String status;
    private boolean working;
    private Session.Msg question;
    private String note;
    private String allowText;
    private Runnable onAllow, onDeny;
    private boolean open, hidden;
    private long lastShown;
    private String lastAgentText;
    private Rect dot = new Rect();
    final Rect inputBounds = new Rect();   // kept for tests; there is no text box any more

    ChatPanel(AgentService svc, WindowManager wm, Actions actions) {
        this.svc = svc;
        this.wm = wm;
        this.actions = actions;
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, svc.getResources().getDisplayMetrics());
    }

    private DisplayMetrics screen() { return Screen.real(svc, wm); }

    // ------------------------------------------------------------------ state from outside

    void setSession(Session s) { session = s; refresh(); }
    void setDot(Rect r) { if (r != null) dot = new Rect(r); if (root != null && !dragging) place(); }
    /** What the bubble says while listening before any words come ("Listening…", or a greeting or tip). */
    private String placeholder = "Listening…";
    void setPlaceholder(String p) { placeholder = Style.low(p == null ? "Listening…" : p); if (live != null && liveEmpty) { contentKey = ""; refresh(); } }
    void setLive(String words) {
        words = Style.low(words);
        // What they said stays in the bubble while the steps show in the status pill at the top.
        if (words == null && live != null && !live.isEmpty()) { heard = live; heldUntil = android.os.SystemClock.uptimeMillis() + HOLD_MS; main.postDelayed(new Runnable() { @Override public void run() { refresh(); } }, HOLD_MS + 20); }
        else if (words != null && !words.isEmpty()) heard = null;
        // While a task runs, tap to talk keeps listening between requests. Listening with no words yet must not
        // take over the bubble: from the traces it swapped the bubble to "Listening" and back (or away) every few
        // seconds, which looked like flicker. Only real words show; until then the task's words stay.
        if (working && words != null && words.isEmpty()) {
            boolean was = live != null;
            live = null; liveEmpty = false;
            if (was) refresh();
            return;
        }
        live = words; liveEmpty = words != null && words.isEmpty();
        if (words != null) { open = true; replyWaiting = false; }   // listening: an older reply is done with
        refresh();
    }
    /**
     * The final words of the request, once handed over: they take the place of the last live words, which can miss
     * the end of the sentence (the bubble said "...tomorrow morning at" for "...at 7:00").
     */
    void handedOver(String words) {
        if (words == null || words.trim().isEmpty() || heard == null) return;
        heard = Style.low(words.trim());
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST bubble shows the final words: " + heard);
        refresh();
    }
    /** The words they said for the task now running (shown while it works; the steps go to the island). */
    private String heard;
    /**
     * Just after a request is handed over, the task isn't showing its first step yet: the words stay in the same frame
     * for that moment instead of the bubble closing and opening again (it shrank and grew between sentences).
     */
    private long heldUntil;
    private boolean keptLogged;   // test log, once per task
    private static final long HOLD_MS = 4000;
    private StatusIsland island;
    private StatusIsland island() { if (island == null) island = new StatusIsland(svc, wm); return island; }

    void setStatus(String s, boolean isWorking) {
        if (isWorking && s != null && !dotGone) island().step(s);
        if (working && !isWorking) {
            replyWaiting = true;   // the task ended: its reply shows
            heard = null;
            // A stopped task isn't "done": no green dot for it.
            Session.Msg lastMsg = lastAgentMsg();
            boolean stopped = lastMsg != null && AgentService.STOPPED.equals(lastMsg.text);
            if (island != null) { if (s == null && lastMsg != null && !stopped) island.finished(); else island.clear(); }
        }
        if (!isWorking) keptLogged = false;
        status = s; working = isWorking; if (isWorking) open = true; refresh();
    }
    void setQuestion(Session.Msg q) { question = q; if (q != null) open = true; refresh(); }
    /**
     * A hint for ms (0: until cleared). Its time doesn't run out while the dot is dragged or the bubble is tucked into
     * it: it starts again once the bubble is back (a long drag used to use it up, and the hint never came back).
     */
    void note(String text, long ms) {
        note = text; open = true; noteMs = ms;
        main.removeCallbacks(noteExpire);
        if (ms > 0) main.postDelayed(noteExpire, ms);
        refresh();
    }
    private long noteMs;
    private final Runnable noteExpire = new Runnable() {
        @Override public void run() {
            if (dragging || tuck < 1f) return;   // posted again when the bubble is back
            clearNote();
        }
    };
    /** When a hint goes, the bubble closes too: it doesn't fall back to an older reply. */
    void clearNote() { main.removeCallbacks(noteExpire); note = null; if (live == null && question == null && allowText == null && !working && !yourTurn) { open = false; replyWaiting = false; } refresh(); }
    void show() { open = true; refresh(); }
    void hide() { open = false; replyWaiting = false; refresh(); }
    /** A new reply or guide line is in the session: it shows next. */
    void refreshMessages() { open = true; replyWaiting = true; refresh(); }
    /** A reply came in and hasn't been shown and closed yet. */
    private boolean replyWaiting;

    /** The Allow step, in the bubble. */
    void setAllow(String text, Runnable allow, Runnable deny) {
        allowText = text; onAllow = allow; onDeny = deny;
        if (text != null) open = true;
        refresh();
    }

    /**
     * Dragging the dot (his ask after v0.9): the bubble isn't there while the dot moves. As the dot lifts, the bubble
     * shrinks into the dot and fades, quickly and accelerating, anchored at the dot. While the dot moves there is only
     * the dot, and the bubble's window stays where it is (nothing resizes or moves each frame). Once the dot has
     * settled, the window moves once, unseen, to the dot's new place and side, and the bubble grows back out of the dot
     * on a soft spring. Only scale and alpha move, so the text never reflows. A new grab while it comes back sends it
     * back into the dot from where it is. Words that arrive meanwhile are in it when it returns.
     */
    private boolean dragging;
    private Boolean dragRight;   // kept so the bubble doesn't switch sides while it shrinks away
    private float tuck = 1f;     // 1 = the bubble shown, 0 = inside the dot
    private ValueAnimator tuckAnim;
    void setDragging(boolean d) {
        if (d == dragging) return;
        dragging = d;
        if (d) {
            dragRight = dot.isEmpty() || dot.centerX() > screen().widthPixels / 2;
            if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST bubble tucks into the dot while dragging");
            tuckTo(0f);
            return;
        }
        dragRight = null;
        // What showed when the dot was lifted comes back, and stays its full time from now (it was hidden by its
        // timer during a long drag before, so nothing came back).
        main.removeCallbacks(autoHide);   // its time starts again once it is back beside the dot (tuckTo)
        if ("live".equals(contentKey) && content instanceof TextView && talkShown != null && talkColor != -1) {
            // Fitted again for the room at the new spot, before it grows back out.
            talkLines = 1; talkW = 0;
            if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST talk frame new turn");
            setTalk((TextView) content, talkShown, talkColor);
            resizeTo(content, true);
        }
        place();   // one move, while the bubble is inside the dot
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST bubble back after the drag");
        tuckTo(1f);
    }

    private void tuckTo(final float target) {
        if (tuckAnim != null) tuckAnim.cancel();
        final float from = tuck;
        if (card == null) { tuck = target; return; }
        if (from == target) { applyTuck(target); return; }
        tuckAnim = ValueAnimator.ofFloat(0f, 1f);
        final boolean out = target < from;
        tuckAnim.setDuration(out ? Motion.TUCK_OUT_MS : Motion.TUCK_IN_MS);
        tuckAnim.setInterpolator(new android.animation.TimeInterpolator() {
            @Override public float getInterpolation(float f) { return out ? Motion.tuckOut(f) : Motion.tuckIn(f); }
        });
        tuckAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator va) { applyTuck(from + (target - from) * (float) va.getAnimatedValue()); }
        });
        tuckAnim.addListener(new android.animation.AnimatorListenerAdapter() {
            boolean cancelled;
            @Override public void onAnimationCancel(android.animation.Animator a) { cancelled = true; }
            @Override public void onAnimationEnd(android.animation.Animator a) {
                if (cancelled) return;
                if (target == 1f) {
                    // Back beside the dot: what it shows stays its full time from now.
                    lastShown = System.currentTimeMillis();
                    main.removeCallbacks(autoHide);
                    if (contentKey.startsWith("msg:") || contentKey.startsWith("note:")) main.postDelayed(autoHide, AUTO_HIDE_MS);
                    if (note != null && noteMs > 0) { main.removeCallbacks(noteExpire); main.postDelayed(noteExpire, noteMs); }
                }
                if (Tests.on()) android.util.Log.i("PhoneAgent", target == 0f ? "TEST bubble is inside the dot" : "TEST bubble shown again beside the dot");
            }
        });
        tuckAnim.start();
    }

    /** The bubble at a point between inside the dot (0) and shown (1): scale and alpha, anchored where the dot is. */
    private void applyTuck(float t) {
        tuck = t;
        if (card == null) return;
        DisplayMetrics dm = screen();
        boolean right = side(dm);
        boolean low = !dot.isEmpty() && dot.centerY() > dm.heightPixels * 0.68;
        // The ball's near edge (the card ends 10 dp before the dot's window, the ball starts 10 dp inside it), a little in.
        card.setPivotX(right ? card.getWidth() + dp(Motion.PIVOT_DP) : -dp(Motion.PIVOT_DP));
        card.setPivotY(low ? card.getHeight() - dp(22) : dp(22));
        float sc = Motion.tuckScale(t);
        card.setScaleX(sc); card.setScaleY(sc);
        card.setAlpha(Motion.tuckAlpha(t));
    }

    private boolean side(DisplayMetrics dm) { return dragRight != null ? dragRight : dot.isEmpty() || dot.centerX() > dm.widthPixels / 2; }

    void setHidden(boolean h) {
        hidden = h;
        if (island != null) island.setHidden(h);
        if (root == null) return;
        // The window's own alpha, not the view's visibility: the screen compositor applies it in the next frame,
        // with no redraw, so the bubble and the dot hide and come back together (on a slow phone a redraw lagged by seconds).
        float a = h ? 0f : 1f;
        if (lp.alpha == a) return;   // unchanged: no window update (an update that changes nothing still blinked on a Galaxy)
        lp.alpha = a;
        try { wm.updateViewLayout(root, lp); } catch (Exception ignored) { }
    }

    /** During Pilot's own taps and swipes: touches go through the bubble, but it stays on screen. */
    private boolean passThroughNow;
    void setPassThrough(boolean on) { passThroughNow = on; }   // the bubble never takes touches, so nothing to change

    /** Test check: the bubble is on screen right now (not hidden, not faded out). */
    boolean onScreen() { return root != null && card != null && lp.alpha > 0f && root.getAlpha() > .05f && card.getHeight() > 0; }

    void destroy() {
        main.removeCallbacksAndMessages(null);
        if (island != null) island.destroy();
        if (sizeAnim != null) sizeAnim.cancel();
        if (root != null) { try { wm.removeView(root); } catch (Exception ignored) { } }
        root = null; card = null; content = null; contentKey = "";
    }

    // ------------------------------------------------------------------ what to show: one thing

    private boolean dotGone, yourTurn;
    /** Guide mode waits on the person: the instruction stays up (no auto-hide) until they act. */
    void setYourTurn(boolean on) { yourTurn = on; if (on && island != null) island.clear(); if (on) { open = true; replyWaiting = true; working = false; status = null; } refresh(); }
    /** The dot was hidden (dragged to the ✕): the bubble goes with it and stays away until the dot is back. */
    void setDotGone(boolean gone) {
        dotGone = gone;
        if (gone && root != null) AgentLog.add("TEST bubble hidden with the dot");
        if (gone && island != null) island.clear();
        if (gone) { open = false; replyWaiting = false; live = null; note = null; question = null; allowText = null; status = null; working = false; }
        refresh();
    }

    private void refresh() {
        if (wm == null) return;
        if (dotGone) { collapse(); return; }
        String key; View next;
        Session.Msg last = lastAgentMsg();
        BubbleRule.State st = new BubbleRule.State();
        st.listening = live != null; st.note = note != null; st.allow = allowText != null; st.question = question != null;
        st.working = working; st.hasStatus = status != null; st.replyWaiting = replyWaiting && open && last != null;
        st.held = heard != null && !working && android.os.SystemClock.uptimeMillis() < heldUntil;
        String talkText = null; int talkCol = TEXT;
        switch (BubbleRule.pick(st)) {
            case LIVE:
                key = "live"; next = null;
                if (live != null) { talkText = liveEmpty ? placeholder : live; talkCol = liveEmpty ? MUTED : TEXT; }
                else { talkText = heard; talkCol = SOFT; }
                break;
            // Built only when the bubble is to show something new.
            case NOTE: key = "note:" + note; next = key.equals(contentKey) ? null : textView(note, TEXT, false); break;
            case ALLOW: key = "allow:" + allowText; next = key.equals(contentKey) ? null : allowView(); break;
            case QUESTION: key = "q:" + question.text; next = key.equals(contentKey) ? null : questionView(question); break;
            case STEP: {
                // Pilot said something during the task (an answer to "What happened?"): it shows until the person
                // speaks again or the task ends.
                Session.Msg newest = newestMsg();
                if (newest != null && newest.kind == Session.Msg.AGENT && live == null) {
                    key = "msg:" + newest.text;
                    next = key.equals(contentKey) ? null : streamView(newest.text, !newest.text.equals(lastAgentText));
                    lastAgentText = newest.text;
                    if (Tests.on() && !key.equals(contentKey)) android.util.Log.i("PhoneAgent", "TEST bubble shows Pilot's answer during the task");
                    break;
                }
                // The bubble never goes away while a task runs: it keeps the words of the request (the steps go to
                // the island at the top).
                // They show in the same fixed frame as the words while speaking, so the bubble keeps its size.
                String w = heard != null ? heard : lastUserText();
                if (w == null || w.isEmpty()) w = talkShown != null ? talkShown : "On it.";
                key = "live"; next = null; talkText = w; talkCol = SOFT;
                if (Tests.on() && !keptLogged) { keptLogged = true; android.util.Log.i("PhoneAgent", "TEST bubble keeps your words while the island shows the step"); }
                break;
            }
            case REPLY:
                key = "msg:" + last.text;
                // A guide instruction shows at once (they act on it); replies come in word by word.
                next = ("msg:" + last.text).equals(contentKey) ? null
                        : streamView(last.text, last.kind != Session.Msg.GUIDE && !yourTurn && !last.text.equals(lastAgentText)
                                && !AgentService.STOPPED.equals(last.text));   // the stop words show whole, at once (no empty frame)
                lastAgentText = last.text;
                break;
            default: key = ""; next = null;
        }
        if (key.isEmpty()) { collapse(); return; }
        if (root == null) build();
        if (root == null) return;
        if ("live".equals(key)) {
            // The greeting gives way to their first words in one motion: it drifts up and out while the words rise
            // in and the bubble springs to fit them. After that, words are added in place.
            boolean greetingToWords = talkColor == MUTED && talkCol != MUTED;
            if ("live".equals(contentKey) && content instanceof TextView && !greetingToWords) {
                // While the dot is dragged the bubble is inside it: the same words aren't laid out again for every
                // spot the dot passes (the room beside it changes); they are fitted once where it lands.
                if (dragging && talkText.equals(talkShown) && talkCol == talkColor) return;
                setTalk((TextView) content, talkText, talkCol);
                resizeTo(content, true);
                if (Tests.on()) { main.removeCallbacks(checkWords); main.postDelayed(checkWords, checkDelay()); }
            } else {
                // (v0.9's empty bubble on a tap: this line used to say talkColor = -1, which set the local colour, not
                // this field, so the greeting was drawn in white on the white bubble.)
                talkLines = 1; talkW = 0; this.talkColor = -1;
                if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST talk frame new turn");
                TextView tv = talkView();
                setTalk(tv, talkText, talkCol);
                swap(tv, "live");
            }
        } else if (!key.equals(contentKey) && next != null) {
            swap(next, key);
        }
        if ((key.startsWith("allow:") || key.startsWith("q:")) && hint != null) {
            boolean said = live != null && !liveEmpty;
            String t = said ? live : hintDefault;
            t = Style.low(t); if (!t.contentEquals(hint.getText())) { hint.setText(t); hint.setTextColor(said ? TEXT : MUTED); resizeTo(content, false); }
        }
        lastShown = System.currentTimeMillis();
        main.removeCallbacks(autoHide);
        if (key.startsWith("msg:") || key.startsWith("note:")) main.postDelayed(autoHide, AUTO_HIDE_MS);
    }

    /**
     * New words fade in over a few frames instead of popping in; the words already shown stay exactly as they are.
     */
    private ValueAnimator wordFade;
    /**
     * An answer with several items shows them as points: each line that starts with a bullet (or "- ") gets a bullet
     * and its wrapped lines sit under its words, not under the bullet (Jan 1, Galaxy Fold: a dish's contents came as
     * one block of text).
     */
    static CharSequence points(String s, android.graphics.Paint paint) {
        if (s == null || !s.contains("\n")) return s;
        String[] lines = s.split("\n", -1);
        boolean any = false;
        for (String l : lines) if (l.trim().matches("^(\u2022|-|\\*)\\s+.*")) { any = true; break; }
        if (!any) return s;
        android.text.SpannableStringBuilder b = new android.text.SpannableStringBuilder();
        int indent = Math.round(paint.measureText("\u2022  "));
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i].trim();
            if (l.isEmpty()) continue;
            if (b.length() > 0) b.append('\n');
            int start = b.length();
            if (l.matches("^(\u2022|-|\\*)\\s+.*")) {
                b.append("\u2022  ").append(l.replaceFirst("^(\u2022|-|\\*)\\s+", ""));
                b.setSpan(new android.text.style.LeadingMarginSpan.Standard(0, indent), start, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else b.append(l);
        }
        return b;
    }

    private void setLiveText(final TextView tv, final String words, int color, boolean grew) {
        String old = tv.getText().toString();
        tv.setTextColor(color);
        if (wordFade != null) wordFade.cancel();
        if (color != TEXT || words.isEmpty() || !words.startsWith(old) || old.isEmpty() || old.equals(words)) { tv.setText(words); return; }
        final int from = old.length();
        final SpannableString sp = new SpannableString(words);
        final ForegroundColorSpan[] span = { new ForegroundColorSpan(Color.TRANSPARENT) };
        sp.setSpan(span[0], from, words.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        tv.setText(sp);
        wordFade = ValueAnimator.ofInt(0, 255);
        wordFade.setDuration(160);
        // A new word comes in once the bubble has grown to hold it (it was clipped at the edge while the card grew).
        // When the bubble already holds it, it comes in at once (Jan 1: the wait added 0.15 s to every word).
        wordFade.setStartDelay(grew ? Math.round(Motion.GROW_MS * .45f) : 0);
        wordFade.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) {
                SpannableString cur = new SpannableString(words);
                cur.setSpan(new ForegroundColorSpan(Color.argb((Integer) a.getAnimatedValue(), Color.red(TEXT), Color.green(TEXT), Color.blue(TEXT))), from, words.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                tv.setText(cur);
            }
        });
        wordFade.start();
    }

    private final Runnable autoHide = new Runnable() {
        @Override public void run() {
            // Not while the dot is dragged or the bubble is tucked into it: the time starts again once it is back.
            if (dragging || tuck < 1f) return;
            if (System.currentTimeMillis() - lastShown < AUTO_HIDE_MS - 50) return;
            if (live == null && question == null && allowText == null && !working && !yourTurn) { open = false; replyWaiting = false; refresh(); }
        }
    };

    private Session.Msg newestMsg() {
        if (session == null) return null;
        List<Session.Msg> msgs = session.snapshot();
        return msgs.isEmpty() ? null : msgs.get(msgs.size() - 1);
    }

    /** The newest thing the person said or typed in this chat. */
    private String lastUserText() {
        if (session == null) return null;
        List<Session.Msg> msgs = session.snapshot();
        for (int i = msgs.size() - 1; i >= 0; i--) if (msgs.get(i).kind == Session.Msg.USER) return msgs.get(i).text;
        return null;
    }

    private Session.Msg lastAgentMsg() {
        if (session == null) return null;
        List<Session.Msg> msgs = session.snapshot();
        for (int i = msgs.size() - 1; i >= 0; i--) {
            Session.Msg m = msgs.get(i);
            if (m.kind == Session.Msg.USER) return null;     // nothing newer than what they said
            if (m.kind == Session.Msg.AGENT || m.kind == Session.Msg.GUIDE) return m;
        }
        return null;
    }

    // ------------------------------------------------------------------ views

    /**
     * The words they say (his ask after v0.9: the bubble fits its words, without the white space of the old fixed
     * frame). While they speak the bubble only grows: its width grows in a few steps of 40 dp as the first line fills,
     * then lines are added, three at most, and the oldest line moves out of the top a whole line at a time. Lines are
     * broken greedily at the full width, and the bubble is never narrower than its widest line, so a word once shown
     * never moves to another line. When the turn is over (the words were handed over) it fits them exactly.
     */
    private int talkLines = 1;
    private int talkW;
    private String talkShown;
    private TextView talkView() {
        TextView tv = textView("", TEXT, false);
        tv.setSingleLine(false);
        return tv;
    }
    private int talkColor = -1;
    static final int TALK_STEP_DP = 40;
    private void setTalk(TextView tv, String words, int color) {
        if (talkColor == MUTED && color != MUTED) { talkLines = 1; talkW = 0; }
        // The next request after one was handed over: it starts small again (it kept the last one's size, so "tomorrow"
        // sat in a box two lines high).
        if (talkColor == SOFT && color == TEXT) { talkLines = 1; talkW = 0; if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST talk frame new turn"); }
        // The turn is over (their words stay while the task runs): fit them exactly.
        boolean exact = color != TEXT;
        if (talkColor == TEXT && color == SOFT) { talkLines = 1; talkW = 0; if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST talk frame fits the handed-over words"); }
        talkColor = color;
        talkShown = words == null ? "" : words;
        // A greeting or question while nothing is said yet shows whole (up to 5 lines); spoken words keep to 3.
        talkMax = color == MUTED ? 5 : 3;
        int maxW = maxContentW();
        int linesBefore = talkLines, wBefore = talkW;
        TalkFrame.Fit f = TalkFrame.fit(Style.low(talkShown), tv.getPaint(), maxW, talkLines, talkMax);
        talkLines = f.lines;
        int want = (int) Math.ceil(f.widest);
        if (!exact && f.lines == 1) want = Math.min(maxW, ((want + dp(TALK_STEP_DP) - 1) / dp(TALK_STEP_DP)) * dp(TALK_STEP_DP));
        if (f.lines > 1 && !exact) want = maxW;   // a second line: the full width, so the first line never re-wraps
        talkW = exact ? want : Math.max(talkW, want);
        tv.setMinLines(talkLines); tv.setMaxLines(talkLines);
        setLiveText(tv, f.shown, color, talkLines > linesBefore || talkW > wBefore);
        if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST talk frame " + talkLines + " lines, " + talkW + " of " + maxW + " wide: " + f.shown);
    }
    private int talkMax = 3;

    private TextView textView(String s, int color, boolean medium) {
        // Hugs its words: a reply or question that wraps is as wide as its widest line, not the whole room beside the
        // dot. Lines are broken greedily, so laying them out again at that width keeps every line as it is.
        TextView tv = new TextView(svc) {
            @Override protected void onMeasure(int w, int h) {
                super.onMeasure(w, h);
                if (View.MeasureSpec.getMode(w) == View.MeasureSpec.EXACTLY) return;
                android.text.Layout l = getLayout();
                if (l == null || l.getLineCount() < 2) return;
                float m = 0f;
                for (int i = 0; i < l.getLineCount(); i++) m = Math.max(m, l.getLineWidth(i));
                int want = (int) Math.ceil(m) + getCompoundPaddingLeft() + getCompoundPaddingRight();
                if (want < getMeasuredWidth()) setMeasuredDimension(want, getMeasuredHeight());
            }
        };
        tv.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);
        tv.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
        s = Style.low(s);
        tv.setText(points(s, tv.getPaint()));
        if (Tests.on() && s != null && !s.isEmpty()) android.util.Log.i("PhoneAgent", "TEST bubble text: " + s.replace("\n", " "));
        tv.setTextColor(color);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setLineHeight(Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 21, svc.getResources().getDisplayMetrics())));
        tv.setLetterSpacing(-0.01f);
        tv.setFontFeatureSettings(Tokens.FEATURES);
        tv.setTypeface(svc.brandFont(medium ? 560 : 450));
        return tv;
    }

    /** A reply: its size is final at once, and its words appear one by one. */
    private View streamView(String s0, boolean animate) {
        final String s = Style.low(s0);
        final TextView tv = textView(s, TEXT, false);
        if (!animate) return tv;
        final String[] words = s.split(" ");
        // The first word is there from the start, so the card is never empty while the rest come in.
        final int[] shown = {1};
        SpannableString sp = new SpannableString(s);
        int first = Math.min(s.length(), words[0].length() + 1);
        if (first < s.length()) sp.setSpan(new ForegroundColorSpan(Color.TRANSPARENT), first, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        tv.setText(sp);
        main.postDelayed(new Runnable() {
            @Override public void run() {
                shown[0]++;
                int end = 0;
                for (int i = 0; i < shown[0] && i < words.length; i++) end += words[i].length() + 1;
                end = Math.min(end, s.length());
                SpannableString cur = new SpannableString(s);
                if (end < s.length()) cur.setSpan(new ForegroundColorSpan(Color.TRANSPARENT), end, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                if (shown[0] <= words.length) {
                    // the newest word comes in a little dimmer, as if fading in
                    int start = Math.max(0, end - (words[shown[0] - 1].length() + 1));
                    cur.setSpan(new ForegroundColorSpan(Color.argb(150, Color.red(TEXT), Color.green(TEXT), Color.blue(TEXT))), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                tv.setText(cur);
                if (shown[0] <= words.length) main.postDelayed(this, 70);
            }
        }, 120);
        return tv;
    }

    private View questionView(final Session.Msg q) {
        LinearLayout col = new LinearLayout(svc);
        col.setOrientation(LinearLayout.VERTICAL);
        // WRAP_CONTENT, not LinearLayout's default MATCH_PARENT: a match-parent child in a wrap-content column is
        // squeezed to the widest other line (the short hint), which wrapped the question two words a line.
        col.addView(textView(q.text, TEXT, true), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (!q.options.isEmpty()) {
            // Plain text, no buttons: the person answers by voice ("the second one", "7 AM").
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < q.options.size() && i < 6; i++) {
                if (i > 0) sb.append('\n');
                sb.append(i + 1).append(". ").append(q.options.get(i).trim());
            }
            TextView list = textView(sb.toString(), SOFT, false);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(6);
            col.addView(list, lp);
            if (Tests.on()) android.util.Log.i("PhoneAgent", "TEST question options as text: " + sb.toString().replace('\n', '|'));
        }
        col.addView(hintView("Just say your answer"), hintParams());
        return col;
    }

    /** The Allow step: answered by voice ("yes", "no"), never with a tap. The microphone opens by itself. */
    private View allowView() {
        LinearLayout col = new LinearLayout(svc);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(textView("OK to go ahead? " + allowText.replace("\n", " "), TEXT, true),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        col.addView(hintView("Just say yes or no"), hintParams());
        return col;
    }

    private TextView hint;          // the hint under a question or Allow step: shows their answer as they say it
    private String hintDefault;
    private TextView hintView(String t) {
        hint = textView(t, MUTED, false);
        hintDefault = t;
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        return hint;
    }

    private LinearLayout.LayoutParams hintParams() {
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hp.topMargin = dp(8);
        return hp;
    }

    // ------------------------------------------------------------------ window, size and motion

    private int maxContentW() {
        DisplayMetrics dm = screen();
        // Room beside the dot (the whole width but a margin if the dot's place isn't known yet).
        int side = dot.isEmpty() ? dm.widthPixels - dp(80) : (dot.centerX() > dm.widthPixels / 2 ? dot.left : dm.widthPixels - dot.right);
        return Math.max(dp(160), Math.min(dp(280), side - dp(10) - dp(28))) - 2 * dp(PAD_X);   // the spec: one width, 280 dp
    }

    private void build() {
        root = new FrameLayout(svc);
        card = new FrameLayout(svc);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Tokens.RAISED);
        bg.setCornerRadius(dp(16));
        bg.setStroke(Math.max(1, dp(1)), Tokens.LINE);
        card.setBackground(bg);
        card.setElevation(dp(6));
        card.setOutlineAmbientShadowColor(Tokens.SHADOW);
        card.setOutlineSpotShadowColor(Tokens.SHADOW);
        card.setClipToOutline(true);
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(dp(44), dp(44));
        cp.setMargins(dp(4), dp(4), dp(4), dp(10));    // room for the shadow
        root.addView(card, cp);
        curW = dp(44); curH = dp(44); winCardW = winCardH = 0;
        // One window at the bubble's largest size, never resized: only the card inside it animates, so the window
        // manager never has to catch up with the card (that lag was the flicker). Nothing in the bubble takes a tap
        // (answers are spoken), so the window lets every touch through to the app below.
        lp = new WindowManager.LayoutParams(maxCardW() + dp(8), maxCardH() + dp(14),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.alpha = hidden ? 0f : 1f;
        place();
        fixWindow(0, 0);
        card.setAlpha(0f);
        try { wm.addView(root, lp); } catch (Exception e) { AgentLog.add("Could not show the bubble: " + e.getMessage()); root = null; card = null; return; }
        card.post(new Runnable() { @Override public void run() {
            if (card == null) return;
            boolean dotOnRight = side(screen());
            card.setPivotX(dotOnRight ? card.getWidth() : 0); card.setPivotY(card.getHeight() / 2f);
            if (dragging || tuck < 1f) { applyTuck(tuck); return; }   // made while the dot is dragged: stays inside it
            card.setScaleX(.86f); card.setScaleY(.86f);
            card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(280).setInterpolator(new PathInterpolator(.2f, .9f, .25f, 1f)).start();
        } });
    }

    /** Beside the dot: to its left when the dot is on the right half, otherwise to its right; one line sits level with it. */
    private void place() {
        if (lp == null) return;
        DisplayMetrics dm = screen();
        boolean rightSide = side(dm);
        boolean low = !dot.isEmpty() && dot.centerY() > dm.heightPixels * 0.68;
        int g0 = lp.gravity, x0 = lp.x, y0 = lp.y;
        lp.gravity = (rightSide ? Gravity.RIGHT : Gravity.LEFT) | (low ? Gravity.BOTTOM : Gravity.TOP);
        lp.x = dot.isEmpty() ? dp(80) : (rightSide ? dm.widthPixels - dot.left + dp(10) - dp(4) : dot.right + dp(10) - dp(4));
        int lineTop = dot.isEmpty() ? dm.heightPixels / 3 : dot.centerY() - dp(22) - dp(4);
        lp.y = low ? dm.heightPixels - dot.centerY() - dp(22) - dp(10) : Math.max(dp(24), lineTop);
        boolean moved = g0 != lp.gravity || x0 != lp.x || y0 != lp.y;
        // Only a real move updates the window: an update that changes nothing still made the bubble blink on a Galaxy.
        if (root != null) { if (moved) { try { wm.updateViewLayout(root, lp); Overlays.windowUpdates++; } catch (Exception ignored) { } } fixWindow(0, 0); }
        main.post(new Runnable() { @Override public void run() { reportRect(); } });
        if (Tests.on() && root != null && root.getVisibility() == View.VISIBLE) {
            long now = System.currentTimeMillis();
            if (now - lastPlaceLog > 300) { lastPlaceLog = now; AgentLog.add("TEST bubble next to the dot at " + dot.centerX() + "," + dot.centerY()); }
        }
    }
    private long lastPlaceLog;

    /** Crossfade: the old content drifts up and fades, the new one rises in, while the bubble springs to fit. */
    private void swap(final View next, String key) {
        if (card == null) return;
        contentKey = key;
        final View old = content;
        content = next;
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.leftMargin = dp(PAD_X); p.topMargin = dp(PAD_Y);
        next.setAlpha(0f);
        next.setTranslationY(dp(8));
        card.addView(next, p);
        if (old != null) {
            final FrameLayout c = card;
            old.animate().alpha(0f).translationY(-dp(8)).setDuration(170).withEndAction(new Runnable() {
                @Override public void run() { c.removeView(old); }
            }).start();
        }
        // The new words come in while the old ones go (they used to wait for them, which left the card empty for a
        // few frames).
        next.animate().alpha(1f).translationY(0).setStartDelay(old == null ? 40 : 60).setDuration(240)
                .setInterpolator(new PathInterpolator(.2f, .9f, .25f, 1f)).start();
        resizeTo(next, "live".equals(key));
        android.util.Log.i("PhoneAgent", "TEST bubble shows " + key);
        if (Tests.on()) { main.removeCallbacks(checkWords); main.postDelayed(checkWords, checkDelay()); }
    }

    /**
     * Test check (his v0.9 photo of an empty bubble): a bubble that shows must show words someone can read. Logged
     * when the card is up and no text in it is both non-empty and dark enough to read on the white card.
     */
    private final Runnable checkWords = new Runnable() {
        @Override public void run() {
            if (card == null || root == null || content == null || tuck < 1f || card.getAlpha() < .5f || hidden) return;
            if (!readable(content)) android.util.Log.i("PhoneAgent", "TEST bubble shows no words (" + contentKey.split(":")[0] + ")");
            else android.util.Log.i("PhoneAgent", "TEST bubble words readable (" + contentKey.split(":")[0] + ")");
        }
    };
    /** After the new words have faded in (longer when the phone's animations are slowed, as in the slow-motion runs). */
    private long checkDelay() {
        float k = android.provider.Settings.Global.getFloat(svc.getContentResolver(), android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        return (long) (600 * Math.max(1f, k));
    }

    private static boolean readable(View v) {
        if (v.getVisibility() != View.VISIBLE || v.getAlpha() < .5f) return false;
        if (v instanceof TextView) {
            TextView t = (TextView) v;
            int c = t.getCurrentTextColor();
            double lum = (0.2126 * Color.red(c) + 0.7152 * Color.green(c) + 0.0722 * Color.blue(c)) / 255.0;
            return t.getText().toString().trim().length() > 0 && Color.alpha(c) > 128 && lum < 0.75;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) if (readable(g.getChildAt(i))) return true;
        }
        return false;
    }

    private void resizeTo(View v, final boolean liveWords) {
        int maxW = maxContentW();
        // Words as you speak: the width setTalk chose (it only grows while they speak). Anything else hugs its text.
        v.measure(liveWords ? View.MeasureSpec.makeMeasureSpec(Math.max(1, Math.min(maxW, talkW)), View.MeasureSpec.EXACTLY)
                        : View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        // The content is laid out at exactly the size it was measured at, so its lines wrap the same way while the
        // card grows (it used to re-wrap narrower mid-animation, so a question's last lines were cut off).
        ViewGroup.LayoutParams vp = v.getLayoutParams();
        if (vp != null) { vp.width = Math.min(v.getMeasuredWidth(), maxW); vp.height = v.getMeasuredHeight(); v.setLayoutParams(vp); }
        final int tw = v.getMeasuredWidth() + 2 * dp(PAD_X), th = Math.min(maxCardH(), Math.max(dp(44), v.getMeasuredHeight() + 2 * dp(PAD_Y)));
        if (sizeAnim != null) sizeAnim.cancel();
        final int fw = curW, fh = curH;
        // The spring overshoots a little: never past the room beside the dot, or the window manager pushes the
        // bubble over the dot while it grows.
        final int capW = maxW + 2 * dp(PAD_X);
        // The window is sized once, to the larger of the two sizes, and the card grows inside it from the dot's
        // side. (Resizing a wrap-content window on every frame let the window manager lag a frame behind the card,
        // so words jumped sideways as the bubble grew: the glitch between the first and second word.)
        fixWindow(0, 0);
        sizeAnim = ValueAnimator.ofFloat(0f, 1f);
        // Words as you speak: a soft spring that settles without a visible overshoot (Motion.grow).
        // New content: a soft spring with a touch of overshoot.
        sizeAnim.setDuration(liveWords ? Motion.GROW_MS : 420);
        sizeAnim.setInterpolator(liveWords ? new android.animation.TimeInterpolator() {
            @Override public float getInterpolation(float x) { return Motion.grow(x); }
        } : new PathInterpolator(.22f, 1.18f, .36f, 1f));
        sizeAnim.addListener(new android.animation.AnimatorListenerAdapter() {
            boolean cut;
            @Override public void onAnimationCancel(android.animation.Animator an) { cut = true; }   // a newer size took over
            @Override public void onAnimationEnd(android.animation.Animator an) {
                if (cut || card == null) return;
                // The last frame always lands on the target size (a busy phone can drop frames, and the card was
                // seen staying at the size before, cutting off the newest word).
                curW = Math.min(capW, tw); curH = th;
                ViewGroup.LayoutParams cp = card.getLayoutParams();
                if (cp.width != curW || cp.height != curH) { cp.width = curW; cp.height = curH; card.setLayoutParams(cp); }
                else card.requestLayout();
                if (Tests.on() && content != null) main.postDelayed(new Runnable() { @Override public void run() {
                    if (card == null || content == null || root == null) return;
                    if (sizeAnim != null && sizeAnim.isRunning()) return;   // newer words are already growing it
                    android.util.Log.i("PhoneAgent", "TEST bubble layout " + contentKey.split(":")[0] + ": card " + card.getWidth() + "x" + card.getHeight()
                            + ", content " + content.getWidth() + "x" + content.getHeight() + ", window " + root.getWidth() + "x" + root.getHeight()
                            + ", max text width " + maxContentW() + ", dot " + dot.toShortString()
                            + ", wanted " + tw + "x" + th + ", set " + card.getLayoutParams().width + ", parent " + ((View) card.getParent()).getWidth()
                            + (content.getHeight() + 2 * dp(PAD_Y) > card.getHeight() + 1 || content.getWidth() + 2 * dp(PAD_X) > card.getWidth() + 1 || card.getWidth() > root.getWidth() ? " CUT" : " fits"));
                } }, 120);
            }
        });
        sizeAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) {
                float f = (float) a.getAnimatedValue();
                curW = Math.min(capW, (int) (fw + (tw - fw) * f)); curH = (int) (fh + (th - fh) * f);
                if (card == null) return;
                ViewGroup.LayoutParams cp = card.getLayoutParams();
                cp.width = curW; cp.height = curH;
                card.setLayoutParams(cp);
                reportRect();
                if (Tests.on()) { checkOverDot(); checkSteady(); }
            }
        });
        sizeAnim.start();
    }

    /** Test check: while the bubble grows, its edge on the dot's side must stay put on screen (no jumps). */
    private int lastEdge = Integer.MIN_VALUE; private long lastEdgeAt, lastSteadyLog;
    private void checkSteady() {
        if (card == null || !card.isAttachedToWindow()) return;
        // The tuck after a drag scales the card on purpose: its edge moves with the scale, not with a jump.
        if (tuck < 1f || (tuckAnim != null && tuckAnim.isRunning()) || Math.abs(card.getScaleX() - 1f) > .001f) { lastEdge = Integer.MIN_VALUE; return; }
        int[] at = new int[2];
        card.getLocationOnScreen(at);
        boolean rightSide = dot.isEmpty() || dot.centerX() > screen().widthPixels / 2;
        int edge = rightSide ? at[0] + card.getWidth() : at[0];
        long now = android.os.SystemClock.uptimeMillis();
        if (lastEdge != Integer.MIN_VALUE && now - lastEdgeAt < 100 && Math.abs(edge - lastEdge) > dp(2) && !dragging
                && now - lastSteadyLog > 500) {
            lastSteadyLog = now;
            android.util.Log.i("PhoneAgent", "TEST bubble edge jumped " + Math.abs(edge - lastEdge) + " px while growing");
        }
        lastEdge = edge; lastEdgeAt = now;
    }

    /** Sets the window to hold a card of w x h (plus its shadow margins), with the card on the dot's side. */
    private int winCardW, winCardH;   // kept for the collapse reset

    /** The largest card: the room beside the dot, and at most half the screen tall. */
    private int maxCardW() { return maxContentW() + 2 * dp(PAD_X); }
    private int maxCardH() { return Math.min(dp(460), screen().heightPixels / 2); }

    /** Puts the card on the dot's side of the fixed window (the window itself never changes size). */
    private void fixWindow(int unusedW, int unusedH) {
        if (root == null || lp == null || card == null) return;
        DisplayMetrics dm = screen();
        boolean rightSide = side(dm);
        boolean low = !dot.isEmpty() && dot.centerY() > dm.heightPixels * 0.68;
        FrameLayout.LayoutParams cp = (FrameLayout.LayoutParams) card.getLayoutParams();
        int g = (rightSide ? Gravity.RIGHT : Gravity.LEFT) | (low ? Gravity.BOTTOM : Gravity.TOP);
        if (cp.gravity != g) { cp.gravity = g; card.setLayoutParams(cp); }
        int ww = maxCardW() + dp(8), wh = maxCardH() + dp(14);
        if (!dragging && (lp.width != ww || lp.height != wh)) { lp.width = ww; lp.height = wh; try { wm.updateViewLayout(root, lp); } catch (Exception ignored) { } }
    }

    /** Tells the overlay owner where the bubble is, so Pilot's own taps there hide it first. */
    private void reportRect() {
        if (card == null || root == null) { svc.overlays.setBubbleRect(null); return; }
        Rect r = new Rect();
        if (!card.getGlobalVisibleRect(r)) { svc.overlays.setBubbleRect(null); return; }
        int[] w = new int[2];
        root.getLocationOnScreen(w);
        r.offset(w[0], w[1]);
        svc.overlays.setBubbleRect(r);
    }

    /** Test check: the bubble's card must never overlap the dot (logged; the suite fails on it). */
    private long lastOverLog;
    private void checkOverDot() {
        if (card == null || dot.isEmpty() || !card.isAttachedToWindow()) return;
        if (tuck < 1f || card.getAlpha() < .5f) return;   // tucked into the dot on purpose while it is dragged
        Rect r = new Rect();
        if (root == null || !card.getGlobalVisibleRect(r)) return;   // what is really shown (clipped by its window)
        int[] w = new int[2];
        root.getLocationOnScreen(w);   // the window's place on the screen
        r.offset(w[0], w[1]);
        Rect d = new Rect(dot); d.inset(dp(10), dp(10));   // the visible dot, inside its window's margin
        if (Rect.intersects(r, d) && System.currentTimeMillis() - lastOverLog > 500) {
            lastOverLog = System.currentTimeMillis();
            android.util.Log.i("PhoneAgent", "TEST bubble over the dot: bubble " + r.toShortString() + " dot " + d.toShortString());
        }
    }

    private void collapse() {
        if (working && Tests.on() && root != null && !dotGone) android.util.Log.i("PhoneAgent", "TEST bubble went away during a task");
        svc.overlays.setBubbleRect(null);
        if (root == null) return;
        final View r = root;
        root = null; card = null; content = null; contentKey = "";
        if (sizeAnim != null) sizeAnim.cancel();
        // A gentle exit: the bubble eases back toward the dot as it fades (not a sudden cut).
        final View c = r instanceof ViewGroup && ((ViewGroup) r).getChildCount() > 0 ? ((ViewGroup) r).getChildAt(0) : r;
        boolean dotOnRight = dot.isEmpty() || dot.centerX() > screen().widthPixels / 2;
        c.setPivotX(dotOnRight ? c.getWidth() : 0);
        c.setPivotY(c.getHeight() / 2f);
        c.animate().cancel();
        c.animate().alpha(0f).scaleX(.82f).scaleY(.82f).translationX(dotOnRight ? dp(10) : -dp(10)).setDuration(340)
                .setInterpolator(new PathInterpolator(.3f, 0f, .2f, 1f)).withEndAction(new Runnable() {
            @Override public void run() { try { wm.removeView(r); } catch (Exception ignored) { } }
        }).start();
        winCardW = winCardH = 0;
    }
}
