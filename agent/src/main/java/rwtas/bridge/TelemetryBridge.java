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
 * MUST only be invoked on the main Slick2D thread. Never mutates engine state.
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
        Object playerTeam = RwHandles.playerTeamField.get(engine);
        int playerTeamId = playerTeam != null ? RwHandles.teamIdField.getInt(playerTeam) : 0;
        int playerAlliance = playerTeam != null ? RwHandles.teamAllianceGroupField.getInt(playerTeam) : playerTeamId;
        Object fogObj = playerTeam != null ? RwHandles.teamFogGridField.get(playerTeam) : null;
        byte[][] fogGrid = (fogObj instanceof byte[][]) ? (byte[][]) fogObj : null;

        boolean fogEnabled = false;
        float tileW = 20.0f;
        float tileH = 20.0f;
        float invTileW = 1.0f / 20.0f;
        float invTileH = 1.0f / 20.0f;
        int tilesX = 0;
        int tilesY = 0;
        Object gameMap = RwHandles.gameMapField.get(engine);
        if (gameMap != null) {
            fogEnabled = RwHandles.mapFogEnabledField.getBoolean(gameMap);
            int tw = RwHandles.mapTileWidthField.getInt(gameMap);
            int th = RwHandles.mapTileHeightField.getInt(gameMap);
            tileW = tw > 0 ? (float) tw : 20.0f;
            tileH = th > 0 ? (float) th : 20.0f;
            float rVal = RwHandles.mapInvTileWidthField.getFloat(gameMap);
            float sVal = RwHandles.mapInvTileHeightField.getFloat(gameMap);
            invTileW = rVal > 0.0f ? rVal : (1.0f / tileW);
            invTileH = sVal > 0.0f ? sVal : (1.0f / tileH);
            tilesX = Math.max(0, RwHandles.mapWidthTilesField.getInt(gameMap));
            tilesY = Math.max(0, RwHandles.mapHeightTilesField.getInt(gameMap));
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
        Object transportParent = RwHandles.unitTransportParentField.get(unit);
        Object attachedParent = RwHandles.unitAttachedParentField.get(unit);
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
        int unitAlliance = RwHandles.teamAllianceGroupField.getInt(unitTeam);
        return unitAlliance != fog.playerAlliance;
    }

    static List<Map<String, Object>> captureUnitTelemetry(
            Object engine,
            UnitTracker tracker,
            Integer teamFilter,
            boolean selectedOnly,
            boolean excludeTrees,
            int limit) {
        return captureUnitTelemetry(engine, tracker, teamFilter, selectedOnly, excludeTrees, false, limit);
    }

    static List<Map<String, Object>> captureUnitTelemetry(
            Object engine,
            UnitTracker tracker,
            Integer teamFilter,
            boolean selectedOnly,
            boolean excludeTrees,
            boolean includeDetails,
            int limit) {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        if (!RwHandles.initialized || engine == null || !EngineBridge.isInTasEligibleMatch(engine)) {
            return result;
        }
        int cap = limit > 0 ? Math.min(limit, 2000) : 500;
        try {
            Object liveObj = RwHandles.unitLiveListField.get(null);
            if (!(liveObj instanceof Iterable)) {
                return result;
            }
            FogContext fog = captureFogContext(engine);
            for (Object u : (Iterable<?>) liveObj) {
                if (u == null || !RwHandles.unitClass.isInstance(u)) {
                    continue;
                }
                if (RwHandles.unitIsDeadField.getBoolean(u)) {
                    continue;
                }
                boolean isTree = RwHandles.treeClass.isInstance(u);
                if (excludeTrees && isTree) {
                    continue;
                }
                boolean selected = RwHandles.unitSelectedField.getBoolean(u);
                if (selectedOnly && !selected) {
                    continue;
                }
                Object team = RwHandles.unitTeamField.get(u);
                int teamId = team != null ? RwHandles.teamIdField.getInt(team) : -1;
                if (teamFilter != null && teamFilter.intValue() != teamId) {
                    continue;
                }
                Map<String, Object> row = buildUnitTelemetryRow(u, team, teamId, selected, isTree, tracker, fog);
                if (includeDetails) {
                    IntelTelemetryBridge.populateUnitDetails(u, fog, row);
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
            FogContext fog) throws Throwable {
        long id = RwHandles.gameObjectIdField.getLong(u);
        Object uType = RwHandles.unitGetTypeMethod.invoke(u);
        String typeName = uType != null ? String.valueOf(RwHandles.unitTypeIdMethod.invoke(uType)) : "unknown";
        String tag = tracker != null ? tracker.getTagForId(id) : null;

        float x = RwHandles.gameObjectXField.getFloat(u);
        float y = RwHandles.gameObjectYField.getFloat(u);

        float cooldown = 0.0f;
        float warmup = 0.0f;
        Object turretsObj = RwHandles.unitTurretsField.get(u);
        if (turretsObj != null && Array.getLength(turretsObj) > 0) {
            Object t0 = Array.get(turretsObj, 0);
            if (t0 != null) {
                cooldown = RwHandles.turretReloadTimerField.getFloat(t0);
                warmup = RwHandles.turretShootDelayField.getFloat(t0);
            }
        }

        boolean canAttack = Boolean.TRUE.equals(RwHandles.unitCanAttackMethod.invoke(u));
        float attackRange = 0.0f;
        float sightRange = 0.0f;
        float targetScanTimer = 0.0f;
        float stuckTimer = 0.0f;
        if (RwHandles.orderableUnitClass.isInstance(u)) {
            targetScanTimer = RwHandles.unitTargetScanTimerField.getFloat(u);
            stuckTimer = RwHandles.unitStuckTimerField.getFloat(u);
            if (canAttack) {
                float rawRange = ((Float) RwHandles.orderableAttackRangeMethod.invoke(u)).floatValue();
                attackRange = rawRange > 0.0f ? rawRange : 0.0f;
            }
            int sightTiles = ((Integer) RwHandles.orderableSightTilesMethod.invoke(u)).intValue();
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
        row.put("hp", Float.valueOf(RwHandles.unitHpField.getFloat(u)));
        row.put("maxHp", Float.valueOf(RwHandles.unitMaxHpField.getFloat(u)));
        row.put("shield", Float.valueOf(RwHandles.unitShieldField.getFloat(u)));
        row.put("maxShield", Float.valueOf(RwHandles.unitMaxShieldField.getFloat(u)));
        row.put("energy", Float.valueOf(RwHandles.unitEnergyField.getFloat(u)));
        row.put("buildProgress", Float.valueOf(RwHandles.unitBuildProgressField.getFloat(u)));
        row.put("selected", Boolean.valueOf(selected));
        row.put("isBuilding", Boolean.valueOf(Boolean.TRUE.equals(RwHandles.unitIsBuildingMethod.invoke(u))));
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
    static List<EngineBridge.TacticalUnitRing> captureTacticalRingUnits(Object engine) {
        List<EngineBridge.TacticalUnitRing> result = new ArrayList<EngineBridge.TacticalUnitRing>();
        if (!RwHandles.initialized || engine == null || !EngineBridge.isInTasEligibleMatch(engine)) {
            return result;
        }
        try {
            Object liveObj = RwHandles.unitLiveListField.get(null);
            if (!(liveObj instanceof Iterable)) {
                return result;
            }
            FogContext fog = captureFogContext(engine);
            for (Object u : (Iterable<?>) liveObj) {
                if (u == null
                        || !RwHandles.orderableUnitClass.isInstance(u)
                        || RwHandles.unitIsDeadField.getBoolean(u)
                        || RwHandles.treeClass.isInstance(u)) {
                    continue;
                }
                Object team = RwHandles.unitTeamField.get(u);
                int teamId = team != null ? RwHandles.teamIdField.getInt(team) : -1;
                float x = RwHandles.gameObjectXField.getFloat(u);
                float y = RwHandles.gameObjectYField.getFloat(u);
                boolean fogVisible = isUnitFogVisibleReadOnly(u, team, x, y, fog);
                boolean enemy = isEnemyTeam(team, teamId, fog);
                boolean selected = RwHandles.unitSelectedField.getBoolean(u);
                boolean canAttack = Boolean.TRUE.equals(RwHandles.unitCanAttackMethod.invoke(u));
                float attackRange = 0.0f;
                if (canAttack) {
                    float raw = ((Float) RwHandles.orderableAttackRangeMethod.invoke(u)).floatValue();
                    if (raw > 0.0f) {
                        attackRange = raw;
                    }
                }
                int sightTiles = ((Integer) RwHandles.orderableSightTilesMethod.invoke(u)).intValue();
                float sightRange = sightTiles > 0 ? (sightTiles * fog.tileWidth) : 0.0f;
                if (attackRange <= 0.0f && sightRange <= 0.0f) {
                    continue;
                }
                result.add(new EngineBridge.TacticalUnitRing(
                        RwHandles.gameObjectIdField.getLong(u),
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
    static List<UnitTrailBuffer.UnitSample> captureUnitTrailSamples(Object engine) {
        List<UnitTrailBuffer.UnitSample> result = new ArrayList<UnitTrailBuffer.UnitSample>();
        if (!RwHandles.initialized || engine == null || !EngineBridge.isInTasEligibleMatch(engine)) {
            return result;
        }
        try {
            Object liveObj = RwHandles.unitLiveListField.get(null);
            if (!(liveObj instanceof Iterable)) {
                return result;
            }
            for (Object u : (Iterable<?>) liveObj) {
                if (u == null
                        || !RwHandles.unitClass.isInstance(u)
                        || RwHandles.unitIsDeadField.getBoolean(u)
                        || RwHandles.treeClass.isInstance(u)) {
                    continue;
                }
                long id = RwHandles.gameObjectIdField.getLong(u);
                Object team = RwHandles.unitTeamField.get(u);
                int teamId = team != null ? RwHandles.teamIdField.getInt(team) : -1;
                Object uType = RwHandles.unitGetTypeMethod.invoke(u);
                String typeName = uType != null ? String.valueOf(RwHandles.unitTypeIdMethod.invoke(uType)) : "unknown";
                result.add(new UnitTrailBuffer.UnitSample(
                        id,
                        teamId,
                        typeName,
                        RwHandles.gameObjectXField.getFloat(u),
                        RwHandles.gameObjectYField.getFloat(u),
                        RwHandles.unitHpField.getFloat(u),
                        RwHandles.unitMaxHpField.getFloat(u),
                        RwHandles.unitSelectedField.getBoolean(u),
                        Boolean.TRUE.equals(RwHandles.unitIsBuildingMethod.invoke(u))));
            }
        } catch (Throwable t) {
            TasLogger.error("captureUnitTrailSamples failed", t);
        }
        return result;
    }

    /** Returns the set of currently selected live unit IDs (read-only). */
    static Set<Long> getSelectedUnitIds(Object engine) {
        Set<Long> selected = new HashSet<Long>();
        if (!RwHandles.initialized || engine == null || !EngineBridge.isInTasEligibleMatch(engine)) {
            return selected;
        }
        try {
            Object liveObj = RwHandles.unitLiveListField.get(null);
            if (!(liveObj instanceof Iterable)) {
                return selected;
            }
            for (Object u : (Iterable<?>) liveObj) {
                if (u == null
                        || !RwHandles.unitClass.isInstance(u)
                        || RwHandles.unitIsDeadField.getBoolean(u)) {
                    continue;
                }
                if (RwHandles.unitSelectedField.getBoolean(u)) {
                    selected.add(Long.valueOf(RwHandles.gameObjectIdField.getLong(u)));
                }
            }
        } catch (Throwable t) {
            TasLogger.error("getSelectedUnitIds failed", t);
        }
        return selected;
    }

    static List<Map<String, Object>> captureTeamTelemetry(Object engine) {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        if (!RwHandles.initialized || engine == null || !EngineBridge.isInTasEligibleMatch(engine)) {
            return result;
        }
        try {
            int maxSlots = RwHandles.teamMaxSlotsField.getInt(null);
            int playerTeamId = EngineBridge.getPlayerTeamId(engine);
            Map<Integer, Integer> liveUnitCounts = countLiveUnitsByTeam();

            for (int i = 0; i < maxSlots; i++) {
                Object team = RwHandles.teamGetByIdMethod.invoke(null, Integer.valueOf(i));
                if (team == null) {
                    continue;
                }
                int tid = RwHandles.teamIdField.getInt(team);
                Integer countObj = liveUnitCounts.get(Integer.valueOf(tid));
                int unitCount = countObj != null ? countObj.intValue() : 0;

                Map<String, Object> row = new LinkedHashMap<String, Object>();
                row.put("teamId", Integer.valueOf(tid));
                row.put("isPlayer", Boolean.valueOf(tid == playerTeamId));
                row.put("isAi", Boolean.valueOf(RwHandles.teamIsAiField.getBoolean(team)));
                row.put("credits", Double.valueOf(RwHandles.teamCreditsField.getDouble(team)));
                row.put("creditsPrev", Double.valueOf(RwHandles.teamCreditsPrevField.getDouble(team)));
                row.put("unitCount", Integer.valueOf(unitCount));
                row.put("peakUnits", Integer.valueOf(RwHandles.teamPeakUnitsField.getInt(team)));
                row.put("aiDifficulty", Integer.valueOf(RwHandles.teamAiDifficultyField.getInt(team)));
                if (RwHandles.aiControllerClass.isInstance(team)) {
                    row.put("aiBaseAccum", Float.valueOf(RwHandles.aiBaseAccumField.getFloat(team)));
                    row.put("aiStratCooldown", Float.valueOf(RwHandles.aiStratCooldownField.getFloat(team)));
                    row.put("aiStartDelay", Float.valueOf(RwHandles.aiStartDelayField.getFloat(team)));
                    row.put("aiDefeated", Boolean.valueOf(RwHandles.aiDefeatedField.getBoolean(team)));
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
        Object liveObj = RwHandles.unitLiveListField.get(null);
        if (!(liveObj instanceof Iterable)) {
            return liveUnitCounts;
        }
        for (Object u : (Iterable<?>) liveObj) {
            if (u == null || !RwHandles.unitClass.isInstance(u) || RwHandles.unitIsDeadField.getBoolean(u)) {
                continue;
            }
            Object t = RwHandles.unitTeamField.get(u);
            if (t != null) {
                Integer tid = Integer.valueOf(RwHandles.teamIdField.getInt(t));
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
    static Map<String, Object> captureMapTelemetry(Object engine, int maxGridDim) {
        return captureMapTelemetry(engine, maxGridDim, false);
    }

    static Map<String, Object> captureMapTelemetry(Object engine, int maxGridDim, boolean includeIntel) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        if (!RwHandles.initialized || engine == null || !EngineBridge.isInTasEligibleMatch(engine)) {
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
            Object gameMap = RwHandles.gameMapField.get(engine);
            if (gameMap != null) {
                tilesX = Math.max(0, RwHandles.mapWidthTilesField.getInt(gameMap));
                tilesY = Math.max(0, RwHandles.mapHeightTilesField.getInt(gameMap));
                tileW = Math.max(1, RwHandles.mapTileWidthField.getInt(gameMap));
                tileH = Math.max(1, RwHandles.mapTileHeightField.getInt(gameMap));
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
            cam.put("x", Float.valueOf(RwHandles.cameraXField.getFloat(engine)));
            cam.put("y", Float.valueOf(RwHandles.cameraYField.getFloat(engine)));
            cam.put("snapX", Float.valueOf(RwHandles.cameraSnapXField.getFloat(engine)));
            cam.put("snapY", Float.valueOf(RwHandles.cameraSnapYField.getFloat(engine)));
            cam.put("zoom", Float.valueOf(RwHandles.cameraZoomField.getFloat(engine)));
            cam.put("effectiveZoom", Float.valueOf(RwHandles.cameraEffZoomField.getFloat(engine)));
            cam.put("viewWorldW", Float.valueOf(RwHandles.cameraViewWorldWField.getFloat(engine)));
            cam.put("viewWorldH", Float.valueOf(RwHandles.cameraViewWorldHField.getFloat(engine)));
            out.put("camera", cam);

            populateTerrainGrid(engine, tilesX, tilesY, capDim, out);
            if (includeIntel) {
                IntelTelemetryBridge.populateMapIntel(engine, gameMap, tilesX, tilesY, tileW, tileH, out);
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
        Object pathEngine = RwHandles.pathEngineField.get(engine);
        if (pathEngine == null || tilesX <= 0 || tilesY <= 0) {
            out.put("gridW", Integer.valueOf(0));
            out.put("gridH", Integer.valueOf(0));
            out.put("terrain", "");
            return;
        }
        Object layersObj = RwHandles.pathCostLayersField.get(pathEngine);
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
            Object mt = RwHandles.pathLayerMovementTypeField.get(layer);
            if (!(mt instanceof Enum)) {
                continue;
            }
            int ord = ((Enum<?>) mt).ordinal();
            byte[] arr = (byte[]) RwHandles.pathLayerTerrainField.get(layer);
            if (arr == null) {
                continue;
            }
            int lw = RwHandles.pathLayerWidthField.getInt(layer);
            int lh = RwHandles.pathLayerHeightField.getInt(layer);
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
    static void captureSupportedActionsByUnitType(Object engine, Map<String, Set<String>> cache) {
        if (!RwHandles.initialized || engine == null || cache == null
                || !EngineBridge.isInTasEligibleMatch(engine)) {
            return;
        }
        try {
            Object unitList = RwHandles.unitLiveListField.get(null);
            if (!(unitList instanceof List)) {
                return;
            }
            List<?> units = (List<?>) unitList;
            for (int i = 0; i < units.size(); i++) {
                Object u = units.get(i);
                if (u == null || RwHandles.unitIsDeadField.getBoolean(u)) {
                    continue;
                }
                Object uTypeObj = RwHandles.unitGetTypeMethod.invoke(u);
                String typeId = uTypeObj != null
                        ? String.valueOf(RwHandles.unitTypeIdMethod.invoke(uTypeObj))
                        : null;
                if (typeId == null || typeId.isEmpty() || cache.containsKey(typeId)) {
                    continue;
                }
                Set<String> supported = new HashSet<String>();
                Object actionsObj = RwHandles.unitGetActionsMethod.invoke(u);
                if (actionsObj instanceof List) {
                    List<?> actions = (List<?>) actionsObj;
                    for (int a = 0; a < actions.size(); a++) {
                        Object act = actions.get(a);
                        if (act == null) {
                            continue;
                        }
                        Object aidObj = RwHandles.actionGetIdMethod.invoke(act);
                        if (aidObj != null) {
                            Object raw = RwHandles.actionIdValueMethod.invoke(aidObj);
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
        }
    }
}
