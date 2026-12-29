package app.phoneagent;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

/**
 * Minimal HTTPS helper. Connections are kept open between requests (keep-alive), so each AI step skips a fresh
 * TLS handshake. A request in progress can be cancelled from another thread, which is how Stop works instantly.
 */
final class Http {
    private static final java.util.Map<Thread, HttpURLConnection> LIVE =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<Thread, HttpURLConnection>());

    /** The copies a hedged request runs on other threads, by the thread that waits for them (so Stop reaches them). */
    private static final java.util.Map<Thread, java.util.List<Thread>> COPIES =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<Thread, java.util.List<Thread>>());

    /** Breaks off the request that this thread is waiting on, if any, and every copy of it. */
    static void cancel(Thread t) {
        HttpURLConnection c = LIVE.remove(t);
        if (c != null) { try { c.disconnect(); } catch (Exception ignored) { } }
        java.util.List<Thread> copies = COPIES.remove(t);
        if (copies != null) for (Thread x : copies) cancel(x);
    }
    static final Charset UTF8 = Charset.forName("UTF-8");

    static final class Result { int code; String body; }

    private Http() {}

    static Result send(String method, String url, Map<String, String> headers, String json,
                       int readTimeoutMs) throws IOException {
        return send(method, url, headers, json, readTimeoutMs, false);
    }

    /** With gzip, the body is compressed (Pilot's server accepts that; it keeps big requests small). */
    static Result send(String method, String url, Map<String, String> headers, String json,
                       int readTimeoutMs, boolean gzip) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        Thread me = Thread.currentThread();
        LIVE.put(me, c);
        boolean ok = false;
        try {
            c.setRequestMethod(method);
            c.setConnectTimeout(15000);
            c.setReadTimeout(readTimeoutMs);
            for (Map.Entry<String, String> h : headers.entrySet()) c.setRequestProperty(h.getKey(), h.getValue());
            if (json != null) {
                byte[] bytes = json.getBytes(UTF8);
                if (gzip) {
                    ByteArrayOutputStream zb = new ByteArrayOutputStream(bytes.length / 2 + 64);
                    GZIPOutputStream z = new GZIPOutputStream(zb);
                    z.write(bytes);
                    z.close();
                    bytes = zb.toByteArray();
                    c.setRequestProperty("content-encoding", "gzip");
                }
                c.setDoOutput(true);
                c.setRequestProperty("content-type", "application/json");
                c.setFixedLengthStreamingMode(bytes.length);
                OutputStream os = c.getOutputStream();
                os.write(bytes);
                os.close();
            }
            Result r = new Result();
            r.code = c.getResponseCode();
            InputStream is = r.code >= 400 ? c.getErrorStream() : c.getInputStream();
            r.body = is == null ? "" : readAll(is);
            ok = true;
            return r;
        } finally {
            LIVE.remove(me);
            // Reading the whole reply and closing its stream hands the socket back for reuse; only drop it on errors.
            if (!ok) c.disconnect();
        }
    }

    private static String readAll(InputStream is) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = is.read(buf)) > 0) out.write(buf, 0, n);
        is.close();
        return new String(out.toByteArray(), UTF8);
    }

    /**
     * The same request, with a second copy sent if no answer has come after hedgeMs; the first answer wins.
     * A step that normally answers in 2 s sometimes hangs for a minute somewhere on the way (seen in tests).
     */
    static Result sendHedged(final String method, final String url, final Map<String, String> headers, final String json,
                             final int readTimeoutMs, final boolean gzip, long hedgeMs) throws IOException {
        final java.util.concurrent.LinkedBlockingQueue<Object> q = new java.util.concurrent.LinkedBlockingQueue<Object>();
        final Runnable one = new Runnable() { @Override public void run() {
            try { q.add(send(method, url, headers, json, readTimeoutMs, gzip)); } catch (Throwable e) { q.add(e); }
        } };
        final Thread me = Thread.currentThread();
        final java.util.List<Thread> copies = new java.util.concurrent.CopyOnWriteArrayList<Thread>();
        COPIES.put(me, copies);
        Thread t1 = new Thread(one, "pa-http-1");
        copies.add(t1);
        t1.start();
        int running = 1, failed = 0;
        long end = System.currentTimeMillis() + readTimeoutMs + 20000;
        Object first = null;
        try {
            first = q.poll(hedgeMs, java.util.concurrent.TimeUnit.MILLISECONDS);
            if (first == null && COPIES.containsKey(me)) {
                AgentLog.add("Timing: no answer after " + hedgeMs + " ms, sending a second copy");
                Thread t2 = new Thread(one, "pa-http-2");
                copies.add(t2);
                t2.start();
                running = 2;
            }
            while (true) {
                if (first == null) first = q.poll(Math.max(1, end - System.currentTimeMillis()), java.util.concurrent.TimeUnit.MILLISECONDS);
                if (first == null) throw new IOException("timeout");
                if (first instanceof Result) return (Result) first;
                failed++;
                if (failed >= running) {
                    if (first instanceof IOException) throw (IOException) first;
                    throw new IOException(String.valueOf(first));
                }
                first = null;
            }
        } catch (InterruptedException e) {
            throw new IOException("interrupted");
        } finally {
            // The first answer won (or the step was stopped): the other copy is broken off, not left running.
            COPIES.remove(me);
            for (Thread x : copies) cancel(x);
        }
    }
}
