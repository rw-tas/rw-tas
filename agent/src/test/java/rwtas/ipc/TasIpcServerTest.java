package rwtas.ipc;

import org.junit.jupiter.api.Test;
import rwtas.core.TasRuntime;
import rwtas.movie.MinimalJson;
import rwtas.movie.MovieHeader;
import rwtas.movie.MovieMode;
import rwtas.movie.TasCommand;
import rwtas.movie.TasMovie;
import rwtas.movie.TasWaypoint;
import rwtas.movie.UnitMetadata;
import rwtas.savestate.GreenzoneBuffer;
import rwtas.savestate.Savestate;
import rwtas.savestate.SavestateSidecar;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TasIpcServerTest {

    @Test
    void rfc6455AcceptKeyMatchesStandardVector() {
        assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=",
                WebSocketCodec.computeAcceptKey("dGhlIHNhbXBsZSBub25jZQ=="));
    }

    @Test
    void originPolicyAllowsOnlyLocalOrigins() {
        assertTrue(WebSocketCodec.isAllowedLocalOrigin(null));
        assertTrue(WebSocketCodec.isAllowedLocalOrigin("http://127.0.0.1:8080"));
        assertTrue(WebSocketCodec.isAllowedLocalOrigin("http://localhost:3000"));
        assertTrue(WebSocketCodec.isAllowedLocalOrigin("http://[::1]:43980"));
        assertFalse(WebSocketCodec.isAllowedLocalOrigin("null"));
        assertFalse(WebSocketCodec.isAllowedLocalOrigin("https://evil.example.com"));
        assertFalse(WebSocketCodec.isAllowedLocalOrigin("http://localhost.evil.com"));
    }

    @Test
    void websocketJsonRpcEndToEndAndMovieEditing() throws Exception {
        // Initialize runtime with IPC disabled on default port, then start an isolated ephemeral test server.
        TasRuntime runtime = TasRuntime.initialize("ipcPort=0");
        TasIpcServer server = new TasIpcServer(0);
        assertTrue(server.start());
        int port = server.getBoundPort();
        assertTrue(port > 0);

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
        }, "test-main-thread-drainer");
        drainer.start();

        try (Socket sock = new Socket("127.0.0.1", port)) {
            sock.setSoTimeout(3000);
            InputStream in = WebSocketCodec.wrapBuffered(sock.getInputStream());
            OutputStream out = sock.getOutputStream();

            // 1. Perform RFC 6455 client handshake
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
            assertTrue(hdr.toString().contains("Sec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo="));

            // 2. ping
            Map<String, Object> pingResp = rpc(in, out, 1, "ping", "{}");
            Map<String, Object> pingRes = MinimalJson.getObject(pingResp, "result");
            assertNotNull(pingRes);
            assertEquals(Boolean.TRUE, pingRes.get("pong"));
            assertEquals(Boolean.FALSE, pingRes.get("inMatch"));

            // 3. control.step & control.setSpeed
            Map<String, Object> stepResp = rpc(in, out, 2, "control.step", "{\"ticks\":5}");
            assertEquals(5, MinimalJson.getInt(MinimalJson.getObject(stepResp, "result"), "pendingSteps", -1));

            Map<String, Object> spdResp = rpc(in, out, 3, "control.setSpeed", "{\"multiplier\":4.0}");
            assertEquals("4.0x", MinimalJson.getString(MinimalJson.getObject(spdResp, "result"), "speedLabel", ""));

            // 4. Arm an offline movie and test movie.addCommands / shiftCommands / updateCommand / deleteCommand
            MovieHeader header = new MovieHeader(
                    1, "1.15", 176, 96, "maps/test.tmx", "test", "", Collections.emptyList(),
                    "campaign", 12345, 1.0f, 0, 0, 0, "", "", "");
            TasMovie movie = new TasMovie(header);
            runtime.getMovieManager().armLoadedMovie(null, runtime.getTasRng(), movie, MovieMode.READ_WRITE);

            String batchParams = "{\"commands\":["
                    + "{\"tick\":10,\"team\":0,\"units\":[101],\"wp\":{\"type\":\"move\",\"x\":100.5,\"y\":200.25}},"
                    + "{\"tick\":20,\"team\":0,\"units\":[101,102],\"wp\":{\"type\":\"attackMove\",\"x\":300.0,\"y\":400.0}}"
                    + "]}";
            Map<String, Object> addResp = rpc(in, out, 4, "movie.addCommands", batchParams);
            assertEquals(2, MinimalJson.getInt(MinimalJson.getObject(addResp, "result"), "added", -1));

            Map<String, Object> shiftResp = rpc(in, out, 5, "movie.shiftCommands",
                    "{\"fromTick\":15,\"toTick\":-1,\"deltaTicks\":5}");
            assertEquals(1, MinimalJson.getInt(MinimalJson.getObject(shiftResp, "result"), "moved", -1));

            Map<String, Object> mvResp = rpc(in, out, 6, "movie.get", "{}");
            List<Object> cmds = MinimalJson.getArray(MinimalJson.getObject(mvResp, "result"), "commands");
            assertNotNull(cmds);
            assertEquals(2, cmds.size());
            @SuppressWarnings("unchecked")
            Map<String, Object> secondCmd = (Map<String, Object>) cmds.get(1);
            assertEquals(25, MinimalJson.getInt(secondCmd, "tick", -1));

            Map<String, Object> delResp = rpc(in, out, 7, "movie.deleteCommand", "{\"tick\":10,\"seq\":0}");
            assertEquals(1, MinimalJson.getInt(MinimalJson.getObject(delResp, "result"), "commandCount", -1));

            // 5. Unknown method returns JSON-RPC -32601
            Map<String, Object> errResp = rpc(in, out, 8, "does.not.exist", "{}");
            Map<String, Object> errObj = MinimalJson.getObject(errResp, "error");
            assertNotNull(errObj);
            assertEquals(-32601, MinimalJson.getInt(errObj, "code", 0));

            // 6. Match-only method when engine == null returns -32001
            Map<String, Object> noMatchResp = rpc(in, out, 9, "memory.units", "{}");
            assertEquals(-32001, MinimalJson.getInt(MinimalJson.getObject(noMatchResp, "error"), "code", 0));

            // 7. seek.cancel & seeking state field
            Map<String, Object> cancelResp = rpc(in, out, 10, "seek.cancel", "{}");
            assertEquals(Boolean.FALSE, MinimalJson.getObject(cancelResp, "result").get("cancelled"));
            Map<String, Object> stateResp = rpc(in, out, 11, "state.get", "{}");
            Map<String, Object> seekingObj = MinimalJson.getObject(MinimalJson.getObject(stateResp, "result"), "seeking");
            assertNotNull(seekingObj);
            assertEquals(Boolean.FALSE, seekingObj.get("active"));

            // 8. Phase 10A: savestate.captureGreenzone is match-only (-32001 when engine == null)
            Map<String, Object> capGzResp = rpc(in, out, 12, "savestate.captureGreenzone", "{}");
            assertEquals(-32001, MinimalJson.getInt(MinimalJson.getObject(capGzResp, "error"), "code", 0));

            // 8b. Phase 8: movie.verify is match-only (-32001), movie.lintReport & state.get lint summary work offline
            Map<String, Object> verifyResp = rpc(in, out, 120, "movie.verify", "{}");
            assertEquals(-32001, MinimalJson.getInt(MinimalJson.getObject(verifyResp, "error"), "code", 0));
            Map<String, Object> lintRptResp = rpc(in, out, 121, "movie.lintReport", "{}");
            Map<String, Object> lintRptRes = MinimalJson.getObject(lintRptResp, "result");
            assertNotNull(lintRptRes);
            assertEquals(Boolean.FALSE, lintRptRes.get("active"));
            assertEquals(Boolean.FALSE, lintRptRes.get("completed"));
            Map<String, Object> lintCancelResp = rpc(in, out, 122, "movie.lintCancel", "{}");
            assertEquals(Boolean.FALSE, MinimalJson.getObject(lintCancelResp, "result").get("cancelled"));
            Map<String, Object> lintStateObj = MinimalJson.getObject(MinimalJson.getObject(stateResp, "result"), "lint");
            assertNotNull(lintStateObj);
            assertEquals(Boolean.FALSE, lintStateObj.get("active"));

            // 9. Phase 10A: movie.replaceAll canonical diff + optional earliestEditedTick hint
            GreenzoneBuffer gz = runtime.getSavestateManager().getGreenzone();
            gz.clear();
            for (int t : new int[]{0, 60, 90, 120, 180}) {
                gz.record(makeDummySavestate(t));
            }
            assertEquals(5, gz.size());

            // Seed 3 commands at ticks 10, 70, 150
            String seedCmds = "{\"commands\":["
                    + "{\"tick\":10,\"team\":0,\"units\":[101],\"wp\":{\"type\":\"move\",\"x\":10.0,\"y\":20.0}},"
                    + "{\"tick\":70,\"team\":0,\"units\":[101],\"wp\":{\"type\":\"move\",\"x\":70.0,\"y\":80.0}},"
                    + "{\"tick\":150,\"team\":0,\"units\":[101],\"wp\":{\"type\":\"move\",\"x\":150.0,\"y\":160.0}}"
                    + "]}";
            rpc(in, out, 13, "movie.replaceAll", seedCmds);
            // Re-seed GZ after initial setup
            gz.clear();
            for (int t : new int[]{0, 60, 90, 120, 180}) {
                gz.record(makeDummySavestate(t));
            }

            // 9a. Identical commands -> invalidate NOTHING (earliestEditedTick == -1)
            Map<String, Object> sameResp = rpc(in, out, 14, "movie.replaceAll", seedCmds);
            Map<String, Object> sameRes = MinimalJson.getObject(sameResp, "result");
            assertEquals(-1, MinimalJson.getInt(sameRes, "earliestEditedTick", 999));
            assertEquals(0, MinimalJson.getInt(sameRes, "greenzoneInvalidated", 999));
            assertEquals(5, gz.size());

            // 9b. Identical commands even with earliestEditedTick hint -> still invalidate NOTHING
            String sameWithHint = "{\"earliestEditedTick\":30,\"commands\":["
                    + "{\"tick\":10,\"team\":0,\"units\":[101],\"wp\":{\"type\":\"move\",\"x\":10.0,\"y\":20.0}},"
                    + "{\"tick\":70,\"team\":0,\"units\":[101],\"wp\":{\"type\":\"move\",\"x\":70.0,\"y\":80.0}},"
                    + "{\"tick\":150,\"team\":0,\"units\":[101],\"wp\":{\"type\":\"move\",\"x\":150.0,\"y\":160.0}}"
                    + "]}";
            Map<String, Object> sameHintResp = rpc(in, out, 15, "movie.replaceAll", sameWithHint);
            Map<String, Object> sameHintRes = MinimalJson.getObject(sameHintResp, "result");
            assertEquals(-1, MinimalJson.getInt(sameHintRes, "earliestEditedTick", 999));
            assertEquals(0, MinimalJson.getInt(sameHintRes, "greenzoneInvalidated", 999));
            assertEquals(5, gz.size());

            // 9c. Modify only T150 -> earliestEditedTick=150, only T180 invalidated; T0/T60/T90/T120 preserved!
            String edit150 = "{\"commands\":["
                    + "{\"tick\":10,\"team\":0,\"units\":[101],\"wp\":{\"type\":\"move\",\"x\":10.0,\"y\":20.0}},"
                    + "{\"tick\":70,\"team\":0,\"units\":[101],\"wp\":{\"type\":\"move\",\"x\":70.0,\"y\":80.0}},"
                    + "{\"tick\":150,\"team\":0,\"units\":[101],\"wp\":{\"type\":\"move\",\"x\":250.0,\"y\":160.0}}"
                    + "]}";
            Map<String, Object> edit150Resp = rpc(in, out, 16, "movie.replaceAll", edit150);
            Map<String, Object> edit150Res = MinimalJson.getObject(edit150Resp, "result");
            assertEquals(150, MinimalJson.getInt(edit150Res, "earliestEditedTick", -1));
            assertEquals(1, MinimalJson.getInt(edit150Res, "greenzoneInvalidated", -1));
            assertNull(gz.getExact(180));
            assertNotNull(gz.getExact(120));
            assertNotNull(gz.getExact(90));
            assertNotNull(gz.getExact(60));

            // 9d. Modify T150 again with earlier hint=80 -> min(150, 80)=80, invalidates T90 & T120; T0/T60 preserved!
            String edit150Hint80 = "{\"earliestEditedTick\":80,\"commands\":["
                    + "{\"tick\":10,\"team\":0,\"units\":[101],\"wp\":{\"type\":\"move\",\"x\":10.0,\"y\":20.0}},"
                    + "{\"tick\":70,\"team\":0,\"units\":[101],\"wp\":{\"type\":\"move\",\"x\":70.0,\"y\":80.0}},"
                    + "{\"tick\":150,\"team\":0,\"units\":[101],\"wp\":{\"type\":\"move\",\"x\":350.0,\"y\":160.0}}"
                    + "]}";
            Map<String, Object> editHintResp = rpc(in, out, 17, "movie.replaceAll", edit150Hint80);
            Map<String, Object> editHintRes = MinimalJson.getObject(editHintResp, "result");
            assertEquals(80, MinimalJson.getInt(editHintRes, "earliestEditedTick", -1));
            assertEquals(2, MinimalJson.getInt(editHintRes, "greenzoneInvalidated", -1));
            assertNull(gz.getExact(120));
            assertNull(gz.getExact(90));
            assertNotNull(gz.getExact(60));

            // 9e. Delete T10 command -> earliestEditedTick=10, invalidates T60; T0 preserved!
            String del10 = "{\"commands\":["
                    + "{\"tick\":70,\"team\":0,\"units\":[101],\"wp\":{\"type\":\"move\",\"x\":70.0,\"y\":80.0}},"
                    + "{\"tick\":150,\"team\":0,\"units\":[101],\"wp\":{\"type\":\"move\",\"x\":350.0,\"y\":160.0}}"
                    + "]}";
            Map<String, Object> del10Resp = rpc(in, out, 18, "movie.replaceAll", del10);
            Map<String, Object> del10Res = MinimalJson.getObject(del10Resp, "result");
            assertEquals(10, MinimalJson.getInt(del10Res, "earliestEditedTick", -1));
            assertEquals(1, MinimalJson.getInt(del10Res, "greenzoneInvalidated", -1));
            assertNull(gz.getExact(60));
            assertNotNull(gz.getExact(0));

            // 10. v1.1 Cross-seed / header / checkpoints restoration on movie.replaceAll
            gz.clear();
            for (int t : new int[]{0, 60, 120}) {
                gz.record(makeDummySavestate(t));
            }
            String crossSeed = "{\"initialSeed\":99999,\"aiDifficulty\":2,\"checkpoints\":{\"60\":\"abc123\"},\"commands\":["
                    + "{\"tick\":70,\"team\":0,\"units\":[101],\"wp\":{\"type\":\"move\",\"x\":70.0,\"y\":80.0}},"
                    + "{\"tick\":150,\"team\":0,\"units\":[101],\"wp\":{\"type\":\"move\",\"x\":350.0,\"y\":160.0}}"
                    + "]}";
            Map<String, Object> csResp = rpc(in, out, 19, "movie.replaceAll", crossSeed);
            Map<String, Object> csRes = MinimalJson.getObject(csResp, "result");
            assertEquals(Boolean.TRUE, csRes.get("headerChanged"));
            assertEquals(99999, MinimalJson.getInt(csRes, "initialSeed", -1));
            assertEquals(2, MinimalJson.getInt(csRes, "aiDifficulty", -1));
            assertEquals(0, MinimalJson.getInt(csRes, "earliestEditedTick", -1));
            assertEquals(2, MinimalJson.getInt(csRes, "greenzoneInvalidated", -1));
            assertEquals("abc123", movie.getCheckpoints().get(Integer.valueOf(60)));
            assertNull(gz.getExact(60));
            assertNotNull(gz.getExact(0));

            // 10b. v1.3.1: unitRegistry / checkpoints isolation & explicit units/clearUnits/clearCheckpoints
            movie.registerUnit(new UnitMetadata(101L, "tank#1", "tank", 0, 0, 10.0f, 20.0f));
            movie.registerUnit(new UnitMetadata(112L, "airFactory#1", "airFactory", 0, 240, 30.0f, 40.0f));
            movie.putCheckpoint(120, "deadbeef");
            assertEquals(2, movie.getAllUnitMetadata().size());
            assertEquals(2, movie.getCheckpoints().size());

            // Changing seed without explicit units/checkpoints prunes post-T0 units & clears stale checkpoints
            String seedPrune = "{\"initialSeed\":55555,\"commands\":["
                    + "{\"tick\":70,\"team\":0,\"units\":[101],\"wp\":{\"type\":\"move\",\"x\":70.0,\"y\":80.0}}"
                    + "]}";
            Map<String, Object> spRes = MinimalJson.getObject(rpc(in, out, 191, "movie.replaceAll", seedPrune), "result");
            assertEquals(Boolean.TRUE, spRes.get("headerChanged"));
            assertEquals(1, MinimalJson.getInt(spRes, "unitCount", -1));
            assertNotNull(movie.getUnitMetadata(101L));
            assertNull(movie.getUnitMetadata(112L));
            assertTrue(movie.getCheckpoints().isEmpty());

            // clearUnits=true & clearCheckpoints=true wipe everything cleanly
            movie.putCheckpoint(60, "cafe0001");
            String clearBoth = "{\"clearUnits\":true,\"clearCheckpoints\":true,\"commands\":["
                    + "{\"tick\":70,\"team\":0,\"units\":[101],\"wp\":{\"type\":\"move\",\"x\":70.0,\"y\":80.0}}"
                    + "]}";
            Map<String, Object> cbRes = MinimalJson.getObject(rpc(in, out, 192, "movie.replaceAll", clearBoth), "result");
            assertEquals(0, MinimalJson.getInt(cbRes, "unitCount", -1));
            assertTrue(movie.getAllUnitMetadata().isEmpty());
            assertTrue(movie.getCheckpoints().isEmpty());

            // Explicit units=[...] replaces the unit registry (used by cross-branch Undo/Redo)
            String restoreUnits = "{\"units\":[{\"record\":\"unit\",\"id\":205,\"tag\":\"hoverTank#1\","
                    + "\"type\":\"hoverTank\",\"team\":0,\"tick\":15,\"x\":50.0,\"y\":60.0}],\"commands\":["
                    + "{\"tick\":70,\"team\":0,\"units\":[205],\"wp\":{\"type\":\"move\",\"x\":70.0,\"y\":80.0}}"
                    + "]}";
            Map<String, Object> ruRes = MinimalJson.getObject(rpc(in, out, 193, "movie.replaceAll", restoreUnits), "result");
            assertEquals(1, MinimalJson.getInt(ruRes, "unitCount", -1));
            UnitMetadata restoredMeta = movie.getUnitMetadata(205L);
            assertNotNull(restoredMeta);
            assertEquals("hoverTank#1", restoredMeta.tag);
            assertEquals(15, restoredMeta.firstSeenTick);

            // 11. v1.1 Configurable Hotkeys & HUD Overlay IPC endpoints
            Map<String, Object> hkGet = MinimalJson.getObject(rpc(in, out, 20, "hotkeys.get", "{}"), "result");
            assertNotNull(hkGet);
            assertEquals("US", hkGet.get("preset"));
            Map<String, Object> hkSet = MinimalJson.getObject(
                    rpc(in, out, 21, "hotkeys.set", "{\"preset\":\"QWERTZ\",\"bindings\":{\"step_1\":\"K\"}}"),
                    "result");
            assertEquals(Boolean.TRUE, hkSet.get("ok"));
            assertEquals("QWERTZ", hkSet.get("preset"));
            assertEquals("K", MinimalJson.getString(MinimalJson.getObject(hkSet, "bindings"), "step_1", ""));
            // Reset back to US so other tests see default state
            rpc(in, out, 22, "hotkeys.set", "{\"preset\":\"US\"}");

            Map<String, Object> ovSet = MinimalJson.getObject(
                    rpc(in, out, 23, "overlay.setConfig",
                            "{\"waypointOverlay\":true,\"lookaheadTicks\":420,"
                                    + "\"attackRangeRings\":true,\"sightRangeRings\":true,"
                                    + "\"ringScope\":\"enemies\",\"astarPaths\":true}"),
                    "result");
            assertEquals(Boolean.TRUE, ovSet.get("waypointOverlay"));
            assertEquals(420, MinimalJson.getInt(ovSet, "lookaheadTicks", -1));
            assertEquals(Boolean.TRUE, ovSet.get("attackRangeRings"));
            assertEquals(Boolean.TRUE, ovSet.get("sightRangeRings"));
            assertEquals("enemies", ovSet.get("ringScope"));
            assertEquals(Boolean.TRUE, ovSet.get("astarPaths"));
            Map<String, Object> ovGet = MinimalJson.getObject(rpc(in, out, 24, "overlay.getConfig", "{}"), "result");
            assertEquals(Boolean.TRUE, ovGet.get("waypointOverlay"));
            assertEquals(420, MinimalJson.getInt(ovGet, "lookaheadTicks", -1));
            assertEquals(Boolean.TRUE, ovGet.get("attackRangeRings"));
            assertEquals(Boolean.TRUE, ovGet.get("sightRangeRings"));
            assertEquals("enemies", ovGet.get("ringScope"));
            assertEquals(Boolean.TRUE, ovGet.get("astarPaths"));
            Map<String, Object> stateWithOv = MinimalJson.getObject(rpc(in, out, 240, "state.get", "{}"), "result");
            Map<String, Object> stateOvObj = MinimalJson.getObject(stateWithOv, "overlay");
            assertNotNull(stateOvObj);
            assertEquals(Boolean.TRUE, stateOvObj.get("astarPaths"));
            rpc(in, out, 25, "overlay.setConfig",
                    "{\"waypointOverlay\":false,\"lookaheadTicks\":300,"
                            + "\"attackRangeRings\":false,\"sightRangeRings\":false,"
                            + "\"ringScope\":\"selected\",\"astarPaths\":false}");
            Map<String, Object> ovReset = MinimalJson.getObject(rpc(in, out, 250, "overlay.getConfig", "{}"), "result");
            assertEquals(Boolean.FALSE, ovReset.get("astarPaths"));

            // 12. v1.2.0 / v1.3.0 match-only memory.* RPCs (-32001 when engine == null) & replay.import validation
            Map<String, Object> trailsErr = rpc(in, out, 26, "memory.trails", "{}");
            assertEquals(-32001, MinimalJson.getInt(MinimalJson.getObject(trailsErr, "error"), "code", 0));
            Map<String, Object> importErr = rpc(in, out, 27, "replay.import", "{}");
            assertEquals(-32602, MinimalJson.getInt(MinimalJson.getObject(importErr, "error"), "code", 0));
            Map<String, Object> aiErr = rpc(in, out, 28, "memory.ai", "{}");
            assertEquals(-32001, MinimalJson.getInt(MinimalJson.getObject(aiErr, "error"), "code", 0));
            Map<String, Object> projErr = rpc(in, out, 29, "memory.projectiles", "{\"limit\":200}");
            assertEquals(-32001, MinimalJson.getInt(MinimalJson.getObject(projErr, "error"), "code", 0));
            Map<String, Object> trigErr = rpc(in, out, 30, "memory.triggers", "{}");
            assertEquals(-32001, MinimalJson.getInt(MinimalJson.getObject(trigErr, "error"), "code", 0));
            Map<String, Object> actErr = rpc(in, out, 31, "memory.actions", "{\"unitType\":\"tank\"}");
            assertEquals(-32001, MinimalJson.getInt(MinimalJson.getObject(actErr, "error"), "code", 0));
            Map<String, Object> unitsDetErr = rpc(in, out, 32, "memory.units", "{\"includeDetails\":true}");
            assertEquals(-32001, MinimalJson.getInt(MinimalJson.getObject(unitsDetErr, "error"), "code", 0));
            Map<String, Object> mapIntelErr = rpc(in, out, 33, "memory.map", "{\"includeIntel\":true}");
            assertEquals(-32001, MinimalJson.getInt(MinimalJson.getObject(mapIntelErr, "error"), "code", 0));
        } finally {
            keepDraining.set(false);
            drainer.join(2000);
            server.stop();
        }
    }

    @Test
    void findEarliestDiffTickCoversEdgeCases() {
        TasCommand c10 = new TasCommand(10, 0, 0, null, new long[]{1L}, null, TasWaypoint.move(1f, 2f),
                null, null, null, -1L, null, null, null, false, false, false, false, false, (short) 0, false, 0f, 0f, 0);
        TasCommand c50 = new TasCommand(50, 0, 0, null, new long[]{1L}, null, TasWaypoint.move(3f, 4f),
                null, null, null, -1L, null, null, null, false, false, false, false, false, (short) 0, false, 0f, 0f, 0);
        TasCommand c80 = new TasCommand(80, 0, 0, null, new long[]{1L}, null, TasWaypoint.move(5f, 6f),
                null, null, null, -1L, null, null, null, false, false, false, false, false, (short) 0, false, 0f, 0f, 0);
        TasCommand c80Alt = new TasCommand(80, 0, 0, null, new long[]{1L}, null, TasWaypoint.move(9f, 6f),
                null, null, null, -1L, null, null, null, false, false, false, false, false, (short) 0, false, 0f, 0f, 0);

        // Empty vs empty -> -1
        assertEquals(-1, TasMovie.findEarliestDiffTick(Collections.emptyList(), Collections.emptyList()));
        // Empty vs non-empty -> tick of first added command
        assertEquals(50, TasMovie.findEarliestDiffTick(Collections.emptyList(), Collections.singletonList(c50)));
        // Non-empty vs empty -> tick of first removed command
        assertEquals(10, TasMovie.findEarliestDiffTick(java.util.Arrays.asList(c10, c50), Collections.emptyList()));
        // Appended tail command -> tick of appended command
        assertEquals(80, TasMovie.findEarliestDiffTick(java.util.Arrays.asList(c10, c50), java.util.Arrays.asList(c10, c50, c80)));
        // Moved command earlier (T80 -> T50) -> min(80, 50) = 50
        assertEquals(50, TasMovie.findEarliestDiffTick(java.util.Arrays.asList(c10, c80), java.util.Arrays.asList(c10, c50)));
        // Modified payload at T80 -> 80
        assertEquals(80, TasMovie.findEarliestDiffTick(java.util.Arrays.asList(c10, c80), java.util.Arrays.asList(c10, c80Alt)));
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
}
