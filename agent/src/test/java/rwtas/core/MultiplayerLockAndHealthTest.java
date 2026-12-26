package rwtas.core;

import org.junit.jupiter.api.Test;
import rwtas.bridge.EngineBridge;
import rwtas.bridge.SingleplayerSessionGuard;
import rwtas.determinism.TasRng;
import rwtas.hooks.EngineHooks;
import rwtas.hud.HotkeyManager;
import rwtas.hud.SlickHudOverlay;
import rwtas.hud.WaypointOverlayRenderer;
import rwtas.ipc.TasIpcServer;
import rwtas.ipc.WebSocketCodec;
import rwtas.mappings.Rw115Mappings;
import rwtas.movie.MinimalJson;
import rwtas.movie.MovieHeader;
import rwtas.movie.MovieMode;
import rwtas.movie.TasCommand;
import rwtas.movie.TasMovie;
import rwtas.movie.TasWaypoint;
import rwtas.savestate.GreenzoneBuffer;
import rwtas.savestate.Savestate;
import rwtas.savestate.SavestateManager;
import rwtas.savestate.SavestateSidecar;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Automated verification of:
 * <ol>
 *   <li>Hard Singleplayer-Only Anti-Abuse Lock across multiplayer flags, hooks, hotkeys,
 *       savestates, command injection, Memory Watch, and every IPC endpoint.</li>
 *   <li>RW v1.15 version / ASM hook-health fail-fast warning diagnostics.</li>
 * </ol>
 */
class MultiplayerLockAndHealthTest {

    @Test
    void checkMultiplayerFlagsAllowsOnlyOfflineSingleplayerModes() {
        // Offline Campaign / Survival: B=false, C=false, D=false, F=false, conns=0
        assertFalse(EngineBridge.checkMultiplayerFlags(false, false, false, false, 0));
        // Offline Skirmish active match: RW clears B=false while keeping C=true & F=true, conns=0
        assertFalse(EngineBridge.checkMultiplayerFlags(false, true, false, true, 0));

        // Any multiplayer match or lobby (B=true)
        assertTrue(EngineBridge.checkMultiplayerFlags(true, false, false, false, 0));
        assertTrue(EngineBridge.checkMultiplayerFlags(true, true, false, false, 0));
        // Skirmish setup lobby before match starts (B=true, C=true, F=true)
        assertTrue(EngineBridge.checkMultiplayerFlags(true, true, false, true, 0));
        // Multiplayer host server (C=true, F=false) even if B were cleared
        assertTrue(EngineBridge.checkMultiplayerFlags(false, true, false, false, 0));
        // Dedicated / relay host (D=true)
        assertTrue(EngineBridge.checkMultiplayerFlags(false, false, true, false, 0));
        // Any connected remote peer socket (activeConnections > 0) even with F=true
        assertTrue(EngineBridge.checkMultiplayerFlags(false, true, false, true, 1));
        assertTrue(EngineBridge.checkMultiplayerFlags(false, false, false, false, 2));

        // Comprehensive 17-flag RW 1.15 NetworkEngine / GameEngine / Steam audit
        // Baseline offline SP & offline Skirmish (C=true, F=true) MUST stay allowed
        assertFalse(EngineBridge.checkMultiplayerFlags(
                false, false, false, false, 0,
                0, false, false, false, false, false, false, false, false, false, false, false));
        assertFalse(EngineBridge.checkMultiplayerFlags(
                false, true, false, true, 0,
                0, false, false, false, false, false, false, false, false, false, false, false));

        // Each newly audited flag MUST independently lock out TAS
        assertTrue(EngineBridge.checkMultiplayerFlags(
                false, true, false, true, 0,
                1, false, false, false, false, false, false, false, false, false, false, false)); // pending packets
        assertTrue(EngineBridge.checkMultiplayerFlags(
                false, true, false, true, 0,
                0, true, false, false, false, false, false, false, false, false, false, false)); // remote relay flag
        assertTrue(EngineBridge.checkMultiplayerFlags(
                false, true, false, true, 0,
                0, false, true, false, false, false, false, false, false, false, false, false)); // proxy controller
        assertTrue(EngineBridge.checkMultiplayerFlags(
                false, true, false, true, 0,
                0, false, false, true, false, false, false, false, false, false, false, false)); // server info
        assertTrue(EngineBridge.checkMultiplayerFlags(
                false, true, false, true, 0,
                0, false, false, false, true, false, false, false, false, false, false, false)); // client handshake
        assertTrue(EngineBridge.checkMultiplayerFlags(
                false, true, false, true, 0,
                0, false, false, false, false, true, false, false, false, false, false, false)); // server ended game
        assertTrue(EngineBridge.checkMultiplayerFlags(
                false, true, false, true, 0,
                0, false, false, false, false, false, true, false, false, false, false, false)); // TCP/UDP/LAN runner
        assertTrue(EngineBridge.checkMultiplayerFlags(
                false, true, false, true, 0,
                0, false, false, false, false, false, false, true, false, false, false, false)); // async join
        assertTrue(EngineBridge.checkMultiplayerFlags(
                false, true, false, true, 0,
                0, false, false, false, false, false, false, false, true, false, false, false)); // remote map stream
        assertTrue(EngineBridge.checkMultiplayerFlags(
                false, true, false, true, 0,
                0, false, false, false, false, false, false, false, false, true, false, false)); // l.M() MP match
        assertTrue(EngineBridge.checkMultiplayerFlags(
                false, true, false, true, 0,
                0, false, false, false, false, false, false, false, false, false, true, false)); // spectator/admin
        assertTrue(EngineBridge.checkMultiplayerFlags(
                false, true, false, true, 0,
                0, false, false, false, false, false, false, false, false, false, false, true)); // Steam lobby/P2P
    }

    @Test
    void multiplayerLockDisarmsAllHooksHotkeysCommandInjectionAndMemoryWatch() {
        TasRuntime rt = TasRuntime.initialize("ipcPort=0");
        try {
            rt.clearMultiplayerLock();
            rt.setTasActiveInMatch(true);
            rt.getTickController().setPaused(true);
            rt.getTickController().setTurbo(true);
            rt.getTickController().requestStep(10);
            rt.getSavestateManager().requestSaveSlot(0);
            rt.setTrialMode(true);
            rt.getUnitTrailBuffer().recordSample(10, Collections.singletonList(
                    new UnitTrailBuffer.UnitSample(1L, 0, "tank", 10f, 20f, 100f, 100f, true, false)));
            assertTrue(rt.isTasActiveInMatch());
            assertTrue(rt.isTrialMode());
            assertTrue(rt.getUnitTrailBuffer().getTotalPoints() > 0);

            // Enter multiplayer lock
            rt.disarmForMultiplayer();
            assertTrue(rt.isMultiplayerLocked());
            assertFalse(rt.isTasActiveInMatch());
            assertFalse(rt.isTrialMode(), "disarmForMultiplayer must reset trialMode=false");
            assertEquals(0, rt.getUnitTrailBuffer().getTotalPoints(),
                    "disarmForMultiplayer must clear UnitTrailBuffer");
            assertFalse(rt.getTickController().isPaused());
            assertFalse(rt.getTickController().isTurbo());
            assertEquals(0, rt.getTickController().getPendingSteps());
            assertFalse(rt.getSavestateManager().hasPendingRequest());

            // Cannot re-arm or enable trialMode while locked
            rt.setTasActiveInMatch(true);
            assertFalse(rt.isTasActiveInMatch());
            rt.setTrialMode(true);
            assertFalse(rt.isTrialMode(), "setTrialMode(true) must stay false while multiplayerLocked");

            // 1) Engine hooks strictly inert while multiplayer locked
            long rngCallsBefore = rt.getTasRng().getCallCount();
            assertEquals(1.375f, EngineHooks.onSimTickEnter(null, 1.375f), 0.0f);
            assertFalse(TasRng.isInSimTick());
            assertFalse(EngineHooks.isLockstepPathingActive(null));
            assertFalse(EngineHooks.shouldSuppressAutosave());
            assertEquals(0.42f, EngineHooks.canonicalizeCosmeticTimer(0.42f), 0.0f);

            // All 6 AI RNG hooks must fall back to vanilla RNG without advancing TasRng
            EngineHooks.aiRngFloatRange(0.0f, 1.0f);
            EngineHooks.aiRngIntMax(10);
            EngineHooks.aiRngIntRangeInclusive(1, 5);
            EngineHooks.deterministicMathRandom();
            EngineHooks.deterministicRandomNextInt(new Random(7L), 10);
            List<Integer> list = new ArrayList<Integer>(Arrays.asList(1, 2, 3, 4));
            EngineHooks.deterministicShuffle(list);
            assertEquals(rngCallsBefore, rt.getTasRng().getCallCount());

            // Command dispatch hooks are strict no-ops
            EngineHooks.onCommandControllerDispatch(null);
            EngineHooks.onCommandControllerDispatchExit(null);

            // 2) Every single hotkey is ignored (never consumed, never mutates state)
            int[] allHotkeys = new int[]{
                    HotkeyManager.KEY_F1, HotkeyManager.KEY_F2, HotkeyManager.KEY_F3,
                    HotkeyManager.KEY_F4, HotkeyManager.KEY_F5, HotkeyManager.KEY_F6,
                    HotkeyManager.KEY_F7, HotkeyManager.KEY_F8, HotkeyManager.KEY_F9,
                    HotkeyManager.KEY_F10, HotkeyManager.KEY_F11, HotkeyManager.KEY_F12,
                    HotkeyManager.KEY_PAUSE, HotkeyManager.KEY_PERIOD, HotkeyManager.KEY_COMMA,
                    HotkeyManager.KEY_SLASH, HotkeyManager.KEY_LBRACKET, HotkeyManager.KEY_RBRACKET,
                    HotkeyManager.KEY_BACKSLASH, HotkeyManager.KEY_BACK, HotkeyManager.KEY_DELETE
            };
            HotkeyManager hotkeys = rt.getHotkeyManager();
            for (int key : allHotkeys) {
                assertFalse(hotkeys.handleKeyPressed(new Object(), key, '\0'),
                        "Hotkey " + key + " must NOT fire when multiplayerLocked");
            }
            assertFalse(rt.getTickController().isPaused());
            assertFalse(rt.getSavestateManager().hasPendingRequest());

            // 3) Command injection and Memory Watch bridges refuse ineligible engine
            TasCommand dummyCmd = new TasCommand(
                    1, 0, 0, null, new long[]{1L}, null, TasWaypoint.move(10f, 20f),
                    null, null, null, -1L, null, null, null,
                    false, false, false, false, false, (short) 0, false, 0f, 0f, 0);
            assertFalse(EngineBridge.enqueuePlayerCommand(null, dummyCmd));
            assertTrue(EngineBridge.captureUnitTelemetry(null, null, null, false, 100).isEmpty());
            assertTrue(EngineBridge.captureUnitTelemetry(null, null, null, false, true, true, 100).isEmpty());
            assertTrue(EngineBridge.captureTeamTelemetry(null).isEmpty());
            assertTrue(EngineBridge.captureAiTelemetry(null, null).isEmpty());
            assertTrue(EngineBridge.captureProjectileTelemetry(null, null, 100).isEmpty());
            Map<String, Object> emptyTriggers = EngineBridge.captureTriggerTelemetry(null);
            assertEquals(Boolean.FALSE, emptyTriggers.get("hasMissionEngine"));
            assertTrue(((List<?>) emptyTriggers.get("triggers")).isEmpty());
            assertTrue(EngineBridge.captureActionCatalog(null, null, null, null).isEmpty());
            assertTrue(EngineBridge.captureUnitAstarPaths(null).isEmpty());
            assertEquals(0, EngineBridge.getLiveUnitCount(null));
            assertNull(EngineBridge.verifySingleplayerSession(null));

            // 4) SingleplayerSessionGuard cannot be forged publicly and HUD overlays fail closed on null guard
            assertEquals(0, SingleplayerSessionGuard.class.getConstructors().length,
                    "SingleplayerSessionGuard must have NO public constructors");
            new SlickHudOverlay().renderMatchHud(null, new Object(), new Object(), rt);
            new WaypointOverlayRenderer().render(
                    null, new Object(), new Object(), rt, true, 300, true, true, "selected", true);
        } finally {
            rt.clearMultiplayerLock();
            rt.setTasActiveInMatch(false);
        }
    }

    @Test
    void mappingsNeverExposeMultiplayerCommandQueueOrPacketSendSurface() throws Exception {
        for (java.lang.reflect.Field f : Rw115Mappings.class.getDeclaredFields()) {
            if (!java.lang.reflect.Modifier.isStatic(f.getModifiers()) || f.getType() != String.class) {
                continue;
            }
            String name = f.getName();
            String val = (String) f.get(null);
            if (name.startsWith("FIELD_CMD_PENDING")) {
                assertFalse("d".equals(val), "Must NEVER bind CommandController.d (MP outgoing queue)");
                assertFalse("c".equals(val), "Must NEVER bind CommandController.c (MP incoming queue)");
            }
            if (name.startsWith("METHOD_CMD_")) {
                assertFalse("e".equals(val), "Must NEVER bind CommandController.e (MP dispatch)");
            }
            if (name.startsWith("METHOD_NET_")) {
                assertTrue(
                        "METHOD_NET_STEP_RATE".equals(name) || "METHOD_NET_SET_STEP_RATE".equals(name),
                        "NetworkEngine must NEVER bind packet/command send methods: " + name);
            }
        }
    }

    @Test
    void savestateManagerRefusesAllOperationsWhenMatchIsIneligible() {
        final AtomicBoolean eligible = new AtomicBoolean(true);
        SavestateManager.EngineAccessor accessor = new SavestateManager.EngineAccessor() {
            @Override
            public boolean isTasEligibleMatch(Object engine) {
                return eligible.get();
            }

            @Override
            public String getMapPath(Object engine) {
                return "maps/test.tmx";
            }

            @Override
            public int getTick(Object engine) {
                return 60;
            }

            @Override
            public byte[] captureSaveBytes(Object engine) {
                return new byte[]{1, 2, 3, 4};
            }

            @Override
            public SavestateSidecar captureSidecar(Object engine, TasRng rng) {
                return new SavestateSidecar(
                        60, 960, 12345, rng.getState(), rng.getCallCount(), 0,
                        0.0f, 1.0f, 1.0f, 1.0f, false, false, false, true,
                        0, 0, false, 0.0f,
                        new SavestateSidecar.TeamSnapshot[0],
                        SavestateSidecar.PathStateSnapshot.EMPTY,
                        new SavestateSidecar.UnitAiLinkSnapshot[0],
                        new SavestateSidecar.UnitRuntimeSnapshot[0],
                        new SavestateSidecar.TreeVisualSnapshot[0]);
            }

            @Override
            public boolean loadSaveBytes(Object engine, byte[] bytes) {
                return true;
            }

            @Override
            public boolean restoreSidecar(Object engine, SavestateSidecar sidecar, TasRng rng) {
                return true;
            }

            @Override
            public void enforcePostLoadInvariants(Object engine, float fixedDt) {
                // No-op mock.
            }
        };

        TasRuntime rt = TasRuntime.initialize("ipcPort=0");
        TasRng rng = new TasRng(42L);
        GreenzoneBuffer gz = new GreenzoneBuffer(60, 20, 4 * 1024 * 1024);
        SavestateManager mgr = new SavestateManager(gz, accessor);
        Object fakeEngine = new Object();

        // Capture one valid savestate while eligible (singleplayer)
        Savestate validState = mgr.saveToSlot(0, fakeEngine, rng);
        assertNotNull(validState);
        assertEquals(1, gz.size());

        // Switch to multiplayer / ineligible
        eligible.set(false);
        assertNull(mgr.captureNow(fakeEngine, rng));
        assertNull(mgr.captureTickZeroAnchor(fakeEngine, rng));
        assertNull(mgr.captureToGreenzone(fakeEngine, rng));
        assertNull(mgr.saveToSlot(1, fakeEngine, rng));
        assertFalse(mgr.restoreNow(fakeEngine, validState, rng, rt.getTickController(), true, rt));

        mgr.requestLoadSlot(0);
        assertFalse(mgr.processPendingActions(fakeEngine, rt));
        mgr.requestSaveSlot(2);
        assertFalse(mgr.processPendingActions(fakeEngine, rt));
        assertNull(mgr.getSlot(2));
        mgr.onAfterSimTick(fakeEngine, rng);
        assertEquals(0L, mgr.getLoadCount());
    }

    @Test
    void ipcServerRejectsEveryControlMemorySavestateMovieReplayEndpointInMultiplayer() throws Exception {
        TasRuntime runtime = TasRuntime.initialize("ipcPort=0");
        MovieHeader header = new MovieHeader(
                1, "1.15", 176, 96, "maps/test.tmx", "test", "", Collections.emptyList(),
                "campaign", 12345, 1.0f, 0, 0, 0, "", "", "");
        runtime.getMovieManager().armLoadedMovie(null, runtime.getTasRng(), new TasMovie(header), MovieMode.READ_WRITE);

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
        }, "mp-lock-ipc-drainer");
        drainer.start();

        runtime.disarmForMultiplayer();
        try (Socket sock = new Socket("127.0.0.1", port)) {
            sock.setSoTimeout(3000);
            InputStream in = WebSocketCodec.wrapBuffered(sock.getInputStream());
            OutputStream out = sock.getOutputStream();
            performHandshake(in, out, port);

            // Safe status probes report multiplayerLocked=true, inMatch=false, and health object
            Map<String, Object> pingRes = MinimalJson.getObject(rpc(in, out, 1, "ping", "{}"), "result");
            assertNotNull(pingRes);
            assertEquals(Boolean.TRUE, pingRes.get("pong"));
            assertEquals(Boolean.FALSE, pingRes.get("inMatch"));
            assertEquals(Boolean.TRUE, pingRes.get("multiplayerLocked"));
            assertNotNull(MinimalJson.getObject(pingRes, "health"));

            Map<String, Object> stateRes = MinimalJson.getObject(rpc(in, out, 2, "state.get", "{}"), "result");
            assertNotNull(stateRes);
            assertEquals(Boolean.FALSE, stateRes.get("inMatch"));
            assertEquals(Boolean.TRUE, stateRes.get("multiplayerLocked"));
            assertEquals(0, MinimalJson.getInt(stateRes, "tick", -1));
            assertEquals("", MinimalJson.getString(stateRes, "mapPath", "nonempty"));
            assertNull(stateRes.get("units"));
            assertNull(stateRes.get("teams"));
            assertNotNull(MinimalJson.getObject(stateRes, "health"));

            // Every control, savestate, Memory Watch, hash, seek, movie, replay, and subscribe endpoint MUST fail -32010
            String[] blockedMethods = new String[]{
                    "telemetry.subscribe",
                    "control.pause", "control.resume", "control.togglePause",
                    "control.step", "control.setSpeed", "control.setTurbo", "control.setTrialMode",
                    "control.dismissModal",
                    "savestate.saveSlot", "savestate.loadSlot", "savestate.rewindGreenzone",
                    "savestate.rewindTickZero", "savestate.loadGreenzoneTick", "savestate.captureGreenzone",
                    "memory.units", "memory.teams", "memory.map", "memory.trails",
                    "memory.ai", "memory.projectiles", "memory.triggers", "memory.actions",
                    "hash.capture",
                    "seek.toTick", "seek.cancel",
                    "movie.get", "movie.setMode", "movie.startRecording", "movie.save", "movie.load",
                    "movie.clearStaged", "movie.addCommand", "movie.addCommands", "movie.updateCommand",
                    "movie.deleteCommand", "movie.shiftCommands", "movie.replaceAll",
                    "movie.verify", "movie.remap", "movie.lintReport", "movie.applyLint", "movie.lintCancel",
                    "replay.exportMovie", "replay.abortExport", "replay.import",
                    "hotkeys.get", "hotkeys.set",
                    "overlay.getConfig", "overlay.setConfig"
            };
            int id = 10;
            for (String method : blockedMethods) {
                Map<String, Object> resp = rpc(in, out, id++, method, "{}");
                Map<String, Object> err = MinimalJson.getObject(resp, "error");
                assertNotNull(err, "Method '" + method + "' MUST return JSON-RPC error in multiplayer");
                assertEquals(-32010, MinimalJson.getInt(err, "code", 0),
                        "Method '" + method + "' expected multiplayer lock code -32010");
                assertTrue(MinimalJson.getString(err, "message", "").toLowerCase(java.util.Locale.ROOT)
                        .contains("multiplayer"));
            }
        } finally {
            runtime.clearMultiplayerLock();
            keepDraining.set(false);
            drainer.join(2000);
            server.stop();
        }
    }

    @Test
    void hookHealthDetectsVersionGameCodeBridgeAndHookCountMismatches() {
        HookHealth health = new HookHealth();
        assertTrue(health.isHealthy());
        assertFalse(health.hasWarnings());

        // Valid RW 1.15 version checks
        assertTrue(HookHealth.isExpectedVersionString("1.15"));
        assertTrue(HookHealth.isExpectedVersionString("1.15p11"));
        assertFalse(HookHealth.isExpectedVersionString("1.150"));
        assertFalse(HookHealth.isExpectedVersionString("1.16"));
        assertFalse(HookHealth.isExpectedVersionString(""));
        assertFalse(HookHealth.isExpectedVersionString(null));

        // Healthy baseline
        health.recordBridgeInit(true, "");
        health.recordDetectedEngineVersion("1.15", 176);
        health.recordHookCount("GameLogic.spStep", 1, 1);
        health.recordHookCount("Projectile.cosmeticTimers", 2, 2);
        health.recordAiClass(61);
        assertTrue(health.isHealthy());
        assertTrue(health.getSummary().contains("OK (RW 1.15, code 176)"));

        // Simulate incompatible RW 1.16 binary + degraded subsystem/handle
        HookHealth bad = new HookHealth();
        bad.recordBridgeInit(false, "NoSuchFieldException: bx");
        bad.recordSubsystemHealth("IntelHandles", false, "NoSuchFieldException: foo");
        bad.recordDegradedHandle("SidecarHandles.hoverTankPhase", "NoSuchFieldException: c");
        bad.recordDetectedEngineVersion("1.16", 180);
        bad.recordHookCount("GameLogic.spStep", 0, 1);
        bad.recordHookCount("Projectile.cosmeticTimers", 1, 2);
        bad.recordTransformError("com/example/Broken", new IllegalStateException("bad frame"));
        bad.recordCustomUnitClass();
        for (int i = 0; i < 6; i++) {
            bad.recordAiClass(0);
        }

        assertFalse(bad.isHealthy());
        assertTrue(bad.hasWarnings());
        List<String> warnings = bad.evaluateWarnings();
        assertEquals(9, warnings.size());
        assertTrue(bad.getSummary().startsWith("INCOMPATIBLE (9 warnings):"));
        bad.logLoudWarningIfUnhealthy();

        Map<String, Object> map = bad.toTelemetryMap();
        assertEquals(Boolean.FALSE, map.get("healthy"));
        assertEquals("1.15", map.get("expectedVersion"));
        assertEquals(176, ((Number) map.get("expectedGameCode")).intValue());
        assertEquals("1.16", map.get("detectedVersion"));
        assertEquals(180, ((Number) map.get("detectedGameCode")).intValue());
        assertEquals(Boolean.FALSE, map.get("bridgeInitialized"));
        Map<String, Object> hookCounts = MinimalJson.getObject(map, "hookCounts");
        assertNotNull(hookCounts);
        assertEquals(1, ((Number) hookCounts.get("customUnitClassesTransformed")).intValue());
        assertNotNull(MinimalJson.getObject(map, "degradedHandles"));
        assertNotNull(MinimalJson.getObject(map, "degradedSubsystems"));
        List<Object> warnArr = MinimalJson.getArray(map, "warnings");
        assertNotNull(warnArr);
        assertEquals(9, warnArr.size());
    }

    private static void performHandshake(InputStream in, OutputStream out, int port) throws IOException {
        String key = "dGhlIHNhbXBsZSBub25jZQ==";
        String req = "GET / HTTP/1.1\r\n"
                + "Host: 127.0.0.1:" + port + "\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Key: " + key + "\r\n"
                + "Sec-WebSocket-Version: 13\r\n\r\n";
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
        assertTrue(hdr.toString().contains("101 Switching Protocols"));
    }

    private static Map<String, Object> rpc(InputStream in, OutputStream out, int id, String method, String paramsJson)
            throws IOException {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"" + method + "\",\"params\":" + paramsJson + "}";
        byte[] payload = body.getBytes(StandardCharsets.UTF_8);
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

        WebSocketCodec.Frame frame = WebSocketCodec.readFrame(in);
        assertNotNull(frame);
        assertEquals(WebSocketCodec.OPCODE_TEXT, frame.opcode);
        return MinimalJson.parseObject(frame.payloadAsUtf8());
    }
}
