package rwtas.bridge;

import rwtas.core.TasLogger;
import rwtas.determinism.TasRng;
import rwtas.savestate.SavestateSidecar;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Package-internal bridge for in-RAM {@code GameSaver} serialization/deserialization and
 * full {@link SavestateSidecar} capture/restoration (engine, mission, units, spatial hash,
 * fog refresh timer, projectiles, and trees).
 */
final class SidecarBridge {

    private SidecarBridge() {
    }

    static byte[] captureInMemorySaveBytes(Object engine, boolean canonicalizeCamera) {
        try {
            Object saver = RwHandles.gameSaverField.get(engine);
            if (saver == null) {
                return new byte[0];
            }
            Object outStream = RwHandles.outStreamCtor.newInstance();
            if (!canonicalizeCamera) {
                RwHandles.saverWriteStreamMethod.invoke(saver, outStream);
                return (byte[]) RwHandles.outStreamToBytesMethod.invoke(outStream);
            }
            float savedCamX = RwHandles.cameraXField.getFloat(engine);
            float savedCamY = RwHandles.cameraYField.getFloat(engine);
            float savedZoom = RwHandles.cameraZoomField.getFloat(engine);
            float halfW = RwHandles.cameraHalfWField.getFloat(engine);
            float halfH = RwHandles.cameraHalfHField.getFloat(engine);
            try {
                RwHandles.cameraXField.setFloat(engine, -halfW);
                RwHandles.cameraYField.setFloat(engine, -halfH);
                RwHandles.cameraZoomField.setFloat(engine, 1.0f);
                RwHandles.saverWriteStreamMethod.invoke(saver, outStream);
                return (byte[]) RwHandles.outStreamToBytesMethod.invoke(outStream);
            } finally {
                RwHandles.cameraXField.setFloat(engine, savedCamX);
                RwHandles.cameraYField.setFloat(engine, savedCamY);
                RwHandles.cameraZoomField.setFloat(engine, savedZoom);
            }
        } catch (Throwable t) {
            TasLogger.error("Failed to capture in-memory GameSaver snapshot", t);
            return new byte[0];
        }
    }

    static boolean loadInMemorySaveBytes(Object engine, byte[] saveBytes) {
        if (engine == null || saveBytes == null || saveBytes.length == 0) {
            return false;
        }
        try {
            Object saver = RwHandles.gameSaverField.get(engine);
            if (saver == null) {
                return false;
            }
            Object inStream = RwHandles.inStreamBytesCtor.newInstance((Object) saveBytes);
            Object ok = RwHandles.saverReadStreamMethod.invoke(saver, inStream, Boolean.FALSE, Boolean.TRUE, Boolean.TRUE);
            return Boolean.TRUE.equals(ok);
        } catch (Throwable t) {
            TasLogger.error("Failed to restore in-memory GameSaver snapshot", t);
            return false;
        }
    }

    static String capturePlainTextSave(Object engine) {
        try {
            Object saver = RwHandles.gameSaverField.get(engine);
            if (saver == null) {
                return "";
            }
            Object debugOut = RwHandles.debugOutStreamCtor.newInstance();
            RwHandles.saverWriteStreamMethod.invoke(saver, debugOut);
            Object result = RwHandles.outStreamToStringMethod.invoke(debugOut);
            return result != null ? result.toString() : "";
        } catch (Throwable t) {
            TasLogger.error("Failed to capture plain-text GameSaver dump", t);
            return "";
        }
    }

    static SavestateSidecar captureSidecar(Object engine, TasRng rng) {
        try {
            int tick = RwHandles.tickField.getInt(engine);
            int igtMs = RwHandles.igtMsField.getInt(engine);
            int globalSeed = RwHandles.globalSeedField.getInt(engine);
            long rngState = rng != null ? rng.getState() : 0L;
            long rngCalls = rng != null ? rng.getCallCount() : 0L;
            int corpseCounter = RwHandles.corpseCounterField.getInt(engine);
            float stepAccum = RwHandles.stepAccumField.getFloat(engine);
            float tickScale = RwHandles.tickScaleField.getFloat(engine);
            float lastTickDelta = RwHandles.lastTickDeltaField.getFloat(engine);
            float stepRate = EngineBridge.getLockstepDt(engine);
            boolean victory = RwHandles.victoryField.getBoolean(engine);
            boolean defeat = RwHandles.defeatField.getBoolean(engine);
            boolean modalOpen = RwHandles.isModalOpenField.getBoolean(engine);

            Object mission = RwHandles.missionEngineField.get(engine);
            boolean hasMission = (mission != null);
            int missionTrigger = 0;
            int missionVictory = 0;
            boolean missionBriefing = false;
            float missionCamCooldown = 0.0f;
            if (hasMission) {
                missionTrigger = RwHandles.missionTriggerTimeField.getInt(mission);
                missionVictory = RwHandles.missionVictoryTimeField.getInt(mission);
                missionBriefing = RwHandles.missionBriefingPendingField.getBoolean(mission);
                missionCamCooldown = RwHandles.missionCameraPanCooldownField.getFloat(mission);
            }

            SavestateSidecar.TeamSnapshot[] teams = TeamAiSidecarBridge.captureTeamSnapshots();
            SavestateSidecar.PathStateSnapshot pathState = PathSidecarBridge.capturePathState(engine);
            SavestateSidecar.UnitAiLinkSnapshot[] unitAiLinks = TeamAiSidecarBridge.captureUnitAiLinks();
            SavestateSidecar.UnitRuntimeSnapshot[] unitRuntimes = captureUnitRuntimes();
            SavestateSidecar.TreeVisualSnapshot[] treeVisuals = captureTreeVisuals();
            byte[][] pendingAiCommands = CommandBridge.capturePendingAiCommandBytes(engine);
            long[] liveUnitOrder = captureLiveUnitOrder();
            SavestateSidecar.GeoCellSnapshot[] geoCells = captureGeoCells(engine);
            int geoMaxTeam = captureGeoMaxTeam(engine);
            float mapFogRefreshTimer = captureMapFogRefreshTimer(engine);
            SavestateSidecar.ProjectileExtraSnapshot[] projectileExtras = captureProjectileExtras();

            return new SavestateSidecar(
                    tick,
                    igtMs,
                    globalSeed,
                    rngState,
                    rngCalls,
                    corpseCounter,
                    stepAccum,
                    tickScale,
                    lastTickDelta,
                    stepRate,
                    victory,
                    defeat,
                    modalOpen,
                    hasMission,
                    missionTrigger,
                    missionVictory,
                    missionBriefing,
                    missionCamCooldown,
                    teams,
                    pathState,
                    unitAiLinks,
                    unitRuntimes,
                    treeVisuals,
                    pendingAiCommands,
                    liveUnitOrder,
                    geoCells,
                    geoMaxTeam,
                    mapFogRefreshTimer,
                    projectileExtras);
        } catch (Throwable t) {
            TasLogger.error("Failed to capture SavestateSidecar", t);
            return null;
        }
    }

    static boolean restoreSidecar(Object engine, SavestateSidecar sidecar, TasRng rng) {
        if (engine == null || sidecar == null) {
            return false;
        }
        try {
            RwHandles.tickField.setInt(engine, sidecar.tick);
            RwHandles.igtMsField.setInt(engine, sidecar.igtMs);
            EngineBridge.setGlobalSeed(engine, sidecar.globalSeed);
            if (rng != null) {
                rng.restore(sidecar.tasRngState, sidecar.tasRngCallCount);
            }

            RwHandles.corpseCounterField.setInt(engine, sidecar.corpseCounter);
            RwHandles.stepAccumField.setFloat(engine, 0.0f);
            RwHandles.tickScaleField.setFloat(engine, sidecar.tickScale);
            RwHandles.lastTickDeltaField.setFloat(engine, sidecar.lastTickDelta);
            RwHandles.speedScaleField.setFloat(engine, 1.0f);

            Object net = RwHandles.netEngineField.get(engine);
            if (net != null) {
                float currentRate = ((Float) RwHandles.netStepRateMethod.invoke(net)).floatValue();
                if (currentRate != sidecar.stepRate) {
                    RwHandles.netSetStepRateMethod.invoke(net, Float.valueOf(sidecar.stepRate), "rwtas-load");
                }
            }

            RwHandles.victoryField.setBoolean(engine, sidecar.victory);
            RwHandles.defeatField.setBoolean(engine, sidecar.defeat);
            RwHandles.isModalOpenField.setBoolean(engine, sidecar.modalOpen);

            Object mission = RwHandles.missionEngineField.get(engine);
            if (mission != null && sidecar.hasMissionEngine) {
                RwHandles.missionTriggerTimeField.setInt(mission, sidecar.missionTriggerTime);
                RwHandles.missionVictoryTimeField.setInt(mission, sidecar.missionVictoryTime);
                RwHandles.missionBriefingPendingField.setBoolean(mission, sidecar.missionBriefingPending);
                RwHandles.missionCameraPanCooldownField.setFloat(mission, sidecar.missionCameraPanCooldown);
            }

            Map<Long, Object> objectsById = indexAllGameObjects();
            restoreLiveUnitOrder(sidecar.liveUnitOrder, objectsById);
            restoreGeoIndex(engine, sidecar.geoCells, sidecar.geoMaxTeam, objectsById);
            restoreMapFogRefreshTimer(engine, sidecar.mapFogRefreshTimer);
            restoreProjectileExtras(sidecar.projectileExtras, objectsById);
            Map<Long, Object> baseZonesByKey = new HashMap<Long, Object>();
            List<Object> restoredBaseZones = new ArrayList<Object>();
            List<Object> restoredAiTeams = new ArrayList<Object>();
            TeamAiSidecarBridge.restoreTeamSnapshots(
                    sidecar.teams, objectsById, baseZonesByKey, restoredBaseZones, restoredAiTeams);
            TeamAiSidecarBridge.restoreUnitAiLinks(sidecar.unitAiLinks, baseZonesByKey);
            for (Object baseZone : restoredBaseZones) {
                RwHandles.aiBaseRefreshCacheMethod.invoke(baseZone);
            }
            for (Object aiTeam : restoredAiTeams) {
                RwHandles.aiRefreshCountsMethod.invoke(aiTeam);
            }
            restoreUnitRuntimes(sidecar.unitRuntimes, objectsById);
            restoreTreeVisuals(sidecar.treeVisuals, objectsById);

            PathSidecarBridge.enforceSynchronousPathfinding(engine);
            PathSidecarBridge.restorePathState(engine, sidecar.pathState);
            CommandBridge.restorePendingAiCommandBytes(engine, sidecar.pendingAiCommands);
            return true;
        } catch (Throwable t) {
            TasLogger.error("Failed to restore SavestateSidecar", t);
            return false;
        }
    }

    private static Map<Long, Object> indexAllGameObjects() throws Throwable {
        Map<Long, Object> map = new HashMap<Long, Object>();
        Object allObj = RwHandles.gameObjectAllListField.get(null);
        if (allObj instanceof List) {
            List<?> allList = (List<?>) allObj;
            int n = allList.size();
            for (int i = 0; i < n; i++) {
                Object obj = allList.get(i);
                if (obj != null) {
                    map.put(Long.valueOf(RwHandles.gameObjectIdField.getLong(obj)), obj);
                }
            }
        }
        return map;
    }

    private static long[] captureLiveUnitOrder() throws Throwable {
        Object liveObj = RwHandles.unitLiveListField.get(null);
        if (!(liveObj instanceof List)) {
            return new long[0];
        }
        List<?> liveList = (List<?>) liveObj;
        int n = liveList.size();
        long[] ids = new long[n];
        for (int i = 0; i < n; i++) {
            Object u = liveList.get(i);
            ids[i] = (u != null) ? RwHandles.gameObjectIdField.getLong(u) : -1L;
        }
        return ids;
    }

    private static void restoreLiveUnitOrder(long[] liveUnitOrder, Map<Long, Object> objectsById) throws Throwable {
        if (liveUnitOrder == null || liveUnitOrder.length == 0 || RwHandles.unitListAddMethod == null) {
            return;
        }
        Object liveObj = RwHandles.unitLiveListField.get(null);
        if (!(liveObj instanceof List)) {
            return;
        }
        List<?> liveList = (List<?>) liveObj;
        List<Object> existing = new ArrayList<Object>(liveList.size());
        for (int i = 0; i < liveList.size(); i++) {
            Object u = liveList.get(i);
            if (u != null) {
                existing.add(u);
            }
        }
        liveList.clear();
        Set<Long> addedIds = new HashSet<Long>(liveUnitOrder.length * 2);
        for (long id : liveUnitOrder) {
            if (id < 0L) {
                continue;
            }
            Object u = objectsById.get(Long.valueOf(id));
            if (u != null && RwHandles.unitClass.isInstance(u)) {
                RwHandles.unitListAddMethod.invoke(liveObj, u);
                addedIds.add(Long.valueOf(id));
            }
        }
        for (Object u : existing) {
            long id = RwHandles.gameObjectIdField.getLong(u);
            if (!addedIds.contains(Long.valueOf(id)) && RwHandles.unitClass.isInstance(u)) {
                RwHandles.unitListAddMethod.invoke(liveObj, u);
                addedIds.add(Long.valueOf(id));
            }
        }
    }

    private static int captureGeoMaxTeam(Object engine) throws Throwable {
        Object geoIndex = RwHandles.unitGeoIndexField.get(engine);
        return geoIndex != null ? RwHandles.geoIndexMaxTeamField.getInt(geoIndex) : 0;
    }

    private static SavestateSidecar.GeoCellSnapshot[] captureGeoCells(Object engine) throws Throwable {
        Object geoIndex = RwHandles.unitGeoIndexField.get(engine);
        if (geoIndex == null) {
            return new SavestateSidecar.GeoCellSnapshot[0];
        }
        Object gridObj = RwHandles.geoIndexGridField.get(geoIndex);
        if (gridObj == null) {
            return new SavestateSidecar.GeoCellSnapshot[0];
        }
        int rows = Array.getLength(gridObj);
        List<SavestateSidecar.GeoCellSnapshot> cells = new ArrayList<SavestateSidecar.GeoCellSnapshot>();
        for (int x = 0; x < rows; x++) {
            Object colObj = Array.get(gridObj, x);
            if (colObj == null) {
                continue;
            }
            int cols = Array.getLength(colObj);
            for (int y = 0; y < cols; y++) {
                SavestateSidecar.GeoCellSnapshot snap = captureGeoCell(Array.get(colObj, y), x, y);
                if (snap != null) {
                    cells.add(snap);
                }
            }
        }
        return cells.toArray(new SavestateSidecar.GeoCellSnapshot[cells.size()]);
    }

    private static SavestateSidecar.GeoCellSnapshot captureGeoCell(Object cell, int x, int y) throws Throwable {
        if (cell == null) {
            return null;
        }
        Object allBucket = RwHandles.geoCellAllField.get(cell);
        if (allBucket == null) {
            return null;
        }
        int size = RwHandles.geoBucketSizeField.getInt(allBucket);
        float maxRadius = RwHandles.geoCellMaxRadiusField.getFloat(cell);
        if (size <= 0 && maxRadius == 0.0f) {
            return null;
        }
        Object arr = RwHandles.geoBucketArrayField.get(allBucket);
        long[] ids = new long[size];
        for (int i = 0; i < size; i++) {
            Object u = (arr != null && i < Array.getLength(arr)) ? Array.get(arr, i) : null;
            ids[i] = (u != null) ? RwHandles.gameObjectIdField.getLong(u) : -1L;
        }
        return new SavestateSidecar.GeoCellSnapshot((short) ((x << 5) | (y & 31)), maxRadius, ids);
    }

    private static void restoreGeoIndex(
            Object engine,
            SavestateSidecar.GeoCellSnapshot[] geoCells,
            int geoMaxTeam,
            Map<Long, Object> objectsById) throws Throwable {
        if (geoCells == null || geoCells.length == 0) {
            return;
        }
        Object geoIndex = RwHandles.unitGeoIndexField.get(engine);
        if (geoIndex == null) {
            return;
        }
        Object gridObj = RwHandles.geoIndexGridField.get(geoIndex);
        if (gridObj == null) {
            return;
        }
        int rows = Array.getLength(gridObj);
        for (int x = 0; x < rows; x++) {
            Object colObj = Array.get(gridObj, x);
            if (colObj == null) {
                continue;
            }
            int cols = Array.getLength(colObj);
            for (int y = 0; y < cols; y++) {
                Array.set(colObj, y, RwHandles.geoCellCtor.newInstance());
            }
        }
        resetLiveUnitGeoCoords();
        for (SavestateSidecar.GeoCellSnapshot snap : geoCells) {
            int x = (snap.cellIndex >> 5) & 31;
            int y = snap.cellIndex & 31;
            if (x >= rows) {
                continue;
            }
            Object colObj = Array.get(gridObj, x);
            if (colObj == null || y >= Array.getLength(colObj)) {
                continue;
            }
            Object cell = Array.get(colObj, y);
            for (long uid : snap.unitIds) {
                if (uid < 0L) {
                    continue;
                }
                Object u = objectsById.get(Long.valueOf(uid));
                if (u == null || !RwHandles.unitClass.isInstance(u)) {
                    continue;
                }
                Object team = RwHandles.unitTeamField.get(u);
                int teamId = (team != null) ? RwHandles.teamIdField.getInt(team) : -2;
                RwHandles.unitGeoXField.setInt(u, x);
                RwHandles.unitGeoYField.setInt(u, y);
                RwHandles.unitGeoTeamField.setInt(u, teamId);
                RwHandles.geoCellAddMethod.invoke(cell, u);
            }
            RwHandles.geoCellMaxRadiusField.setFloat(cell, snap.maxRadius);
        }
        RwHandles.geoIndexMaxTeamField.setInt(geoIndex, geoMaxTeam);
    }

    private static void resetLiveUnitGeoCoords() throws Throwable {
        Object liveObj = RwHandles.unitLiveListField.get(null);
        if (!(liveObj instanceof List)) {
            return;
        }
        List<?> liveList = (List<?>) liveObj;
        for (int i = 0; i < liveList.size(); i++) {
            Object u = liveList.get(i);
            if (u != null) {
                RwHandles.unitGeoXField.setInt(u, -1);
                RwHandles.unitGeoYField.setInt(u, -1);
                RwHandles.unitGeoTeamField.setInt(u, -2);
            }
        }
    }

    private static float captureMapFogRefreshTimer(Object engine) throws Throwable {
        Object map = RwHandles.gameMapField.get(engine);
        return (map != null) ? RwHandles.mapFogRefreshTimerField.getFloat(map) : 0.0f;
    }

    private static void restoreMapFogRefreshTimer(Object engine, float timer) throws Throwable {
        Object map = RwHandles.gameMapField.get(engine);
        if (map != null) {
            RwHandles.mapFogRefreshTimerField.setFloat(map, timer);
        }
    }

    private static SavestateSidecar.ProjectileExtraSnapshot[] captureProjectileExtras() throws Throwable {
        Object allObj = RwHandles.gameObjectAllListField.get(null);
        if (!(allObj instanceof List)) {
            return new SavestateSidecar.ProjectileExtraSnapshot[0];
        }
        List<?> allList = (List<?>) allObj;
        List<SavestateSidecar.ProjectileExtraSnapshot> list =
                new ArrayList<SavestateSidecar.ProjectileExtraSnapshot>();
        int n = allList.size();
        for (int i = 0; i < n; i++) {
            Object obj = allList.get(i);
            if (obj == null || !RwHandles.projectileClass.isInstance(obj)) {
                continue;
            }
            float vx = RwHandles.projVelXField.getFloat(obj);
            float vy = RwHandles.projVelYField.getFloat(obj);
            float vz = RwHandles.projVelZField.getFloat(obj);
            float wob = RwHandles.projWobblePhaseField.getFloat(obj);
            if (vx != 0.0f || vy != 0.0f || vz != 0.0f || wob != 0.0f) {
                list.add(new SavestateSidecar.ProjectileExtraSnapshot(
                        RwHandles.gameObjectIdField.getLong(obj), vx, vy, vz, wob));
            }
        }
        return list.toArray(new SavestateSidecar.ProjectileExtraSnapshot[list.size()]);
    }

    private static void restoreProjectileExtras(
            SavestateSidecar.ProjectileExtraSnapshot[] extras,
            Map<Long, Object> objectsById) throws Throwable {
        if (extras == null || extras.length == 0) {
            return;
        }
        for (SavestateSidecar.ProjectileExtraSnapshot snap : extras) {
            Object obj = objectsById.get(Long.valueOf(snap.projId));
            if (obj != null && RwHandles.projectileClass.isInstance(obj)) {
                RwHandles.projVelXField.setFloat(obj, snap.velX);
                RwHandles.projVelYField.setFloat(obj, snap.velY);
                RwHandles.projVelZField.setFloat(obj, snap.velZ);
                RwHandles.projWobblePhaseField.setFloat(obj, snap.wobblePhase);
            }
        }
    }

    private static float captureHoverBobPhase(Object obj) throws Throwable {
        if (RwHandles.hoverExpTankClass.isInstance(obj)) {
            return RwHandles.hoverExpPhaseField.getFloat(obj);
        }
        if (RwHandles.hoverHeavyTankClass.isInstance(obj)) {
            return RwHandles.hoverHeavyPhaseField.getFloat(obj);
        }
        if (RwHandles.hoverTankClass.isInstance(obj)) {
            return RwHandles.hoverTankPhaseField.getFloat(obj);
        }
        if (RwHandles.hoverCraftClass.isInstance(obj)) {
            return RwHandles.hoverCraftPhaseField.getFloat(obj);
        }
        if (RwHandles.airGunshipClass.isInstance(obj)) {
            return RwHandles.airGunshipPhaseField.getFloat(obj);
        }
        if (RwHandles.airAmphibJetClass.isInstance(obj)) {
            return RwHandles.airAmphibJetPhaseField.getFloat(obj);
        }
        return Float.NaN;
    }

    private static void restoreHoverBobPhase(Object obj, float phase) throws Throwable {
        if (RwHandles.hoverExpTankClass.isInstance(obj)) {
            RwHandles.hoverExpPhaseField.setFloat(obj, phase);
        } else if (RwHandles.hoverHeavyTankClass.isInstance(obj)) {
            RwHandles.hoverHeavyPhaseField.setFloat(obj, phase);
        } else if (RwHandles.hoverTankClass.isInstance(obj)) {
            RwHandles.hoverTankPhaseField.setFloat(obj, phase);
        } else if (RwHandles.hoverCraftClass.isInstance(obj)) {
            RwHandles.hoverCraftPhaseField.setFloat(obj, phase);
        } else if (RwHandles.airGunshipClass.isInstance(obj)) {
            RwHandles.airGunshipPhaseField.setFloat(obj, phase);
        } else if (RwHandles.airAmphibJetClass.isInstance(obj)) {
            RwHandles.airAmphibJetPhaseField.setFloat(obj, phase);
        }
    }

    private static SavestateSidecar.UnitRuntimeSnapshot[] captureUnitRuntimes() throws Throwable {
        List<SavestateSidecar.UnitRuntimeSnapshot> list = new ArrayList<SavestateSidecar.UnitRuntimeSnapshot>();
        Object allObj = RwHandles.gameObjectAllListField.get(null);
        if (allObj instanceof List) {
            List<?> allList = (List<?>) allObj;
            int n = allList.size();
            for (int i = 0; i < n; i++) {
                Object obj = allList.get(i);
                if (obj == null || !RwHandles.unitClass.isInstance(obj) || RwHandles.treeClass.isInstance(obj)) {
                    continue;
                }
                list.add(captureSingleUnitRuntime(obj));
            }
        }
        return list.toArray(new SavestateSidecar.UnitRuntimeSnapshot[list.size()]);
    }

    private static SavestateSidecar.UnitRuntimeSnapshot captureSingleUnitRuntime(Object obj) throws Throwable {
        long unitId = RwHandles.gameObjectIdField.getLong(obj);
        boolean sepDirty = RwHandles.unitSeparationDirtyField.getBoolean(obj);
        SavestateSidecar.TurretExtraSnapshot[] turrets = captureTurretExtras(obj);

        boolean isOrderable = RwHandles.orderableUnitClass.isInstance(obj);
        float targetScanTimer = 0.0f;
        float stuckTimer = 0.0f;
        boolean firstTickInit = false;
        boolean neighborActive = false;
        int neighborNextMs = -9999;
        long[] neighborUnitIds = new long[0];
        float[] neighborDists = new float[0];
        long collisionUnitId = -1L;
        int collisionTick = 0;
        int formationGroupId = 0;
        boolean repairActive = false;
        boolean blockedMove = false;
        if (isOrderable) {
            targetScanTimer = RwHandles.unitTargetScanTimerField.getFloat(obj);
            stuckTimer = RwHandles.unitStuckTimerField.getFloat(obj);
            firstTickInit = RwHandles.unitFirstTickInitField.getBoolean(obj);
            neighborActive = RwHandles.unitNeighborActiveField.getBoolean(obj);
            neighborNextMs = RwHandles.unitNeighborNextMsField.getInt(obj);
            Object colUnit = RwHandles.unitCollisionUnitField.get(obj);
            if (colUnit != null) {
                collisionUnitId = RwHandles.gameObjectIdField.getLong(colUnit);
            }
            collisionTick = RwHandles.unitCollisionTickField.getInt(obj);
            formationGroupId = RwHandles.unitFormationGroupField.getInt(obj);
            repairActive = RwHandles.unitRepairActiveField.getBoolean(obj);
            blockedMove = RwHandles.unitBlockedMoveField.getBoolean(obj);
            int nbCount = RwHandles.unitNeighborCountField.getByte(obj) & 0xFF;
            Object nbUnitsArr = RwHandles.unitNeighborUnitsField.get(obj);
            float[] nbDistsArr = (float[]) RwHandles.unitNeighborDistsField.get(obj);
            if (nbCount > 0 && nbUnitsArr != null && nbDistsArr != null) {
                int lim = Math.min(nbCount, Math.min(Array.getLength(nbUnitsArr), nbDistsArr.length));
                neighborUnitIds = new long[lim];
                neighborDists = new float[lim];
                for (int j = 0; j < lim; j++) {
                    Object nb = Array.get(nbUnitsArr, j);
                    neighborUnitIds[j] = (nb != null) ? RwHandles.gameObjectIdField.getLong(nb) : -1L;
                    neighborDists[j] = nbDistsArr[j];
                }
            }
        }

        return new SavestateSidecar.UnitRuntimeSnapshot(
                unitId,
                sepDirty,
                turrets,
                isOrderable,
                targetScanTimer,
                stuckTimer,
                firstTickInit,
                neighborActive,
                neighborNextMs,
                neighborUnitIds,
                neighborDists,
                captureHoverBobPhase(obj),
                collisionUnitId,
                collisionTick,
                formationGroupId,
                repairActive,
                blockedMove);
    }

    private static SavestateSidecar.TurretExtraSnapshot[] captureTurretExtras(Object obj) throws Throwable {
        Object turretsArr = RwHandles.unitTurretsField.get(obj);
        if (turretsArr == null) {
            return new SavestateSidecar.TurretExtraSnapshot[0];
        }
        int tLen = Array.getLength(turretsArr);
        SavestateSidecar.TurretExtraSnapshot[] turrets = new SavestateSidecar.TurretExtraSnapshot[tLen];
        for (int t = 0; t < tLen; t++) {
            Object ts = Array.get(turretsArr, t);
            if (ts != null) {
                turrets[t] = new SavestateSidecar.TurretExtraSnapshot(
                        RwHandles.turretIdleAngleField.getFloat(ts),
                        RwHandles.turretFlagGField.getBoolean(ts),
                        RwHandles.turretSweepTimerField.getFloat(ts),
                        RwHandles.turretSweepTargetField.getFloat(ts),
                        RwHandles.turretFlagMField.getBoolean(ts));
            } else {
                turrets[t] = new SavestateSidecar.TurretExtraSnapshot(0.0f, false, 0.0f, 0.0f, false);
            }
        }
        return turrets;
    }

    private static void restoreUnitRuntimes(
            SavestateSidecar.UnitRuntimeSnapshot[] runtimes,
            Map<Long, Object> objectsById) throws Throwable {
        if (runtimes == null || runtimes.length == 0) {
            return;
        }
        for (SavestateSidecar.UnitRuntimeSnapshot snap : runtimes) {
            Object obj = objectsById.get(Long.valueOf(snap.unitId));
            if (obj == null || !RwHandles.unitClass.isInstance(obj)) {
                continue;
            }
            RwHandles.unitSeparationDirtyField.setBoolean(obj, snap.separationDirty);
            restoreTurretExtras(obj, snap.turrets);

            if (!Float.isNaN(snap.hoverBobPhase)) {
                restoreHoverBobPhase(obj, snap.hoverBobPhase);
            }
            if (snap.isOrderable && RwHandles.orderableUnitClass.isInstance(obj)) {
                restoreOrderableUnitRuntime(obj, snap, objectsById);
            }
        }
    }

    private static void restoreTurretExtras(
            Object obj, SavestateSidecar.TurretExtraSnapshot[] turrets) throws Throwable {
        Object turretsArr = RwHandles.unitTurretsField.get(obj);
        if (turretsArr == null || turrets.length == 0) {
            return;
        }
        int lim = Math.min(turrets.length, Array.getLength(turretsArr));
        for (int t = 0; t < lim; t++) {
            Object ts = Array.get(turretsArr, t);
            if (ts != null) {
                SavestateSidecar.TurretExtraSnapshot tSnap = turrets[t];
                RwHandles.turretIdleAngleField.setFloat(ts, tSnap.idleAngle);
                RwHandles.turretFlagGField.setBoolean(ts, tSnap.flagG);
                RwHandles.turretSweepTimerField.setFloat(ts, tSnap.sweepTimer);
                RwHandles.turretSweepTargetField.setFloat(ts, tSnap.sweepTarget);
                RwHandles.turretFlagMField.setBoolean(ts, tSnap.flagM);
            }
        }
    }

    private static void restoreOrderableUnitRuntime(
            Object obj,
            SavestateSidecar.UnitRuntimeSnapshot snap,
            Map<Long, Object> objectsById) throws Throwable {
        RwHandles.unitTargetScanTimerField.setFloat(obj, snap.targetScanTimer);
        RwHandles.unitStuckTimerField.setFloat(obj, snap.stuckTimer);
        RwHandles.unitFirstTickInitField.setBoolean(obj, snap.firstTickInit);
        RwHandles.unitNeighborActiveField.setBoolean(obj, snap.neighborActive);
        RwHandles.unitNeighborNextMsField.setInt(obj, snap.neighborNextMs);
        Object colUnit = snap.collisionUnitId >= 0L ? objectsById.get(Long.valueOf(snap.collisionUnitId)) : null;
        RwHandles.unitCollisionUnitField.set(
                obj, (colUnit != null && RwHandles.unitClass.isInstance(colUnit)) ? colUnit : null);
        RwHandles.unitCollisionTickField.setInt(obj, snap.collisionTick);
        RwHandles.unitFormationGroupField.setInt(obj, snap.formationGroupId);
        RwHandles.unitRepairActiveField.setBoolean(obj, snap.repairActive);
        RwHandles.unitBlockedMoveField.setBoolean(obj, snap.blockedMove);

        Object nbUnitsArr = RwHandles.unitNeighborUnitsField.get(obj);
        float[] nbDistsArr = (float[]) RwHandles.unitNeighborDistsField.get(obj);
        if (snap.neighborUnitIds.length > 0) {
            int cap = Math.max(10, snap.neighborUnitIds.length);
            if (nbUnitsArr == null || Array.getLength(nbUnitsArr) < cap) {
                nbUnitsArr = Array.newInstance(RwHandles.unitClass, cap);
                RwHandles.unitNeighborUnitsField.set(obj, nbUnitsArr);
            }
            if (nbDistsArr == null || nbDistsArr.length < cap) {
                nbDistsArr = new float[cap];
                RwHandles.unitNeighborDistsField.set(obj, nbDistsArr);
            }
        }
        if (nbUnitsArr != null && nbDistsArr != null) {
            int arrLen = Math.min(Array.getLength(nbUnitsArr), nbDistsArr.length);
            int count = Math.min(snap.neighborUnitIds.length, arrLen);
            for (int j = 0; j < count; j++) {
                long nbId = snap.neighborUnitIds[j];
                Object nbObj = nbId >= 0L ? objectsById.get(Long.valueOf(nbId)) : null;
                Array.set(nbUnitsArr, j, (nbObj != null && RwHandles.unitClass.isInstance(nbObj)) ? nbObj : null);
                nbDistsArr[j] = j < snap.neighborDists.length ? snap.neighborDists[j] : 0.0f;
            }
            for (int j = count; j < arrLen; j++) {
                Array.set(nbUnitsArr, j, null);
                nbDistsArr[j] = 0.0f;
            }
            RwHandles.unitNeighborCountField.setByte(obj, (byte) count);
        } else {
            RwHandles.unitNeighborCountField.setByte(obj, (byte) 0);
        }
    }

    private static SavestateSidecar.TreeVisualSnapshot[] captureTreeVisuals() throws Throwable {
        List<SavestateSidecar.TreeVisualSnapshot> list = new ArrayList<SavestateSidecar.TreeVisualSnapshot>();
        Object allObj = RwHandles.gameObjectAllListField.get(null);
        if (allObj instanceof List) {
            List<?> allList = (List<?>) allObj;
            int n = allList.size();
            for (int i = 0; i < n; i++) {
                Object obj = allList.get(i);
                if (obj != null && RwHandles.treeClass.isInstance(obj)) {
                    list.add(new SavestateSidecar.TreeVisualSnapshot(
                            RwHandles.gameObjectIdField.getLong(obj),
                            RwHandles.treeScaleField.getFloat(obj),
                            RwHandles.treeFrameYField.getInt(obj)));
                }
            }
        }
        return list.toArray(new SavestateSidecar.TreeVisualSnapshot[list.size()]);
    }

    private static void restoreTreeVisuals(
            SavestateSidecar.TreeVisualSnapshot[] trees,
            Map<Long, Object> objectsById) throws Throwable {
        if (trees == null || trees.length == 0) {
            return;
        }
        for (SavestateSidecar.TreeVisualSnapshot snap : trees) {
            Object obj = objectsById.get(Long.valueOf(snap.unitId));
            if (obj != null && RwHandles.treeClass.isInstance(obj)) {
                RwHandles.treeScaleField.setFloat(obj, snap.scale);
                RwHandles.treeFrameYField.setInt(obj, snap.frameY);
            }
        }
    }
}
