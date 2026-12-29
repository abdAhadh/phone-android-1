package app.phoneagent;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** A small in-memory log that the main screen shows. */
public final class AgentLog {
    public interface Listener { void onLogChanged(); }

    private static final StringBuilder BUF = new StringBuilder();
    private static final List<Listener> LISTENERS = new ArrayList<Listener>();
    private static final int MAX_CHARS = 60000;
    private static long total = 0;   // characters ever added, so a run can find its own lines

    /** A position in the log; pass it to {@link #since} later. */
    public static int mark() { synchronized (BUF) { return (int) Math.min(Integer.MAX_VALUE, total); } }

    /** Everything logged after the mark that is still in the buffer. */
    public static String since(int mark) {
        synchronized (BUF) {
            long dropped = total - BUF.length();
            int from = (int) Math.max(0, mark - dropped);
            return from >= BUF.length() ? "" : BUF.substring(from);
        }
    }

    private AgentLog() {}

    public static void add(String line) {
        String stamp = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        List<Listener> copy;
        synchronized (BUF) {
            int before = BUF.length();
            BUF.append(stamp).append("  ").append(line).append('\n');
            total += BUF.length() - before;
            if (BUF.length() > MAX_CHARS) BUF.delete(0, BUF.length() - MAX_CHARS);
            copy = new ArrayList<Listener>(LISTENERS);
        }
        android.util.Log.i("PhoneAgent", line);
        for (Listener l : copy) l.onLogChanged();
    }

    public static String text() {
        synchronized (BUF) { return BUF.toString(); }
    }

    public static void clear() {
        List<Listener> copy;
        synchronized (BUF) { BUF.setLength(0); copy = new ArrayList<Listener>(LISTENERS); }
        for (Listener l : copy) l.onLogChanged();
    }

    public static void addListener(Listener l) { synchronized (BUF) { LISTENERS.add(l); } }
    public static void removeListener(Listener l) { synchronized (BUF) { LISTENERS.remove(l); } }
}
