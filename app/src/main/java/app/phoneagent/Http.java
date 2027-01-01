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
        okhttp3.Call call = CALLS.remove(t);
        if (call != null) call.cancel();
        java.util.List<Thread> copies = COPIES.remove(t);
        if (copies != null) for (Thread x : copies) cancel(x);
    }
    static final Charset UTF8 = Charset.forName("UTF-8");

    static final class Result { int code; String body; boolean fresh; }

    /** A phone on a stalled network waited 15 s to connect (Dec 31 trace); 4 s is plenty when the network works. */
    static final int CONNECT_MS = 4000;

    /** One way to send a request: the pooled connection (first copy) or a new one (the second copy of a hedge). */
    interface Sender { Result send(boolean freshConnection) throws IOException; }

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
            c.setConnectTimeout(CONNECT_MS);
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
     * The same request, with a second copy sent if no answer has come after hedgeMs; the first answer wins and the
     * other copy is broken off, so an answer is acted on once only. The second copy goes on a new connection: on a
     * stalled network the pooled one is often the one that hangs (Dec 31 trace: 10.5 s on one request).
     */
    static Result sendHedged(final String method, final String url, final Map<String, String> headers, final String json,
                             final int readTimeoutMs, final boolean gzip, long hedgeMs) throws IOException {
        return hedge(new Sender() {
            @Override public Result send(boolean fresh) throws IOException {
                return fresh ? sendFresh(method, url, headers, json, readTimeoutMs, gzip) : Http.send(method, url, headers, json, readTimeoutMs, gzip);
            }
        }, readTimeoutMs, hedgeMs);
    }

    /** The hedge itself, with any sender (unit tests use a fake one). */
    static Result hedge(final Sender sender, final int readTimeoutMs, long hedgeMs) throws IOException {
        final java.util.concurrent.LinkedBlockingQueue<Object> q = new java.util.concurrent.LinkedBlockingQueue<Object>();
        final Thread me = Thread.currentThread();
        final java.util.List<Thread> copies = new java.util.concurrent.CopyOnWriteArrayList<Thread>();
        COPIES.put(me, copies);
        Thread t1 = new Thread(new Runnable() { @Override public void run() {
            try { q.add(sender.send(false)); } catch (Throwable e) { q.add(e); }
        } }, "pa-http-1");
        copies.add(t1);
        t1.start();
        int running = 1, failed = 0;
        long end = System.currentTimeMillis() + readTimeoutMs + 20000;
        Object first = null;
        try {
            first = q.poll(hedgeMs, java.util.concurrent.TimeUnit.MILLISECONDS);
            // The first copy failing fast (a dead pooled socket) also sends the second at once, on a new connection.
            if ((first == null || !(first instanceof Result)) && COPIES.containsKey(me)) {
                AgentLog.add(first == null ? "Timing: no answer after " + hedgeMs + " ms, sending a second copy on a new connection"
                        : "Timing: the request failed (" + first + "), sending it again on a new connection");
                if (first != null) { failed = 1; first = null; }
                Thread t2 = new Thread(new Runnable() { @Override public void run() {
                    try { Result r = sender.send(true); r.fresh = true; q.add(r); } catch (Throwable e) { q.add(e); }
                } }, "pa-http-2");
                copies.add(t2);
                t2.start();
                running = 2;
            }
            while (true) {
                if (first == null) first = q.poll(Math.max(1, end - System.currentTimeMillis()), java.util.concurrent.TimeUnit.MILLISECONDS);
                if (first == null) throw new IOException("timeout");
                if (first instanceof Result) {
                    if (((Result) first).fresh) AgentLog.add("Timing: the second copy answered first");
                    return (Result) first;
                }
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
            // The first answer won (or the step was stopped): the other copy is broken off, not left running, and
            // whatever it brings back later is dropped with the queue.
            COPIES.remove(me);
            for (Thread x : copies) cancel(x);
        }
    }

    /** No pooled connections: every request here opens its own. */
    private static final okhttp3.OkHttpClient FRESH = new okhttp3.OkHttpClient.Builder()
            .connectionPool(new okhttp3.ConnectionPool(0, 1, java.util.concurrent.TimeUnit.MILLISECONDS))
            .connectTimeout(CONNECT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false).build();
    private static final java.util.Map<Thread, okhttp3.Call> CALLS =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<Thread, okhttp3.Call>());

    /** The same request on a connection of its own. */
    static Result sendFresh(String method, String url, Map<String, String> headers, String json, int readTimeoutMs, boolean gzip) throws IOException {
        byte[] bytes = json == null ? new byte[0] : json.getBytes(UTF8);
        okhttp3.Request.Builder b = new okhttp3.Request.Builder().url(url);
        for (Map.Entry<String, String> h : headers.entrySet()) b.header(h.getKey(), h.getValue());
        if (gzip) {
            ByteArrayOutputStream zb = new ByteArrayOutputStream(bytes.length / 2 + 64);
            GZIPOutputStream z = new GZIPOutputStream(zb);
            z.write(bytes);
            z.close();
            bytes = zb.toByteArray();
            b.header("content-encoding", "gzip");
        }
        okhttp3.RequestBody body = json == null ? null : okhttp3.RequestBody.create(bytes, okhttp3.MediaType.get("application/json"));
        b.method(method, body);
        okhttp3.Call call = FRESH.newBuilder().readTimeout(readTimeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS).build().newCall(b.build());
        Thread me = Thread.currentThread();
        CALLS.put(me, call);
        try (okhttp3.Response resp = call.execute()) {
            Result r = new Result();
            r.code = resp.code();
            okhttp3.ResponseBody rb = resp.body();
            r.body = rb == null ? "" : rb.string();
            return r;
        } finally {
            CALLS.remove(me);
        }
    }
}
