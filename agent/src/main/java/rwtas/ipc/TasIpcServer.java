package rwtas.ipc;

import rwtas.bridge.EngineBridge;
import rwtas.core.TasLogger;
import rwtas.core.TasRuntime;
import rwtas.movie.MinimalJson;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Embedded localhost-only ({@code 127.0.0.1}) RFC 6455 WebSocket + JSON-RPC 2.0 server
 * for the external Python TAStudio companion UI.
 *
 * <p>Thread safety &amp; determinism guarantee: client socket threads NEVER read or mutate live
 * Rusted Warfare engine state directly. Every RPC request is queued and drained synchronously
 * on the main Slick2D thread at exact tick/render boundaries via {@link #drainPendingRequests}.</p>
 */
public final class TasIpcServer {

    public static final int DEFAULT_PORT = 43980;
    private static final long RPC_TIMEOUT_MS = 5000L;
    private static final int MAX_CLIENTS = 8;

    private final Object lifecycleLock = new Object();
    private final int configuredPort;
    private final Queue<PendingRpc> pendingRpcs = new ConcurrentLinkedQueue<PendingRpc>();
    private final List<ClientSession> clients = new CopyOnWriteArrayList<ClientSession>();
    private final AtomicInteger clientIdSeq = new AtomicInteger(1);

    private volatile boolean running;
    private volatile int boundPort;
    private volatile ServerSocket serverSocket;

    // Telemetry broadcast throttling
    private long lastBroadcastMs;

    public TasIpcServer(int port) {
        this.configuredPort = port;
        this.boundPort = -1;
    }

    /** Starts listening strictly on {@code 127.0.0.1}. Pass {@code 0} to bind an ephemeral port in tests. */
    public boolean start() {
        synchronized (lifecycleLock) {
            if (running) {
                return true;
            }
            try {
                InetAddress loopback = InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
                ServerSocket ss = new ServerSocket(configuredPort, 16, loopback);
                this.serverSocket = ss;
                this.boundPort = ss.getLocalPort();
                this.running = true;

                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        acceptLoop();
                    }
                }, "rw-tas-ipc-accept");
                t.setDaemon(true);
                t.start();
                TasLogger.info("TAS IPC WebSocket server listening on ws://127.0.0.1:" + boundPort + "/");
                return true;
            } catch (IOException e) {
                TasLogger.error("Failed to start TAS IPC server on 127.0.0.1:" + configuredPort, e);
                return false;
            }
        }
    }

    public void stop() {
        synchronized (lifecycleLock) {
            running = false;
            ServerSocket ss = this.serverSocket;
            this.serverSocket = null;
            if (ss != null) {
                try {
                    ss.close();
                } catch (IOException ignored) {
                    // Ignore close failure during shutdown.
                }
            }
            for (ClientSession c : clients) {
                c.closeQuietly();
            }
            clients.clear();
            PendingRpc rpc;
            while ((rpc = pendingRpcs.poll()) != null) {
                rpc.completeError(-32000, "IPC server stopped");
            }
        }
    }

    public boolean isRunning() {
        return running;
    }

    public int getBoundPort() {
        return boundPort;
    }

    public int getClientCount() {
        return clients.size();
    }

    public boolean hasPendingRequests() {
        return !pendingRpcs.isEmpty();
    }

    private void acceptLoop() {
        while (running) {
            ServerSocket ss = this.serverSocket;
            if (ss == null || ss.isClosed()) {
                break;
            }
            try {
                Socket sock = ss.accept();
                if (clients.size() >= MAX_CLIENTS) {
                    sock.close();
                    continue;
                }
                sock.setTcpNoDelay(true);
                int id = clientIdSeq.getAndIncrement();
                final ClientSession session = new ClientSession(id, sock);
                Thread ct = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        session.runLoop();
                    }
                }, "rw-tas-ipc-client-" + id);
                ct.setDaemon(true);
                ct.start();
            } catch (IOException e) {
                if (running) {
                    TasLogger.warn("IPC accept error: " + e.getMessage());
                }
            }
        }
    }

    /**
     * Drains all queued JSON-RPC requests on the main Slick2D thread and emits periodic telemetry
     * notifications to subscribed clients. Safe to call both in-match and on the main menu.
     */
    public void drainPendingRequests(Object engine, TasRuntime runtime) {
        if (!running) {
            return;
        }
        int processed = 0;
        while (processed < 64) {
            PendingRpc rpc = pendingRpcs.poll();
            if (rpc == null) {
                break;
            }
            processed++;
            try {
                Object result = TasIpcDispatcher.dispatch(
                        rpc.method, rpc.params, rpc.session, engine, runtime, boundPort);
                rpc.completeResult(result);
            } catch (TasIpcDispatcher.RpcException re) {
                rpc.completeError(re.code, re.getMessage());
            } catch (Throwable t) {
                TasLogger.error("IPC RPC '" + rpc.method + "' threw exception", t);
                rpc.completeError(-32603, "Internal error: " + t.getMessage());
            }
        }
        broadcastTelemetryIfDue(engine, runtime);
    }

    private void broadcastTelemetryIfDue(Object engine, TasRuntime runtime) {
        if (clients.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        boolean anyNeedBasic = false;
        boolean anyNeedUnits = false;
        for (ClientSession c : clients) {
            if (c.telemetryIntervalMs > 0 && now - c.lastTelemetrySentMs >= c.telemetryIntervalMs) {
                anyNeedBasic = true;
                if (c.telemetryIncludeUnits) {
                    anyNeedUnits = true;
                }
            }
        }
        if (!anyNeedBasic || now - lastBroadcastMs < 25L) {
            return;
        }
        lastBroadcastMs = now;

        boolean mpLocked = TasIpcDispatcher.isMultiplayerLocked(engine, runtime);
        Map<String, Object> state = TasIpcDispatcher.buildStateSnapshot(engine, runtime);
        Map<String, Object> stateWithUnits = null;
        if (!mpLocked && anyNeedUnits && engine != null && EngineBridge.isInTasEligibleMatch(engine)) {
            stateWithUnits = new LinkedHashMap<String, Object>(state);
            stateWithUnits.put("units", EngineBridge.captureUnitTelemetry(
                    engine, runtime.getMovieManager().getUnitTracker(), null, false, true, 300));
            stateWithUnits.put("teams", EngineBridge.captureTeamTelemetry(engine));
        }

        String basicJson = null;
        String unitsJson = null;
        for (ClientSession c : clients) {
            if (c.telemetryIntervalMs > 0 && now - c.lastTelemetrySentMs >= c.telemetryIntervalMs) {
                c.lastTelemetrySentMs = now;
                if (c.telemetryIncludeUnits && stateWithUnits != null) {
                    if (unitsJson == null) {
                        unitsJson = encodeNotification("telemetry", stateWithUnits);
                    }
                    c.sendTextAsync(unitsJson);
                } else {
                    if (basicJson == null) {
                        basicJson = encodeNotification("telemetry", state);
                    }
                    c.sendTextAsync(basicJson);
                }
            }
        }
    }

    private static String encodeResponse(Object id, Object result) {
        Map<String, Object> env = new LinkedHashMap<String, Object>();
        env.put("jsonrpc", "2.0");
        env.put("id", id);
        env.put("result", result);
        return MinimalJson.stringify(env);
    }

    private static String encodeError(Object id, int code, String message) {
        Map<String, Object> err = new LinkedHashMap<String, Object>();
        err.put("code", Integer.valueOf(code));
        err.put("message", message != null ? message : "Unknown error");
        Map<String, Object> env = new LinkedHashMap<String, Object>();
        env.put("jsonrpc", "2.0");
        env.put("id", id);
        env.put("error", err);
        return MinimalJson.stringify(env);
    }

    private static String encodeNotification(String method, Object params) {
        Map<String, Object> env = new LinkedHashMap<String, Object>();
        env.put("jsonrpc", "2.0");
        env.put("method", method);
        env.put("params", params);
        return MinimalJson.stringify(env);
    }

    private static final class PendingRpc {
        final String method;
        final Map<String, Object> params;
        final ClientSession session;
        final CountDownLatch latch = new CountDownLatch(1);
        volatile Object result;
        volatile boolean isError;
        volatile int errorCode;
        volatile String errorMessage;

        PendingRpc(String method, Map<String, Object> params, ClientSession session) {
            this.method = method;
            this.params = params;
            this.session = session;
        }

        void completeResult(Object res) {
            this.result = res;
            this.isError = false;
            latch.countDown();
        }

        void completeError(int code, String msg) {
            this.isError = true;
            this.errorCode = code;
            this.errorMessage = msg;
            latch.countDown();
        }
    }

    final class ClientSession {
        final int id;
        final Socket socket;
        private OutputStream rawOut;
        private final Object writeLock = new Object();
        volatile int telemetryIntervalMs;
        volatile boolean telemetryIncludeUnits;
        volatile long lastTelemetrySentMs;

        ClientSession(int id, Socket socket) {
            this.id = id;
            this.socket = socket;
        }

        void runLoop() {
            try {
                InputStream in = WebSocketCodec.wrapBuffered(socket.getInputStream());
                OutputStream out = socket.getOutputStream();
                this.rawOut = out;

                if (!WebSocketCodec.performServerHandshake(in, out)) {
                    return;
                }
                clients.add(this);
                TasLogger.info("TAS IPC client #" + id + " connected from " + socket.getRemoteSocketAddress());

                ByteArrayOutputStream fragBuf = null;
                while (running && !socket.isClosed()) {
                    WebSocketCodec.Frame frame = WebSocketCodec.readFrame(in);
                    if (frame == null) {
                        break;
                    }
                    if (frame.opcode == WebSocketCodec.OPCODE_CLOSE) {
                        try {
                            synchronized (writeLock) {
                                WebSocketCodec.writeServerClose(out, 1000);
                            }
                        } catch (IOException ignored) {
                            // Ignore close-ack failure on disconnect.
                        }
                        break;
                    }
                    if (frame.opcode == WebSocketCodec.OPCODE_PING) {
                        synchronized (writeLock) {
                            WebSocketCodec.writeServerFrame(out, WebSocketCodec.OPCODE_PONG, frame.payload);
                        }
                        continue;
                    }
                    if (frame.opcode == WebSocketCodec.OPCODE_PONG) {
                        continue;
                    }
                    if (frame.opcode == WebSocketCodec.OPCODE_TEXT) {
                        if (frame.fin) {
                            handleTextMessage(frame.payloadAsUtf8());
                        } else {
                            fragBuf = new ByteArrayOutputStream(frame.payload.length * 2);
                            fragBuf.write(frame.payload);
                        }
                    } else if (frame.opcode == WebSocketCodec.OPCODE_CONT && fragBuf != null) {
                        if (fragBuf.size() + frame.payload.length > WebSocketCodec.MAX_FRAME_BYTES) {
                            break;
                        }
                        fragBuf.write(frame.payload);
                        if (frame.fin) {
                            String text = new String(fragBuf.toByteArray(), StandardCharsets.UTF_8);
                            fragBuf = null;
                            handleTextMessage(text);
                        }
                    }
                }
            } catch (IOException ignored) {
                // Normal client disconnect.
            } finally {
                clients.remove(this);
                closeQuietly();
                TasLogger.info("TAS IPC client #" + id + " disconnected.");
            }
        }

        private void handleTextMessage(String text) {
            Object idObj = null;
            try {
                Map<String, Object> req = MinimalJson.parseObject(text);
                idObj = req.get("id");
                String method = MinimalJson.getString(req, "method", null);
                if (method == null || method.isEmpty()) {
                    if (idObj != null) {
                        sendTextAsync(encodeError(idObj, -32600, "Invalid Request: missing method"));
                    }
                    return;
                }
                Map<String, Object> params = MinimalJson.getObject(req, "params");
                if (params == null) {
                    params = new LinkedHashMap<String, Object>();
                }
                PendingRpc rpc = new PendingRpc(method, params, this);
                pendingRpcs.offer(rpc);
                boolean done = rpc.latch.await(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (!done) {
                    if (idObj != null) {
                        sendTextAsync(encodeError(idObj, -32000, "Timed out waiting for RW main thread"));
                    }
                    return;
                }
                if (idObj != null) {
                    if (rpc.isError) {
                        sendTextAsync(encodeError(idObj, rpc.errorCode, rpc.errorMessage));
                    } else {
                        sendTextAsync(encodeResponse(idObj, rpc.result));
                    }
                }
            } catch (IllegalArgumentException parseErr) {
                sendTextAsync(encodeError(idObj, -32700, "Parse error: " + parseErr.getMessage()));
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }

        void sendTextAsync(String text) {
            OutputStream out = this.rawOut;
            if (out == null || socket.isClosed()) {
                return;
            }
            try {
                synchronized (writeLock) {
                    WebSocketCodec.writeServerText(out, text);
                }
            } catch (IOException ignored) {
                closeQuietly();
            }
        }

        void closeQuietly() {
            try {
                socket.close();
            } catch (IOException ignored) {
                // Ignore socket close errors on cleanup.
            }
        }
    }
}
