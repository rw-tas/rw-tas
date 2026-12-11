package rwtas.bridge;

import rwtas.core.TasLogger;
import rwtas.movie.UnitTracker;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Package-internal read-only Memory Watch telemetry bridge for live units and teams.
 * MUST only be invoked on the main Slick2D thread. Never mutates engine state.
 */
final class TelemetryBridge {

    private TelemetryBridge() {
    }

    static List<Map<String, Object>> captureUnitTelemetry(
            Object engine,
            UnitTracker tracker,
            Integer teamFilter,
            boolean selectedOnly,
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
            for (Object u : (Iterable<?>) liveObj) {
                if (u == null || !RwHandles.unitClass.isInstance(u)) {
                    continue;
                }
                if (RwHandles.unitIsDeadField.getBoolean(u)) {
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
                result.add(buildUnitTelemetryRow(u, teamId, selected, tracker));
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
            Object u, int teamId, boolean selected, UnitTracker tracker) throws Throwable {
        long id = RwHandles.gameObjectIdField.getLong(u);
        Object uType = RwHandles.unitGetTypeMethod.invoke(u);
        String typeName = uType != null ? String.valueOf(RwHandles.unitTypeIdMethod.invoke(uType)) : "unknown";
        String tag = tracker != null ? tracker.getTagForId(id) : null;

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

        float targetScanTimer = 0.0f;
        float stuckTimer = 0.0f;
        if (RwHandles.orderableUnitClass.isInstance(u)) {
            targetScanTimer = RwHandles.unitTargetScanTimerField.getFloat(u);
            stuckTimer = RwHandles.unitStuckTimerField.getFloat(u);
        }

        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("id", Long.valueOf(id));
        row.put("tag", tag != null ? tag : "");
        row.put("type", typeName);
        row.put("team", Integer.valueOf(teamId));
        row.put("x", Float.valueOf(RwHandles.gameObjectXField.getFloat(u)));
        row.put("y", Float.valueOf(RwHandles.gameObjectYField.getFloat(u)));
        row.put("hp", Float.valueOf(RwHandles.unitHpField.getFloat(u)));
        row.put("maxHp", Float.valueOf(RwHandles.unitMaxHpField.getFloat(u)));
        row.put("shield", Float.valueOf(RwHandles.unitShieldField.getFloat(u)));
        row.put("maxShield", Float.valueOf(RwHandles.unitMaxShieldField.getFloat(u)));
        row.put("energy", Float.valueOf(RwHandles.unitEnergyField.getFloat(u)));
        row.put("buildProgress", Float.valueOf(RwHandles.unitBuildProgressField.getFloat(u)));
        row.put("selected", Boolean.valueOf(selected));
        row.put("isBuilding", Boolean.valueOf(Boolean.TRUE.equals(RwHandles.unitIsBuildingMethod.invoke(u))));
        row.put("cooldown", Float.valueOf(cooldown));
        row.put("warmup", Float.valueOf(warmup));
        row.put("targetScanTimer", Float.valueOf(targetScanTimer));
        row.put("stuckTimer", Float.valueOf(stuckTimer));
        return row;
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
}
