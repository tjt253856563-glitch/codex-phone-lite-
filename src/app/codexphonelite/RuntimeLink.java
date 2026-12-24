package app.codexphonelite;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONException;
import org.json.JSONObject;

final class RuntimeLink implements AutoCloseable {
    enum End {
        CLIENT_CLOSED, CONNECT_TIMEOUT, HANDSHAKE_IO, PEER_EOF, HEARTBEAT_TIMEOUT,
        READ_IO, INVALID_FRAME, WRITE_IO, SOCKET_RESET, SOCKET_ABORTED, SOCKET_CLOSED, SOCKET_UNREACHABLE,
        WORKER_FINISHED, ROTATE
    }

    record Failure(End reason, long idleMs) {}
    private static final int FRAME_LIMIT = 2 * 1024 * 1024;
    private static final int BUFFER_LIMIT = 6 * 1024 * 1024;
    private static final int RECOVERY_SECONDS = 15;
    private static final long TCP_ROTATE = TimeUnit.SECONDS.toNanos(6);
    private record Pending(long seq, JSONObject payload, int bytes) {}
    private final ServerSocket listener;
    private final ServerSocket standby;
    private final LocalServerSocket localListener;
    private final String endpoint;
    private final ArrayDeque<Pending> output = new ArrayDeque<>();
    private int outputBytes;
    private long sent, next, received;
    private final String secret = J.token();
    private volatile Closeable peer;
    private volatile boolean localConnected;
    private volatile boolean closed;
    private volatile long lastFrameNanos;
    private boolean started;
    private boolean interactive;
    private boolean stopping;
    private final AtomicReference<End> end = new AtomicReference<>();

    RuntimeLink(JSONObject setup, Consumer<JSONObject> receive, Consumer<Failure> disconnected) throws IOException {
        listener = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        listener.setSoTimeout(200);
        ServerSocket alternative;
        String alternativeType;
        try {
            alternative = new ServerSocket(0, 8, InetAddress.getByName("::1"));
            alternativeType = "v6";
        } catch (IOException unavailable) {
            try { alternative = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")); }
            catch (IOException noSecondListener) { alternative = null; }
            alternativeType = "v4";
        }
        standby = alternative;
        if (standby != null) standby.setSoTimeout(200);
        String address = "codex-phone-lite-" + J.token().substring(0, 32);
        LocalServerSocket local;
        try { local = new LocalServerSocket(address); }
        catch (IOException unavailable) { local = null; }
        localListener = local;
        endpoint = (local == null ? "" : "unix:" + address + ":") + listener.getLocalPort()
                + (standby == null ? "" : "," + alternativeType + "," + standby.getLocalPort());
        new Thread(() -> listen(setup, receive, disconnected), "codex-link").start();
    }

    String secret() { return secret; }
    String endpoint() { return endpoint; }
    boolean localConnected() { return localConnected; }
    synchronized void setInteractive(boolean value) {
        interactive = value;
        if (value) notifyAll();
    }

    synchronized boolean send(JSONObject value) {
        if (closed || stopping || output.size() >= 24) return false;
        int bytes = value.toString().getBytes(StandardCharsets.UTF_8).length;
        if (bytes > FRAME_LIMIT - 160 || outputBytes + bytes > BUFFER_LIMIT) return false;
        output.addLast(new Pending(++next, value, bytes));
        outputBytes += bytes;
        notifyAll();
        return true;
    }

    private void listen(JSONObject setup, Consumer<JSONObject> receive, Consumer<Failure> disconnected) {
        End reason = End.CONNECT_TIMEOUT;
        boolean routine = false;
        try {
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(18);
            while (!closed && System.nanoTime() < until) {
                try {
                    End finished = connect(setup, receive, routine);
                    if (finished == null) continue;
                    routine = finished == End.ROTATE;
                    reason = routine ? End.HEARTBEAT_TIMEOUT : finished;
                    if (reason == End.WORKER_FINISHED || reason == End.INVALID_FRAME || reason == End.CLIENT_CLOSED || closed) break;
                    if (started) {
                        until = lastFrameNanos + TimeUnit.SECONDS.toNanos(RECOVERY_SECONDS);
                        if (!routine) receive.accept(J.obj("event", "wire_wait", "reason", reason.name()));
                    }
                } catch (SocketTimeoutException ignored) {
                    // Poll the listener deadline while waiting for Termux.
                }
            }
        } catch (IOException unexpected) {
            if (!started) reason = ioReason(unexpected, End.HANDSHAKE_IO);
        } catch (RuntimeException unexpected) {
            if (!started) reason = End.HANDSHAKE_IO;
        } finally {
            closeAs(reason);
            long last = lastFrameNanos;
            disconnected.accept(new Failure(end.get(), last == 0 ? -1
                    : TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - last)));
        }
    }

    private End connect(JSONObject setup, Consumer<JSONObject> receive, boolean routine) throws IOException {
        Closeable accepted = accept();
        if (accepted == null) return null;
        try (accepted) {
            setTimeout(accepted, 1200);
            if (accepted instanceof Socket ip) ip.setTcpNoDelay(true);
            InputStream incoming = accepted instanceof Socket ip ? ip.getInputStream() : ((LocalSocket) accepted).getInputStream();
            var input = new BufferedInputStream(incoming, 16 * 1024);
            String nonce;
            try {
                String hello = J.line(input, 256, false, System.nanoTime() + TimeUnit.SECONDS.toNanos(2));
                if (hello == null) return null;
                JSONObject envelope = new JSONObject(hello);
                nonce = envelope.optString("nonce");
                if (!nonce.matches("[a-f0-9]{32}") || !Mcp.validToken(proof("client", nonce), envelope.optString("proof"))) return null;
            } catch (Exception invalidHello) {
                return null;
            }
            boolean resumed = started;
            synchronized (this) {
                if (closed || stopping) return End.CLIENT_CLOSED;
                peer = accepted;
                localConnected = accepted instanceof LocalSocket;
            }
            try {
                setTimeout(accepted, 5500);
                OutputStream outgoing = accepted instanceof Socket ip ? ip.getOutputStream() : ((LocalSocket) accepted).getOutputStream();
                // Repeated start replies are harmless until the first poll proves the worker got one.
                write(outgoing, J.obj("proof", proof("server", nonce), "setup", resumed ? J.obj("type", "resume") : setup));
                boolean first = true;
                long rotateAfter = accepted instanceof Socket && standby != null
                        ? System.nanoTime() + TCP_ROTATE : Long.MAX_VALUE;
                while (!closed) {
                    String raw = J.line(input, FRAME_LIMIT, false, System.nanoTime() + TimeUnit.SECONDS.toNanos(6));
                    if (raw == null) return End.PEER_EOF;
                    JSONObject poll = new JSONObject(raw);
                    long sequence = poll.optLong("seq", 0);
                    long acknowledgement = poll.getLong("ack");
                    JSONObject payload = poll.optJSONObject("payload");
                    if (!"poll".equals(poll.optString("type")) || acknowledgement < 0 || acknowledgement > sent
                            || sequence < 0 || sequence > received + 1 || (payload == null) != (sequence == 0)) {
                        return End.INVALID_FRAME;
                    }
                    boolean finished = poll.optBoolean("finished");
                    if (first && resumed && !routine) receive.accept(J.obj("event", "wire_resumed"));
                    first = false;
                    started = true;
                    lastFrameNanos = System.nanoTime();
                    if (sequence > received) {
                        receive.accept(payload);
                        received = sequence;
                    }
                    JSONObject response = exchange(acknowledgement, finished || payload != null);
                    boolean rotate = !finished && !response.optBoolean("stop") && System.nanoTime() >= rotateAfter;
                    if (rotate) response.put("rotate", true);
                    write(outgoing, response);
                    if (response.optBoolean("stop")) return End.CLIENT_CLOSED;
                    if (finished) return End.WORKER_FINISHED;
                    if (rotate) return End.ROTATE;
                }
                return End.CLIENT_CLOSED;
            } catch (SocketTimeoutException timedOut) {
                return End.HEARTBEAT_TIMEOUT;
            } catch (JSONException invalid) {
                return End.INVALID_FRAME;
            } catch (IOException broken) {
                return switch (String.valueOf(broken.getMessage())) {
                    case "deadline" -> End.HEARTBEAT_TIMEOUT;
                    case "line limit", "truncated line", "invalid line break" -> End.INVALID_FRAME;
                    default -> ioReason(broken, End.READ_IO);
                };
            }
        }
    }

    private static End ioReason(IOException failure, End fallback) {
        // Some libcore paths keep errno while others expose only a fixed socket message.
        // Publish only the classified enum, never text from either exception.
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof ErrnoException error) {
                if (error.errno == OsConstants.ECONNRESET || error.errno == OsConstants.EPIPE) return End.SOCKET_RESET;
                if (error.errno == OsConstants.ECONNABORTED) return End.SOCKET_ABORTED;
                if (error.errno == OsConstants.EBADF) return End.SOCKET_CLOSED;
                if (error.errno == OsConstants.ENETUNREACH || error.errno == OsConstants.EHOSTUNREACH)
                    return End.SOCKET_UNREACHABLE;
            }
            String message = String.valueOf(cause.getMessage()).toLowerCase(Locale.ROOT);
            if (message.contains("connection reset") || message.contains("broken pipe")) return End.SOCKET_RESET;
            if (message.contains("connection abort")) return End.SOCKET_ABORTED;
            if (message.contains("socket closed") || message.contains("socket is closed")) return End.SOCKET_CLOSED;
            if (message.contains("network is unreachable") || message.contains("no route to host")) return End.SOCKET_UNREACHABLE;
        }
        return fallback;
    }

    private String proof(String role, String nonce) {
        try {
            Mac signer = Mac.getInstance("HmacSHA256");
            signer.init(new SecretKeySpec(secret.getBytes(StandardCharsets.US_ASCII), "HmacSHA256"));
            byte[] raw = signer.doFinal(("phone-wire-v1:" + role + ":" + nonce).getBytes(StandardCharsets.US_ASCII));
            return java.util.HexFormat.of().formatHex(raw);
        } catch (java.security.GeneralSecurityException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private Closeable accept() throws IOException {
        if (localListener == null) return acceptIp();
        var pending = new StructPollfd();
        pending.fd = localListener.getFileDescriptor();
        if (pending.fd == null || !pending.fd.valid()) return acceptIp();
        pending.events = (short) OsConstants.POLLIN;
        try {
            if (Os.poll(new StructPollfd[]{pending}, 60) > 0 && (pending.revents & OsConstants.POLLIN) != 0) {
                return localListener.accept();
            }
        } catch (ErrnoException failure) {
            if (closed) throw new IOException("listener closed", failure);
            // Some Android builds can bind the abstract socket but cannot poll it.
            // Closing it lets the Termux connector use the already-bound IP listener.
            try { localListener.close(); } catch (IOException ignored) {}
        }
        return acceptIp();
    }

    private Socket acceptIp() throws IOException {
        try { return listener.accept(); }
        catch (SocketTimeoutException noPrimary) {
            if (standby == null) throw noPrimary;
            return standby.accept();
        }
    }

    private static void setTimeout(Closeable connection, int millis) throws IOException {
        if (connection instanceof Socket ip) ip.setSoTimeout(millis);
        else ((LocalSocket) connection).setSoTimeout(millis);
    }

    private void closeListener() {
        if (localListener != null) {
            try { localListener.close(); } catch (IOException ignored) {}
        }
        try { listener.close(); } catch (IOException ignored) {}
        if (standby != null) {
            try { standby.close(); } catch (IOException ignored) {}
        }
    }

    private synchronized JSONObject exchange(long acknowledgement, boolean immediate) {
        while (!output.isEmpty() && output.peekFirst().seq <= acknowledgement) {
            outputBytes -= output.removeFirst().bytes;
        }
        if (!immediate && output.isEmpty() && !closed && !stopping) {
            try { wait(interactive ? 350 : 1250); }
            catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
        }
        if (stopping) return J.obj("ack", received, "stop", true);
        Pending message = output.peekFirst();
        if (message == null) return J.obj("ack", received);
        sent = Math.max(sent, message.seq);
        return J.obj("ack", received, "seq", message.seq, "payload", message.payload);
    }

    private static void write(OutputStream stream, JSONObject message) throws IOException {
        stream.write((message.toString() + "\n").getBytes(StandardCharsets.UTF_8));
        stream.flush();
    }

    public void close() { closeAs(End.CLIENT_CLOSED); }

    synchronized void stopWorker() {
        if (closed || stopping) return;
        stopping = true;
        output.clear();
        outputBytes = 0;
        notifyAll();
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(this::close, 1200);
    }

    private synchronized void closeAs(End reason) {
        end.compareAndSet(null, reason);
        if (closed) return;
        closed = true;
        closeListener();
        if (peer != null) {
            try { peer.close(); } catch (IOException ignored) {}
        }
        output.clear();
        outputBytes = 0;
        notifyAll();
    }
}
