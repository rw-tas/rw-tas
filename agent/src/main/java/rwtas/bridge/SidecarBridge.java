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
 *
 * <p>Every entry point requires a non-null {@link SingleplayerSessionGuard} issued by
 * {@link EngineBridge#verifySingleplayerSession(Object)} and fails closed immediately if missing.</p>
 */
final class SidecarBridge {

    private SidecarBridge() {
    }

    static byte[] captureInMemorySaveBytes(
            SingleplayerSessionGuard guard, Object engine, boolean canonicalizeCamera) {
        if (guard == null || !guard.isForEngine(engine) || !SidecarHandles.isReady() || !CoreHandles.isReady()) {
            return new byte[0];
        }
        try {
            Object saver = CoreHandles.gameSaverField.get(engine);
            if (saver == null) {
                return new byte[0];
            }
            Object outStream = SidecarHandles.outStreamCtor.newInstance();
            if (!canonicalizeCamera) {
                SidecarHandles.saverWriteStreamMethod.invoke(saver, outStream);
                return (byte[]) SidecarHandles.outStreamToBytesMethod.invoke(outStream);
            }
            float savedCamX = CoreHandles.cameraXField.getFloat(engine);
            float savedCamY = CoreHandles.cameraYField.getFloat(engine);
            float savedZoom = CoreHandles.cameraZoomField.getFloat(engine);
            float halfW = CoreHandles.cameraHalfWField.getFloat(engine);
            float halfH = CoreHandles.cameraHalfHField.getFloat(engine);
            try {
                CoreHandles.cameraXField.setFloat(engine, -halfW);
                CoreHandles.cameraYField.setFloat(engine, -halfH);
                CoreHandles.cameraZoomField.setFloat(engine, 1.0f);
                SidecarHandles.saverWriteStreamMethod.invoke(saver, outStream);
                return (byte[]) SidecarHandles.outStreamToBytesMethod.invoke(outStream);
            } finally {
                CoreHandles.cameraXField.setFloat(engine, savedCamX);
                CoreHandles.cameraYField.setFloat(engine, savedCamY);
                CoreHandles.cameraZoomField.setFloat(engine, savedZoom);
            }
        } catch (Throwable t) {
            TasLogger.error("Failed to capture in-memory GameSaver snapshot", t);
            return new byte[0];
        }
    }

    static boolean loadInMemorySaveBytes(SingleplayerSessionGuard guard, Object engine, byte[] saveBytes) {
        if (guard == null
                || !guard.isForEngine(engine)
                || saveBytes == null
                || saveBytes.length == 0
                || !SidecarHandles.isReady()
                || !CoreHandles.isReady()) {
            return false;
        }
        try {
            Object saver = CoreHandles.gameSaverField.get(engine);
            if (saver == null) {
                return false;
            }
            Object inStream = SidecarHandles.inStreamBytesCtor.newInstance((Object) saveBytes);
            Object ok = SidecarHandles.saverReadStreamMethod.invoke(
                    saver, inStream, Boolean.FALSE, Boolean.TRUE, Boolean.TRUE);
            return Boolean.TRUE.equals(ok);
        } catch (Throwable t) {
            TasLogger.error("Failed to restore in-memory GameSaver snapshot", t);
            return false;
        }
    }

    static String capturePlainTextSave(SingleplayerSessionGuard guard, Object engine) {
        if (guard == null || !guard.isForEngine(engine) || !SidecarHandles.isReady() || !CoreHandles.isReady()) {
            return "";
        }
        try {
            Object saver = CoreHandles.gameSaverField.get(engine);
            if (saver == null) {
                return "";
            }
            Object debugOut = SidecarHandles.debugOutStreamCtor.newInstance();
            SidecarHandles.saverWriteStreamMethod.invoke(saver, debugOut);
            Object result = SidecarHandles.outStreamToStringMethod.invoke(debugOut);
            return result != null ? result.toString() : "";
        } catch (Throwable t) {
            TasLogger.error("Failed to capture plain-text GameSaver dump", t);
            return "";
        }
    }

    static SavestateSidecar captureSidecar(SingleplayerSessionGuard guard, Object engine, TasRng rng) {
        if (guard == null
                || !guard.isForEngine(engine)
                || !SidecarHandles.isReady()
                || !CommandHandles.isReady()
                || !CoreHandles.isReady()) {
            return null;
        }
        try {
            int tick = EngineBridge.getTick(engine);
            int igtMs = CoreHandles.igtMsField.getInt(engine);
            int globalSeed = CoreHandles.globalSeedField.getInt(engine);
            long rngState = rng != null ? rng.getState() : 0L;
            long rngCalls = rng != null ? rng.getCallCount() : 0L;
            int corpseCounter = CoreHandles.corpseCounterField.getInt(engine);
            float stepAccum = CoreHandles.stepAccumField.getFloat(engine);
            float tickScale = CoreHandles.tickScaleField.getFloat(engine);
            float lastTickDelta = CoreHandles.lastTickDeltaField.getFloat(engine);
            float stepRate = EngineBridge.getLockstepDt(engine);
            boolean victory = CoreHandles.victoryField.getBoolean(engine);
            boolean defeat = CoreHandles.defeatField.getBoolean(engine);
            boolean modalOpen = CoreHandles.isModalOpenField.getBoolean(engine);

            Object mission = CoreHandles.missionEngineField.get(engine);
            boolean hasMission = (mission != null);
            int missionTrigger = 0;
            int missionVictory = 0;
            boolean missionBriefing = false;
            float missionCamCooldown = 0.0f;
            if (hasMission) {
                missionTrigger = SidecarHandles.missionTriggerTimeField.getInt(mission);
                missionVictory = SidecarHandles.missionVictoryTimeField.getInt(mission);
                missionBriefing = CoreHandles.missionBriefingPendingField.getBoolean(mission);
                missionCamCooldown = SidecarHandles.missionCameraPanCooldownField.getFloat(mission);
            }

            SavestateSidecar.TeamSnapshot[] teams = TeamAiSidecarBridge.captureTeamSnapshots();
            SavestateSidecar.PathStateSnapshot pathState = PathSidecarBridge.capturePathState(engine);
            SavestateSidecar.UnitAiLinkSnapshot[] unitAiLinks = TeamAiSidecarBridge.captureUnitAiLinks();
            SavestateSidecar.UnitRuntimeSnapshot[] unitRuntimes = captureUnitRuntimes();
            SavestateSidecar.TreeVisualSnapshot[] treeVisuals = captureTreeVisuals();
            byte[][] pendingAiCommands = CommandBridge.capturePendingAiCommandBytes(guard, engine);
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

    static boolean restoreSidecar(
            SingleplayerSessionGuard guard, Object engine, SavestateSidecar sidecar, TasRng rng) {
        if (guard == null
                || !guard.isForEngine(engine)
                || sidecar == null
                || !SidecarHandles.isReady()
                || !CommandHandles.isReady()
                || !CoreHandles.isReady()) {
            return false;
        }
        try {
            CoreHandles.tickField.setInt(engine, sidecar.tick);
            CoreHandles.igtMsField.setInt(engine, sidecar.igtMs);
            EngineBridge.setGlobalSeed(engine, sidecar.globalSeed);
            if (rng != null) {
                rng.restore(sidecar.tasRngState, sidecar.tasRngCallCount);
            }

            CoreHandles.corpseCounterField.setInt(engine, sidecar.corpseCounter);
            CoreHandles.stepAccumField.setFloat(engine, 0.0f);
            CoreHandles.tickScaleField.setFloat(engine, sidecar.tickScale);
            CoreHandles.lastTickDeltaField.setFloat(engine, sidecar.lastTickDelta);
            CoreHandles.speedScaleField.setFloat(engine, 1.0f);

            Object net = CoreHandles.netEngineField.get(engine);
            if (net != null) {
                float currentRate = ((Float) CoreHandles.netStepRateMethod.invoke(net)).floatValue();
                if (currentRate != sidecar.stepRate) {
                    CoreHandles.netSetStepRateMethod.invoke(net, Float.valueOf(sidecar.stepRate), "rwtas-load");
                }
            }

            CoreHandles.victoryField.setBoolean(engine, sidecar.victory);
            CoreHandles.defeatField.setBoolean(engine, sidecar.defeat);
            CoreHandles.isModalOpenField.setBoolean(engine, sidecar.modalOpen);

            Object mission = CoreHandles.missionEngineField.get(engine);
            if (mission != null && sidecar.hasMissionEngine) {
                SidecarHandles.missionTriggerTimeField.setInt(mission, sidecar.missionTriggerTime);
                SidecarHandles.missionVictoryTimeField.setInt(mission, sidecar.missionVictoryTime);
                CoreHandles.missionBriefingPendingField.setBoolean(mission, sidecar.missionBriefingPending);
                SidecarHandles.missionCameraPanCooldownField.setFloat(mission, sidecar.missionCameraPanCooldown);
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
                SidecarHandles.aiBaseRefreshCacheMethod.invoke(baseZone);
            }
            for (Object aiTeam : restoredAiTeams) {
                SidecarHandles.aiRefreshCountsMethod.invoke(aiTeam);
            }
            restoreUnitRuntimes(sidecar.unitRuntimes, objectsById);
            restoreTreeVisuals(sidecar.treeVisuals, objectsById);

            PathSidecarBridge.enforceSynchronousPathfinding(engine);
            PathSidecarBridge.restorePathState(engine, sidecar.pathState);
            CommandBridge.restorePendingAiCommandBytes(guard, engine, sidecar.pendingAiCommands);
            return true;
        } catch (Throwable t) {
            TasLogger.error("Failed to restore SavestateSidecar", t);
            return false;
        }
    }

    private static Map<Long, Object> indexAllGameObjects() throws Throwable {
        Map<Long, Object> map = new HashMap<Long, Object>();
        Object allObj = SidecarHandles.gameObjectAllListField.get(null);
        if (allObj instanceof List) {
            List<?> allList = (List<?>) allObj;
            int n = allList.size();
            for (int i = 0; i < n; i++) {
                Object obj = allList.get(i);
                if (obj != null) {
                    map.put(Long.valueOf(CommandHandles.gameObjectIdField.getLong(obj)), obj);
                }
            }
        }
        return map;
    }

    private static long[] captureLiveUnitOrder() throws Throwable {
        Object liveObj = CommandHandles.unitLiveListField.get(null);
        if (!(liveObj instanceof List)) {
            return new long[0];
        }
        List<?> liveList = (List<?>) liveObj;
        int n = liveList.size();
        long[] ids = new long[n];
        for (int i = 0; i < n; i++) {
            Object u = liveList.get(i);
            ids[i] = (u != null) ? CommandHandles.gameObjectIdField.getLong(u) : -1L;
        }
        return ids;
    }

    private static void restoreLiveUnitOrder(long[] liveUnitOrder, Map<Long, Object> objectsById) throws Throwable {
        if (liveUnitOrder == null || liveUnitOrder.length == 0 || SidecarHandles.unitListAddMethod == null) {
            return;
        }
        Object liveObj = CommandHandles.unitLiveListField.get(null);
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
            if (u != null && CommandHandles.unitClass.isInstance(u)) {
                SidecarHandles.unitListAddMethod.invoke(liveObj, u);
                addedIds.add(Long.valueOf(id));
            }
        }
        for (Object u : existing) {
            long id = CommandHandles.gameObjectIdField.getLong(u);
            if (!addedIds.contains(Long.valueOf(id)) && CommandHandles.unitClass.isInstance(u)) {
                SidecarHandles.unitListAddMethod.invoke(liveObj, u);
                addedIds.add(Long.valueOf(id));
            }
        }
    }

    private static int captureGeoMaxTeam(Object engine) throws Throwable {
        Object geoIndex = CoreHandles.unitGeoIndexField.get(engine);
        return geoIndex != null ? SidecarHandles.geoIndexMaxTeamField.getInt(geoIndex) : 0;
    }

    private static SavestateSidecar.GeoCellSnapshot[] captureGeoCells(Object engine) throws Throwable {
        Object geoIndex = CoreHandles.unitGeoIndexField.get(engine);
        if (geoIndex == null) {
            return new SavestateSidecar.GeoCellSnapshot[0];
        }
        Object gridObj = SidecarHandles.geoIndexGridField.get(geoIndex);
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
        Object allBucket = SidecarHandles.geoCellAllField.get(cell);
        if (allBucket == null) {
            return null;
        }
        int size = SidecarHandles.geoBucketSizeField.getInt(allBucket);
        float maxRadius = SidecarHandles.geoCellMaxRadiusField.getFloat(cell);
        if (size <= 0 && maxRadius == 0.0f) {
            return null;
        }
        Object arr = SidecarHandles.geoBucketArrayField.get(allBucket);
        long[] ids = new long[size];
        for (int i = 0; i < size; i++) {
            Object u = (arr != null && i < Array.getLength(arr)) ? Array.get(arr, i) : null;
            ids[i] = (u != null) ? CommandHandles.gameObjectIdField.getLong(u) : -1L;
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
        Object geoIndex = CoreHandles.unitGeoIndexField.get(engine);
        if (geoIndex == null) {
            return;
        }
        Object gridObj = SidecarHandles.geoIndexGridField.get(geoIndex);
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
                Array.set(colObj, y, SidecarHandles.geoCellCtor.newInstance());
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
                if (u == null || !CommandHandles.unitClass.isInstance(u)) {
                    continue;
                }
                Object team = CommandHandles.unitTeamField.get(u);
                int teamId = (team != null) ? CoreHandles.teamIdField.getInt(team) : -2;
                SidecarHandles.unitGeoXField.setInt(u, x);
                SidecarHandles.unitGeoYField.setInt(u, y);
                SidecarHandles.unitGeoTeamField.setInt(u, teamId);
                SidecarHandles.geoCellAddMethod.invoke(cell, u);
            }
            SidecarHandles.geoCellMaxRadiusField.setFloat(cell, snap.maxRadius);
        }
        SidecarHandles.geoIndexMaxTeamField.setInt(geoIndex, geoMaxTeam);
    }

    private static void resetLiveUnitGeoCoords() throws Throwable {
        Object liveObj = CommandHandles.unitLiveListField.get(null);
        if (!(liveObj instanceof List)) {
            return;
        }
        List<?> liveList = (List<?>) liveObj;
        for (int i = 0; i < liveList.size(); i++) {
            Object u = liveList.get(i);
            if (u != null) {
                SidecarHandles.unitGeoXField.setInt(u, -1);
                SidecarHandles.unitGeoYField.setInt(u, -1);
                SidecarHandles.unitGeoTeamField.setInt(u, -2);
            }
        }
    }

    private static float captureMapFogRefreshTimer(Object engine) throws Throwable {
        Object map = CoreHandles.gameMapField.get(engine);
        return (map != null) ? SidecarHandles.mapFogRefreshTimerField.getFloat(map) : 0.0f;
    }

    private static void restoreMapFogRefreshTimer(Object engine, float timer) throws Throwable {
        Object map = CoreHandles.gameMapField.get(engine);
        if (map != null) {
            SidecarHandles.mapFogRefreshTimerField.setFloat(map, timer);
        }
    }

    private static SavestateSidecar.ProjectileExtraSnapshot[] captureProjectileExtras() throws Throwable {
        Object allObj = SidecarHandles.gameObjectAllListField.get(null);
        if (!(allObj instanceof List)) {
            return new SavestateSidecar.ProjectileExtraSnapshot[0];
        }
        List<?> allList = (List<?>) allObj;
        List<SavestateSidecar.ProjectileExtraSnapshot> list =
                new ArrayList<SavestateSidecar.ProjectileExtraSnapshot>();
        int n = allList.size();
        for (int i = 0; i < n; i++) {
            Object obj = allList.get(i);
            if (obj == null || !SidecarHandles.projectileClass.isInstance(obj)) {
                continue;
            }
            float vx = SidecarHandles.projVelXField.getFloat(obj);
            float vy = SidecarHandles.projVelYField.getFloat(obj);
            float vz = SidecarHandles.projVelZField.getFloat(obj);
            float wob = SidecarHandles.projWobblePhaseField.getFloat(obj);
            if (vx != 0.0f || vy != 0.0f || vz != 0.0f || wob != 0.0f) {
                list.add(new SavestateSidecar.ProjectileExtraSnapshot(
                        CommandHandles.gameObjectIdField.getLong(obj), vx, vy, vz, wob));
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
            if (obj != null && SidecarHandles.projectileClass.isInstance(obj)) {
                SidecarHandles.projVelXField.setFloat(obj, snap.velX);
                SidecarHandles.projVelYField.setFloat(obj, snap.velY);
                SidecarHandles.projVelZField.setFloat(obj, snap.velZ);
                SidecarHandles.projWobblePhaseField.setFloat(obj, snap.wobblePhase);
            }
        }
    }

    private static float captureHoverBobPhase(Object obj) throws Throwable {
        if (SidecarHandles.hoverExpTankClass != null
                && SidecarHandles.hoverExpPhaseField != null
                && SidecarHandles.hoverExpTankClass.isInstance(obj)) {
            return SidecarHandles.hoverExpPhaseField.getFloat(obj);
        }
        if (SidecarHandles.hoverHeavyTankClass != null
                && SidecarHandles.hoverHeavyPhaseField != null
                && SidecarHandles.hoverHeavyTankClass.isInstance(obj)) {
            return SidecarHandles.hoverHeavyPhaseField.getFloat(obj);
        }
        if (SidecarHandles.hoverTankClass != null
                && SidecarHandles.hoverTankPhaseField != null
                && SidecarHandles.hoverTankClass.isInstance(obj)) {
            return SidecarHandles.hoverTankPhaseField.getFloat(obj);
        }
        if (SidecarHandles.hoverCraftClass != null
                && SidecarHandles.hoverCraftPhaseField != null
                && SidecarHandles.hoverCraftClass.isInstance(obj)) {
            return SidecarHandles.hoverCraftPhaseField.getFloat(obj);
        }
        if (SidecarHandles.airGunshipClass != null
                && SidecarHandles.airGunshipPhaseField != null
                && SidecarHandles.airGunshipClass.isInstance(obj)) {
            return SidecarHandles.airGunshipPhaseField.getFloat(obj);
        }
        if (SidecarHandles.airAmphibJetClass != null
                && SidecarHandles.airAmphibJetPhaseField != null
                && SidecarHandles.airAmphibJetClass.isInstance(obj)) {
            return SidecarHandles.airAmphibJetPhaseField.getFloat(obj);
        }
        return Float.NaN;
    }

    private static void restoreHoverBobPhase(Object obj, float phase) throws Throwable {
        if (SidecarHandles.hoverExpTankClass != null
                && SidecarHandles.hoverExpPhaseField != null
                && SidecarHandles.hoverExpTankClass.isInstance(obj)) {
            SidecarHandles.hoverExpPhaseField.setFloat(obj, phase);
        } else if (SidecarHandles.hoverHeavyTankClass != null
                && SidecarHandles.hoverHeavyPhaseField != null
                && SidecarHandles.hoverHeavyTankClass.isInstance(obj)) {
            SidecarHandles.hoverHeavyPhaseField.setFloat(obj, phase);
        } else if (SidecarHandles.hoverTankClass != null
                && SidecarHandles.hoverTankPhaseField != null
                && SidecarHandles.hoverTankClass.isInstance(obj)) {
            SidecarHandles.hoverTankPhaseField.setFloat(obj, phase);
        } else if (SidecarHandles.hoverCraftClass != null
                && SidecarHandles.hoverCraftPhaseField != null
                && SidecarHandles.hoverCraftClass.isInstance(obj)) {
            SidecarHandles.hoverCraftPhaseField.setFloat(obj, phase);
        } else if (SidecarHandles.airGunshipClass != null
                && SidecarHandles.airGunshipPhaseField != null
                && SidecarHandles.airGunshipClass.isInstance(obj)) {
            SidecarHandles.airGunshipPhaseField.setFloat(obj, phase);
        } else if (SidecarHandles.airAmphibJetClass != null
                && SidecarHandles.airAmphibJetPhaseField != null
                && SidecarHandles.airAmphibJetClass.isInstance(obj)) {
            SidecarHandles.airAmphibJetPhaseField.setFloat(obj, phase);
        }
    }

    private static SavestateSidecar.UnitRuntimeSnapshot[] captureUnitRuntimes() throws Throwable {
        List<SavestateSidecar.UnitRuntimeSnapshot> list = new ArrayList<SavestateSidecar.UnitRuntimeSnapshot>();
        Object allObj = SidecarHandles.gameObjectAllListField.get(null);
        if (allObj instanceof List) {
            List<?> allList = (List<?>) allObj;
            int n = allList.size();
            for (int i = 0; i < n; i++) {
                Object obj = allList.get(i);
                if (obj == null
                        || !CommandHandles.unitClass.isInstance(obj)
                        || CommandHandles.treeClass.isInstance(obj)) {
                    continue;
                }
                list.add(captureSingleUnitRuntime(obj));
            }
        }
        return list.toArray(new SavestateSidecar.UnitRuntimeSnapshot[list.size()]);
    }

    private static SavestateSidecar.UnitRuntimeSnapshot captureSingleUnitRuntime(Object obj) throws Throwable {
        long unitId = CommandHandles.gameObjectIdField.getLong(obj);
        boolean sepDirty = SidecarHandles.unitSeparationDirtyField.getBoolean(obj);
        SavestateSidecar.TurretExtraSnapshot[] turrets = captureTurretExtras(obj);

        boolean isOrderable = CommandHandles.orderableUnitClass.isInstance(obj);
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
            targetScanTimer = SidecarHandles.unitTargetScanTimerField.getFloat(obj);
            stuckTimer = SidecarHandles.unitStuckTimerField.getFloat(obj);
            firstTickInit = SidecarHandles.unitFirstTickInitField.getBoolean(obj);
            neighborActive = SidecarHandles.unitNeighborActiveField.getBoolean(obj);
            neighborNextMs = SidecarHandles.unitNeighborNextMsField.getInt(obj);
            Object colUnit = SidecarHandles.unitCollisionUnitField.get(obj);
            if (colUnit != null) {
                collisionUnitId = CommandHandles.gameObjectIdField.getLong(colUnit);
            }
            collisionTick = SidecarHandles.unitCollisionTickField.getInt(obj);
            formationGroupId = SidecarHandles.unitFormationGroupField.getInt(obj);
            repairActive = SidecarHandles.unitRepairActiveField.getBoolean(obj);
            blockedMove = SidecarHandles.unitBlockedMoveField.getBoolean(obj);
            int nbCount = SidecarHandles.unitNeighborCountField.getByte(obj) & 0xFF;
            Object nbUnitsArr = SidecarHandles.unitNeighborUnitsField.get(obj);
            float[] nbDistsArr = (float[]) SidecarHandles.unitNeighborDistsField.get(obj);
            if (nbCount > 0 && nbUnitsArr != null && nbDistsArr != null) {
                int lim = Math.min(nbCount, Math.min(Array.getLength(nbUnitsArr), nbDistsArr.length));
                neighborUnitIds = new long[lim];
                neighborDists = new float[lim];
                for (int j = 0; j < lim; j++) {
                    Object nb = Array.get(nbUnitsArr, j);
                    neighborUnitIds[j] = (nb != null) ? CommandHandles.gameObjectIdField.getLong(nb) : -1L;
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
        Object turretsArr = SidecarHandles.unitTurretsField.get(obj);
        if (turretsArr == null) {
            return new SavestateSidecar.TurretExtraSnapshot[0];
        }
        int tLen = Array.getLength(turretsArr);
        SavestateSidecar.TurretExtraSnapshot[] turrets = new SavestateSidecar.TurretExtraSnapshot[tLen];
        for (int t = 0; t < tLen; t++) {
            Object ts = Array.get(turretsArr, t);
            if (ts != null) {
                turrets[t] = new SavestateSidecar.TurretExtraSnapshot(
                        SidecarHandles.turretIdleAngleField.getFloat(ts),
                        SidecarHandles.turretFlagGField.getBoolean(ts),
                        SidecarHandles.turretSweepTimerField.getFloat(ts),
                        SidecarHandles.turretSweepTargetField.getFloat(ts),
                        SidecarHandles.turretFlagMField.getBoolean(ts));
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
            if (obj == null || !CommandHandles.unitClass.isInstance(obj)) {
                continue;
            }
            SidecarHandles.unitSeparationDirtyField.setBoolean(obj, snap.separationDirty);
            restoreTurretExtras(obj, snap.turrets);

            if (!Float.isNaN(snap.hoverBobPhase)) {
                restoreHoverBobPhase(obj, snap.hoverBobPhase);
            }
            if (snap.isOrderable && CommandHandles.orderableUnitClass.isInstance(obj)) {
                restoreOrderableUnitRuntime(obj, snap, objectsById);
            }
        }
    }

    private static void restoreTurretExtras(
            Object obj, SavestateSidecar.TurretExtraSnapshot[] turrets) throws Throwable {
        Object turretsArr = SidecarHandles.unitTurretsField.get(obj);
        if (turretsArr == null || turrets.length == 0) {
            return;
        }
        int lim = Math.min(turrets.length, Array.getLength(turretsArr));
        for (int t = 0; t < lim; t++) {
            Object ts = Array.get(turretsArr, t);
            if (ts != null) {
                SavestateSidecar.TurretExtraSnapshot tSnap = turrets[t];
                SidecarHandles.turretIdleAngleField.setFloat(ts, tSnap.idleAngle);
                SidecarHandles.turretFlagGField.setBoolean(ts, tSnap.flagG);
                SidecarHandles.turretSweepTimerField.setFloat(ts, tSnap.sweepTimer);
                SidecarHandles.turretSweepTargetField.setFloat(ts, tSnap.sweepTarget);
                SidecarHandles.turretFlagMField.setBoolean(ts, tSnap.flagM);
            }
        }
    }

    private static void restoreOrderableUnitRuntime(
            Object obj,
            SavestateSidecar.UnitRuntimeSnapshot snap,
            Map<Long, Object> objectsById) throws Throwable {
        SidecarHandles.unitTargetScanTimerField.setFloat(obj, snap.targetScanTimer);
        SidecarHandles.unitStuckTimerField.setFloat(obj, snap.stuckTimer);
        SidecarHandles.unitFirstTickInitField.setBoolean(obj, snap.firstTickInit);
        SidecarHandles.unitNeighborActiveField.setBoolean(obj, snap.neighborActive);
        SidecarHandles.unitNeighborNextMsField.setInt(obj, snap.neighborNextMs);
        Object colUnit = snap.collisionUnitId >= 0L ? objectsById.get(Long.valueOf(snap.collisionUnitId)) : null;
        SidecarHandles.unitCollisionUnitField.set(
                obj, (colUnit != null && CommandHandles.unitClass.isInstance(colUnit)) ? colUnit : null);
        SidecarHandles.unitCollisionTickField.setInt(obj, snap.collisionTick);
        SidecarHandles.unitFormationGroupField.setInt(obj, snap.formationGroupId);
        SidecarHandles.unitRepairActiveField.setBoolean(obj, snap.repairActive);
        SidecarHandles.unitBlockedMoveField.setBoolean(obj, snap.blockedMove);

        Object nbUnitsArr = SidecarHandles.unitNeighborUnitsField.get(obj);
        float[] nbDistsArr = (float[]) SidecarHandles.unitNeighborDistsField.get(obj);
        if (snap.neighborUnitIds.length > 0) {
            int cap = Math.max(10, snap.neighborUnitIds.length);
            if (nbUnitsArr == null || Array.getLength(nbUnitsArr) < cap) {
                nbUnitsArr = Array.newInstance(CommandHandles.unitClass, cap);
                SidecarHandles.unitNeighborUnitsField.set(obj, nbUnitsArr);
            }
            if (nbDistsArr == null || nbDistsArr.length < cap) {
                nbDistsArr = new float[cap];
                SidecarHandles.unitNeighborDistsField.set(obj, nbDistsArr);
            }
        }
        if (nbUnitsArr != null && nbDistsArr != null) {
            int arrLen = Math.min(Array.getLength(nbUnitsArr), nbDistsArr.length);
            int count = Math.min(snap.neighborUnitIds.length, arrLen);
            for (int j = 0; j < count; j++) {
                long nbId = snap.neighborUnitIds[j];
                Object nbObj = nbId >= 0L ? objectsById.get(Long.valueOf(nbId)) : null;
                Array.set(
                        nbUnitsArr,
                        j,
                        (nbObj != null && CommandHandles.unitClass.isInstance(nbObj)) ? nbObj : null);
                nbDistsArr[j] = j < snap.neighborDists.length ? snap.neighborDists[j] : 0.0f;
            }
            for (int j = count; j < arrLen; j++) {
                Array.set(nbUnitsArr, j, null);
                nbDistsArr[j] = 0.0f;
            }
            SidecarHandles.unitNeighborCountField.setByte(obj, (byte) count);
        } else {
            SidecarHandles.unitNeighborCountField.setByte(obj, (byte) 0);
        }
    }

    private static SavestateSidecar.TreeVisualSnapshot[] captureTreeVisuals() throws Throwable {
        List<SavestateSidecar.TreeVisualSnapshot> list = new ArrayList<SavestateSidecar.TreeVisualSnapshot>();
        Object allObj = SidecarHandles.gameObjectAllListField.get(null);
        if (allObj instanceof List) {
            List<?> allList = (List<?>) allObj;
            int n = allList.size();
            for (int i = 0; i < n; i++) {
                Object obj = allList.get(i);
                if (obj != null && CommandHandles.treeClass.isInstance(obj)) {
                    list.add(new SavestateSidecar.TreeVisualSnapshot(
                            CommandHandles.gameObjectIdField.getLong(obj),
                            SidecarHandles.treeScaleField.getFloat(obj),
                            SidecarHandles.treeFrameYField.getInt(obj)));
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
            if (obj != null && CommandHandles.treeClass.isInstance(obj)) {
                SidecarHandles.treeScaleField.setFloat(obj, snap.scale);
                SidecarHandles.treeFrameYField.setInt(obj, snap.frameY);
            }
        }
    }
}
