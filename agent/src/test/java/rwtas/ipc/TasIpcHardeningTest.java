package rwtas.ipc;

import org.junit.jupiter.api.Test;
import rwtas.core.TasRuntime;
import rwtas.movie.MinimalJson;
import rwtas.movie.MovieHeader;
import rwtas.movie.MovieMode;
import rwtas.movie.TasMovie;
import rwtas.savestate.GreenzoneBuffer;
import rwtas.savestate.Savestate;
import rwtas.savestate.SavestateSidecar;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Security, concurrency, telemetry-diet, and contract tests for v1.3.2 IPC hardening.
 */
class TasIpcHardeningTest {

    @Test
    void strictOriginPolicyRejectsBypassVectorsAndAllowsExactLoopback() throws Exception {
        // Allowed: absent Origin (Java null) and exact loopback http/https origins
        assertTrue(WebSocketCodec.isAllowedLocalOrigin(null));
        assertTrue(WebSocketCodec.isAllowedLocalOrigin("http://127.0.0.1"));
        assertTrue(WebSocketCodec.isAllowedLocalOrigin("https://127.0.0.1"));
        assertTrue(WebSocketCodec.isAllowedLocalOrigin("http://127.0.0.1:8080"));
        assertTrue(WebSocketCodec.isAllowedLocalOrigin("https://127.0.0.1:43980"));
        assertTrue(WebSocketCodec.isAllowedLocalOrigin("http://127.0.0.1:1"));
        assertTrue(WebSocketCodec.isAllowedLocalOrigin("http://127.0.0.1:65535"));
        assertTrue(WebSocketCodec.isAllowedLocalOrigin("http://localhost"));
        assertTrue(WebSocketCodec.isAllowedLocalOrigin("https://localhost"));
        assertTrue(WebSocketCodec.isAllowedLocalOrigin("http://localhost:3000"));
        assertTrue(WebSocketCodec.isAllowedLocalOrigin("HTTP://LOCALHOST:3000"));
        assertTrue(WebSocketCodec.isAllowedLocalOrigin("http://[::1]"));
        assertTrue(WebSocketCodec.isAllowedLocalOrigin("https://[::1]"));
        assertTrue(WebSocketCodec.isAllowedLocalOrigin("http://[::1]:8080"));
        assertTrue(WebSocketCodec.isAllowedLocalOrigin("https://[::1]:43980"));

        // Rejected: literal "null" (sandboxed iframes / file://), empty, bypass vectors
        String[] rejected = new String[]{
                "",
                "   ",
                "null",
                "NULL",
                " null ",
                "file://",
                "file:///C:/evil.html",
                "ws://localhost:43980",
                "wss://127.0.0.1:43980",
                "ftp://localhost:21",
                "javascript://localhost",
                "http:localhost",
                "http://localhost.evil.com",
                "https://localhost.evil.com:8080",
                "http://127.0.0.1.evil.com",
                "http://127.0.0.1.nip.io:8080",
                "http://127.0.0.2:8080",
                "http://localhost.",
                "http://[::1].evil.com",
                "http://[::2]:8080",
                "http://[0:0:0:0:0:0:0:1]:8080",
                "http://localhost@evil.com",
                "http://evil.com@localhost",
                "http://user:pass@127.0.0.1:8080",
                "http://localhost:0",
                "http://localhost:65536",
                "http://localhost:-1",
                "http://localhost:",
                "http://localhost:999999999999",
                "http://localhost:08080",
                "http://localhost:8080/path",
                "http://localhost:8080?x=1",
                "http://localhost:8080#frag",
                "https://evil.example.com"
        };
        for (String origin : rejected) {
            assertFalse(WebSocketCodec.isAllowedLocalOrigin(origin),
                    "Origin MUST be rejected: '" + origin + "'");
        }

        // Verify live HTTP Upgrade handshake enforces Origin policy
        assertTrue(runHandshakeWithOrigin(null).contains("101 Switching Protocols"));
        assertTrue(runHandshakeWithOrigin("http://[::1]:8080").contains("101 Switching Protocols"));
        assertTrue(runHandshakeWithOrigin("null").contains("403 Forbidden"));
        assertTrue(runHandshakeWithOrigin("http://localhost.evil.com").contains("403 Forbidden"));
        assertTrue(runHandshakeWithOrigin("http://localhost@evil.com").contains("403 Forbidden"));
    }

    @Test
    void perMethodRpcTimeoutMappingMatchesContract() {
        assertEquals(30000L, TasIpcServer.timeoutForMethod("replay.import"));
        assertEquals(30000L, TasIpcServer.timeoutForMethod("hash.capture"));
        assertEquals(5000L, TasIpcServer.timeoutForMethod("ping"));
        assertEquals(5000L, TasIpcServer.timeoutForMethod("state.get"));
        assertEquals(5000L, TasIpcServer.timeoutForMethod("control.setTrialMode"));
        assertEquals(5000L, TasIpcServer.timeoutForMethod("movie.replaceAll"));
        assertEquals(5000L, TasIpcServer.timeoutForMethod(null));
    }

    @Test
    void cancelledRpcOnTimeoutAndDisconnectNeverExecutesOnMainThread() throws Exception {
        TasRuntime runtime = TasRuntime.initialize("ipcPort=0");
        runtime.clearMultiplayerLock();
        runtime.getTickController().setSpeedMultiplier(1.0f);

        // Short 120ms RPC timeout so timeout + cancellation executes quickly in tests
        TasIpcServer server = new TasIpcServer(0, 120L, 1000);
        assertTrue(server.start());
        int port = server.getBoundPort();

        try {
            // 1. Timed-out RPC MUST return -32000 and be skipped when drainPendingRequests runs later
            try (Socket sock = new Socket("127.0.0.1", port)) {
                sock.setSoTimeout(3000);
                InputStream in = WebSocketCodec.wrapBuffered(sock.getInputStream());
                OutputStream out = sock.getOutputStream();
                performHandshake(in, out, port, null);

                Map<String, Object> timeoutResp = rpc(in, out, 1, "control.setSpeed", "{\"multiplier\":8.0}");
                Map<String, Object> err = MinimalJson.getObject(timeoutResp, "error");
                assertNotNull(err);
                assertEquals(-32000, MinimalJson.getInt(err, "code", 0));

                // Drain AFTER timeout: the cancelled RPC must be skipped without mutating speed
                server.drainPendingRequests(null, runtime);
                assertEquals(1.0f, runtime.getTickController().getSpeedMultiplier(), 0.001f);
            }

            // 2. Disconnected client's queued RPC MUST be skipped when drainPendingRequests runs later
            TasIpcServer server2 = new TasIpcServer(0, 2000L, 1000);
            assertTrue(server2.start());
            try {
                try (Socket sock2 = new Socket("127.0.0.1", server2.getBoundPort())) {
                    sock2.setSoTimeout(3000);
                    InputStream in2 = WebSocketCodec.wrapBuffered(sock2.getInputStream());
                    OutputStream out2 = sock2.getOutputStream();
                    performHandshake(in2, out2, server2.getBoundPort(), null);

                    writeMaskedClientText(out2,
                            "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"control.setSpeed\",\"params\":{\"multiplier\":4.0}}");
                    waitUntil(() -> server2.hasPendingRequests(), 2000L);
                    assertTrue(server2.hasPendingRequests());

                    // Force-disconnect session while RPC is queued (simulates mid-wait disconnect)
                    List<TasIpcServer.ClientSession> sessions = server2.getClientSessionsSnapshot();
                    assertEquals(1, sessions.size());
                    sessions.get(0).closeQuietly();
                    waitUntil(() -> server2.getActiveClientSlotCount() == 0, 2000L);
                }
                server2.drainPendingRequests(null, runtime);
                assertEquals(1.0f, runtime.getTickController().getSpeedMultiplier(), 0.001f);
            } finally {
                server2.stop();
            }
        } finally {
            runtime.getTickController().setSpeedMultiplier(1.0f);
            server.stop();
        }
    }

    @Test
    void handshakeTimeoutAndMaxClientsAtomicReservationAreEnforced() throws Exception {
        // 1. Handshake SO_TIMEOUT disconnects stalled pre-upgrade clients and frees their slot
        TasIpcServer timeoutServer = new TasIpcServer(0, 500L, 180);
        assertTrue(timeoutServer.start());
        try (Socket stalled = new Socket("127.0.0.1", timeoutServer.getBoundPort())) {
            stalled.setSoTimeout(2000);
            // Send nothing; server should time out the handshake (~180ms) and close socket
            int eof = stalled.getInputStream().read();
            assertEquals(-1, eof, "Stalled handshake socket should be closed by server SO_TIMEOUT");
            waitUntil(() -> timeoutServer.getActiveClientSlotCount() == 0, 2000L);
            assertEquals(0, timeoutServer.getActiveClientSlotCount());
            assertEquals(0, timeoutServer.getClientCount());
        } finally {
            timeoutServer.stop();
        }

        // 2. MAX_CLIENTS atomic reservation counts pre-handshake + upgraded sockets with no TOCTOU bypass
        TasIpcServer capServer = new TasIpcServer(0, 500L, 4000);
        assertTrue(capServer.start());
        int port = capServer.getBoundPort();
        List<Socket> held = new ArrayList<Socket>();
        try {
            // Hold 4 upgraded clients + 4 in-progress pre-handshake sockets = MAX_CLIENTS (8)
            for (int i = 0; i < 4; i++) {
                Socket s = new Socket("127.0.0.1", port);
                s.setSoTimeout(3000);
                performHandshake(WebSocketCodec.wrapBuffered(s.getInputStream()), s.getOutputStream(), port, null);
                held.add(s);
            }
            for (int i = 0; i < TasIpcServer.MAX_CLIENTS - 4; i++) {
                Socket s = new Socket("127.0.0.1", port);
                s.setSoTimeout(3000);
                // Partial HTTP request holds the slot during handshake
                s.getOutputStream().write("GET / HTTP/1.1\r\n".getBytes(StandardCharsets.ISO_8859_1));
                s.getOutputStream().flush();
                held.add(s);
            }
            waitUntil(() -> capServer.getActiveClientSlotCount() == TasIpcServer.MAX_CLIENTS, 2000L);
            assertEquals(TasIpcServer.MAX_CLIENTS, capServer.getActiveClientSlotCount());

            // 9th connection MUST be rejected immediately without upgrading
            try (Socket extra = new Socket("127.0.0.1", port)) {
                extra.setSoTimeout(1500);
                boolean rejected = false;
                try {
                    String req = buildHandshakeRequest(port, null);
                    extra.getOutputStream().write(req.getBytes(StandardCharsets.ISO_8859_1));
                    extra.getOutputStream().flush();
                    int firstByte = extra.getInputStream().read();
                    rejected = (firstByte == -1);
                } catch (IOException ioe) {
                    rejected = true;
                }
                assertTrue(rejected, "Connection beyond MAX_CLIENTS must be closed without upgrade");
            }

            // Close one held client -> slot frees -> new connection succeeds
            held.remove(0).close();
            waitUntil(() -> capServer.getActiveClientSlotCount() < TasIpcServer.MAX_CLIENTS, 2000L);
            try (Socket replacement = new Socket("127.0.0.1", port)) {
                replacement.setSoTimeout(3000);
                String resp = performHandshake(
                        WebSocketCodec.wrapBuffered(replacement.getInputStream()),
                        replacement.getOutputStream(),
                        port,
                        null);
                assertTrue(resp.contains("101 Switching Protocols"));
            }
        } finally {
            for (Socket s : held) {
                try {
                    s.close();
                } catch (IOException ignored) {
                    // Ignore cleanup close error.
                }
            }
            capServer.stop();
            waitUntil(() -> capServer.getActiveClientSlotCount() == 0, 2000L);
            assertEquals(0, capServer.getActiveClientSlotCount());
        }
    }

    @Test
    void greenzoneVersionTelemetryDietMovieRevisionAndTrialModeWorkEndToEnd() throws Exception {
        TasRuntime runtime = TasRuntime.initialize("ipcPort=0");
        runtime.clearMultiplayerLock();
        runtime.setTrialMode(false);

        MovieHeader header = new MovieHeader(
                1, "1.15", 176, 96, "maps/test.tmx", "test", "", Collections.emptyList(),
                "campaign", 12345, 1.0f, 0, 0, 0, "", "", "");
        TasMovie movie = new TasMovie(header);
        runtime.getMovieManager().armLoadedMovie(null, runtime.getTasRng(), movie, MovieMode.READ_WRITE);

        GreenzoneBuffer gz = runtime.getSavestateManager().getGreenzone();
        gz.clear();
        gz.record(makeDummySavestate(0));
        gz.record(makeDummySavestate(60));
        gz.record(makeDummySavestate(120));
        long gzVer = gz.getVersion();

        TasIpcServer server = new TasIpcServer(0);
        assertTrue(server.start());
        int port = server.getBoundPort();

        AtomicBoolean keepDraining = new AtomicBoolean(true);
        Thread drainer = new Thread(() -> {
            while (keepDraining.get()) {
                server.drainPendingRequests(null, runtime);
                try {
                    Thread.sleep(5);
                } catch (InterruptedException ignored) {
                    break;
                }
            }
        }, "v132-contract-drainer");
        drainer.start();

        try (Socket sock = new Socket("127.0.0.1", port)) {
            sock.setSoTimeout(3000);
            InputStream in = WebSocketCodec.wrapBuffered(sock.getInputStream());
            OutputStream out = sock.getOutputStream();
            performHandshake(in, out, port, null);

            // 1. state.get defaults: greenzone.version, greenzone.ticks, movie.revision, trialMode
            Map<String, Object> stateDefault = MinimalJson.getObject(rpc(in, out, 1, "state.get", "{}"), "result");
            assertNotNull(stateDefault);
            assertEquals(Boolean.FALSE, stateDefault.get("trialMode"));
            Map<String, Object> gzDefault = MinimalJson.getObject(stateDefault, "greenzone");
            assertNotNull(gzDefault);
            assertEquals(gzVer, MinimalJson.getLong(gzDefault, "version", -999L));
            List<Object> ticksDefault = MinimalJson.getArray(gzDefault, "ticks");
            assertNotNull(ticksDefault);
            assertEquals(3, ticksDefault.size());

            Map<String, Object> mvDefault = MinimalJson.getObject(stateDefault, "movie");
            assertNotNull(mvDefault);
            assertEquals(runtime.getMovieManager().getMovieRevision(), MinimalJson.getLong(mvDefault, "revision", -1L));

            // 2. state.get with includeGreenzoneTicks=false omits greenzone.ticks
            Map<String, Object> stateNoTicks = MinimalJson.getObject(
                    rpc(in, out, 2, "state.get", "{\"includeGreenzoneTicks\":false}"), "result");
            Map<String, Object> gzNoTicks = MinimalJson.getObject(stateNoTicks, "greenzone");
            assertEquals(gzVer, MinimalJson.getLong(gzNoTicks, "version", -999L));
            assertFalse(gzNoTicks.containsKey("ticks"));

            // 3. state.get with matching knownGreenzoneVersion omits greenzone.ticks
            Map<String, Object> stateKnownSame = MinimalJson.getObject(
                    rpc(in, out, 3, "state.get", "{\"knownGreenzoneVersion\":" + gzVer + "}"), "result");
            Map<String, Object> gzKnownSame = MinimalJson.getObject(stateKnownSame, "greenzone");
            assertEquals(gzVer, MinimalJson.getLong(gzKnownSame, "version", -999L));
            assertFalse(gzKnownSame.containsKey("ticks"));

            // 4. state.get with mismatched knownGreenzoneVersion includes greenzone.ticks
            Map<String, Object> stateKnownDiff = MinimalJson.getObject(
                    rpc(in, out, 4, "state.get", "{\"knownGreenzoneVersion\":" + (gzVer + 1L) + "}"), "result");
            Map<String, Object> gzKnownDiff = MinimalJson.getObject(stateKnownDiff, "greenzone");
            assertTrue(gzKnownDiff.containsKey("ticks"));
            assertEquals(3, MinimalJson.getArray(gzKnownDiff, "ticks").size());

            // 5. movie.replaceAll bumps movie.revision on initialSeed & aiDifficulty header edits
            long revBeforeSeed = runtime.getMovieManager().getMovieRevision();
            Map<String, Object> seedRes = MinimalJson.getObject(
                    rpc(in, out, 5, "movie.replaceAll", "{\"initialSeed\":77777,\"commands\":[]}"), "result");
            long revAfterSeed = runtime.getMovieManager().getMovieRevision();
            assertTrue(revAfterSeed > revBeforeSeed, "Changing initialSeed must bump movie.revision");
            assertEquals(revAfterSeed, MinimalJson.getLong(seedRes, "revision", -1L));

            Map<String, Object> diffRes = MinimalJson.getObject(
                    rpc(in, out, 6, "movie.replaceAll", "{\"aiDifficulty\":3,\"commands\":[]}"), "result");
            long revAfterDiff = runtime.getMovieManager().getMovieRevision();
            assertTrue(revAfterDiff > revAfterSeed, "Changing aiDifficulty must bump movie.revision");
            assertEquals(revAfterDiff, MinimalJson.getLong(diffRes, "revision", -1L));

            Map<String, Object> stateAfterHeader = MinimalJson.getObject(rpc(in, out, 7, "state.get", "{}"), "result");
            assertEquals(revAfterDiff,
                    MinimalJson.getLong(MinimalJson.getObject(stateAfterHeader, "movie"), "revision", -1L));

            // 6. control.setTrialMode in singleplayer
            Map<String, Object> trialOn = MinimalJson.getObject(
                    rpc(in, out, 8, "control.setTrialMode", "{\"enabled\":true}"), "result");
            assertEquals(Boolean.TRUE, trialOn.get("ok"));
            assertEquals(Boolean.TRUE, trialOn.get("trialMode"));
            assertTrue(runtime.isTrialMode());
            Map<String, Object> stateTrialOn = MinimalJson.getObject(rpc(in, out, 9, "state.get", "{}"), "result");
            assertEquals(Boolean.TRUE, stateTrialOn.get("trialMode"));

            Map<String, Object> trialOff = MinimalJson.getObject(
                    rpc(in, out, 10, "control.setTrialMode", "{\"enabled\":false}"), "result");
            assertEquals(Boolean.TRUE, trialOff.get("ok"));
            assertEquals(Boolean.FALSE, trialOff.get("trialMode"));
            assertFalse(runtime.isTrialMode());

            // 7. control.setTrialMode strictly multiplayer-locked (-32010)
            runtime.disarmForMultiplayer();
            try {
                Map<String, Object> mpResp = rpc(in, out, 11, "control.setTrialMode", "{\"enabled\":true}");
                Map<String, Object> mpErr = MinimalJson.getObject(mpResp, "error");
                assertNotNull(mpErr, "control.setTrialMode MUST return error in multiplayer");
                assertEquals(-32010, MinimalJson.getInt(mpErr, "code", 0));
                assertTrue(MinimalJson.getString(mpErr, "message", "").toLowerCase(Locale.ROOT)
                        .contains("multiplayer"));
                assertFalse(runtime.isTrialMode());
            } finally {
                runtime.clearMultiplayerLock();
            }
        } finally {
            runtime.setTrialMode(false);
            runtime.clearMultiplayerLock();
            keepDraining.set(false);
            drainer.join(2000);
            server.stop();
        }
    }

    @Test
    void telemetryPushOmitsUnchangedGreenzoneTicksAndReincludesOnVersionChange() throws Exception {
        TasRuntime runtime = TasRuntime.initialize("ipcPort=0");
        runtime.clearMultiplayerLock();
        GreenzoneBuffer gz = runtime.getSavestateManager().getGreenzone();
        gz.clear();
        gz.record(makeDummySavestate(0));
        gz.record(makeDummySavestate(60));
        long gzVer = gz.getVersion();

        TasIpcServer server = new TasIpcServer(0);
        assertTrue(server.start());
        int port = server.getBoundPort();

        try (Socket sock = new Socket("127.0.0.1", port)) {
            sock.setSoTimeout(3000);
            InputStream in = WebSocketCodec.wrapBuffered(sock.getInputStream());
            OutputStream out = sock.getOutputStream();
            performHandshake(in, out, port, null);

            // Subscribe to telemetry at 50ms interval using manual main-thread drain
            writeMaskedClientText(out,
                    "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"telemetry.subscribe\",\"params\":{\"intervalMs\":50}}");
            waitUntil(() -> server.hasPendingRequests(), 2000L);
            server.drainPendingRequests(null, runtime);

            // Read subscribe RPC response and first telemetry notification
            Map<String, Object> firstPush = null;
            for (int i = 0; i < 2; i++) {
                WebSocketCodec.Frame frame = WebSocketCodec.readFrame(in);
                assertNotNull(frame);
                Map<String, Object> msg = MinimalJson.parseObject(frame.payloadAsUtf8());
                if ("telemetry".equals(MinimalJson.getString(msg, "method", null))) {
                    firstPush = msg;
                }
            }
            assertNotNull(firstPush, "Expected initial telemetry push after subscribe");
            Map<String, Object> p1 = MinimalJson.getObject(firstPush, "params");
            assertNotNull(p1);
            assertEquals(Boolean.valueOf(runtime.isTrialMode()), p1.get("trialMode"));
            assertTrue(MinimalJson.getObject(p1, "movie").containsKey("revision"));
            Map<String, Object> gz1 = MinimalJson.getObject(p1, "greenzone");
            assertEquals(gzVer, MinimalJson.getLong(gz1, "version", -999L));
            assertTrue(gz1.containsKey("ticks"), "Initial telemetry push MUST include greenzone.ticks");
            assertEquals(2, MinimalJson.getArray(gz1, "ticks").size());

            // Wait > 60ms and drain again with unchanged greenzone.version -> ticks MUST be omitted
            Thread.sleep(70L);
            server.drainPendingRequests(null, runtime);
            WebSocketCodec.Frame secondFrame = WebSocketCodec.readFrame(in);
            assertNotNull(secondFrame);
            Map<String, Object> secondPush = MinimalJson.parseObject(secondFrame.payloadAsUtf8());
            assertEquals("telemetry", MinimalJson.getString(secondPush, "method", null));
            Map<String, Object> gz2 = MinimalJson.getObject(MinimalJson.getObject(secondPush, "params"), "greenzone");
            assertEquals(gzVer, MinimalJson.getLong(gz2, "version", -999L));
            assertFalse(gz2.containsKey("ticks"), "Unchanged greenzone.version MUST omit greenzone.ticks");

            // Simulate greenzone version mismatch on the session -> next push MUST re-include ticks
            List<TasIpcServer.ClientSession> sessions = server.getClientSessionsSnapshot();
            assertEquals(1, sessions.size());
            sessions.get(0).lastSentGreenzoneVersion = gzVer - 1L;
            Thread.sleep(70L);
            server.drainPendingRequests(null, runtime);
            WebSocketCodec.Frame thirdFrame = WebSocketCodec.readFrame(in);
            assertNotNull(thirdFrame);
            Map<String, Object> thirdPush = MinimalJson.parseObject(thirdFrame.payloadAsUtf8());
            Map<String, Object> gz3 = MinimalJson.getObject(MinimalJson.getObject(thirdPush, "params"), "greenzone");
            assertTrue(gz3.containsKey("ticks"), "Changed greenzone.version MUST re-include greenzone.ticks");
            assertEquals(2, MinimalJson.getArray(gz3, "ticks").size());
        } finally {
            server.stop();
        }
    }

    @Test
    void asyncWriterCoalescesStaleTelemetryAndNeverBlocksMainThreadOrHealthyClient() throws Exception {
        TasRuntime runtime = TasRuntime.initialize("ipcPort=0");
        runtime.clearMultiplayerLock();

        TasIpcServer server = new TasIpcServer(0);
        assertTrue(server.start());
        int port = server.getBoundPort();

        try (Socket slowSock = new Socket("127.0.0.1", port);
             Socket healthySock = new Socket("127.0.0.1", port)) {
            slowSock.setReceiveBufferSize(4096);
            slowSock.setSoTimeout(3000);
            healthySock.setSoTimeout(3000);

            InputStream slowIn = WebSocketCodec.wrapBuffered(slowSock.getInputStream());
            OutputStream slowOut = slowSock.getOutputStream();
            performHandshake(slowIn, slowOut, port, null);
            waitUntil(() -> server.getClientCount() == 1, 2000L);
            TasIpcServer.ClientSession slowSession = server.getClientSessionsSnapshot().get(0);

            InputStream healthyIn = WebSocketCodec.wrapBuffered(healthySock.getInputStream());
            OutputStream healthyOut = healthySock.getOutputStream();
            performHandshake(healthyIn, healthyOut, port, null);
            waitUntil(() -> server.getClientCount() == 2, 2000L);

            // Build a large telemetry payload (~64 KiB) to saturate loopback TCP buffer when slow client never reads
            StringBuilder pad = new StringBuilder(65536);
            for (int i = 0; i < 65536; i++) {
                pad.append('x');
            }
            String padding = pad.toString();

            // Enqueue 400 telemetry frames rapidly without reading from slowSock; must return immediately and coalesce
            long startNs = System.nanoTime();
            for (int i = 0; i < 400; i++) {
                Map<String, Object> params = new LinkedHashMap<String, Object>();
                params.put("seq", Integer.valueOf(i));
                params.put("pad", padding);
                Map<String, Object> env = new LinkedHashMap<String, Object>();
                env.put("jsonrpc", "2.0");
                env.put("method", "telemetry");
                env.put("params", params);
                slowSession.enqueueTelemetry(env, 0L, false);
            }
            long enqueueElapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
            assertTrue(enqueueElapsedMs < 500L,
                    "Enqueuing 400 telemetry snapshots to a stalled client must not block (took "
                            + enqueueElapsedMs + "ms)");
            assertTrue(slowSession.getCoalescedTelemetryCount() > 0L,
                    "Expected stale telemetry frames to be coalesced for slow client");

            // Healthy sibling client MUST still execute RPCs smoothly while slow client is stalled
            writeMaskedClientText(healthyOut, "{\"jsonrpc\":\"2.0\",\"id\":42,\"method\":\"ping\",\"params\":{}}");
            waitUntil(() -> server.hasPendingRequests(), 2000L);
            long drainStartNs = System.nanoTime();
            server.drainPendingRequests(null, runtime);
            long drainMs = (System.nanoTime() - drainStartNs) / 1_000_000L;
            assertTrue(drainMs < 200L, "Main-thread drain must never block on slow client (took " + drainMs + "ms)");

            WebSocketCodec.Frame pongFrame = WebSocketCodec.readFrame(healthyIn);
            assertNotNull(pongFrame);
            Map<String, Object> pongResp = MinimalJson.parseObject(pongFrame.payloadAsUtf8());
            assertEquals(Boolean.TRUE, MinimalJson.getObject(pongResp, "result").get("pong"));

            // Once slow client resumes reading, it drains far fewer than 400 frames and receives latest seq=399
            int framesRead = 0;
            int lastSeq = -1;
            while (lastSeq < 399 && framesRead < 400) {
                WebSocketCodec.Frame f = WebSocketCodec.readFrame(slowIn);
                assertNotNull(f);
                Map<String, Object> msg = MinimalJson.parseObject(f.payloadAsUtf8());
                lastSeq = MinimalJson.getInt(MinimalJson.getObject(msg, "params"), "seq", -1);
                framesRead++;
            }
            assertEquals(399, lastSeq, "Slow client must receive the latest coalesced telemetry frame");
            assertTrue(framesRead < 390,
                    "Coalescing should drop stale intermediate frames (read " + framesRead + " of 400)");
        } finally {
            server.stop();
        }
    }

    private static String runHandshakeWithOrigin(String origin) throws IOException {
        String req = buildHandshakeRequest(43980, origin);
        ByteArrayInputStream in = new ByteArrayInputStream(req.getBytes(StandardCharsets.ISO_8859_1));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        WebSocketCodec.performServerHandshake(in, out);
        return new String(out.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static String buildHandshakeRequest(int port, String origin) {
        StringBuilder sb = new StringBuilder();
        sb.append("GET / HTTP/1.1\r\n");
        sb.append("Host: 127.0.0.1:").append(port).append("\r\n");
        sb.append("Upgrade: websocket\r\n");
        sb.append("Connection: Upgrade\r\n");
        sb.append("Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n");
        sb.append("Sec-WebSocket-Version: 13\r\n");
        if (origin != null) {
            sb.append("Origin: ").append(origin).append("\r\n");
        }
        sb.append("\r\n");
        return sb.toString();
    }

    private static String performHandshake(InputStream in, OutputStream out, int port, String origin)
            throws IOException {
        String req = buildHandshakeRequest(port, origin);
        out.write(req.getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
        StringBuilder hdr = new StringBuilder();
        int b;
        while ((b = in.read()) != -1) {
            hdr.append((char) b);
            if (hdr.toString().endsWith("\r\n\r\n")) {
                break;
            }
        }
        return hdr.toString();
    }

    private static Map<String, Object> rpc(InputStream in, OutputStream out, int id, String method, String paramsJson)
            throws IOException {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"" + method + "\",\"params\":" + paramsJson + "}";
        writeMaskedClientText(out, body);
        WebSocketCodec.Frame frame = WebSocketCodec.readFrame(in);
        assertNotNull(frame);
        assertEquals(WebSocketCodec.OPCODE_TEXT, frame.opcode);
        return MinimalJson.parseObject(frame.payloadAsUtf8());
    }

    private static void writeMaskedClientText(OutputStream out, String text) throws IOException {
        byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        byte[] mask = new byte[]{0x12, 0x34, 0x56, 0x78};
        ByteArrayOutputStream hdr = new ByteArrayOutputStream();
        hdr.write(0x80 | WebSocketCodec.OPCODE_TEXT);
        if (payload.length <= 125) {
            hdr.write(0x80 | payload.length);
        } else {
            hdr.write(0x80 | 126);
            hdr.write((payload.length >>> 8) & 0xFF);
            hdr.write(payload.length & 0xFF);
        }
        hdr.write(mask);
        byte[] masked = new byte[payload.length];
        for (int i = 0; i < payload.length; i++) {
            masked[i] = (byte) (payload[i] ^ mask[i & 3]);
        }
        out.write(hdr.toByteArray());
        out.write(masked);
        out.flush();
    }

    private static Savestate makeDummySavestate(int tick) {
        SavestateSidecar sidecar = new SavestateSidecar(
                tick, tick * 16, 12345, 100L + tick, tick, 0,
                0.0f, 1.0f, 1.0f, 1.0f, false, false, false, true,
                0, 0, false, 0.0f,
                new SavestateSidecar.TeamSnapshot[0],
                SavestateSidecar.PathStateSnapshot.EMPTY,
                new SavestateSidecar.UnitAiLinkSnapshot[0],
                new SavestateSidecar.UnitRuntimeSnapshot[0],
                new SavestateSidecar.TreeVisualSnapshot[0]);
        return new Savestate(new byte[64], sidecar, "maps/test.tmx", 1000L + tick, 100_000L);
    }

    private interface Condition {
        boolean check();
    }

    private static void waitUntil(Condition condition, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (!condition.check() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L);
        }
    }
}
