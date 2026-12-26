package rwtas.ipc;

import rwtas.bridge.EngineBridge;
import rwtas.core.TasRuntime;
import rwtas.core.UnitTrailBuffer;
import rwtas.determinism.StateHasher;
import rwtas.movie.MinimalJson;
import rwtas.savestate.SavestateSidecar;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Package-internal handler for read-only {@code memory.*} telemetry and {@code hash.capture}
 * JSON-RPC methods (all strictly gated behind singleplayer match eligibility).
 */
final class MemoryIpcHandler {

    private MemoryIpcHandler() {
    }

    static Object handleMemoryAndHash(
            String method,
            Map<String, Object> params,
            Object engine,
            TasRuntime runtime,
            boolean inMatch) throws TasIpcDispatcher.RpcException {
        if ("memory.units".equals(method)) {
            TasIpcDispatcher.requireInMatch(inMatch);
            Integer team = MinimalJson.getNullableInt(params, "team");
            boolean selectedOnly = MinimalJson.getBoolean(params, "selectedOnly", false);
            boolean excludeTrees = MinimalJson.getBoolean(params, "excludeTrees", false);
            boolean includeDetails = MinimalJson.getBoolean(params, "includeDetails", false);
            int limit = MinimalJson.getInt(params, "limit", 500);
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("tick", Integer.valueOf(EngineBridge.getTick(engine)));
            res.put("units", EngineBridge.captureUnitTelemetry(
                    engine,
                    runtime.getMovieManager().getUnitTracker(),
                    team,
                    selectedOnly,
                    excludeTrees,
                    includeDetails,
                    limit));
            return res;
        }
        if ("memory.teams".equals(method)) {
            TasIpcDispatcher.requireInMatch(inMatch);
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("tick", Integer.valueOf(EngineBridge.getTick(engine)));
            res.put("teams", EngineBridge.captureTeamTelemetry(engine));
            return res;
        }
        if ("memory.map".equals(method)) {
            TasIpcDispatcher.requireInMatch(inMatch);
            int maxDim = MinimalJson.getInt(params, "maxGridDim", 96);
            boolean includeIntel = MinimalJson.getBoolean(params, "includeIntel", false);
            Map<String, Object> res = EngineBridge.captureMapTelemetry(engine, maxDim, includeIntel);
            res.put("tick", Integer.valueOf(EngineBridge.getTick(engine)));
            return res;
        }
        if ("memory.ai".equals(method)) {
            TasIpcDispatcher.requireInMatch(inMatch);
            Integer team = MinimalJson.getNullableInt(params, "team");
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("tick", Integer.valueOf(EngineBridge.getTick(engine)));
            res.put("aiTeams", EngineBridge.captureAiTelemetry(engine, team));
            return res;
        }
        if ("memory.projectiles".equals(method)) {
            TasIpcDispatcher.requireInMatch(inMatch);
            Integer team = MinimalJson.getNullableInt(params, "team");
            int limit = MinimalJson.getInt(params, "limit", 500);
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("tick", Integer.valueOf(EngineBridge.getTick(engine)));
            res.put("projectiles", EngineBridge.captureProjectileTelemetry(engine, team, limit));
            return res;
        }
        if ("memory.triggers".equals(method)) {
            TasIpcDispatcher.requireInMatch(inMatch);
            Map<String, Object> trigData = EngineBridge.captureTriggerTelemetry(engine);
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("tick", Integer.valueOf(EngineBridge.getTick(engine)));
            res.putAll(trigData);
            return res;
        }
        if ("memory.actions".equals(method)) {
            TasIpcDispatcher.requireInMatch(inMatch);
            Long unitId = MinimalJson.getNullableLong(params, "unitId");
            String unitType = MinimalJson.getString(params, "unitType", null);
            Integer team = MinimalJson.getNullableInt(params, "team");
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("tick", Integer.valueOf(EngineBridge.getTick(engine)));
            res.put("unitTypes", EngineBridge.captureActionCatalog(engine, unitId, unitType, team));
            return res;
        }
        if ("memory.trails".equals(method)) {
            TasIpcDispatcher.requireInMatch(inMatch);
            return handleMemoryTrails(params, engine, runtime);
        }
        if ("hash.capture".equals(method)) {
            TasIpcDispatcher.requireInMatch(inMatch);
            return handleHashCapture(params, engine, runtime);
        }
        throw new TasIpcDispatcher.RpcException(-32601, "Method not found: " + method);
    }

    private static Map<String, Object> handleMemoryTrails(
            Map<String, Object> params, Object engine, TasRuntime runtime) {
        UnitTrailBuffer trails = runtime.getUnitTrailBuffer();
        if (MinimalJson.getBoolean(params, "clear", false)) {
            trails.clear();
        }
        String scope = MinimalJson.getString(params, "scope", "all");
        int sinceTick = MinimalJson.getInt(params, "sinceTick", 0);
        int maxPts = MinimalJson.getInt(params, "maxPointsPerUnit", 200);
        int maxEvs = MinimalJson.getInt(params, "maxEvents", 300);
        boolean includeEvents = MinimalJson.getBoolean(params, "includeEvents", true);
        Set<Long> explicitIds = null;
        List<Object> rawIds = MinimalJson.getArray(params, "unitIds");
        if (rawIds != null && !rawIds.isEmpty()) {
            explicitIds = new HashSet<Long>();
            for (int i = 0; i < rawIds.size(); i++) {
                Object item = rawIds.get(i);
                if (item instanceof Number) {
                    explicitIds.add(Long.valueOf(((Number) item).longValue()));
                }
            }
        }
        int curTick = EngineBridge.getTick(engine);
        int playerTeam = EngineBridge.getPlayerTeamId(engine);
        Set<Long> selectedIds = EngineBridge.getSelectedUnitIds(engine);
        return trails.buildTelemetryMap(
                curTick,
                scope,
                explicitIds,
                playerTeam,
                selectedIds,
                runtime.getMovieManager().getUnitTracker(),
                sinceTick,
                maxPts,
                maxEvs,
                includeEvents);
    }

    private static Map<String, Object> handleHashCapture(
            Map<String, Object> params, Object engine, TasRuntime runtime) {
        StateHasher.Snapshot snap = StateHasher.capture(engine, runtime.getTasRng());
        runtime.setLastSnapshot(snap);
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("tick", Integer.valueOf(snap.tick));
        res.put("igtMs", Integer.valueOf(snap.igtMs));
        res.put("globalSeed", Integer.valueOf(snap.globalSeed));
        res.put("corpseCounter", Integer.valueOf(snap.corpseCounter));
        res.put("saveBytes", Integer.valueOf(snap.saveByteCount));
        res.put("saveSha256", snap.saveSha256);
        res.put("combinedSha256", snap.combinedSha256);
        res.put("replayChecksum", Long.valueOf(snap.replayChecksum));
        res.put("rngState", Long.toHexString(snap.rngState));
        res.put("rngCalls", Long.valueOf(snap.rngCalls));
        if (MinimalJson.getBoolean(params, "includeDump", false)) {
            res.put("plainTextDump", EngineBridge.capturePlainTextSave(engine));
        }
        if (MinimalJson.getBoolean(params, "includeSidecar", false)) {
            SavestateSidecar sidecar = EngineBridge.captureSidecar(engine, runtime.getTasRng());
            if (sidecar != null) {
                res.put("sidecarSummary", sidecar.toSummaryString());
                res.put("sidecar", sidecar.toTelemetryMap());
            }
        }
        return res;
    }
}
