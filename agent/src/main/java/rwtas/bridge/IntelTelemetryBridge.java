package rwtas.bridge;

import rwtas.core.TasLogger;
import rwtas.movie.TasCommand;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Package-internal strictly read-only Pillar 1 engine intel bridge for AI brains/zones,
 * active projectiles, MissionEngine triggers &amp; Survival waves, unit action catalogs,
 * extended unit details (turrets/factory/waypoints/A* paths), and map intel (resource pools &amp; fog).
 *
 * <p>MUST only be invoked on the main Slick2D thread. Never mutates engine state.</p>
 */
final class IntelTelemetryBridge {

    static final int MAX_ASTAR_PATH_NODES = 256;
    private static final int MAX_PROJECTILE_LIMIT = 2000;
    private static final int DEFAULT_PROJECTILE_LIMIT = 500;
    private static final byte FOG_VISIBLE_THRESHOLD = 5;
    private static final byte FOG_UNEXPLORED_VALUE = 10;

    private IntelTelemetryBridge() {
    }

    // -------------------------------------------------------------------------
    // memory.ai
    // -------------------------------------------------------------------------

    static List<Map<String, Object>> captureAiTelemetry(Object engine, Integer teamFilter) {
        List<Map<String, Object>> aiTeams = new ArrayList<Map<String, Object>>();
        if (!RwHandles.initialized || engine == null || !EngineBridge.isInTasEligibleMatch(engine)) {
            return aiTeams;
        }
        try {
            int maxSlots = RwHandles.teamMaxSlotsField.getInt(null);
            for (int i = 0; i < maxSlots; i++) {
                Object team = RwHandles.teamGetByIdMethod.invoke(null, Integer.valueOf(i));
                if (team == null || !RwHandles.aiControllerClass.isInstance(team)) {
                    continue;
                }
                int tid = RwHandles.teamIdField.getInt(team);
                if (teamFilter != null && teamFilter.intValue() != tid) {
                    continue;
                }
                aiTeams.add(buildAiTeamRow(team, tid));
            }
        } catch (Throwable t) {
            TasLogger.error("captureAiTelemetry failed", t);
        }
        return aiTeams;
    }

    private static Map<String, Object> buildAiTeamRow(Object aiTeam, int teamId) throws Throwable {
        List<Map<String, Object>> baseZones = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> attackGroups = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> transportGroups = new ArrayList<Map<String, Object>>();

        Object zonesObj = RwHandles.aiZonesQueueField.get(aiTeam);
        if (zonesObj instanceof Collection) {
            for (Object zone : (Collection<?>) zonesObj) {
                if (zone == null || RwHandles.aiZoneRemovedField.getBoolean(zone)) {
                    continue;
                }
                if (RwHandles.aiBaseZoneClass.isInstance(zone)) {
                    baseZones.add(buildBaseZoneRow(zone));
                } else if (RwHandles.aiAttackGroupClass.isInstance(zone)) {
                    attackGroups.add(buildAttackGroupRow(zone));
                } else if (RwHandles.aiTransportGroupClass.isInstance(zone)) {
                    transportGroups.add(buildTransportGroupRow(zone));
                }
            }
        }

        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("teamId", Integer.valueOf(teamId));
        row.put("credits", Double.valueOf(RwHandles.teamCreditsField.getDouble(aiTeam)));
        row.put("difficulty", Integer.valueOf(RwHandles.teamAiDifficultyField.getInt(aiTeam)));
        row.put("defeated", Boolean.valueOf(RwHandles.aiDefeatedField.getBoolean(aiTeam)));
        row.put("baseAccum", Float.valueOf(RwHandles.aiBaseAccumField.getFloat(aiTeam)));
        row.put("stratCooldown", Float.valueOf(RwHandles.aiStratCooldownField.getFloat(aiTeam)));
        row.put("startDelay", Float.valueOf(RwHandles.aiStartDelayField.getFloat(aiTeam)));
        row.put("baseZones", baseZones);
        row.put("attackGroups", attackGroups);
        row.put("transportGroups", transportGroups);
        return row;
    }

    private static Map<String, Object> buildBaseZoneRow(Object zone) throws Throwable {
        Object stateObj = RwHandles.aiBaseStateField.get(zone);
        String state = (stateObj instanceof Enum) ? ((Enum<?>) stateObj).name() : "";

        Object targetTypeObj = RwHandles.aiBaseTargetBuildingField.get(zone);
        if (targetTypeObj == null) {
            targetTypeObj = RwHandles.aiBaseTargetFactoryUnitField.get(zone);
        }
        String targetBuildingType = resolveUnitTypeId(targetTypeObj);

        int unaffordablePrice = readCostCredits(RwHandles.aiBaseUnaffordableBuildingCostField.get(zone));
        if (unaffordablePrice <= 0) {
            unaffordablePrice = readCostCredits(RwHandles.aiBaseUnaffordableFactoryCostField.get(zone));
        }
        if (unaffordablePrice <= 0) {
            unaffordablePrice = readCostCredits(RwHandles.aiBaseUnaffordableShortfallField.get(zone));
        }

        Object cachedUnits = RwHandles.aiBaseUnitsCacheField.get(zone);
        int unitCount = (cachedUnits instanceof Collection) ? ((Collection<?>) cachedUnits).size() : 0;

        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("zoneId", Integer.valueOf(RwHandles.aiZoneIdField.getInt(zone)));
        row.put("x", Float.valueOf(RwHandles.aiZoneXField.getFloat(zone)));
        row.put("y", Float.valueOf(RwHandles.aiZoneYField.getFloat(zone)));
        row.put("radius", Float.valueOf(RwHandles.aiZoneRadiusField.getFloat(zone)));
        row.put("state", state);
        row.put("underAttack", Boolean.valueOf(RwHandles.aiBaseUnderAttackField.getBoolean(zone)));
        row.put("underAttackTimer", Float.valueOf(RwHandles.aiBaseAttackTimerField.getFloat(zone)));
        row.put("buildDelay", Float.valueOf(RwHandles.aiBaseBuildDelayField.getFloat(zone)));
        row.put("targetBuildingType", targetBuildingType);
        row.put("unaffordablePrice", Integer.valueOf(unaffordablePrice));
        row.put("builders", Integer.valueOf(RwHandles.aiBaseJField.getInt(zone)));
        row.put("idleBuilders", Integer.valueOf(RwHandles.aiBaseKField.getInt(zone)));
        row.put("unitCount", Integer.valueOf(unitCount));
        return row;
    }

    private static Map<String, Object> buildAttackGroupRow(Object zone) throws Throwable {
        float x = RwHandles.aiZoneXField.getFloat(zone);
        float y = RwHandles.aiZoneYField.getFloat(zone);
        List<Long> members = extractGroupMemberIds(zone);

        Object targetUnit = RwHandles.aiAtkTargetUnitField.get(zone);
        long targetUnitId = -1L;
        float targetX = x;
        float targetY = y;
        if (targetUnit != null) {
            targetUnitId = RwHandles.gameObjectIdField.getLong(targetUnit);
            targetX = RwHandles.gameObjectXField.getFloat(targetUnit);
            targetY = RwHandles.gameObjectYField.getFloat(targetUnit);
        }

        Object moveTypeObj = RwHandles.aiAtkMoveTypeField.get(zone);
        String moveType = (moveTypeObj instanceof Enum) ? ((Enum<?>) moveTypeObj).name() : "";

        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("zoneId", Integer.valueOf(RwHandles.aiZoneIdField.getInt(zone)));
        row.put("x", Float.valueOf(x));
        row.put("y", Float.valueOf(y));
        row.put("radius", Float.valueOf(RwHandles.aiZoneRadiusField.getFloat(zone)));
        row.put("attacking", Boolean.valueOf(RwHandles.aiAtkAttackingField.getBoolean(zone)));
        row.put("staging", Boolean.valueOf(RwHandles.aiAtkStagingField.getBoolean(zone)));
        row.put("desiredSize", Integer.valueOf(RwHandles.aiAtkDesiredSizeField.getInt(zone)));
        row.put("memberUnitIds", members);
        row.put("memberCount", Integer.valueOf(members.size()));
        row.put("waitTimer", Float.valueOf(RwHandles.aiAtkWaitTimerField.getFloat(zone)));
        row.put("stageTimer", Float.valueOf(RwHandles.aiAtkStageElapsedField.getFloat(zone)));
        row.put("targetX", Float.valueOf(targetX));
        row.put("targetY", Float.valueOf(targetY));
        row.put("targetUnitId", Long.valueOf(targetUnitId));
        row.put("moveType", moveType);
        return row;
    }

    private static Map<String, Object> buildTransportGroupRow(Object zone) throws Throwable {
        List<Long> members = extractGroupMemberIds(zone);
        Object targetUnit = RwHandles.aiTransTargetUnitField.get(zone);
        long targetUnitId = targetUnit != null ? RwHandles.gameObjectIdField.getLong(targetUnit) : -1L;

        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("zoneId", Integer.valueOf(RwHandles.aiZoneIdField.getInt(zone)));
        row.put("x", Float.valueOf(RwHandles.aiZoneXField.getFloat(zone)));
        row.put("y", Float.valueOf(RwHandles.aiZoneYField.getFloat(zone)));
        row.put("radius", Float.valueOf(RwHandles.aiZoneRadiusField.getFloat(zone)));
        row.put("ready", Boolean.valueOf(RwHandles.aiTransReadyField.getBoolean(zone)));
        row.put("desiredCount", Integer.valueOf(RwHandles.aiTransDesiredCountField.getInt(zone)));
        row.put("memberUnitIds", members);
        row.put("memberCount", Integer.valueOf(members.size()));
        row.put("targetX", Float.valueOf(RwHandles.aiTransTargetXField.getFloat(zone)));
        row.put("targetY", Float.valueOf(RwHandles.aiTransTargetYField.getFloat(zone)));
        row.put("targetUnitId", Long.valueOf(targetUnitId));
        return row;
    }

    private static List<Long> extractGroupMemberIds(Object group) throws Throwable {
        List<Long> ids = new ArrayList<Long>();
        Object membersObj = RwHandles.aiGroupMembersField.get(group);
        if (membersObj instanceof List) {
            List<?> list = (List<?>) membersObj;
            for (int i = 0; i < list.size(); i++) {
                Object u = list.get(i);
                if (u != null && !RwHandles.unitIsDeadField.getBoolean(u)) {
                    ids.add(Long.valueOf(RwHandles.gameObjectIdField.getLong(u)));
                }
            }
        }
        return ids;
    }

    // -------------------------------------------------------------------------
    // memory.projectiles
    // -------------------------------------------------------------------------

    static List<Map<String, Object>> captureProjectileTelemetry(Object engine, Integer teamFilter, int limit) {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        if (!RwHandles.initialized || engine == null || !EngineBridge.isInTasEligibleMatch(engine)) {
            return result;
        }
        int cap = limit > 0 ? Math.min(limit, MAX_PROJECTILE_LIMIT) : DEFAULT_PROJECTILE_LIMIT;
        try {
            Object activeObj = RwHandles.projActiveListField.get(null);
            if (!(activeObj instanceof Iterable)) {
                return result;
            }
            for (Object p : (Iterable<?>) activeObj) {
                if (p == null || !RwHandles.projectileClass.isInstance(p)) {
                    continue;
                }
                if (RwHandles.gameObjectDeletedField.getBoolean(p)) {
                    continue;
                }
                Object srcUnit = RwHandles.projSourceUnitField.get(p);
                long sourceUnitId = -1L;
                int teamId = -1;
                if (srcUnit != null) {
                    sourceUnitId = RwHandles.gameObjectIdField.getLong(srcUnit);
                    Object srcTeam = RwHandles.unitTeamField.get(srcUnit);
                    if (srcTeam != null) {
                        teamId = RwHandles.teamIdField.getInt(srcTeam);
                    }
                }
                if (teamFilter != null && teamFilter.intValue() != teamId) {
                    continue;
                }
                Object tgtUnit = RwHandles.projTargetUnitField.get(p);
                long targetUnitId = tgtUnit != null ? RwHandles.gameObjectIdField.getLong(tgtUnit) : -1L;

                float vx = RwHandles.projVelXField.getFloat(p);
                float vy = RwHandles.projVelYField.getFloat(p);
                float vz = RwHandles.projVelZField.getFloat(p);
                if (vx == 0.0f && vy == 0.0f && vz == 0.0f) {
                    float speed = RwHandles.projSpeedField.getFloat(p);
                    if (speed != 0.0f) {
                        double rad = Math.toRadians(RwHandles.projHeadingField.getFloat(p));
                        vx = (float) (Math.cos(rad) * speed);
                        vy = (float) (Math.sin(rad) * speed);
                    }
                }

                boolean ballistic = RwHandles.projBallisticField.getBoolean(p);
                boolean targetGround = RwHandles.projTargetGroundField.getBoolean(p);
                boolean homing = tgtUnit != null && !ballistic && !targetGround;

                Map<String, Object> row = new LinkedHashMap<String, Object>();
                row.put("id", Long.valueOf(RwHandles.gameObjectIdField.getLong(p)));
                row.put("team", Integer.valueOf(teamId));
                row.put("x", Float.valueOf(RwHandles.gameObjectXField.getFloat(p)));
                row.put("y", Float.valueOf(RwHandles.gameObjectYField.getFloat(p)));
                row.put("z", Float.valueOf(RwHandles.gameObjectZField.getFloat(p)));
                row.put("vx", Float.valueOf(vx));
                row.put("vy", Float.valueOf(vy));
                row.put("vz", Float.valueOf(vz));
                row.put("sourceUnitId", Long.valueOf(sourceUnitId));
                row.put("targetUnitId", Long.valueOf(targetUnitId));
                row.put("directDamage", Float.valueOf(RwHandles.projDirectDamageField.getFloat(p)));
                row.put("areaDamage", Float.valueOf(RwHandles.projAreaDamageField.getFloat(p)));
                row.put("splashRadius", Float.valueOf(RwHandles.projSplashRadiusField.getFloat(p)));
                row.put("homing", Boolean.valueOf(homing));
                row.put("remainingLife", Float.valueOf(RwHandles.projRemainingLifeField.getFloat(p)));
                result.add(row);
                if (result.size() >= cap) {
                    break;
                }
            }
        } catch (Throwable t) {
            TasLogger.error("captureProjectileTelemetry failed", t);
        }
        return result;
    }

    // -------------------------------------------------------------------------
    // memory.triggers
    // -------------------------------------------------------------------------

    static Map<String, Object> captureTriggerTelemetry(Object engine) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        Map<String, Object> survival = new LinkedHashMap<String, Object>();
        List<Map<String, Object>> triggers = new ArrayList<Map<String, Object>>();

        boolean hasMission = false;
        boolean isSkirmish = false;
        boolean survivalActive = false;
        int waveNumber = 0;
        float waveTimer = 0.0f;

        if (RwHandles.initialized && engine != null && EngineBridge.isInTasEligibleMatch(engine)) {
            try {
                Object mission = RwHandles.missionEngineField.get(engine);
                if (mission != null) {
                    hasMission = true;
                    isSkirmish = RwHandles.missionIsSkirmishField.getBoolean(mission);
                    survivalActive = RwHandles.missionSurvivalActiveField.getBoolean(mission);
                    waveNumber = RwHandles.missionWaveNumberField.getInt(mission);
                    waveTimer = RwHandles.missionWaveTimerField.getFloat(mission);
                    Object listObj = RwHandles.missionTriggersListField.get(mission);
                    if (listObj instanceof List) {
                        List<?> rawList = (List<?>) listObj;
                        for (int i = 0; i < rawList.size(); i++) {
                            Object trig = rawList.get(i);
                            if (trig != null && RwHandles.mapTriggerClass.isInstance(trig)) {
                                triggers.add(buildTriggerRow(trig));
                            }
                        }
                    }
                }
            } catch (Throwable t) {
                TasLogger.error("captureTriggerTelemetry failed", t);
            }
        }

        survival.put("active", Boolean.valueOf(survivalActive));
        survival.put("waveNumber", Integer.valueOf(waveNumber));
        survival.put("waveTimer", Float.valueOf(waveTimer));

        out.put("hasMissionEngine", Boolean.valueOf(hasMission));
        out.put("isSkirmish", Boolean.valueOf(isSkirmish));
        out.put("survival", survival);
        out.put("triggers", triggers);
        return out;
    }

    private static Map<String, Object> buildTriggerRow(Object trig) throws Throwable {
        String id = nonNullString(RwHandles.triggerIdField.get(trig));
        String rawId = nonNullString(RwHandles.triggerRawIdField.get(trig));
        if (id.isEmpty()) {
            id = rawId;
        }
        String name = nonNullString(RwHandles.triggerNameField.get(trig));
        if (name.isEmpty()) {
            name = rawId;
        }
        Object typeObj = RwHandles.triggerTypeField.get(trig);
        String type = (typeObj instanceof Enum) ? ((Enum<?>) typeObj).name() : "";

        Object teamObj = RwHandles.triggerTeamField.get(trig);
        int teamId = teamObj != null ? RwHandles.teamIdField.getInt(teamObj) : -1;

        boolean activated = RwHandles.triggerActivatedField.getBoolean(trig);
        int repeatCount = RwHandles.triggerRepeatCountField.getInt(trig);
        int repeatDelayMs = RwHandles.triggerRepeatDelayMsField.getInt(trig);
        boolean repeat = repeatDelayMs > 0 || repeatCount > 0;
        int warmupMs = RwHandles.triggerWarmupMsField.getInt(trig);
        int delayMs = RwHandles.triggerDelayMsField.getInt(trig);
        int warmupStartMs = RwHandles.triggerWarmupStartMsField.getInt(trig);
        int activatedMs = RwHandles.triggerActivatedMsField.getInt(trig);
        int timerMs = warmupStartMs >= 0 ? warmupStartMs : activatedMs;

        String text = readLocaleStringReadOnly(RwHandles.triggerTextField.get(trig));
        if (text.isEmpty()) {
            text = readLocaleStringReadOnly(RwHandles.triggerGlobalMsgField.get(trig));
        }

        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("id", id);
        row.put("name", name);
        row.put("type", type);
        row.put("team", Integer.valueOf(teamId));
        row.put("activated", Boolean.valueOf(activated));
        row.put("repeat", Boolean.valueOf(repeat));
        row.put("warmupMs", Integer.valueOf(warmupMs));
        row.put("delayMs", Integer.valueOf(delayMs));
        row.put("timerMs", Integer.valueOf(timerMs));
        row.put("text", text);
        return row;
    }

    // -------------------------------------------------------------------------
    // memory.actions
    // -------------------------------------------------------------------------

    static Map<String, Object> captureActionCatalog(
            Object engine, Long unitIdFilter, String unitTypeFilter, Integer teamFilter) {
        Map<String, Object> unitTypes = new LinkedHashMap<String, Object>();
        if (!RwHandles.initialized || engine == null || !EngineBridge.isInTasEligibleMatch(engine)) {
            return unitTypes;
        }
        String normTypeFilter = (unitTypeFilter != null && !unitTypeFilter.trim().isEmpty())
                ? unitTypeFilter.trim()
                : null;
        try {
            Object liveObj = RwHandles.unitLiveListField.get(null);
            if (!(liveObj instanceof Iterable)) {
                return unitTypes;
            }
            for (Object u : (Iterable<?>) liveObj) {
                if (u == null
                        || !RwHandles.unitClass.isInstance(u)
                        || RwHandles.unitIsDeadField.getBoolean(u)
                        || RwHandles.treeClass.isInstance(u)) {
                    continue;
                }
                if (unitIdFilter != null && RwHandles.gameObjectIdField.getLong(u) != unitIdFilter.longValue()) {
                    continue;
                }
                if (teamFilter != null) {
                    Object team = RwHandles.unitTeamField.get(u);
                    int tid = team != null ? RwHandles.teamIdField.getInt(team) : -1;
                    if (tid != teamFilter.intValue()) {
                        continue;
                    }
                }
                String typeId = resolveUnitTypeId(RwHandles.unitGetTypeMethod.invoke(u));
                if (typeId.isEmpty()) {
                    continue;
                }
                if (normTypeFilter != null && !normTypeFilter.equals(typeId)) {
                    continue;
                }
                if (unitTypes.containsKey(typeId)) {
                    if (unitIdFilter != null) {
                        break;
                    }
                    continue;
                }
                unitTypes.put(typeId, captureActionsForUnit(u));
                if (unitIdFilter != null) {
                    break;
                }
            }
        } catch (Throwable t) {
            TasLogger.error("captureActionCatalog failed", t);
        }
        return unitTypes;
    }

    private static List<Map<String, Object>> captureActionsForUnit(Object u) throws Throwable {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        Object actionsObj = RwHandles.unitGetActionsMethod.invoke(u);
        if (!(actionsObj instanceof List)) {
            return out;
        }
        List<?> actions = (List<?>) actionsObj;
        for (int i = 0; i < actions.size(); i++) {
            Object act = actions.get(i);
            if (act == null || !RwHandles.unitActionClass.isInstance(act)) {
                continue;
            }
            Object aidObj = RwHandles.actionGetIdMethod.invoke(act);
            if (aidObj == null) {
                continue;
            }
            Object rawId = RwHandles.actionIdValueMethod.invoke(aidObj);
            String actionId = TasCommand.normalizeActionId(rawId != null ? rawId.toString() : null);
            if (actionId == null || actionId.isEmpty()) {
                continue;
            }
            String title = invokeStringSafe(RwHandles.actionTitleMethod, act);
            String description = invokeStringSafe(RwHandles.actionDescriptionMethod, act);
            int creditsCost = invokeIntSafe(RwHandles.actionCreditsCostMethod, act, 0);
            boolean isQueue = Boolean.TRUE.equals(invokeObjSafe(RwHandles.actionIsQueueMethod, act))
                    || RwHandles.queueUnitActionClass.isInstance(act);
            float buildSpeed = 0.0f;
            if (RwHandles.queueUnitActionClass.isInstance(act)) {
                Object bsObj = invokeObjSafe(RwHandles.queueActionBuildSpeedMethod, act);
                if (bsObj instanceof Number) {
                    float rawSpeed = ((Number) bsObj).floatValue();
                    if (rawSpeed > 0.0f && !Float.isNaN(rawSpeed) && !Float.isInfinite(rawSpeed)) {
                        buildSpeed = rawSpeed;
                    }
                }
            }
            int buildTimeTicks = buildSpeed > 0.0f ? (int) Math.ceil(1.0 / (double) buildSpeed) : 0;
            String buildUnitType = resolveUnitTypeId(invokeObjSafe(RwHandles.actionBuildUnitTypeMethod, act));

            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("actionId", actionId);
            row.put("title", title);
            row.put("description", description);
            row.put("creditsCost", Integer.valueOf(creditsCost));
            row.put("buildSpeed", Float.valueOf(buildSpeed));
            row.put("buildTimeTicks", Integer.valueOf(buildTimeTicks));
            row.put("isQueueAction", Boolean.valueOf(isQueue));
            row.put("buildUnitType", buildUnitType);
            out.add(row);
        }
        return out;
    }

    // -------------------------------------------------------------------------
    // Extended memory.units (includeDetails=true)
    // -------------------------------------------------------------------------

    static void populateUnitDetails(
            Object u, TelemetryBridge.FogContext fog, Map<String, Object> row) throws Throwable {
        row.put("z", Float.valueOf(RwHandles.gameObjectZField.getFloat(u)));
        row.put("facing", Float.valueOf(RwHandles.unitFacingField.getFloat(u)));
        row.put("vx", Float.valueOf(RwHandles.unitVelXField.getFloat(u)));
        row.put("vy", Float.valueOf(RwHandles.unitVelYField.getFloat(u)));
        row.put("turrets", captureTurrets(u));
        row.put("factory", captureFactoryState(u));
        row.put("waypoints", captureActiveWaypoints(u));
        row.put("path", captureUnitPath(u, fog));
    }

    private static List<Map<String, Object>> captureTurrets(Object u) throws Throwable {
        List<Map<String, Object>> turrets = new ArrayList<Map<String, Object>>();
        Object turretsObj = RwHandles.unitTurretsField.get(u);
        if (turretsObj == null || !turretsObj.getClass().isArray()) {
            return turrets;
        }
        int len = Array.getLength(turretsObj);
        for (int i = 0; i < len; i++) {
            Object t = Array.get(turretsObj, i);
            if (t == null) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("index", Integer.valueOf(i));
            row.put("angle", Float.valueOf(RwHandles.turretAngleField.getFloat(t)));
            row.put("reload", Float.valueOf(RwHandles.turretReloadTimerField.getFloat(t)));
            row.put("warmup", Float.valueOf(RwHandles.turretShootDelayField.getFloat(t)));
            turrets.add(row);
        }
        return turrets;
    }

    private static Map<String, Object> captureFactoryState(Object u) throws Throwable {
        if (!RwHandles.factoryInterfaceClass.isInstance(u)) {
            return null;
        }
        Object mgr = null;
        if (RwHandles.factoryBuildingClass.isInstance(u)) {
            mgr = RwHandles.factoryBuildingManagerField.get(u);
        } else if (RwHandles.customUnitClass.isInstance(u)) {
            mgr = RwHandles.customUnitFactoryManagerField.get(u);
        }

        Object queueObj = mgr != null
                ? RwHandles.factoryMgrQueueField.get(mgr)
                : RwHandles.factoryGetQueueMethod.invoke(u);
        Object activeItem = mgr != null
                ? RwHandles.factoryMgrActiveItemField.get(mgr)
                : RwHandles.factoryGetActiveItemMethod.invoke(u);
        float activeProgress = mgr != null
                ? Math.max(0.0f, RwHandles.factoryMgrActiveProgressField.getFloat(mgr))
                : (activeItem != null ? Math.max(0.0f, RwHandles.queueItemProgressField.getFloat(activeItem)) : 0.0f);

        Float rallyX = null;
        Float rallyY = null;
        if (mgr != null) {
            Object rallyPt = RwHandles.factoryMgrRallyPointField.get(mgr);
            if (rallyPt != null) {
                rallyX = Float.valueOf(RwHandles.pointFXField.getFloat(rallyPt));
                rallyY = Float.valueOf(RwHandles.pointFYField.getFloat(rallyPt));
            }
        }

        List<Map<String, Object>> queueRows = new ArrayList<Map<String, Object>>();
        if (queueObj instanceof List) {
            List<?> items = (List<?>) queueObj;
            for (int i = 0; i < items.size(); i++) {
                Object item = items.get(i);
                if (item == null || !RwHandles.factoryQueueItemClass.isInstance(item)) {
                    continue;
                }
                Object aidObj = RwHandles.queueItemActionIdField.get(item);
                String actionId = "";
                if (aidObj != null) {
                    Object raw = RwHandles.actionIdValueMethod.invoke(aidObj);
                    String norm = TasCommand.normalizeActionId(raw != null ? raw.toString() : null);
                    if (norm != null) {
                        actionId = norm;
                    }
                }
                String unitType = resolveUnitTypeId(RwHandles.queueItemUnitTypeField.get(item));
                int count = RwHandles.queueItemCountField.getInt(item);
                float rawProg = RwHandles.queueItemProgressField.getFloat(item);
                float itemProg = (item == activeItem)
                        ? Math.max(activeProgress, Math.max(0.0f, rawProg))
                        : Math.max(0.0f, rawProg);

                Map<String, Object> qRow = new LinkedHashMap<String, Object>();
                qRow.put("actionId", actionId);
                qRow.put("unitType", unitType);
                qRow.put("count", Integer.valueOf(count));
                qRow.put("progress", Float.valueOf(itemProg));
                queueRows.add(qRow);
            }
        }
        if (queueRows.isEmpty()) {
            activeProgress = 0.0f;
        }

        Map<String, Object> factory = new LinkedHashMap<String, Object>();
        factory.put("queue", queueRows);
        factory.put("activeProgress", Float.valueOf(activeProgress));
        factory.put("rallyX", rallyX);
        factory.put("rallyY", rallyY);
        return factory;
    }

    private static List<Map<String, Object>> captureActiveWaypoints(Object u) throws Throwable {
        List<Map<String, Object>> waypoints = new ArrayList<Map<String, Object>>();
        if (!RwHandles.orderableUnitClass.isInstance(u)) {
            return waypoints;
        }
        int count = RwHandles.unitWaypointCountField.getInt(u);
        Object arrObj = RwHandles.unitWaypointArrayField.get(u);
        if (count <= 0 || arrObj == null || !arrObj.getClass().isArray()) {
            return waypoints;
        }
        int len = Math.min(count, Array.getLength(arrObj));
        for (int i = 0; i < len; i++) {
            Object wp = Array.get(arrObj, i);
            if (wp == null) {
                continue;
            }
            Object typeObj = RwHandles.wpTypeField.get(wp);
            String typeName = (typeObj instanceof Enum) ? ((Enum<?>) typeObj).name() : "move";
            long targetUnitId = RwHandles.wpTargetIdField.getLong(wp);
            if (targetUnitId == -1L) {
                Object tgtUnit = RwHandles.wpTargetUnitField.get(wp);
                if (tgtUnit != null) {
                    targetUnitId = RwHandles.gameObjectIdField.getLong(tgtUnit);
                }
            }
            String buildType = resolveUnitTypeId(RwHandles.wpBuildTypeField.get(wp));

            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("type", typeName);
            row.put("x", Float.valueOf(RwHandles.wpXField.getFloat(wp)));
            row.put("y", Float.valueOf(RwHandles.wpYField.getFloat(wp)));
            row.put("targetUnitId", Long.valueOf(targetUnitId));
            row.put("buildType", buildType);
            waypoints.add(row);
        }
        return waypoints;
    }

    private static Map<String, Object> captureUnitPath(Object u, TelemetryBridge.FogContext fog) throws Throwable {
        if (!RwHandles.orderableUnitClass.isInstance(u)) {
            return null;
        }
        Object req = RwHandles.unitActivePathRequestField.get(u);
        if (req == null || RwHandles.pathReqCancelledField.getBoolean(req)) {
            return null;
        }
        float tileW = fog != null ? fog.tileWidth : 20.0f;
        float tileH = fog != null ? fog.tileHeight : 20.0f;
        List<Object> nodes = new ArrayList<Object>();
        Object solvedObj = RwHandles.pathReqSolvedNodesField.get(req);
        if (solvedObj instanceof List) {
            List<?> rawNodes = (List<?>) solvedObj;
            int cap = Math.min(rawNodes.size(), MAX_ASTAR_PATH_NODES);
            for (int i = 0; i < cap; i++) {
                Object node = rawNodes.get(i);
                if (node == null) {
                    continue;
                }
                int tx = RwHandles.pathNodeXField.getShort(node);
                int ty = RwHandles.pathNodeYField.getShort(node);
                List<Object> pair = new ArrayList<Object>(2);
                pair.add(Float.valueOf((tx + 0.5f) * tileW));
                pair.add(Float.valueOf((ty + 0.5f) * tileH));
                nodes.add(pair);
            }
        }
        Map<String, Object> path = new LinkedHashMap<String, Object>();
        path.put("ready", Boolean.valueOf(RwHandles.pathReqReadyField.getBoolean(req)));
        path.put("remainingDelay", Float.valueOf(RwHandles.pathReqRemainingDelayField.getFloat(req)));
        path.put("nodes", nodes);
        return path;
    }

    // -------------------------------------------------------------------------
    // Extended memory.map (includeIntel=true)
    // -------------------------------------------------------------------------

    static void populateMapIntel(
            Object engine,
            Object gameMap,
            int tilesX,
            int tilesY,
            int tileW,
            int tileH,
            Map<String, Object> out) throws Throwable {
        List<Map<String, Object>> pools = new ArrayList<Map<String, Object>>();
        if (gameMap != null) {
            Object poolsObj = RwHandles.mapResourcePoolsField.get(gameMap);
            if (poolsObj instanceof List) {
                List<?> rawPools = (List<?>) poolsObj;
                for (int i = 0; i < rawPools.size(); i++) {
                    Object pt = rawPools.get(i);
                    if (pt == null || !RwHandles.pointClass.isInstance(pt)) {
                        continue;
                    }
                    int tx = RwHandles.pointXField.getInt(pt);
                    int ty = RwHandles.pointYField.getInt(pt);
                    Map<String, Object> pRow = new LinkedHashMap<String, Object>();
                    pRow.put("tileX", Integer.valueOf(tx));
                    pRow.put("tileY", Integer.valueOf(ty));
                    pRow.put("x", Float.valueOf((tx + 0.5f) * tileW));
                    pRow.put("y", Float.valueOf((ty + 0.5f) * tileH));
                    pools.add(pRow);
                }
            }
        }
        out.put("resourcePools", pools);

        boolean fogEnabled = gameMap != null && RwHandles.mapFogEnabledField.getBoolean(gameMap);
        boolean fogLos = gameMap != null && RwHandles.mapFogLosField.getBoolean(gameMap);
        boolean fogRevealed = gameMap != null && RwHandles.mapFogRevealedField.getBoolean(gameMap);
        int totalTiles = Math.max(0, tilesX) * Math.max(0, tilesY);
        int exploredTiles = totalTiles;
        int visibleTiles = totalTiles;

        if (fogEnabled && totalTiles > 0) {
            Object playerTeam = RwHandles.playerTeamField.get(engine);
            Object fogObj = playerTeam != null ? RwHandles.teamFogGridField.get(playerTeam) : null;
            if (fogObj instanceof byte[][]) {
                byte[][] grid = (byte[][]) fogObj;
                int exp = 0;
                int vis = 0;
                int maxX = Math.min(tilesX, grid.length);
                for (int tx = 0; tx < maxX; tx++) {
                    byte[] col = grid[tx];
                    if (col == null) {
                        continue;
                    }
                    int maxY = Math.min(tilesY, col.length);
                    for (int ty = 0; ty < maxY; ty++) {
                        byte v = col[ty];
                        if (fogRevealed || v < FOG_UNEXPLORED_VALUE) {
                            exp++;
                        }
                        if (v < FOG_VISIBLE_THRESHOLD) {
                            vis++;
                        }
                    }
                }
                exploredTiles = fogRevealed ? totalTiles : exp;
                visibleTiles = vis;
            }
        }

        float exploredRatio = totalTiles > 0 ? ((float) exploredTiles / (float) totalTiles) : 0.0f;
        float visibleRatio = totalTiles > 0 ? ((float) visibleTiles / (float) totalTiles) : 0.0f;

        Map<String, Object> fog = new LinkedHashMap<String, Object>();
        fog.put("enabled", Boolean.valueOf(fogEnabled));
        fog.put("los", Boolean.valueOf(fogLos));
        fog.put("revealed", Boolean.valueOf(fogRevealed));
        fog.put("exploredTiles", Integer.valueOf(exploredTiles));
        fog.put("visibleTiles", Integer.valueOf(visibleTiles));
        fog.put("totalTiles", Integer.valueOf(totalTiles));
        fog.put("exploredRatio", Float.valueOf(exploredRatio));
        fog.put("visibleRatio", Float.valueOf(visibleRatio));
        out.put("fog", fog);
    }

    // -------------------------------------------------------------------------
    // In-Game Slick2D A* Path Overlay Snapshot (Read-Only, Fog-of-War Aware)
    // -------------------------------------------------------------------------

    static List<EngineBridge.UnitAstarPath> captureUnitAstarPaths(Object engine) {
        List<EngineBridge.UnitAstarPath> result = new ArrayList<EngineBridge.UnitAstarPath>();
        if (!RwHandles.initialized || engine == null || !EngineBridge.isInTasEligibleMatch(engine)) {
            return result;
        }
        try {
            Object liveObj = RwHandles.unitLiveListField.get(null);
            if (!(liveObj instanceof Iterable)) {
                return result;
            }
            TelemetryBridge.FogContext fog = TelemetryBridge.captureFogContext(engine);
            for (Object u : (Iterable<?>) liveObj) {
                if (u == null
                        || !RwHandles.orderableUnitClass.isInstance(u)
                        || RwHandles.unitIsDeadField.getBoolean(u)
                        || RwHandles.treeClass.isInstance(u)) {
                    continue;
                }
                Object req = RwHandles.unitActivePathRequestField.get(u);
                if (req == null || RwHandles.pathReqCancelledField.getBoolean(req)) {
                    continue;
                }
                Object solvedObj = RwHandles.pathReqSolvedNodesField.get(req);
                if (!(solvedObj instanceof List)) {
                    continue;
                }
                List<?> rawNodes = (List<?>) solvedObj;
                if (rawNodes.isEmpty()) {
                    continue;
                }
                Object team = RwHandles.unitTeamField.get(u);
                int teamId = team != null ? RwHandles.teamIdField.getInt(team) : -1;
                float ux = RwHandles.gameObjectXField.getFloat(u);
                float uy = RwHandles.gameObjectYField.getFloat(u);
                boolean fogVisible = TelemetryBridge.isUnitFogVisibleReadOnly(u, team, ux, uy, fog);
                boolean enemy = TelemetryBridge.isEnemyTeam(team, teamId, fog);
                boolean selected = RwHandles.unitSelectedField.getBoolean(u);
                boolean ready = RwHandles.pathReqReadyField.getBoolean(req);

                int count = Math.min(rawNodes.size(), MAX_ASTAR_PATH_NODES);
                float[] coords = new float[count * 2];
                int outIdx = 0;
                for (int i = 0; i < count; i++) {
                    Object node = rawNodes.get(i);
                    if (node == null) {
                        continue;
                    }
                    int tx = RwHandles.pathNodeXField.getShort(node);
                    int ty = RwHandles.pathNodeYField.getShort(node);
                    coords[outIdx++] = (tx + 0.5f) * fog.tileWidth;
                    coords[outIdx++] = (ty + 0.5f) * fog.tileHeight;
                }
                if (outIdx == 0) {
                    continue;
                }
                float[] trimmed = (outIdx == coords.length) ? coords : java.util.Arrays.copyOf(coords, outIdx);
                result.add(new EngineBridge.UnitAstarPath(
                        RwHandles.gameObjectIdField.getLong(u),
                        teamId,
                        teamId == fog.playerTeamId,
                        enemy,
                        selected,
                        fogVisible,
                        ready,
                        ux,
                        uy,
                        trimmed));
            }
        } catch (Throwable t) {
            TasLogger.error("captureUnitAstarPaths failed", t);
        }
        return result;
    }

    // -------------------------------------------------------------------------
    // Pure Read-Only Helper Utilities
    // -------------------------------------------------------------------------

    private static String resolveUnitTypeId(Object unitTypeObj) throws Throwable {
        if (unitTypeObj == null) {
            return "";
        }
        Object idStr = RwHandles.unitTypeIdMethod.invoke(unitTypeObj);
        return idStr != null ? idStr.toString() : "";
    }

    private static int readCostCredits(Object costObj) throws Throwable {
        if (costObj == null || !RwHandles.customCostClass.isInstance(costObj)) {
            return 0;
        }
        return RwHandles.customCostCreditsField.getInt(costObj);
    }

    /**
     * Reads an RW {@code LocaleString} strictly read-only without invoking its mutating {@code b()} cache method.
     */
    private static String readLocaleStringReadOnly(Object localeObj) throws Throwable {
        if (localeObj == null || !RwHandles.localeStringClass.isInstance(localeObj)) {
            return "";
        }
        Object cached = RwHandles.localeStringCachedField.get(localeObj);
        if (cached instanceof String && !((String) cached).isEmpty()) {
            return (String) cached;
        }
        Object entriesObj = RwHandles.localeStringEntriesField.get(localeObj);
        if (entriesObj != null && entriesObj.getClass().isArray()) {
            int len = Array.getLength(entriesObj);
            String fallback = null;
            for (int i = 0; i < len; i++) {
                Object entry = Array.get(entriesObj, i);
                if (entry == null) {
                    continue;
                }
                Object langObj = RwHandles.localeEntryLangField.get(entry);
                Object textObj = RwHandles.localeEntryTextField.get(entry);
                if (!(textObj instanceof String) || ((String) textObj).isEmpty()) {
                    continue;
                }
                String txt = (String) textObj;
                if (langObj == null || "en".equalsIgnoreCase(String.valueOf(langObj))) {
                    return txt;
                }
                if (fallback == null) {
                    fallback = txt;
                }
            }
            if (fallback != null) {
                return fallback;
            }
        }
        Object keyObj = RwHandles.localeStringKeyField.get(localeObj);
        return keyObj instanceof String ? (String) keyObj : "";
    }

    private static String nonNullString(Object obj) {
        return obj != null ? obj.toString() : "";
    }

    private static String invokeStringSafe(java.lang.reflect.Method method, Object target) {
        try {
            Object v = method.invoke(target);
            return v != null ? v.toString() : "";
        } catch (Throwable ignored) {
            // Some custom/mod actions may not provide optional UI strings cleanly.
            return "";
        }
    }

    private static int invokeIntSafe(java.lang.reflect.Method method, Object target, int defaultVal) {
        try {
            Object v = method.invoke(target);
            return v instanceof Number ? ((Number) v).intValue() : defaultVal;
        } catch (Throwable ignored) {
            // Fall back safely if action cost lookup fails.
            return defaultVal;
        }
    }

    private static Object invokeObjSafe(java.lang.reflect.Method method, Object target) {
        try {
            return method.invoke(target);
        } catch (Throwable ignored) {
            // Fall back safely on unexpected custom action implementations.
            return null;
        }
    }
}
