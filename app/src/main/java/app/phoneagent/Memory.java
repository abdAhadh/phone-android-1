package app.phoneagent;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Pilot's long-term memory: a few small text files kept on the phone only (the app's private storage).
 * The agent reads them with read_memory and writes them with write_memory, or with the notes it leaves when it
 * finishes a task. Each session starts with the list of files and the whole of user.md, so it knows the person's
 * names and habits without a lookup. The person can read and wipe them in Settings > Memory.
 *   user.md           people, nicknames, usual choices ("Mom = Ammi in contacts", "usual Swiggy order: ...")
 *   apps/<name>.md    how to get things done in one app ("Settings: dark theme is under Display")
 */
final class Memory {
    static final int MAX_FILE = 4000;      // characters per file
    static final int MAX_FILES = 40;
    static final String USER = "user.md";
    /** Written by the app, not the model: one line per request, so "what I asked yesterday" can be answered. */
    static final String RECENT = "recent.md";
    private static final int RECENT_LINES = 30;

    // Things that must never be stored: long digit runs (card, account or ID numbers) and secret-sounding lines.
    private static final Pattern SECRET = Pattern.compile(
            "(?i)\\b(password|passcode|pin|otp|one[- ]time code|cvv|cvc|card number|account number|aadhaar|pan number|ssn)\\b"
            + "|\\b(?:\\d[ -]?){13,}\\b");

    private Memory() {}

    static File dir(Context c) {
        File d = new File(c.getFilesDir(), "memory");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    /** Turns a name from the model into a safe path: "user.md" or "apps/<name>.md". Null if it isn't allowed. */
    static String clean(String name) {
        if (name == null) return null;
        String n = name.trim().toLowerCase(Locale.ROOT).replace('\\', '/');
        if (n.startsWith("/")) n = n.substring(1);
        if (n.isEmpty()) return null;
        if (!n.endsWith(".md")) n = n + ".md";
        if (n.equals(USER)) return USER;
        if (n.equals(RECENT)) return RECENT;
        if (!n.startsWith("apps/")) n = "apps/" + n;
        String base = n.substring(5, n.length() - 3).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (base.isEmpty() || base.length() > 40) return null;
        return "apps/" + base + ".md";
    }

    static synchronized List<String> list(Context c) {
        List<String> out = new ArrayList<String>();
        File d = dir(c);
        if (new File(d, USER).exists()) out.add(USER);
        if (new File(d, RECENT).exists()) out.add(RECENT);
        File apps = new File(d, "apps");
        String[] names = apps.list();
        if (names != null) {
            Arrays.sort(names);
            for (String n : names) if (n.endsWith(".md")) out.add("apps/" + n);
        }
        return out;
    }

    static synchronized String read(Context c, String name) {
        String n = clean(name);
        if (n == null) return null;
        File f = new File(dir(c), n);
        if (!f.exists()) return null;
        try {
            FileInputStream in = new FileInputStream(f);
            byte[] b = new byte[(int) Math.min(f.length(), 64 * 1024)];
            int off = 0, r;
            while (off < b.length && (r = in.read(b, off, b.length - off)) > 0) off += r;
            in.close();
            return new String(b, 0, off, "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    /** Writes or appends. Returns a short result for the model. */
    static synchronized String write(Context c, String name, String text, boolean append) {
        String n = clean(name);
        if (n == null || RECENT.equals(n)) return "Not saved: use user.md or apps/<app name>.md.";
        if (text == null || text.trim().isEmpty()) return "Not saved: nothing to save.";
        String add = text.trim();
        if (SECRET.matcher(add).find()) return "Not saved: memory never keeps passwords, codes or card, account or ID numbers.";
        String old = append ? read(c, n) : null;
        String all = old == null || old.trim().isEmpty() ? add : old.replaceAll("\\s+$", "") + "\n" + add;
        if (all.length() > MAX_FILE) {
            if (!append) return "Not saved: keep each file under " + MAX_FILE + " characters.";
            return "Not saved: " + n + " is full. Rewrite it shorter with write_memory mode replace.";
        }
        File f = new File(dir(c), n);
        if (!f.exists() && list(c).size() >= MAX_FILES) return "Not saved: too many memory files.";
        try {
            f.getParentFile().mkdirs();
            FileOutputStream o = new FileOutputStream(f);
            o.write((all + "\n").getBytes("UTF-8"));
            o.close();
            AgentLog.add("Memory: saved " + n);
            return "Saved to " + n + ".";
        } catch (Exception e) {
            return "Not saved: " + e.getMessage();
        }
    }

    /** Adds a line to recent.md (keeps the newest RECENT_LINES). */
    static synchronized void logRecent(Context c, String request, String result) {
        String when = new java.text.SimpleDateFormat("d MMM HH:mm", Locale.ENGLISH).format(new java.util.Date());
        String line = "- " + when + ": \"" + one(request, 160) + "\" -> " + one(result, 160);
        String old = read(c, RECENT);
        List<String> lines = new ArrayList<String>();
        if (old != null) for (String l : old.split("\n")) if (!l.trim().isEmpty()) lines.add(l);
        lines.add(line);
        while (lines.size() > RECENT_LINES) lines.remove(0);
        StringBuilder sb = new StringBuilder();
        for (String l : lines) sb.append(l).append('\n');
        try {
            FileOutputStream o = new FileOutputStream(new File(dir(c), RECENT));
            o.write(sb.toString().getBytes("UTF-8"));
            o.close();
        } catch (Exception ignored) { }
    }

    private static String one(String s, int max) {
        s = s == null ? "" : s.replace('\n', ' ').trim();
        return s.length() > max ? s.substring(0, max) + "…" : s;
    }

    static synchronized boolean delete(Context c, String name) {
        String n = clean(name);
        return n != null && new File(dir(c), n).delete();
    }

    static synchronized void wipe(Context c) {
        new java.io.File(c.getFilesDir(), "routes.json").delete();   // routes saved by v0.10 and earlier
        for (String n : list(c)) new File(dir(c), n).delete();
        AgentLog.add("Memory: wiped");
    }

    /** What a new session starts with: the file list and the whole of user.md. */
    static String brief(Context c) {
        List<String> files = list(c);
        StringBuilder sb = new StringBuilder("Your memory files: ");
        if (files.isEmpty()) sb.append("none yet.");
        else {
            for (int i = 0; i < files.size(); i++) { if (i > 0) sb.append(", "); sb.append(files.get(i)); }
            sb.append(".");
        }
        String u = read(c, USER);
        if (u != null && !u.trim().isEmpty()) sb.append("\n\nuser.md:\n").append(u.trim());
        String r = read(c, RECENT);
        if (r != null && !r.trim().isEmpty()) {
            String[] lines = r.trim().split("\n");
            sb.append("\n\nRecent requests (newest last):");
            for (int i = Math.max(0, lines.length - 8); i < lines.length; i++) sb.append('\n').append(lines[i]);
        }
        return sb.toString();
    }
}
