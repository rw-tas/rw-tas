package rwtas.bridge;

import rwtas.core.TasLogger;
import rwtas.core.UnitTrailBuffer;
import rwtas.movie.MovieHeader;
import rwtas.movie.TasCommand;
import rwtas.movie.UnitTracker;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Package-internal read-only Memory Watch telemetry bridge for live units and teams.
 * MUST only be invoked on the main Slick2D thread with a valid {@link SingleplayerSessionGuard}.
 * Never mutates engine state.
 */
final class TelemetryBridge {

    private TelemetryBridge() {
    }

    static final class FogContext {
        final Object playerTeam;
        final int playerTeamId;
        final int playerAlliance;
        final boolean fogEnabled;
        final byte[][] fogGrid;
        final float tileWidth;
        final float tileHeight;
        final float invTileW;
        final float invTileH;
        final int tilesX;
        final int tilesY;

        FogContext(
                Object playerTeam,
                int playerTeamId,
                int playerAlliance,
                boolean fogEnabled,
                byte[][] fogGrid,
                float tileWidth,
                float tileHeight,
                float invTileW,
                float invTileH,
                int tilesX,
                int tilesY) {
            this.playerTeam = playerTeam;
            this.playerTeamId = playerTeamId;
            this.playerAlliance = playerAlliance;
            this.fogEnabled = fogEnabled;
            this.fogGrid = fogGrid;
            this.tileWidth = tileWidth;
            this.tileHeight = tileHeight;
            this.invTileW = invTileW;
            this.invTileH = invTileH;
            this.tilesX = tilesX;
            this.tilesY = tilesY;
        }
    }

    static FogContext captureFogContext(Object engine) throws Throwable {
        Object playerTeam = CoreHandles.playerTeamField.get(engine);
        int playerTeamId = playerTeam != null ? CoreHandles.teamIdField.getInt(playerTeam) : 0;
        int playerAlliance = playerTeam != null
                ? TelemetryHandles.teamAllianceGroupField.getInt(playerTeam)
                : playerTeamId;
        Object fogObj = playerTeam != null ? TelemetryHandles.teamFogGridField.get(playerTeam) : null;
        byte[][] fogGrid = (fogObj instanceof byte[][]) ? (byte[][]) fogObj : null;

        boolean fogEnabled = false;
        float tileW = 20.0f;
        float tileH = 20.0f;
        float invTileW = 1.0f / 20.0f;
        float invTileH = 1.0f / 20.0f;
        int tilesX = 0;
        int tilesY = 0;
        Object gameMap = CoreHandles.gameMapField.get(engine);
        if (gameMap != null) {
            fogEnabled = TelemetryHandles.mapFogEnabledField.getBoolean(gameMap);
            int tw = TelemetryHandles.mapTileWidthField.getInt(gameMap);
            int th = TelemetryHandles.mapTileHeightField.getInt(gameMap);
            tileW = tw > 0 ? (float) tw : 20.0f;
            tileH = th > 0 ? (float) th : 20.0f;
            float rVal = TelemetryHandles.mapInvTileWidthField.getFloat(gameMap);
            float sVal = TelemetryHandles.mapInvTileHeightField.getFloat(gameMap);
            invTileW = rVal > 0.0f ? rVal : (1.0f / tileW);
            invTileH = sVal > 0.0f ? sVal : (1.0f / tileH);
            tilesX = Math.max(0, TelemetryHandles.mapWidthTilesField.getInt(gameMap));
            tilesY = Math.max(0, TelemetryHandles.mapHeightTilesField.getInt(gameMap));
        }
        return new FogContext(
                playerTeam,
                playerTeamId,
                playerAlliance,
                fogEnabled,
                fogGrid,
                tileW,
                tileH,
                invTileW,
                invTileH,
                tilesX,
                tilesY);
    }

    /**
     * Strictly read-only fog-of-war visibility check mirroring RW's {@code Unit.d(Team)}
     * without mutating {@code GameMap}'s scratch tile fields.
     */
    static boolean isUnitFogVisibleReadOnly(
            Object unit,
            Object unitTeam,
            float worldX,
            float worldY,
            FogContext fog) throws Throwable {
        Object transportParent = TelemetryHandles.unitTransportParentField.get(unit);
        Object attachedParent = TelemetryHandles.unitAttachedParentField.get(unit);
        if (transportParent != null || attachedParent != null) {
            return false;
        }
        if (fog == null || !fog.fogEnabled || fog.fogGrid == null) {
            return true;
        }
        if (unitTeam != null && unitTeam == fog.playerTeam) {
            return true;
        }
        int tx = (int) (worldX * fog.invTileW);
        int ty = (int) (worldY * fog.invTileH);
        if (tx >= 0 && tx < fog.tilesX && ty >= 0 && ty < fog.tilesY
                && tx < fog.fogGrid.length && fog.fogGrid[tx] != null && ty < fog.fogGrid[tx].length) {
            return fog.fogGrid[tx][ty] < 5;
        }
        return true;
    }

    static boolean isEnemyTeam(Object unitTeam, int teamId, FogContext fog) throws Throwable {
        if (unitTeam == null || teamId < 0 || fog == null) {
            return false;
        }
        if (unitTeam == fog.playerTeam || teamId == fog.playerTeamId) {
            return false;
        }
        int unitAlliance = TelemetryHandles.teamAllianceGroupField.getInt(unitTeam);
        return unitAlliance != fog.playerAlliance;
    }

    static List<Map<String, Object>> captureUnitTelemetry(
            SingleplayerSessionGuard guard,
            Object engine,
            UnitTracker tracker,
            Integer teamFilter,
            boolean selectedOnly,
            boolean excludeTrees,
            int limit) {
        return captureUnitTelemetry(guard, engine, tracker, teamFilter, selectedOnly, excludeTrees, false, limit);
    }

    static List<Map<String, Object>> captureUnitTelemetry(
            SingleplayerSessionGuard guard,
            Object engine,
            UnitTracker tracker,
            Integer teamFilter,
            boolean selectedOnly,
            boolean excludeTrees,
            boolean includeDetails,
            int limit) {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        if (guard == null
                || !guard.isForEngine(engine)
                || !TelemetryHandles.isReady()
                || !CommandHandles.isReady()
                || !CoreHandles.isReady()) {
            return result;
        }
        int cap = limit > 0 ? Math.min(limit, 2000) : 500;
        try {
            Object liveObj = CommandHandles.unitLiveListField.get(null);
            if (!(liveObj instanceof Iterable)) {
                return result;
            }
            FogContext fog = captureFogContext(engine);
            boolean sidecarReady = SidecarHandles.isReady();
            boolean intelReady = includeDetails && IntelHandles.isReady();
            for (Object u : (Iterable<?>) liveObj) {
                if (u == null || !CommandHandles.unitClass.isInstance(u)) {
                    continue;
                }
                if (CommandHandles.unitIsDeadField.getBoolean(u)) {
                    continue;
                }
                boolean isTree = CommandHandles.treeClass.isInstance(u);
                if (excludeTrees && isTree) {
                    continue;
                }
                boolean selected = TelemetryHandles.unitSelectedField.getBoolean(u);
                if (selectedOnly && !selected) {
                    continue;
                }
                Object team = CommandHandles.unitTeamField.get(u);
                int teamId = team != null ? CoreHandles.teamIdField.getInt(team) : -1;
                if (teamFilter != null && teamFilter.intValue() != teamId) {
                    continue;
                }
                Map<String, Object> row = buildUnitTelemetryRow(
                        u, team, teamId, selected, isTree, tracker, fog, sidecarReady);
                if (intelReady) {
                    IntelTelemetryBridge.populateUnitDetails(guard, u, fog, row);
                }
                result.add(row);
                if (result.size() >= cap) {
                    break;
                }
            }
        } catch (Throwable t) {
            TasLogger.error("captureUnitTelemetry failed", t);
        }
        return result;
    }

    private static Map<String, Object> buildUnitTelemetryRow(
            Object u,
            Object team,
            int teamId,
            boolean selected,
            boolean isTree,
            UnitTracker tracker,
            FogContext fog,
            boolean sidecarReady) throws Throwable {
        long id = CommandHandles.gameObjectIdField.getLong(u);
        Object uType = CommandHandles.unitGetTypeMethod.invoke(u);
        String typeName = uType != null ? String.valueOf(CommandHandles.unitTypeIdMethod.invoke(uType)) : "unknown";
        String tag = tracker != null ? tracker.getTagForId(id) : null;

        float x = CommandHandles.gameObjectXField.getFloat(u);
        float y = CommandHandles.gameObjectYField.getFloat(u);

        float cooldown = 0.0f;
        float warmup = 0.0f;
        if (sidecarReady) {
            Object turretsObj = SidecarHandles.unitTurretsField.get(u);
            if (turretsObj != null && Array.getLength(turretsObj) > 0) {
                Object t0 = Array.get(turretsObj, 0);
                if (t0 != null) {
                    cooldown = TelemetryHandles.turretReloadTimerField.getFloat(t0);
                    warmup = TelemetryHandles.turretShootDelayField.getFloat(t0);
                }
            }
        }

        boolean canAttack = Boolean.TRUE.equals(TelemetryHandles.unitCanAttackMethod.invoke(u));
        float attackRange = 0.0f;
        float sightRange = 0.0f;
        float targetScanTimer = 0.0f;
        float stuckTimer = 0.0f;
        if (CommandHandles.orderableUnitClass.isInstance(u)) {
            if (sidecarReady) {
                targetScanTimer = SidecarHandles.unitTargetScanTimerField.getFloat(u);
                stuckTimer = SidecarHandles.unitStuckTimerField.getFloat(u);
            }
            if (canAttack) {
                float rawRange = ((Float) TelemetryHandles.orderableAttackRangeMethod.invoke(u)).floatValue();
                attackRange = rawRange > 0.0f ? rawRange : 0.0f;
            }
            int sightTiles = ((Integer) TelemetryHandles.orderableSightTilesMethod.invoke(u)).intValue();
            if (sightTiles > 0) {
                sightRange = sightTiles * (fog != null ? fog.tileWidth : 20.0f);
            }
        }

        boolean fogVisible = isUnitFogVisibleReadOnly(u, team, x, y, fog);
        boolean enemy = isEnemyTeam(team, teamId, fog);

        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("id", Long.valueOf(id));
        row.put("tag", tag != null ? tag : "");
        row.put("type", typeName);
        row.put("team", Integer.valueOf(teamId));
        row.put("x", Float.valueOf(x));
        row.put("y", Float.valueOf(y));
        row.put("hp", Float.valueOf(TelemetryHandles.unitHpField.getFloat(u)));
        row.put("maxHp", Float.valueOf(TelemetryHandles.unitMaxHpField.getFloat(u)));
        row.put("shield", Float.valueOf(TelemetryHandles.unitShieldField.getFloat(u)));
        row.put("maxShield", Float.valueOf(TelemetryHandles.unitMaxShieldField.getFloat(u)));
        row.put("energy", Float.valueOf(TelemetryHandles.unitEnergyField.getFloat(u)));
        row.put("buildProgress", Float.valueOf(TelemetryHandles.unitBuildProgressField.getFloat(u)));
        row.put("selected", Boolean.valueOf(selected));
        row.put("isBuilding", Boolean.valueOf(Boolean.TRUE.equals(CommandHandles.unitIsBuildingMethod.invoke(u))));
        row.put("isTree", Boolean.valueOf(isTree));
        row.put("canAttack", Boolean.valueOf(canAttack));
        row.put("attackRange", Float.valueOf(attackRange));
        row.put("sightRange", Float.valueOf(sightRange));
        row.put("fogVisible", Boolean.valueOf(fogVisible));
        row.put("isEnemy", Boolean.valueOf(enemy));
        row.put("cooldown", Float.valueOf(cooldown));
        row.put("warmup", Float.valueOf(warmup));
        row.put("targetScanTimer", Float.valueOf(targetScanTimer));
        row.put("stuckTimer", Float.valueOf(stuckTimer));
        return row;
    }

    /**
     * Captures lightweight read-only ring metadata for live non-tree units for 60 FPS Slick2D HUD
     * range/sight ring rendering (strictly respecting Fog of War and transport containment).
     */
    static List<EngineBridge.TacticalUnitRing> captureTacticalRingUnits(
            SingleplayerSessionGuard guard, Object engine) {
        List<EngineBridge.TacticalUnitRing> result = new ArrayList<EngineBridge.TacticalUnitRing>();
        if (guard == null
                || !guard.isForEngine(engine)
                || !TelemetryHandles.isReady()
                || !CommandHandles.isReady()
                || !CoreHandles.isReady()) {
            return result;
        }
        try {
            Object liveObj = CommandHandles.unitLiveListField.get(null);
            if (!(liveObj instanceof Iterable)) {
                return result;
            }
            FogContext fog = captureFogContext(engine);
            for (Object u : (Iterable<?>) liveObj) {
                if (u == null
                        || !CommandHandles.orderableUnitClass.isInstance(u)
                        || CommandHandles.unitIsDeadField.getBoolean(u)
                        || CommandHandles.treeClass.isInstance(u)) {
                    continue;
                }
                Object team = CommandHandles.unitTeamField.get(u);
                int teamId = team != null ? CoreHandles.teamIdField.getInt(team) : -1;
                float x = CommandHandles.gameObjectXField.getFloat(u);
                float y = CommandHandles.gameObjectYField.getFloat(u);
                boolean fogVisible = isUnitFogVisibleReadOnly(u, team, x, y, fog);
                boolean enemy = isEnemyTeam(team, teamId, fog);
                boolean selected = TelemetryHandles.unitSelectedField.getBoolean(u);
                boolean canAttack = Boolean.TRUE.equals(TelemetryHandles.unitCanAttackMethod.invoke(u));
                float attackRange = 0.0f;
                if (canAttack) {
                    float raw = ((Float) TelemetryHandles.orderableAttackRangeMethod.invoke(u)).floatValue();
                    if (raw > 0.0f) {
                        attackRange = raw;
                    }
                }
                int sightTiles = ((Integer) TelemetryHandles.orderableSightTilesMethod.invoke(u)).intValue();
                float sightRange = sightTiles > 0 ? (sightTiles * fog.tileWidth) : 0.0f;
                if (attackRange <= 0.0f && sightRange <= 0.0f) {
                    continue;
                }
                result.add(new EngineBridge.TacticalUnitRing(
                        CommandHandles.gameObjectIdField.getLong(u),
                        teamId,
                        teamId == fog.playerTeamId,
                        enemy,
                        teamId < 0,
                        selected,
                        canAttack,
                        attackRange,
                        sightRange,
                        x,
                        y,
                        fogVisible));
            }
        } catch (Throwable t) {
            TasLogger.error("captureTacticalRingUnits failed", t);
        }
        return result;
    }

    /** Captures lightweight live unit samples (excluding trees) for {@link UnitTrailBuffer}. */
    static List<UnitTrailBuffer.UnitSample> captureUnitTrailSamples(
            SingleplayerSessionGuard guard, Object engine) {
        List<UnitTrailBuffer.UnitSample> result = new ArrayList<UnitTrailBuffer.UnitSample>();
        if (guard == null
                || !guard.isForEngine(engine)
                || !TelemetryHandles.isReady()
                || !CommandHandles.isReady()
                || !CoreHandles.isReady()) {
            return result;
        }
        try {
            Object liveObj = CommandHandles.unitLiveListField.get(null);
            if (!(liveObj instanceof Iterable)) {
                return result;
            }
            for (Object u : (Iterable<?>) liveObj) {
                if (u == null
                        || !CommandHandles.unitClass.isInstance(u)
                        || CommandHandles.unitIsDeadField.getBoolean(u)
                        || CommandHandles.treeClass.isInstance(u)) {
                    continue;
                }
                long id = CommandHandles.gameObjectIdField.getLong(u);
                Object team = CommandHandles.unitTeamField.get(u);
                int teamId = team != null ? CoreHandles.teamIdField.getInt(team) : -1;
                Object uType = CommandHandles.unitGetTypeMethod.invoke(u);
                String typeName = uType != null
                        ? String.valueOf(CommandHandles.unitTypeIdMethod.invoke(uType))
                        : "unknown";
                result.add(new UnitTrailBuffer.UnitSample(
                        id,
                        teamId,
                        typeName,
                        CommandHandles.gameObjectXField.getFloat(u),
                        CommandHandles.gameObjectYField.getFloat(u),
                        TelemetryHandles.unitHpField.getFloat(u),
                        TelemetryHandles.unitMaxHpField.getFloat(u),
                        TelemetryHandles.unitSelectedField.getBoolean(u),
                        Boolean.TRUE.equals(CommandHandles.unitIsBuildingMethod.invoke(u))));
            }
        } catch (Throwable t) {
            TasLogger.error("captureUnitTrailSamples failed", t);
        }
        return result;
    }

    /** Returns the set of currently selected live unit IDs (read-only). */
    static Set<Long> getSelectedUnitIds(SingleplayerSessionGuard guard, Object engine) {
        Set<Long> selected = new HashSet<Long>();
        if (guard == null
                || !guard.isForEngine(engine)
                || !TelemetryHandles.isReady()
                || !CommandHandles.isReady()) {
            return selected;
        }
        try {
            Object liveObj = CommandHandles.unitLiveListField.get(null);
            if (!(liveObj instanceof Iterable)) {
                return selected;
            }
            for (Object u : (Iterable<?>) liveObj) {
                if (u == null
                        || !CommandHandles.unitClass.isInstance(u)
                        || CommandHandles.unitIsDeadField.getBoolean(u)) {
                    continue;
                }
                if (TelemetryHandles.unitSelectedField.getBoolean(u)) {
                    selected.add(Long.valueOf(CommandHandles.gameObjectIdField.getLong(u)));
                }
            }
        } catch (Throwable t) {
            TasLogger.error("getSelectedUnitIds failed", t);
        }
        return selected;
    }

    static List<Map<String, Object>> captureTeamTelemetry(SingleplayerSessionGuard guard, Object engine) {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        if (guard == null
                || !guard.isForEngine(engine)
                || !TelemetryHandles.isReady()
                || !CommandHandles.isReady()
                || !CoreHandles.isReady()) {
            return result;
        }
        try {
            int maxSlots = CoreHandles.teamMaxSlotsField.getInt(null);
            int playerTeamId = EngineBridge.getPlayerTeamId(engine);
            Map<Integer, Integer> liveUnitCounts = countLiveUnitsByTeam();
            boolean sidecarReady = SidecarHandles.isReady();

            for (int i = 0; i < maxSlots; i++) {
                Object team = CoreHandles.teamGetByIdMethod.invoke(null, Integer.valueOf(i));
                if (team == null) {
                    continue;
                }
                int tid = CoreHandles.teamIdField.getInt(team);
                Integer countObj = liveUnitCounts.get(Integer.valueOf(tid));
                int unitCount = countObj != null ? countObj.intValue() : 0;

                Map<String, Object> row = new LinkedHashMap<String, Object>();
                row.put("teamId", Integer.valueOf(tid));
                row.put("isPlayer", Boolean.valueOf(tid == playerTeamId));
                row.put("isAi", Boolean.valueOf(CommandHandles.teamIsAiField.getBoolean(team)));
                row.put("credits", Double.valueOf(
                        sidecarReady ? SidecarHandles.teamCreditsField.getDouble(team) : 0.0));
                row.put("creditsPrev", Double.valueOf(
                        sidecarReady ? SidecarHandles.teamCreditsPrevField.getDouble(team) : 0.0));
                row.put("unitCount", Integer.valueOf(unitCount));
                row.put("peakUnits", Integer.valueOf(
                        sidecarReady ? SidecarHandles.teamPeakUnitsField.getInt(team) : unitCount));
                row.put("aiDifficulty", Integer.valueOf(
                        sidecarReady ? SidecarHandles.teamAiDifficultyField.getInt(team) : 0));
                if (sidecarReady && SidecarHandles.aiControllerClass.isInstance(team)) {
                    row.put("aiBaseAccum", Float.valueOf(SidecarHandles.aiBaseAccumField.getFloat(team)));
                    row.put("aiStratCooldown", Float.valueOf(SidecarHandles.aiStratCooldownField.getFloat(team)));
                    row.put("aiStartDelay", Float.valueOf(SidecarHandles.aiStartDelayField.getFloat(team)));
                    row.put("aiDefeated", Boolean.valueOf(SidecarHandles.aiDefeatedField.getBoolean(team)));
                }
                result.add(row);
            }
        } catch (Throwable t) {
            TasLogger.error("captureTeamTelemetry failed", t);
        }
        return result;
    }

    private static Map<Integer, Integer> countLiveUnitsByTeam() throws Throwable {
        Map<Integer, Integer> liveUnitCounts = new HashMap<Integer, Integer>();
        Object liveObj = CommandHandles.unitLiveListField.get(null);
        if (!(liveObj instanceof Iterable)) {
            return liveUnitCounts;
        }
        for (Object u : (Iterable<?>) liveObj) {
            if (u == null || !CommandHandles.unitClass.isInstance(u) || CommandHandles.unitIsDeadField.getBoolean(u)) {
                continue;
            }
            Object t = CommandHandles.unitTeamField.get(u);
            if (t != null) {
                Integer tid = Integer.valueOf(CoreHandles.teamIdField.getInt(t));
                Integer prev = liveUnitCounts.get(tid);
                liveUnitCounts.put(tid, Integer.valueOf(prev == null ? 1 : prev.intValue() + 1));
            }
        }
        return liveUnitCounts;
    }

    /**
     * Captures read-only map bounds, camera viewport, and a compact downsampled terrain passability grid
     * from {@code GameMap} and {@code PathEngine}'s static {@code PathCostLayer} arrays.
     */
    static Map<String, Object> captureMapTelemetry(SingleplayerSessionGuard guard, Object engine, int maxGridDim) {
        return captureMapTelemetry(guard, engine, maxGridDim, false);
    }

    static Map<String, Object> captureMapTelemetry(
            SingleplayerSessionGuard guard, Object engine, int maxGridDim, boolean includeIntel) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        if (guard == null || !guard.isForEngine(engine) || !TelemetryHandles.isReady() || !CoreHandles.isReady()) {
            return out;
        }
        int capDim = Math.max(16, Math.min(maxGridDim > 0 ? maxGridDim : 96, 160));
        try {
            String mapPath = EngineBridge.getMapPath(engine);
            out.put("mapPath", mapPath);
            out.put("mapName", MovieHeader.deriveMapName(mapPath));

            int tilesX = 0;
            int tilesY = 0;
            int tileW = 20;
            int tileH = 20;
            Object gameMap = CoreHandles.gameMapField.get(engine);
            if (gameMap != null) {
                tilesX = Math.max(0, TelemetryHandles.mapWidthTilesField.getInt(gameMap));
                tilesY = Math.max(0, TelemetryHandles.mapHeightTilesField.getInt(gameMap));
                tileW = Math.max(1, TelemetryHandles.mapTileWidthField.getInt(gameMap));
                tileH = Math.max(1, TelemetryHandles.mapTileHeightField.getInt(gameMap));
            }
            float worldW = (float) (tilesX * tileW);
            float worldH = (float) (tilesY * tileH);
            out.put("tilesX", Integer.valueOf(tilesX));
            out.put("tilesY", Integer.valueOf(tilesY));
            out.put("tileWidth", Integer.valueOf(tileW));
            out.put("tileHeight", Integer.valueOf(tileH));
            out.put("worldWidth", Float.valueOf(worldW));
            out.put("worldHeight", Float.valueOf(worldH));

            Map<String, Object> cam = new LinkedHashMap<String, Object>();
            cam.put("x", Float.valueOf(CoreHandles.cameraXField.getFloat(engine)));
            cam.put("y", Float.valueOf(CoreHandles.cameraYField.getFloat(engine)));
            cam.put("snapX", Float.valueOf(CoreHandles.cameraSnapXField.getFloat(engine)));
            cam.put("snapY", Float.valueOf(CoreHandles.cameraSnapYField.getFloat(engine)));
            cam.put("zoom", Float.valueOf(CoreHandles.cameraZoomField.getFloat(engine)));
            cam.put("effectiveZoom", Float.valueOf(CoreHandles.cameraEffZoomField.getFloat(engine)));
            cam.put("viewWorldW", Float.valueOf(CoreHandles.cameraViewWorldWField.getFloat(engine)));
            cam.put("viewWorldH", Float.valueOf(CoreHandles.cameraViewWorldHField.getFloat(engine)));
            out.put("camera", cam);

            populateTerrainGrid(engine, tilesX, tilesY, capDim, out);
            if (includeIntel && IntelHandles.isReady()) {
                IntelTelemetryBridge.populateMapIntel(guard, engine, gameMap, tilesX, tilesY, tileW, tileH, out);
            }
        } catch (Throwable t) {
            TasLogger.error("captureMapTelemetry failed", t);
        }
        return out;
    }

    private static void populateTerrainGrid(
            Object engine,
            int tilesX,
            int tilesY,
            int capDim,
            Map<String, Object> out) throws Throwable {
        if (!SidecarHandles.isReady()) {
            out.put("gridW", Integer.valueOf(0));
            out.put("gridH", Integer.valueOf(0));
            out.put("terrain", "");
            return;
        }
        Object pathEngine = CoreHandles.pathEngineField.get(engine);
        if (pathEngine == null || tilesX <= 0 || tilesY <= 0) {
            out.put("gridW", Integer.valueOf(0));
            out.put("gridH", Integer.valueOf(0));
            out.put("terrain", "");
            return;
        }
        Object layersObj = SidecarHandles.pathCostLayersField.get(pathEngine);
        if (layersObj == null || !layersObj.getClass().isArray()) {
            out.put("gridW", Integer.valueOf(0));
            out.put("gridH", Integer.valueOf(0));
            out.put("terrain", "");
            return;
        }
        byte[] landGrid = null;
        byte[] waterGrid = null;
        byte[] hoverGrid = null;
        int srcW = tilesX;
        int srcH = tilesY;
        int len = Array.getLength(layersObj);
        for (int i = 0; i < len; i++) {
            Object layer = Array.get(layersObj, i);
            if (layer == null) {
                continue;
            }
            Object mt = SidecarHandles.pathLayerMovementTypeField.get(layer);
            if (!(mt instanceof Enum)) {
                continue;
            }
            int ord = ((Enum<?>) mt).ordinal();
            byte[] arr = (byte[]) TelemetryHandles.pathLayerTerrainField.get(layer);
            if (arr == null) {
                continue;
            }
            int lw = TelemetryHandles.pathLayerWidthField.getInt(layer);
            int lh = TelemetryHandles.pathLayerHeightField.getInt(layer);
            if (lw > 0 && lh > 0 && arr.length >= lw * lh) {
                srcW = lw;
                srcH = lh;
                if (ord == 1) {
                    landGrid = arr;
                } else if (ord == 4) {
                    waterGrid = arr;
                } else if (ord == 5) {
                    hoverGrid = arr;
                }
            }
        }
        if (landGrid == null && waterGrid == null && hoverGrid == null) {
            out.put("gridW", Integer.valueOf(0));
            out.put("gridH", Integer.valueOf(0));
            out.put("terrain", "");
            return;
        }

        int maxSide = Math.max(srcW, srcH);
        double scale = maxSide > capDim ? ((double) capDim / (double) maxSide) : 1.0;
        int gridW = Math.max(1, (int) Math.round(srcW * scale));
        int gridH = Math.max(1, (int) Math.round(srcH * scale));
        StringBuilder sb = new StringBuilder(gridW * gridH);
        for (int gy = 0; gy < gridH; gy++) {
            int ty = Math.min(srcH - 1, (int) ((gy + 0.5) * srcH / gridH));
            for (int gx = 0; gx < gridW; gx++) {
                int tx = Math.min(srcW - 1, (int) ((gx + 0.5) * srcW / gridW));
                int idx = tx * srcH + ty;
                boolean landOk = landGrid != null && landGrid[idx] != -1;
                boolean waterOk = waterGrid != null && waterGrid[idx] != -1;
                boolean hoverOk = hoverGrid != null && hoverGrid[idx] != -1;
                if (landOk) {
                    sb.append('.');
                } else if (waterOk) {
                    sb.append('~');
                } else if (hoverOk) {
                    sb.append(',');
                } else {
                    sb.append('#');
                }
            }
        }
        out.put("gridW", Integer.valueOf(gridW));
        out.put("gridH", Integer.valueOf(gridH));
        out.put("terrain", sb.toString());
    }

    /**
     * Populates {@code cache} with the read-only set of normalized special action IDs supported
     * by each newly observed live unit type (e.g. {@code landFactory -> [u_hoverTank, u_scout, ...]}).
     * Never mutates engine state.
     */
    static void captureSupportedActionsByUnitType(
            SingleplayerSessionGuard guard, Object engine, Map<String, Set<String>> cache) {
        if (guard == null
                || !guard.isForEngine(engine)
                || cache == null
                || !CommandHandles.isReady()) {
            return;
        }
        try {
            Object unitList = CommandHandles.unitLiveListField.get(null);
            if (!(unitList instanceof List)) {
                return;
            }
            List<?> units = (List<?>) unitList;
            for (int i = 0; i < units.size(); i++) {
                Object u = units.get(i);
                if (u == null || CommandHandles.unitIsDeadField.getBoolean(u)) {
                    continue;
                }
                Object uTypeObj = CommandHandles.unitGetTypeMethod.invoke(u);
                String typeId = uTypeObj != null
                        ? String.valueOf(CommandHandles.unitTypeIdMethod.invoke(uTypeObj))
                        : null;
                if (typeId == null || typeId.isEmpty() || cache.containsKey(typeId)) {
                    continue;
                }
                Set<String> supported = new HashSet<String>();
                Object actionsObj = CommandHandles.unitGetActionsMethod.invoke(u);
                if (actionsObj instanceof List) {
                    List<?> actions = (List<?>) actionsObj;
                    for (int a = 0; a < actions.size(); a++) {
                        Object act = actions.get(a);
                        if (act == null) {
                            continue;
                        }
                        Object aidObj = CommandHandles.actionGetIdMethod.invoke(act);
                        if (aidObj != null) {
                            Object raw = CommandHandles.actionIdValueMethod.invoke(aidObj);
                            String norm = TasCommand.normalizeActionId(raw != null ? raw.toString() : null);
                            if (norm != null) {
                                supported.add(norm);
                            }
                        }
                    }
                }
                cache.put(typeId, supported);
            }
        } catch (Throwable ignored) {
            // Best-effort read-only unit action discovery.
        }
    }
}
