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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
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
 * on the main Slick2D thread at exact tick/render boundaries via {@link #drainPendingRequests}.
 * Outbound JSON serialization ({@link MinimalJson#stringify}) and socket writes execute strictly
 * on each client's dedicated daemon writer thread so a slow or stalled client can never block
 * the Slick2D main thread.</p>
 */
public final class TasIpcServer {

    public static final int DEFAULT_PORT = 43980;
    static final long DEFAULT_RPC_TIMEOUT_MS = 5000L;
    static final long LONG_RPC_TIMEOUT_MS = 30000L;
    static final int HANDSHAKE_TIMEOUT_MS = 5000;
    static final int MAX_CLIENTS = 8;
    static final int MAX_OUTBOUND_QUEUE_SIZE = 64;

    private final Object lifecycleLock = new Object();
    private final int configuredPort;
    private final long defaultRpcTimeoutMs;
    private final int handshakeTimeoutMs;
    private final Queue<PendingRpc> pendingRpcs = new ConcurrentLinkedQueue<PendingRpc>();
    private final List<ClientSession> clients = new CopyOnWriteArrayList<ClientSession>();
    private final Set<ClientSession> activeSessions =
            Collections.newSetFromMap(new ConcurrentHashMap<ClientSession, Boolean>());
    private final AtomicInteger activeClientSlots = new AtomicInteger(0);
    private final AtomicInteger clientIdSeq = new AtomicInteger(1);

    private volatile boolean running;
    private volatile int boundPort;
    private volatile ServerSocket serverSocket;

    // Telemetry broadcast throttling
    private long lastBroadcastMs;

    public TasIpcServer(int port) {
        this(port, DEFAULT_RPC_TIMEOUT_MS, HANDSHAKE_TIMEOUT_MS);
    }

    /** Package-private constructor allowing unit tests to configure shorter RPC/handshake timeouts. */
    TasIpcServer(int port, long defaultRpcTimeoutMs, int handshakeTimeoutMs) {
        this.configuredPort = port;
        this.defaultRpcTimeoutMs = Math.max(10L, defaultRpcTimeoutMs);
        this.handshakeTimeoutMs = Math.max(50, handshakeTimeoutMs);
        this.boundPort = -1;
    }

    /** Returns the canonical RPC timeout in milliseconds for the given JSON-RPC method. */
    static long timeoutForMethod(String method) {
        if ("replay.import".equals(method) || "hash.capture".equals(method)) {
            return LONG_RPC_TIMEOUT_MS;
        }
        return DEFAULT_RPC_TIMEOUT_MS;
    }

    private long resolveRpcTimeoutMs(String method) {
        if ("replay.import".equals(method) || "hash.capture".equals(method)) {
            return LONG_RPC_TIMEOUT_MS;
        }
        return defaultRpcTimeoutMs;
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
            for (ClientSession c : activeSessions) {
                c.closeQuietly();
            }
            clients.clear();
            PendingRpc rpc;
            while ((rpc = pendingRpcs.poll()) != null) {
                rpc.cancelAndFail(-32000, "IPC server stopped");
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

    int getActiveClientSlotCount() {
        return activeClientSlots.get();
    }

    List<ClientSession> getClientSessionsSnapshot() {
        return new ArrayList<ClientSession>(clients);
    }

    public boolean hasPendingRequests() {
        return !pendingRpcs.isEmpty();
    }

    private boolean tryReserveClientSlot() {
        while (true) {
            int current = activeClientSlots.get();
            if (current >= MAX_CLIENTS) {
                return false;
            }
            if (activeClientSlots.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    private void acceptLoop() {
        while (running) {
            ServerSocket ss = this.serverSocket;
            if (ss == null || ss.isClosed()) {
                break;
            }
            try {
                Socket sock = ss.accept();
                if (!tryReserveClientSlot()) {
                    closeSocketQuietly(sock);
                    continue;
                }
                boolean started = false;
                ClientSession session = null;
                try {
                    sock.setTcpNoDelay(true);
                    int id = clientIdSeq.getAndIncrement();
                    session = new ClientSession(id, sock);
                    activeSessions.add(session);
                    final ClientSession spawned = session;
                    Thread ct = new Thread(new Runnable() {
                        @Override
                        public void run() {
                            spawned.runLoop();
                        }
                    }, "rw-tas-ipc-client-" + id);
                    ct.setDaemon(true);
                    ct.start();
                    started = true;
                } catch (IOException ioe) {
                    if (!started) {
                        releaseUnstartedSession(session, sock);
                    }
                    throw ioe;
                } catch (RuntimeException re) {
                    if (!started) {
                        releaseUnstartedSession(session, sock);
                    }
                    throw re;
                } catch (Error err) {
                    if (!started) {
                        releaseUnstartedSession(session, sock);
                    }
                    throw err;
                }
            } catch (IOException e) {
                if (running) {
                    TasLogger.warn("IPC accept error: " + e.getMessage());
                }
            }
        }
    }

    private void releaseUnstartedSession(ClientSession session, Socket sock) {
        if (session != null) {
            activeSessions.remove(session);
        }
        activeClientSlots.decrementAndGet();
        closeSocketQuietly(sock);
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
        int drained = 0;
        while (processed < 64 && drained < 256) {
            PendingRpc rpc = pendingRpcs.poll();
            if (rpc == null) {
                break;
            }
            drained++;
            if (!rpc.tryBeginExecution()) {
                continue;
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
            if (!c.isClosed() && c.telemetryIntervalMs > 0 && now - c.lastTelemetrySentMs >= c.telemetryIntervalMs) {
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
        long gzVersion = runtime.getSavestateManager().getGreenzone().getVersion();

        boolean anyNeedTicks = false;
        for (ClientSession c : clients) {
            if (!c.isClosed()
                    && c.telemetryIntervalMs > 0
                    && now - c.lastTelemetrySentMs >= c.telemetryIntervalMs
                    && c.lastSentGreenzoneVersion != gzVersion) {
                anyNeedTicks = true;
                break;
            }
        }

        // Snapshot defensive maps on the main thread; JSON stringification runs off-thread on each client writer.
        Map<String, Object> baseNoTicks = StateSnapshotBuilder.buildStateSnapshot(engine, runtime, false, -1L);
        Map<String, Object> baseWithTicks = null;
        if (anyNeedTicks) {
            List<Integer> gzTicks = runtime.getSavestateManager().getGreenzone().getAvailableTicks();
            baseWithTicks = StateSnapshotBuilder.withGreenzoneTicks(baseNoTicks, gzTicks);
        }

        List<Map<String, Object>> units = null;
        List<Map<String, Object>> teams = null;
        if (!mpLocked && anyNeedUnits && engine != null && EngineBridge.isInTasEligibleMatch(engine)) {
            units = EngineBridge.captureUnitTelemetry(
                    engine, runtime.getMovieManager().getUnitTracker(), null, false, true, 300);
            teams = EngineBridge.captureTeamTelemetry(engine);
        }

        Map<String, Object> basicEnvNoTicks = null;
        Map<String, Object> basicEnvWithTicks = null;
        Map<String, Object> unitsEnvNoTicks = null;
        Map<String, Object> unitsEnvWithTicks = null;

        for (ClientSession c : clients) {
            if (!c.isClosed() && c.telemetryIntervalMs > 0 && now - c.lastTelemetrySentMs >= c.telemetryIntervalMs) {
                c.lastTelemetrySentMs = now;
                boolean includeTicks = c.lastSentGreenzoneVersion != gzVersion;
                boolean includeUnits = c.telemetryIncludeUnits && units != null && teams != null;
                Map<String, Object> env;
                if (includeUnits) {
                    if (includeTicks) {
                        if (unitsEnvWithTicks == null) {
                            Map<String, Object> src = baseWithTicks != null
                                    ? baseWithTicks
                                    : StateSnapshotBuilder.withGreenzoneTicks(
                                            baseNoTicks,
                                            runtime.getSavestateManager().getGreenzone().getAvailableTicks());
                            unitsEnvWithTicks = buildNotificationEnvelope(
                                    "telemetry", StateSnapshotBuilder.withUnitTelemetry(src, units, teams));
                        }
                        env = unitsEnvWithTicks;
                    } else {
                        if (unitsEnvNoTicks == null) {
                            unitsEnvNoTicks = buildNotificationEnvelope(
                                    "telemetry", StateSnapshotBuilder.withUnitTelemetry(baseNoTicks, units, teams));
                        }
                        env = unitsEnvNoTicks;
                    }
                } else if (includeTicks) {
                    if (basicEnvWithTicks == null) {
                        Map<String, Object> src = baseWithTicks != null
                                ? baseWithTicks
                                : StateSnapshotBuilder.withGreenzoneTicks(
                                        baseNoTicks,
                                        runtime.getSavestateManager().getGreenzone().getAvailableTicks());
                        basicEnvWithTicks = buildNotificationEnvelope("telemetry", src);
                    }
                    env = basicEnvWithTicks;
                } else {
                    if (basicEnvNoTicks == null) {
                        basicEnvNoTicks = buildNotificationEnvelope("telemetry", baseNoTicks);
                    }
                    env = basicEnvNoTicks;
                }
                c.enqueueTelemetry(env, gzVersion, includeTicks);
            }
        }
    }

    private static Map<String, Object> buildResponseEnvelope(Object id, Object result) {
        Map<String, Object> env = new LinkedHashMap<String, Object>();
        env.put("jsonrpc", "2.0");
        env.put("id", id);
        env.put("result", result);
        return env;
    }

    private static Map<String, Object> buildErrorEnvelope(Object id, int code, String message) {
        Map<String, Object> err = new LinkedHashMap<String, Object>();
        err.put("code", Integer.valueOf(code));
        err.put("message", message != null ? message : "Unknown error");
        Map<String, Object> env = new LinkedHashMap<String, Object>();
        env.put("jsonrpc", "2.0");
        env.put("id", id);
        env.put("error", err);
        return env;
    }

    private static Map<String, Object> buildNotificationEnvelope(String method, Object params) {
        Map<String, Object> env = new LinkedHashMap<String, Object>();
        env.put("jsonrpc", "2.0");
        env.put("method", method);
        env.put("params", params);
        return env;
    }

    private static void closeSocketQuietly(Socket sock) {
        if (sock == null) {
            return;
        }
        try {
            sock.close();
        } catch (IOException ignored) {
            // Ignore socket close errors on cleanup.
        }
    }

    private static final class PendingRpc {
        private static final int STATE_PENDING = 0;
        private static final int STATE_EXECUTING = 1;
        private static final int STATE_CANCELLED = 2;

        final String method;
        final Map<String, Object> params;
        final ClientSession session;
        final CountDownLatch latch = new CountDownLatch(1);
        private final AtomicInteger state = new AtomicInteger(STATE_PENDING);
        volatile boolean cancelled;
        volatile Object result;
        volatile boolean isError;
        volatile int errorCode;
        volatile String errorMessage;

        PendingRpc(String method, Map<String, Object> params, ClientSession session) {
            this.method = method;
            this.params = params;
            this.session = session;
        }

        void cancel() {
            this.cancelled = true;
            this.state.compareAndSet(STATE_PENDING, STATE_CANCELLED);
        }

        void cancelAndFail(int code, String msg) {
            this.cancelled = true;
            this.state.compareAndSet(STATE_PENDING, STATE_CANCELLED);
            completeError(code, msg);
        }

        boolean isCancelled() {
            return cancelled || state.get() == STATE_CANCELLED;
        }

        boolean tryBeginExecution() {
            if (cancelled || session.isClosed()) {
                state.compareAndSet(STATE_PENDING, STATE_CANCELLED);
                return false;
            }
            return state.compareAndSet(STATE_PENDING, STATE_EXECUTING);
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

    private static final class OutboundItem {
        static final int KIND_JSON_OBJECT = 1;
        static final int KIND_RAW_TEXT = 2;
        static final int KIND_PONG = 3;
        static final int KIND_CLOSE = 4;

        final int kind;
        final Object jsonPayload;
        final String text;
        final byte[] binaryPayload;
        final int closeCode;
        final long greenzoneVersion;
        final boolean updatesGreenzoneVersion;

        private OutboundItem(
                int kind,
                Object jsonPayload,
                String text,
                byte[] binaryPayload,
                int closeCode,
                long greenzoneVersion,
                boolean updatesGreenzoneVersion) {
            this.kind = kind;
            this.jsonPayload = jsonPayload;
            this.text = text;
            this.binaryPayload = binaryPayload;
            this.closeCode = closeCode;
            this.greenzoneVersion = greenzoneVersion;
            this.updatesGreenzoneVersion = updatesGreenzoneVersion;
        }

        static OutboundItem jsonObject(Object payload) {
            return new OutboundItem(KIND_JSON_OBJECT, payload, null, null, 0, -1L, false);
        }

        static OutboundItem telemetry(Object payload, long gzVersion, boolean includesGzTicks) {
            return new OutboundItem(KIND_JSON_OBJECT, payload, null, null, 0, gzVersion, includesGzTicks);
        }

        static OutboundItem rawText(String text) {
            return new OutboundItem(KIND_RAW_TEXT, null, text, null, 0, -1L, false);
        }

        static OutboundItem pong(byte[] payload) {
            byte[] copy = payload != null ? payload.clone() : new byte[0];
            return new OutboundItem(KIND_PONG, null, null, copy, 0, -1L, false);
        }

        static OutboundItem close(int statusCode) {
            return new OutboundItem(KIND_CLOSE, null, null, null, statusCode, -1L, false);
        }
    }

    final class ClientSession {
        final int id;
        final Socket socket;
        private final Object outboundLock = new Object();
        private final Deque<OutboundItem> outboundQueue = new ArrayDeque<OutboundItem>();
        private OutboundItem pendingTelemetry;
        private boolean outboundClosed;
        private boolean closeAfterDrain;
        private long coalescedTelemetryCount;
        private volatile Thread writerThread;
        private volatile PendingRpc activeRpc;
        private volatile boolean closed;

        volatile int telemetryIntervalMs;
        volatile boolean telemetryIncludeUnits;
        volatile long lastTelemetrySentMs;
        volatile long lastSentGreenzoneVersion = -1L;

        ClientSession(int id, Socket socket) {
            this.id = id;
            this.socket = socket;
        }

        boolean isClosed() {
            return closed || socket.isClosed();
        }

        long getCoalescedTelemetryCount() {
            synchronized (outboundLock) {
                return coalescedTelemetryCount;
            }
        }

        void runLoop() {
            try {
                socket.setSoTimeout(handshakeTimeoutMs);
                InputStream in = WebSocketCodec.wrapBuffered(socket.getInputStream());
                final OutputStream out = socket.getOutputStream();

                if (!WebSocketCodec.performServerHandshake(in, out)) {
                    return;
                }
                socket.setSoTimeout(0);

                Thread wt = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        writerLoop(out);
                    }
                }, "rw-tas-ipc-writer-" + id);
                wt.setDaemon(true);
                this.writerThread = wt;
                wt.start();

                clients.add(this);
                if (!running || closed) {
                    clients.remove(this);
                    return;
                }
                TasLogger.info("TAS IPC client #" + id + " connected from " + socket.getRemoteSocketAddress());

                ByteArrayOutputStream fragBuf = null;
                while (running && !closed && !socket.isClosed()) {
                    WebSocketCodec.Frame frame = WebSocketCodec.readFrame(in);
                    if (frame == null) {
                        break;
                    }
                    if (frame.opcode == WebSocketCodec.OPCODE_CLOSE) {
                        enqueueCloseAndWait();
                        break;
                    }
                    if (frame.opcode == WebSocketCodec.OPCODE_PING) {
                        enqueueReliable(OutboundItem.pong(frame.payload));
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
                // Normal client disconnect or handshake timeout.
            } finally {
                clients.remove(this);
                activeSessions.remove(this);
                closeQuietly();
                activeClientSlots.decrementAndGet();
                TasLogger.info("TAS IPC client #" + id + " disconnected.");
            }
        }

        private void writerLoop(OutputStream out) {
            try {
                while (true) {
                    OutboundItem item;
                    synchronized (outboundLock) {
                        while (!outboundClosed
                                && outboundQueue.isEmpty()
                                && pendingTelemetry == null
                                && !closeAfterDrain) {
                            outboundLock.wait();
                        }
                        if (outboundClosed) {
                            break;
                        }
                        if (!outboundQueue.isEmpty()) {
                            item = outboundQueue.pollFirst();
                        } else if (pendingTelemetry != null) {
                            item = pendingTelemetry;
                            pendingTelemetry = null;
                        } else {
                            break;
                        }
                    }
                    if (item == null) {
                        continue;
                    }
                    if (item.updatesGreenzoneVersion) {
                        this.lastSentGreenzoneVersion = item.greenzoneVersion;
                    }
                    if (item.kind == OutboundItem.KIND_JSON_OBJECT) {
                        String json = MinimalJson.stringify(item.jsonPayload);
                        WebSocketCodec.writeServerText(out, json);
                    } else if (item.kind == OutboundItem.KIND_RAW_TEXT) {
                        WebSocketCodec.writeServerText(out, item.text);
                    } else if (item.kind == OutboundItem.KIND_PONG) {
                        WebSocketCodec.writeServerFrame(out, WebSocketCodec.OPCODE_PONG, item.binaryPayload);
                    } else if (item.kind == OutboundItem.KIND_CLOSE) {
                        WebSocketCodec.writeServerClose(out, item.closeCode);
                        break;
                    }
                }
            } catch (IOException ignored) {
                // Client disconnected or socket closed during outbound write.
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            } finally {
                closeQuietly();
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
                        enqueueReliable(OutboundItem.jsonObject(
                                buildErrorEnvelope(idObj, -32600, "Invalid Request: missing method")));
                    }
                    return;
                }
                Map<String, Object> params = MinimalJson.getObject(req, "params");
                if (params == null) {
                    params = new LinkedHashMap<String, Object>();
                }
                if (closed || !running) {
                    return;
                }
                PendingRpc rpc = new PendingRpc(method, params, this);
                this.activeRpc = rpc;
                try {
                    if (closed || !running) {
                        rpc.cancel();
                        return;
                    }
                    pendingRpcs.offer(rpc);
                    long timeoutMs = resolveRpcTimeoutMs(method);
                    boolean done = rpc.latch.await(timeoutMs, TimeUnit.MILLISECONDS);
                    if (!done) {
                        rpc.cancel();
                        if (idObj != null) {
                            enqueueReliable(OutboundItem.jsonObject(
                                    buildErrorEnvelope(idObj, -32000, "Timed out waiting for RW main thread")));
                        }
                        return;
                    }
                    if (idObj != null && !rpc.isCancelled()) {
                        if (rpc.isError) {
                            enqueueReliable(OutboundItem.jsonObject(
                                    buildErrorEnvelope(idObj, rpc.errorCode, rpc.errorMessage)));
                        } else {
                            enqueueReliable(OutboundItem.jsonObject(
                                    buildResponseEnvelope(idObj, rpc.result)));
                        }
                    }
                } catch (InterruptedException ie) {
                    rpc.cancel();
                    Thread.currentThread().interrupt();
                } finally {
                    this.activeRpc = null;
                }
            } catch (IllegalArgumentException parseErr) {
                enqueueReliable(OutboundItem.jsonObject(
                        buildErrorEnvelope(idObj, -32700, "Parse error: " + parseErr.getMessage())));
            }
        }

        void sendTextAsync(String text) {
            if (text == null) {
                return;
            }
            enqueueReliable(OutboundItem.rawText(text));
        }

        void enqueueTelemetry(Map<String, Object> envelope, long gzVersion, boolean includesGzTicks) {
            if (closed || envelope == null) {
                return;
            }
            OutboundItem item = OutboundItem.telemetry(envelope, gzVersion, includesGzTicks);
            synchronized (outboundLock) {
                if (outboundClosed || closeAfterDrain) {
                    return;
                }
                if (pendingTelemetry != null) {
                    coalescedTelemetryCount++;
                }
                pendingTelemetry = item;
                outboundLock.notifyAll();
            }
        }

        private boolean enqueueReliable(OutboundItem item) {
            if (closed || item == null) {
                return false;
            }
            boolean overflow = false;
            synchronized (outboundLock) {
                if (outboundClosed || closeAfterDrain) {
                    return false;
                }
                if (outboundQueue.size() >= MAX_OUTBOUND_QUEUE_SIZE) {
                    overflow = true;
                } else {
                    outboundQueue.addLast(item);
                    outboundLock.notifyAll();
                }
            }
            if (overflow) {
                TasLogger.warn("TAS IPC client #" + id + " outbound queue full ("
                        + MAX_OUTBOUND_QUEUE_SIZE + "); disconnecting slow client.");
                closeQuietly();
                return false;
            }
            return true;
        }

        private void enqueueCloseAndWait() {
            synchronized (outboundLock) {
                if (!outboundClosed && !closeAfterDrain) {
                    closeAfterDrain = true;
                    pendingTelemetry = null;
                    if (outboundQueue.size() < MAX_OUTBOUND_QUEUE_SIZE) {
                        outboundQueue.addLast(OutboundItem.close(1000));
                    }
                    outboundLock.notifyAll();
                }
            }
            Thread wt = this.writerThread;
            if (wt != null && wt != Thread.currentThread()) {
                try {
                    wt.join(250L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        void closeQuietly() {
            this.closed = true;
            PendingRpc pending = this.activeRpc;
            if (pending != null) {
                pending.cancelAndFail(-32000, "Client disconnected");
            }
            synchronized (outboundLock) {
                outboundClosed = true;
                outboundQueue.clear();
                pendingTelemetry = null;
                outboundLock.notifyAll();
            }
            closeSocketQuietly(socket);
        }
    }
}
