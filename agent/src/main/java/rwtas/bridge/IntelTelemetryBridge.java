package rwtas.bridge;

import rwtas.core.TasLogger;
import rwtas.movie.TasCommand;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Package-internal strictly read-only Pillar 1 engine intel bridge for AI brains/zones,
 * active projectiles, MissionEngine triggers &amp; Survival waves, unit action catalogs,
 * extended unit details (turrets/factory/waypoints/A* paths), and map intel (resource pools &amp; fog).
 *
 * <p>MUST only be invoked on the main Slick2D thread with a valid {@link SingleplayerSessionGuard}.
 * Never mutates engine state.</p>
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

    static List<Map<String, Object>> captureAiTelemetry(
            SingleplayerSessionGuard guard, Object engine, Integer teamFilter) {
        List<Map<String, Object>> aiTeams = new ArrayList<Map<String, Object>>();
        if (guard == null
                || !guard.isForEngine(engine)
                || !IntelHandles.isReady()
                || !SidecarHandles.isReady()
                || !CommandHandles.isReady()
                || !CoreHandles.isReady()) {
            return aiTeams;
        }
        try {
            int maxSlots = CoreHandles.teamMaxSlotsField.getInt(null);
            for (int i = 0; i < maxSlots; i++) {
                Object team = CoreHandles.teamGetByIdMethod.invoke(null, Integer.valueOf(i));
                if (team == null || !SidecarHandles.aiControllerClass.isInstance(team)) {
                    continue;
                }
                int tid = CoreHandles.teamIdField.getInt(team);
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

        Object zonesObj = SidecarHandles.aiZonesQueueField.get(aiTeam);
        if (zonesObj instanceof Collection) {
            for (Object zone : (Collection<?>) zonesObj) {
                if (zone == null || SidecarHandles.aiZoneRemovedField.getBoolean(zone)) {
                    continue;
                }
                if (SidecarHandles.aiBaseZoneClass.isInstance(zone)) {
                    baseZones.add(buildBaseZoneRow(zone));
                } else if (SidecarHandles.aiAttackGroupClass.isInstance(zone)) {
                    attackGroups.add(buildAttackGroupRow(zone));
                } else if (SidecarHandles.aiTransportGroupClass.isInstance(zone)) {
                    transportGroups.add(buildTransportGroupRow(zone));
                }
            }
        }

        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("teamId", Integer.valueOf(teamId));
        row.put("credits", Double.valueOf(SidecarHandles.teamCreditsField.getDouble(aiTeam)));
        row.put("difficulty", Integer.valueOf(SidecarHandles.teamAiDifficultyField.getInt(aiTeam)));
        row.put("defeated", Boolean.valueOf(SidecarHandles.aiDefeatedField.getBoolean(aiTeam)));
        row.put("baseAccum", Float.valueOf(SidecarHandles.aiBaseAccumField.getFloat(aiTeam)));
        row.put("stratCooldown", Float.valueOf(SidecarHandles.aiStratCooldownField.getFloat(aiTeam)));
        row.put("startDelay", Float.valueOf(SidecarHandles.aiStartDelayField.getFloat(aiTeam)));
        row.put("baseZones", baseZones);
        row.put("attackGroups", attackGroups);
        row.put("transportGroups", transportGroups);
        return row;
    }

    private static Map<String, Object> buildBaseZoneRow(Object zone) throws Throwable {
        Object stateObj = IntelHandles.aiBaseStateField.get(zone);
        String state = (stateObj instanceof Enum) ? ((Enum<?>) stateObj).name() : "";

        Object targetTypeObj = IntelHandles.aiBaseTargetBuildingField.get(zone);
        if (targetTypeObj == null) {
            targetTypeObj = IntelHandles.aiBaseTargetFactoryUnitField.get(zone);
        }
        String targetBuildingType = resolveUnitTypeId(targetTypeObj);

        int unaffordablePrice = readCostCredits(IntelHandles.aiBaseUnaffordableBuildingCostField.get(zone));
        if (unaffordablePrice <= 0) {
            unaffordablePrice = readCostCredits(IntelHandles.aiBaseUnaffordableFactoryCostField.get(zone));
        }
        if (unaffordablePrice <= 0) {
            unaffordablePrice = readCostCredits(IntelHandles.aiBaseUnaffordableShortfallField.get(zone));
        }

        Object cachedUnits = IntelHandles.aiBaseUnitsCacheField.get(zone);
        int unitCount = (cachedUnits instanceof Collection) ? ((Collection<?>) cachedUnits).size() : 0;

        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("zoneId", Integer.valueOf(SidecarHandles.aiZoneIdField.getInt(zone)));
        row.put("x", Float.valueOf(IntelHandles.aiZoneXField.getFloat(zone)));
        row.put("y", Float.valueOf(IntelHandles.aiZoneYField.getFloat(zone)));
        row.put("radius", Float.valueOf(IntelHandles.aiZoneRadiusField.getFloat(zone)));
        row.put("state", state);
        row.put("underAttack", Boolean.valueOf(SidecarHandles.aiBaseUnderAttackField.getBoolean(zone)));
        row.put("underAttackTimer", Float.valueOf(SidecarHandles.aiBaseAttackTimerField.getFloat(zone)));
        row.put("buildDelay", Float.valueOf(IntelHandles.aiBaseBuildDelayField.getFloat(zone)));
        row.put("targetBuildingType", targetBuildingType);
        row.put("unaffordablePrice", Integer.valueOf(unaffordablePrice));
        row.put("builders", Integer.valueOf(SidecarHandles.aiBaseJField.getInt(zone)));
        row.put("idleBuilders", Integer.valueOf(SidecarHandles.aiBaseKField.getInt(zone)));
        row.put("unitCount", Integer.valueOf(unitCount));
        return row;
    }

    private static Map<String, Object> buildAttackGroupRow(Object zone) throws Throwable {
        float x = IntelHandles.aiZoneXField.getFloat(zone);
        float y = IntelHandles.aiZoneYField.getFloat(zone);
        List<Long> members = extractGroupMemberIds(zone);

        Object targetUnit = SidecarHandles.aiAtkTargetUnitField.get(zone);
        long targetUnitId = -1L;
        float targetX = x;
        float targetY = y;
        if (targetUnit != null) {
            targetUnitId = CommandHandles.gameObjectIdField.getLong(targetUnit);
            targetX = CommandHandles.gameObjectXField.getFloat(targetUnit);
            targetY = CommandHandles.gameObjectYField.getFloat(targetUnit);
        }

        Object moveTypeObj = SidecarHandles.aiAtkMoveTypeField.get(zone);
        String moveType = (moveTypeObj instanceof Enum) ? ((Enum<?>) moveTypeObj).name() : "";

        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("zoneId", Integer.valueOf(SidecarHandles.aiZoneIdField.getInt(zone)));
        row.put("x", Float.valueOf(x));
        row.put("y", Float.valueOf(y));
        row.put("radius", Float.valueOf(IntelHandles.aiZoneRadiusField.getFloat(zone)));
        row.put("attacking", Boolean.valueOf(SidecarHandles.aiAtkAttackingField.getBoolean(zone)));
        row.put("staging", Boolean.valueOf(SidecarHandles.aiAtkStagingField.getBoolean(zone)));
        row.put("desiredSize", Integer.valueOf(IntelHandles.aiAtkDesiredSizeField.getInt(zone)));
        row.put("memberUnitIds", members);
        row.put("memberCount", Integer.valueOf(members.size()));
        row.put("waitTimer", Float.valueOf(SidecarHandles.aiAtkWaitTimerField.getFloat(zone)));
        row.put("stageTimer", Float.valueOf(SidecarHandles.aiAtkStageElapsedField.getFloat(zone)));
        row.put("targetX", Float.valueOf(targetX));
        row.put("targetY", Float.valueOf(targetY));
        row.put("targetUnitId", Long.valueOf(targetUnitId));
        row.put("moveType", moveType);
        return row;
    }

    private static Map<String, Object> buildTransportGroupRow(Object zone) throws Throwable {
        List<Long> members = extractGroupMemberIds(zone);
        Object targetUnit = IntelHandles.aiTransTargetUnitField.get(zone);
        long targetUnitId = targetUnit != null ? CommandHandles.gameObjectIdField.getLong(targetUnit) : -1L;

        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("zoneId", Integer.valueOf(SidecarHandles.aiZoneIdField.getInt(zone)));
        row.put("x", Float.valueOf(IntelHandles.aiZoneXField.getFloat(zone)));
        row.put("y", Float.valueOf(IntelHandles.aiZoneYField.getFloat(zone)));
        row.put("radius", Float.valueOf(IntelHandles.aiZoneRadiusField.getFloat(zone)));
        row.put("ready", Boolean.valueOf(IntelHandles.aiTransReadyField.getBoolean(zone)));
        row.put("desiredCount", Integer.valueOf(SidecarHandles.aiTransDesiredCountField.getInt(zone)));
        row.put("memberUnitIds", members);
        row.put("memberCount", Integer.valueOf(members.size()));
        row.put("targetX", Float.valueOf(IntelHandles.aiTransTargetXField.getFloat(zone)));
        row.put("targetY", Float.valueOf(IntelHandles.aiTransTargetYField.getFloat(zone)));
        row.put("targetUnitId", Long.valueOf(targetUnitId));
        return row;
    }

    private static List<Long> extractGroupMemberIds(Object group) throws Throwable {
        List<Long> ids = new ArrayList<Long>();
        Object membersObj = IntelHandles.aiGroupMembersField.get(group);
        if (membersObj instanceof List) {
            List<?> list = (List<?>) membersObj;
            for (int i = 0; i < list.size(); i++) {
                Object u = list.get(i);
                if (u != null && !CommandHandles.unitIsDeadField.getBoolean(u)) {
                    ids.add(Long.valueOf(CommandHandles.gameObjectIdField.getLong(u)));
                }
            }
        }
        return ids;
    }

    // -------------------------------------------------------------------------
    // memory.projectiles
    // -------------------------------------------------------------------------

    static List<Map<String, Object>> captureProjectileTelemetry(
            SingleplayerSessionGuard guard, Object engine, Integer teamFilter, int limit) {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        if (guard == null
                || !guard.isForEngine(engine)
                || !IntelHandles.isReady()
                || !SidecarHandles.isReady()
                || !CommandHandles.isReady()
                || !CoreHandles.isReady()) {
            return result;
        }
        int cap = limit > 0 ? Math.min(limit, MAX_PROJECTILE_LIMIT) : DEFAULT_PROJECTILE_LIMIT;
        try {
            Object activeObj = IntelHandles.projActiveListField.get(null);
            if (!(activeObj instanceof Iterable)) {
                return result;
            }
            for (Object p : (Iterable<?>) activeObj) {
                if (p == null || !SidecarHandles.projectileClass.isInstance(p)) {
                    continue;
                }
                if (IntelHandles.gameObjectDeletedField.getBoolean(p)) {
                    continue;
                }
                Object srcUnit = IntelHandles.projSourceUnitField.get(p);
                long sourceUnitId = -1L;
                int teamId = -1;
                if (srcUnit != null) {
                    sourceUnitId = CommandHandles.gameObjectIdField.getLong(srcUnit);
                    Object srcTeam = CommandHandles.unitTeamField.get(srcUnit);
                    if (srcTeam != null) {
                        teamId = CoreHandles.teamIdField.getInt(srcTeam);
                    }
                }
                if (teamFilter != null && teamFilter.intValue() != teamId) {
                    continue;
                }
                Object tgtUnit = IntelHandles.projTargetUnitField.get(p);
                long targetUnitId = tgtUnit != null ? CommandHandles.gameObjectIdField.getLong(tgtUnit) : -1L;

                float vx = SidecarHandles.projVelXField.getFloat(p);
                float vy = SidecarHandles.projVelYField.getFloat(p);
                float vz = SidecarHandles.projVelZField.getFloat(p);
                if (vx == 0.0f && vy == 0.0f && vz == 0.0f) {
                    float speed = IntelHandles.projSpeedField.getFloat(p);
                    if (speed != 0.0f) {
                        double rad = Math.toRadians(IntelHandles.projHeadingField.getFloat(p));
                        vx = (float) (Math.cos(rad) * speed);
                        vy = (float) (Math.sin(rad) * speed);
                    }
                }

                boolean ballistic = IntelHandles.projBallisticField.getBoolean(p);
                boolean targetGround = IntelHandles.projTargetGroundField.getBoolean(p);
                boolean homing = tgtUnit != null && !ballistic && !targetGround;

                Map<String, Object> row = new LinkedHashMap<String, Object>();
                row.put("id", Long.valueOf(CommandHandles.gameObjectIdField.getLong(p)));
                row.put("team", Integer.valueOf(teamId));
                row.put("x", Float.valueOf(CommandHandles.gameObjectXField.getFloat(p)));
                row.put("y", Float.valueOf(CommandHandles.gameObjectYField.getFloat(p)));
                row.put("z", Float.valueOf(IntelHandles.gameObjectZField.getFloat(p)));
                row.put("vx", Float.valueOf(vx));
                row.put("vy", Float.valueOf(vy));
                row.put("vz", Float.valueOf(vz));
                row.put("sourceUnitId", Long.valueOf(sourceUnitId));
                row.put("targetUnitId", Long.valueOf(targetUnitId));
                row.put("directDamage", Float.valueOf(IntelHandles.projDirectDamageField.getFloat(p)));
                row.put("areaDamage", Float.valueOf(IntelHandles.projAreaDamageField.getFloat(p)));
                row.put("splashRadius", Float.valueOf(IntelHandles.projSplashRadiusField.getFloat(p)));
                row.put("homing", Boolean.valueOf(homing));
                row.put("remainingLife", Float.valueOf(IntelHandles.projRemainingLifeField.getFloat(p)));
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

    static Map<String, Object> captureTriggerTelemetry(SingleplayerSessionGuard guard, Object engine) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        Map<String, Object> survival = new LinkedHashMap<String, Object>();
        List<Map<String, Object>> triggers = new ArrayList<Map<String, Object>>();

        boolean hasMission = false;
        boolean isSkirmish = false;
        boolean survivalActive = false;
        int waveNumber = 0;
        float waveTimer = 0.0f;

        if (guard != null && guard.isForEngine(engine) && IntelHandles.isReady() && CoreHandles.isReady()) {
            try {
                Object mission = CoreHandles.missionEngineField.get(engine);
                if (mission != null) {
                    hasMission = true;
                    isSkirmish = IntelHandles.missionIsSkirmishField.getBoolean(mission);
                    survivalActive = IntelHandles.missionSurvivalActiveField.getBoolean(mission);
                    waveNumber = IntelHandles.missionWaveNumberField.getInt(mission);
                    waveTimer = IntelHandles.missionWaveTimerField.getFloat(mission);
                    Object listObj = IntelHandles.missionTriggersListField.get(mission);
                    if (listObj instanceof List) {
                        List<?> rawList = (List<?>) listObj;
                        for (int i = 0; i < rawList.size(); i++) {
                            Object trig = rawList.get(i);
                            if (trig != null && IntelHandles.mapTriggerClass.isInstance(trig)) {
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
        String id = nonNullString(IntelHandles.triggerIdField.get(trig));
        String rawId = nonNullString(IntelHandles.triggerRawIdField.get(trig));
        if (id.isEmpty()) {
            id = rawId;
        }
        String name = nonNullString(IntelHandles.triggerNameField.get(trig));
        if (name.isEmpty()) {
            name = rawId;
        }
        Object typeObj = IntelHandles.triggerTypeField.get(trig);
        String type = (typeObj instanceof Enum) ? ((Enum<?>) typeObj).name() : "";

        Object teamObj = IntelHandles.triggerTeamField.get(trig);
        int teamId = teamObj != null ? CoreHandles.teamIdField.getInt(teamObj) : -1;

        boolean activated = IntelHandles.triggerActivatedField.getBoolean(trig);
        int repeatCount = IntelHandles.triggerRepeatCountField.getInt(trig);
        int repeatDelayMs = IntelHandles.triggerRepeatDelayMsField.getInt(trig);
        boolean repeat = repeatDelayMs > 0 || repeatCount > 0;
        int warmupMs = IntelHandles.triggerWarmupMsField.getInt(trig);
        int delayMs = IntelHandles.triggerDelayMsField.getInt(trig);
        int warmupStartMs = IntelHandles.triggerWarmupStartMsField.getInt(trig);
        int activatedMs = IntelHandles.triggerActivatedMsField.getInt(trig);
        int timerMs = warmupStartMs >= 0 ? warmupStartMs : activatedMs;

        String text = readLocaleStringReadOnly(IntelHandles.triggerTextField.get(trig));
        if (text.isEmpty()) {
            text = readLocaleStringReadOnly(IntelHandles.triggerGlobalMsgField.get(trig));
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
            SingleplayerSessionGuard guard,
            Object engine,
            Long unitIdFilter,
            String unitTypeFilter,
            Integer teamFilter) {
        Map<String, Object> unitTypes = new LinkedHashMap<String, Object>();
        if (guard == null
                || !guard.isForEngine(engine)
                || !IntelHandles.isReady()
                || !CommandHandles.isReady()
                || !CoreHandles.isReady()) {
            return unitTypes;
        }
        String normTypeFilter = (unitTypeFilter != null && !unitTypeFilter.trim().isEmpty())
                ? unitTypeFilter.trim()
                : null;
        try {
            Object liveObj = CommandHandles.unitLiveListField.get(null);
            if (!(liveObj instanceof Iterable)) {
                return unitTypes;
            }
            for (Object u : (Iterable<?>) liveObj) {
                if (u == null
                        || !CommandHandles.unitClass.isInstance(u)
                        || CommandHandles.unitIsDeadField.getBoolean(u)
                        || CommandHandles.treeClass.isInstance(u)) {
                    continue;
                }
                if (unitIdFilter != null && CommandHandles.gameObjectIdField.getLong(u) != unitIdFilter.longValue()) {
                    continue;
                }
                if (teamFilter != null) {
                    Object team = CommandHandles.unitTeamField.get(u);
                    int tid = team != null ? CoreHandles.teamIdField.getInt(team) : -1;
                    if (tid != teamFilter.intValue()) {
                        continue;
                    }
                }
                String typeId = resolveUnitTypeId(CommandHandles.unitGetTypeMethod.invoke(u));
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
        Object actionsObj = CommandHandles.unitGetActionsMethod.invoke(u);
        if (!(actionsObj instanceof List)) {
            return out;
        }
        List<?> actions = (List<?>) actionsObj;
        for (int i = 0; i < actions.size(); i++) {
            Object act = actions.get(i);
            if (act == null || !CommandHandles.unitActionClass.isInstance(act)) {
                continue;
            }
            Object aidObj = CommandHandles.actionGetIdMethod.invoke(act);
            if (aidObj == null) {
                continue;
            }
            Object rawId = CommandHandles.actionIdValueMethod.invoke(aidObj);
            String actionId = TasCommand.normalizeActionId(rawId != null ? rawId.toString() : null);
            if (actionId == null || actionId.isEmpty()) {
                continue;
            }
            String title = invokeStringSafe(IntelHandles.actionTitleMethod, act);
            String description = invokeStringSafe(IntelHandles.actionDescriptionMethod, act);
            int creditsCost = invokeIntSafe(IntelHandles.actionCreditsCostMethod, act, 0);
            boolean isQueue = Boolean.TRUE.equals(invokeObjSafe(IntelHandles.actionIsQueueMethod, act))
                    || IntelHandles.queueUnitActionClass.isInstance(act);
            float buildSpeed = 0.0f;
            if (IntelHandles.queueUnitActionClass.isInstance(act)) {
                Object bsObj = invokeObjSafe(IntelHandles.queueActionBuildSpeedMethod, act);
                if (bsObj instanceof Number) {
                    float rawSpeed = ((Number) bsObj).floatValue();
                    if (rawSpeed > 0.0f && !Float.isNaN(rawSpeed) && !Float.isInfinite(rawSpeed)) {
                        buildSpeed = rawSpeed;
                    }
                }
            }
            int buildTimeTicks = buildSpeed > 0.0f ? (int) Math.ceil(1.0 / (double) buildSpeed) : 0;
            String buildUnitType = resolveUnitTypeId(invokeObjSafe(IntelHandles.actionBuildUnitTypeMethod, act));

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
            SingleplayerSessionGuard guard,
            Object u,
            TelemetryBridge.FogContext fog,
            Map<String, Object> row) throws Throwable {
        if (guard == null || u == null || row == null || !IntelHandles.isReady()) {
            return;
        }
        row.put("z", Float.valueOf(IntelHandles.gameObjectZField.getFloat(u)));
        row.put("facing", Float.valueOf(IntelHandles.unitFacingField.getFloat(u)));
        row.put("vx", Float.valueOf(IntelHandles.unitVelXField.getFloat(u)));
        row.put("vy", Float.valueOf(IntelHandles.unitVelYField.getFloat(u)));
        row.put("turrets", captureTurrets(u));
        row.put("factory", captureFactoryState(u));
        row.put("waypoints", captureActiveWaypoints(u));
        row.put("path", captureUnitPath(u, fog));
    }

    private static List<Map<String, Object>> captureTurrets(Object u) throws Throwable {
        List<Map<String, Object>> turrets = new ArrayList<Map<String, Object>>();
        if (!SidecarHandles.isReady() || !TelemetryHandles.isReady()) {
            return turrets;
        }
        Object turretsObj = SidecarHandles.unitTurretsField.get(u);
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
            row.put("angle", Float.valueOf(IntelHandles.turretAngleField.getFloat(t)));
            row.put("reload", Float.valueOf(TelemetryHandles.turretReloadTimerField.getFloat(t)));
            row.put("warmup", Float.valueOf(TelemetryHandles.turretShootDelayField.getFloat(t)));
            turrets.add(row);
        }
        return turrets;
    }

    private static Map<String, Object> captureFactoryState(Object u) throws Throwable {
        if (!IntelHandles.factoryInterfaceClass.isInstance(u)) {
            return null;
        }
        Object mgr = null;
        if (IntelHandles.factoryBuildingClass.isInstance(u)) {
            mgr = IntelHandles.factoryBuildingManagerField.get(u);
        } else if (IntelHandles.customUnitClass.isInstance(u)) {
            mgr = IntelHandles.customUnitFactoryManagerField.get(u);
        }

        Object queueObj = mgr != null
                ? IntelHandles.factoryMgrQueueField.get(mgr)
                : IntelHandles.factoryGetQueueMethod.invoke(u);
        Object activeItem = mgr != null
                ? IntelHandles.factoryMgrActiveItemField.get(mgr)
                : IntelHandles.factoryGetActiveItemMethod.invoke(u);
        float activeProgress = mgr != null
                ? Math.max(0.0f, IntelHandles.factoryMgrActiveProgressField.getFloat(mgr))
                : (activeItem != null
                        ? Math.max(0.0f, IntelHandles.queueItemProgressField.getFloat(activeItem))
                        : 0.0f);

        Float rallyX = null;
        Float rallyY = null;
        if (mgr != null && CommandHandles.isReady()) {
            Object rallyPt = IntelHandles.factoryMgrRallyPointField.get(mgr);
            if (rallyPt != null) {
                rallyX = Float.valueOf(CommandHandles.pointFXField.getFloat(rallyPt));
                rallyY = Float.valueOf(CommandHandles.pointFYField.getFloat(rallyPt));
            }
        }

        List<Map<String, Object>> queueRows = new ArrayList<Map<String, Object>>();
        if (queueObj instanceof List) {
            List<?> items = (List<?>) queueObj;
            for (int i = 0; i < items.size(); i++) {
                Object item = items.get(i);
                if (item == null || !IntelHandles.factoryQueueItemClass.isInstance(item)) {
                    continue;
                }
                Object aidObj = IntelHandles.queueItemActionIdField.get(item);
                String actionId = "";
                if (aidObj != null && CommandHandles.isReady()) {
                    Object raw = CommandHandles.actionIdValueMethod.invoke(aidObj);
                    String norm = TasCommand.normalizeActionId(raw != null ? raw.toString() : null);
                    if (norm != null) {
                        actionId = norm;
                    }
                }
                String unitType = resolveUnitTypeId(IntelHandles.queueItemUnitTypeField.get(item));
                int count = IntelHandles.queueItemCountField.getInt(item);
                float rawProg = IntelHandles.queueItemProgressField.getFloat(item);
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
        if (!CommandHandles.isReady() || !CommandHandles.orderableUnitClass.isInstance(u)) {
            return waypoints;
        }
        int count = IntelHandles.unitWaypointCountField.getInt(u);
        Object arrObj = IntelHandles.unitWaypointArrayField.get(u);
        if (count <= 0 || arrObj == null || !arrObj.getClass().isArray()) {
            return waypoints;
        }
        int len = Math.min(count, Array.getLength(arrObj));
        for (int i = 0; i < len; i++) {
            Object wp = Array.get(arrObj, i);
            if (wp == null) {
                continue;
            }
            Object typeObj = CommandHandles.wpTypeField.get(wp);
            String typeName = (typeObj instanceof Enum) ? ((Enum<?>) typeObj).name() : "move";
            long targetUnitId = CommandHandles.wpTargetIdField.getLong(wp);
            if (targetUnitId == -1L) {
                Object tgtUnit = CommandHandles.wpTargetUnitField.get(wp);
                if (tgtUnit != null) {
                    targetUnitId = CommandHandles.gameObjectIdField.getLong(tgtUnit);
                }
            }
            String buildType = resolveUnitTypeId(CommandHandles.wpBuildTypeField.get(wp));

            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("type", typeName);
            row.put("x", Float.valueOf(CommandHandles.wpXField.getFloat(wp)));
            row.put("y", Float.valueOf(CommandHandles.wpYField.getFloat(wp)));
            row.put("targetUnitId", Long.valueOf(targetUnitId));
            row.put("buildType", buildType);
            waypoints.add(row);
        }
        return waypoints;
    }

    private static Map<String, Object> captureUnitPath(Object u, TelemetryBridge.FogContext fog) throws Throwable {
        if (!CommandHandles.isReady()
                || !SidecarHandles.isReady()
                || !CommandHandles.orderableUnitClass.isInstance(u)) {
            return null;
        }
        Object req = SidecarHandles.unitActivePathRequestField.get(u);
        if (req == null || SidecarHandles.pathReqCancelledField.getBoolean(req)) {
            return null;
        }
        float tileW = fog != null ? fog.tileWidth : 20.0f;
        float tileH = fog != null ? fog.tileHeight : 20.0f;
        List<Object> nodes = new ArrayList<Object>();
        Object solvedObj = SidecarHandles.pathReqSolvedNodesField.get(req);
        if (solvedObj instanceof List) {
            List<?> rawNodes = (List<?>) solvedObj;
            int cap = Math.min(rawNodes.size(), MAX_ASTAR_PATH_NODES);
            for (int i = 0; i < cap; i++) {
                Object node = rawNodes.get(i);
                if (node == null) {
                    continue;
                }
                int tx = SidecarHandles.pathNodeXField.getShort(node);
                int ty = SidecarHandles.pathNodeYField.getShort(node);
                List<Object> pair = new ArrayList<Object>(2);
                pair.add(Float.valueOf((tx + 0.5f) * tileW));
                pair.add(Float.valueOf((ty + 0.5f) * tileH));
                nodes.add(pair);
            }
        }
        Map<String, Object> path = new LinkedHashMap<String, Object>();
        path.put("ready", Boolean.valueOf(SidecarHandles.pathReqReadyField.getBoolean(req)));
        path.put("remainingDelay", Float.valueOf(SidecarHandles.pathReqRemainingDelayField.getFloat(req)));
        path.put("nodes", nodes);
        return path;
    }

    // -------------------------------------------------------------------------
    // Extended memory.map (includeIntel=true)
    // -------------------------------------------------------------------------

    static void populateMapIntel(
            SingleplayerSessionGuard guard,
            Object engine,
            Object gameMap,
            int tilesX,
            int tilesY,
            int tileW,
            int tileH,
            Map<String, Object> out) throws Throwable {
        if (guard == null
                || !guard.isForEngine(engine)
                || out == null
                || !IntelHandles.isReady()
                || !TelemetryHandles.isReady()
                || !CoreHandles.isReady()) {
            return;
        }
        List<Map<String, Object>> pools = new ArrayList<Map<String, Object>>();
        if (gameMap != null) {
            Object poolsObj = IntelHandles.mapResourcePoolsField.get(gameMap);
            if (poolsObj instanceof List) {
                List<?> rawPools = (List<?>) poolsObj;
                for (int i = 0; i < rawPools.size(); i++) {
                    Object pt = rawPools.get(i);
                    if (pt == null || !IntelHandles.pointClass.isInstance(pt)) {
                        continue;
                    }
                    int tx = IntelHandles.pointXField.getInt(pt);
                    int ty = IntelHandles.pointYField.getInt(pt);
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

        boolean fogEnabled = gameMap != null && TelemetryHandles.mapFogEnabledField.getBoolean(gameMap);
        boolean fogLos = gameMap != null && TelemetryHandles.mapFogLosField.getBoolean(gameMap);
        boolean fogRevealed = gameMap != null && TelemetryHandles.mapFogRevealedField.getBoolean(gameMap);
        int totalTiles = Math.max(0, tilesX) * Math.max(0, tilesY);
        int exploredTiles = totalTiles;
        int visibleTiles = totalTiles;

        if (fogEnabled && totalTiles > 0) {
            Object playerTeam = CoreHandles.playerTeamField.get(engine);
            Object fogObj = playerTeam != null ? TelemetryHandles.teamFogGridField.get(playerTeam) : null;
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

    static List<EngineBridge.UnitAstarPath> captureUnitAstarPaths(
            SingleplayerSessionGuard guard, Object engine) {
        List<EngineBridge.UnitAstarPath> result = new ArrayList<EngineBridge.UnitAstarPath>();
        if (guard == null
                || !guard.isForEngine(engine)
                || !IntelHandles.isReady()
                || !SidecarHandles.isReady()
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
            TelemetryBridge.FogContext fog = TelemetryBridge.captureFogContext(engine);
            for (Object u : (Iterable<?>) liveObj) {
                if (u == null
                        || !CommandHandles.orderableUnitClass.isInstance(u)
                        || CommandHandles.unitIsDeadField.getBoolean(u)
                        || CommandHandles.treeClass.isInstance(u)) {
                    continue;
                }
                Object req = SidecarHandles.unitActivePathRequestField.get(u);
                if (req == null || SidecarHandles.pathReqCancelledField.getBoolean(req)) {
                    continue;
                }
                Object solvedObj = SidecarHandles.pathReqSolvedNodesField.get(req);
                if (!(solvedObj instanceof List)) {
                    continue;
                }
                List<?> rawNodes = (List<?>) solvedObj;
                if (rawNodes.isEmpty()) {
                    continue;
                }
                Object team = CommandHandles.unitTeamField.get(u);
                int teamId = team != null ? CoreHandles.teamIdField.getInt(team) : -1;
                float ux = CommandHandles.gameObjectXField.getFloat(u);
                float uy = CommandHandles.gameObjectYField.getFloat(u);
                boolean fogVisible = TelemetryBridge.isUnitFogVisibleReadOnly(u, team, ux, uy, fog);
                boolean enemy = TelemetryBridge.isEnemyTeam(team, teamId, fog);
                boolean selected = TelemetryHandles.unitSelectedField.getBoolean(u);
                boolean ready = SidecarHandles.pathReqReadyField.getBoolean(req);

                int count = Math.min(rawNodes.size(), MAX_ASTAR_PATH_NODES);
                float[] coords = new float[count * 2];
                int outIdx = 0;
                for (int i = 0; i < count; i++) {
                    Object node = rawNodes.get(i);
                    if (node == null) {
                        continue;
                    }
                    int tx = SidecarHandles.pathNodeXField.getShort(node);
                    int ty = SidecarHandles.pathNodeYField.getShort(node);
                    coords[outIdx++] = (tx + 0.5f) * fog.tileWidth;
                    coords[outIdx++] = (ty + 0.5f) * fog.tileHeight;
                }
                if (outIdx == 0) {
                    continue;
                }
                float[] trimmed = (outIdx == coords.length) ? coords : Arrays.copyOf(coords, outIdx);
                result.add(new EngineBridge.UnitAstarPath(
                        CommandHandles.gameObjectIdField.getLong(u),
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
        if (unitTypeObj == null || !CommandHandles.isReady()) {
            return "";
        }
        Object idStr = CommandHandles.unitTypeIdMethod.invoke(unitTypeObj);
        return idStr != null ? idStr.toString() : "";
    }

    private static int readCostCredits(Object costObj) throws Throwable {
        if (costObj == null || !IntelHandles.customCostClass.isInstance(costObj)) {
            return 0;
        }
        return IntelHandles.customCostCreditsField.getInt(costObj);
    }

    /**
     * Reads an RW {@code LocaleString} strictly read-only without invoking its mutating {@code b()} cache method.
     */
    private static String readLocaleStringReadOnly(Object localeObj) throws Throwable {
        if (localeObj == null || !IntelHandles.localeStringClass.isInstance(localeObj)) {
            return "";
        }
        Object cached = IntelHandles.localeStringCachedField.get(localeObj);
        if (cached instanceof String && !((String) cached).isEmpty()) {
            return (String) cached;
        }
        Object entriesObj = IntelHandles.localeStringEntriesField.get(localeObj);
        if (entriesObj != null && entriesObj.getClass().isArray()) {
            int len = Array.getLength(entriesObj);
            String fallback = null;
            for (int i = 0; i < len; i++) {
                Object entry = Array.get(entriesObj, i);
                if (entry == null) {
                    continue;
                }
                Object langObj = IntelHandles.localeEntryLangField.get(entry);
                Object textObj = IntelHandles.localeEntryTextField.get(entry);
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
        Object keyObj = IntelHandles.localeStringKeyField.get(localeObj);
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
