package rwtas.bridge;

import rwtas.core.TasLogger;
import rwtas.savestate.SavestateSidecar;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Package-internal bridge for {@code Team}, {@code AIController}, AI zones/groups,
 * unit AI links, and AI {@code UnitMix} canonicalization.
 */
final class TeamAiSidecarBridge {

    private TeamAiSidecarBridge() {
    }

    static void clearAllTeamSlots() {
        if (!RwHandles.initialized || RwHandles.teamClearAllMethod == null) {
            return;
        }
        try {
            RwHandles.teamClearAllMethod.invoke(null);
        } catch (Throwable t) {
            TasLogger.error("Failed to clear stale team slots", t);
        }
    }

    static void syncTeamUnitCaps() {
        if (!RwHandles.initialized || RwHandles.teamSyncUnitCapsMethod == null) {
            return;
        }
        try {
            RwHandles.teamSyncUnitCapsMethod.invoke(null);
        } catch (Throwable t) {
            TasLogger.error("Failed to sync Tick-0 team unit caps", t);
        }
    }

    static void syncUnlockedAiDifficulty(Object engine) {
        try {
            Object settings = RwHandles.settingsField.get(engine);
            if (settings == null) {
                return;
            }
            int globalDiff = RwHandles.settingsAiDifficultyField.getInt(settings);
            syncUnlockedAiDifficulty(engine, globalDiff);
        } catch (Throwable t) {
            TasLogger.error("Failed to sync AI difficulty across teams", t);
        }
    }

    static void syncUnlockedAiDifficulty(Object engine, int defaultDifficulty) {
        if (!RwHandles.initialized || engine == null) {
            return;
        }
        try {
            int maxSlots = RwHandles.teamMaxSlotsField.getInt(null);
            for (int i = 0; i < maxSlots; i++) {
                Object team = RwHandles.teamGetByIdMethod.invoke(null, i);
                if (team != null
                        && RwHandles.teamIsAiField.getBoolean(team)
                        && !RwHandles.teamAiDiffLockedField.getBoolean(team)) {
                    Object override = RwHandles.teamAiDiffOverrideField.get(team);
                    int target = (override instanceof Integer) ? ((Integer) override).intValue() : defaultDifficulty;
                    RwHandles.teamAiDifficultyField.setInt(team, target);
                }
            }
        } catch (Throwable t) {
            TasLogger.error("Failed to sync AI difficulty across teams", t);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    static void canonicalizeAiUnitMixList(List<?> list) {
        if (!RwHandles.initialized || list == null || list.size() <= 1 || RwHandles.aiUnitMixEntryClass == null) {
            return;
        }
        Object first = list.get(0);
        if (first == null || !RwHandles.aiUnitMixEntryClass.isInstance(first)) {
            return;
        }
        try {
            Collections.sort((List) list, new Comparator<Object>() {
                @Override
                public int compare(Object a, Object b) {
                    return getMixEntryUnitTypeId(a).compareTo(getMixEntryUnitTypeId(b));
                }
            });
        } catch (Throwable t) {
            TasLogger.warn("Failed to canonicalize AI unit mix list: " + t.getMessage());
        }
    }

    private static String getMixEntryUnitTypeId(Object entry) {
        if (entry == null) {
            return "";
        }
        try {
            Object ut = RwHandles.aiMixEntryUnitTypeField.get(entry);
            if (ut == null) {
                return "";
            }
            Object id = RwHandles.unitTypeIdMethod.invoke(ut);
            return id != null ? id.toString() : "";
        } catch (Throwable t) {
            return "";
        }
    }

    static long makeBaseZoneKey(int teamId, int zoneId) {
        return (((long) teamId) << 32) | (zoneId & 0xFFFFFFFFL);
    }

    static SavestateSidecar.TeamSnapshot[] captureTeamSnapshots() throws Throwable {
        int maxSlots = RwHandles.teamMaxSlotsField.getInt(null);
        List<SavestateSidecar.TeamSnapshot> list = new ArrayList<SavestateSidecar.TeamSnapshot>();
        for (int i = 0; i < maxSlots; i++) {
            Object team = RwHandles.teamGetByIdMethod.invoke(null, Integer.valueOf(i));
            if (team == null) {
                continue;
            }
            SavestateSidecar.AiTeamSnapshot aiState = RwHandles.aiControllerClass.isInstance(team)
                    ? captureAiTeamSnapshot(team)
                    : null;
            Object statsCache = RwHandles.teamStatsCacheField.get(team);
            int cachedCap = statsCache != null ? RwHandles.teamStatsUnitCapField.getInt(statsCache) : -1;
            int cachedCnt = statsCache != null ? RwHandles.teamStatsUnitCountField.getInt(statsCache) : -1;
            list.add(new SavestateSidecar.TeamSnapshot(
                    i,
                    RwHandles.teamCreditsField.getDouble(team),
                    RwHandles.teamCreditsPrevField.getDouble(team),
                    RwHandles.teamCreditsChangeField.getInt(team),
                    RwHandles.teamLastPingTimeField.getLong(team),
                    RwHandles.teamResourceTimerField.getFloat(team),
                    RwHandles.teamDefeatStartMsField.getInt(team),
                    RwHandles.teamStatsDirtyField.getBoolean(team),
                    RwHandles.teamHasHadUnitsField.getBoolean(team),
                    RwHandles.teamHasHadCcField.getBoolean(team),
                    RwHandles.teamPeakUnitsField.getInt(team),
                    cachedCap,
                    cachedCnt,
                    aiState));
        }
        return list.toArray(new SavestateSidecar.TeamSnapshot[list.size()]);
    }

    private static SavestateSidecar.AiTeamSnapshot captureAiTeamSnapshot(Object aiTeam) throws Throwable {
        Object borderUnit = RwHandles.aiDamagingBorderField.get(aiTeam);
        long damagingBorderId = borderUnit != null ? RwHandles.gameObjectIdField.getLong(borderUnit) : -1L;

        List<SavestateSidecar.AiBaseZoneSnapshot> baseZones = new ArrayList<SavestateSidecar.AiBaseZoneSnapshot>();
        List<SavestateSidecar.AiAttackGroupSnapshot> attackGroups =
                new ArrayList<SavestateSidecar.AiAttackGroupSnapshot>();
        List<SavestateSidecar.AiTransportGroupSnapshot> transportGroups =
                new ArrayList<SavestateSidecar.AiTransportGroupSnapshot>();

        Object zonesObj = RwHandles.aiZonesQueueField.get(aiTeam);
        if (zonesObj instanceof Collection) {
            for (Object zone : (Collection<?>) zonesObj) {
                if (zone == null) {
                    continue;
                }
                int zoneId = RwHandles.aiZoneIdField.getInt(zone);
                boolean removed = RwHandles.aiZoneRemovedField.getBoolean(zone);
                if (RwHandles.aiBaseZoneClass.isInstance(zone)) {
                    baseZones.add(captureBaseZoneSnapshot(zone, zoneId, removed));
                } else if (RwHandles.aiAttackGroupClass.isInstance(zone)) {
                    attackGroups.add(captureAttackGroupSnapshot(zone, zoneId, removed));
                } else if (RwHandles.aiTransportGroupClass.isInstance(zone)) {
                    transportGroups.add(captureTransportGroupSnapshot(zone, zoneId, removed));
                }
            }
        }

        return new SavestateSidecar.AiTeamSnapshot(
                RwHandles.aiBaseAccumField.getFloat(aiTeam),
                RwHandles.aiBaseElapsedField.getFloat(aiTeam),
                RwHandles.aiStratCooldownField.getFloat(aiTeam),
                RwHandles.aiStratElapsedField.getFloat(aiTeam),
                RwHandles.aiDefeatedField.getBoolean(aiTeam),
                RwHandles.aiDefenseCountField.getInt(aiTeam),
                RwHandles.aiWaterCountField.getInt(aiTeam),
                RwHandles.aiFirstRunDelayedField.getBoolean(aiTeam),
                RwHandles.aiFirstRunPoolsField.getBoolean(aiTeam),
                damagingBorderId,
                RwHandles.aiCachedDifficultyField.getInt(aiTeam),
                RwHandles.aiStartDelayField.getFloat(aiTeam),
                baseZones.toArray(new SavestateSidecar.AiBaseZoneSnapshot[baseZones.size()]),
                attackGroups.toArray(new SavestateSidecar.AiAttackGroupSnapshot[attackGroups.size()]),
                transportGroups.toArray(new SavestateSidecar.AiTransportGroupSnapshot[transportGroups.size()]));
    }

    private static SavestateSidecar.AiBaseZoneSnapshot captureBaseZoneSnapshot(
            Object zone, int zoneId, boolean removed) throws Throwable {
        return new SavestateSidecar.AiBaseZoneSnapshot(
                zoneId,
                removed,
                RwHandles.aiBaseAccumDeltaField.getFloat(zone),
                RwHandles.aiBaseUnderAttackField.getBoolean(zone),
                RwHandles.aiBaseUnderAttackRawField.getBoolean(zone),
                RwHandles.aiBaseAttackTimerField.getFloat(zone),
                RwHandles.aiBaseYField.getInt(zone),
                RwHandles.aiBaseCField.getInt(zone),
                RwHandles.aiBaseDField.getInt(zone),
                RwHandles.aiBaseFField.getInt(zone),
                RwHandles.aiBaseGField.getInt(zone),
                RwHandles.aiBaseHField.getBoolean(zone),
                RwHandles.aiBaseIField.getInt(zone),
                RwHandles.aiBaseJField.getInt(zone),
                RwHandles.aiBaseKField.getInt(zone),
                RwHandles.aiBaseLField.getInt(zone),
                RwHandles.aiBaseMField.getBoolean(zone));
    }

    private static SavestateSidecar.AiAttackGroupSnapshot captureAttackGroupSnapshot(
            Object zone, int zoneId, boolean removed) throws Throwable {
        Object linkedBase = RwHandles.aiAtkBaseZoneField.get(zone);
        int linkedBaseId = linkedBase != null ? RwHandles.aiZoneIdField.getInt(linkedBase) : -1;
        Object targetUnit = RwHandles.aiAtkTargetUnitField.get(zone);
        long targetUnitId = targetUnit != null ? RwHandles.gameObjectIdField.getLong(targetUnit) : -1L;
        Object lastAttacker = RwHandles.aiAtkLastAttackerField.get(zone);
        long lastAttackerId = lastAttacker != null ? RwHandles.gameObjectIdField.getLong(lastAttacker) : -1L;
        Object moveType = RwHandles.aiAtkMoveTypeField.get(zone);
        int moveTypeOrd = (moveType instanceof Enum) ? ((Enum<?>) moveType).ordinal() : -1;
        return new SavestateSidecar.AiAttackGroupSnapshot(
                zoneId,
                removed,
                linkedBaseId,
                RwHandles.aiAtkWaitTimerField.getFloat(zone),
                RwHandles.aiAtkMField.getFloat(zone),
                RwHandles.aiAtkPatrolTimerField.getFloat(zone),
                RwHandles.aiAtkDefendTimerField.getFloat(zone),
                RwHandles.aiAtkStagingField.getBoolean(zone),
                RwHandles.aiAtkStageReadyField.getBoolean(zone),
                RwHandles.aiAtkStagePollField.getFloat(zone),
                RwHandles.aiAtkStageElapsedField.getFloat(zone),
                RwHandles.aiAtkAttackingField.getBoolean(zone),
                targetUnitId,
                RwHandles.aiAtkAgeField.getFloat(zone),
                RwHandles.aiAtkRecruitCooldownField.getFloat(zone),
                RwHandles.aiAtkOrderCooldownField.getFloat(zone),
                RwHandles.aiAtkLastDmgMsField.getInt(zone),
                lastAttackerId,
                moveTypeOrd);
    }

    private static SavestateSidecar.AiTransportGroupSnapshot captureTransportGroupSnapshot(
            Object zone, int zoneId, boolean removed) throws Throwable {
        Object linkedBase = RwHandles.aiTransBaseZoneField.get(zone);
        int linkedBaseId = linkedBase != null ? RwHandles.aiZoneIdField.getInt(linkedBase) : -1;
        return new SavestateSidecar.AiTransportGroupSnapshot(
                zoneId,
                removed,
                linkedBaseId,
                RwHandles.aiTransEField.getFloat(zone),
                RwHandles.aiTransFField.getFloat(zone),
                RwHandles.aiTransGField.getFloat(zone),
                RwHandles.aiTransHField.getFloat(zone),
                RwHandles.aiTransIField.getFloat(zone),
                RwHandles.aiTransJField.getFloat(zone),
                RwHandles.aiTransKField.getFloat(zone),
                RwHandles.aiTransDesiredCountField.getInt(zone));
    }

    static void restoreTeamSnapshots(
            SavestateSidecar.TeamSnapshot[] teams,
            Map<Long, Object> objectsById,
            Map<Long, Object> baseZonesByKey,
            List<Object> restoredBaseZones,
            List<Object> restoredAiTeams) throws Throwable {
        if (teams == null) {
            return;
        }
        for (SavestateSidecar.TeamSnapshot snap : teams) {
            Object team = RwHandles.teamGetByIdMethod.invoke(null, Integer.valueOf(snap.teamId));
            if (team == null) {
                continue;
            }
            RwHandles.teamCreditsField.setDouble(team, snap.exactCredits);
            RwHandles.teamCreditsPrevField.setDouble(team, snap.creditsPrev);
            RwHandles.teamCreditsChangeField.setInt(team, snap.creditsChange);
            RwHandles.teamLastPingTimeField.setLong(team, snap.lastPingTime);
            RwHandles.teamResourceTimerField.setFloat(team, snap.resourceTimer);
            RwHandles.teamDefeatStartMsField.setInt(team, snap.defeatStartMs);
            RwHandles.teamStatsDirtyField.setBoolean(team, snap.statsDirty);
            Object statsCache = RwHandles.teamStatsCacheField.get(team);
            if (statsCache != null && snap.cachedUnitCap >= 0) {
                RwHandles.teamStatsUnitCapField.setInt(statsCache, snap.cachedUnitCap);
            }
            if (statsCache != null && snap.cachedUnitCount >= 0) {
                RwHandles.teamStatsUnitCountField.setInt(statsCache, snap.cachedUnitCount);
            }
            RwHandles.teamHasHadUnitsField.setBoolean(team, snap.hasEverHadUnits);
            RwHandles.teamHasHadCcField.setBoolean(team, snap.hasEverHadCommandCenter);
            RwHandles.teamPeakUnitsField.setInt(team, snap.peakUnitCount);

            if (snap.aiState != null && RwHandles.aiControllerClass.isInstance(team)) {
                restoreAiTeamSnapshot(team, snap.teamId, snap.aiState, objectsById, baseZonesByKey, restoredBaseZones);
                restoredAiTeams.add(team);
            }
        }
    }

    private static void restoreAiTeamSnapshot(
            Object aiTeam,
            int teamId,
            SavestateSidecar.AiTeamSnapshot ai,
            Map<Long, Object> objectsById,
            Map<Long, Object> baseZonesByKey,
            List<Object> restoredBaseZones) throws Throwable {
        RwHandles.aiBaseAccumField.setFloat(aiTeam, ai.baseAccum);
        RwHandles.aiBaseElapsedField.setFloat(aiTeam, ai.baseElapsed);
        RwHandles.aiStratCooldownField.setFloat(aiTeam, ai.stratCooldown);
        RwHandles.aiStratElapsedField.setFloat(aiTeam, ai.stratElapsed);
        RwHandles.aiDefeatedField.setBoolean(aiTeam, ai.defeated);
        RwHandles.aiDefenseCountField.setInt(aiTeam, ai.defenseCount);
        RwHandles.aiWaterCountField.setInt(aiTeam, ai.waterCount);
        RwHandles.aiFirstRunDelayedField.setBoolean(aiTeam, ai.firstRunDelayed);
        RwHandles.aiFirstRunPoolsField.setBoolean(aiTeam, ai.firstRunPools);
        Object borderUnit = ai.damagingBorderUnitId >= 0L
                ? objectsById.get(Long.valueOf(ai.damagingBorderUnitId))
                : null;
        if (borderUnit == null || RwHandles.aiDamagingBorderField.getType().isInstance(borderUnit)) {
            RwHandles.aiDamagingBorderField.set(aiTeam, borderUnit);
        }
        RwHandles.aiCachedDifficultyField.setInt(aiTeam, ai.cachedDifficulty);
        RwHandles.aiStartDelayField.setFloat(aiTeam, ai.startDelay);

        Map<Integer, Object> zoneById = indexAiZones(aiTeam, teamId, baseZonesByKey);
        restoreBaseZones(ai.baseZones, zoneById, restoredBaseZones);
        restoreAttackGroups(ai.attackGroups, zoneById, objectsById);
        restoreTransportGroups(ai.transportGroups, zoneById);
    }

    private static Map<Integer, Object> indexAiZones(
            Object aiTeam, int teamId, Map<Long, Object> baseZonesByKey) throws Throwable {
        Map<Integer, Object> zoneById = new HashMap<Integer, Object>();
        Object zonesObj = RwHandles.aiZonesQueueField.get(aiTeam);
        if (zonesObj instanceof Collection) {
            for (Object zone : (Collection<?>) zonesObj) {
                if (zone != null) {
                    int zId = RwHandles.aiZoneIdField.getInt(zone);
                    zoneById.put(Integer.valueOf(zId), zone);
                    if (RwHandles.aiBaseZoneClass.isInstance(zone)) {
                        baseZonesByKey.put(Long.valueOf(makeBaseZoneKey(teamId, zId)), zone);
                    }
                }
            }
        }
        return zoneById;
    }

    private static void restoreBaseZones(
            SavestateSidecar.AiBaseZoneSnapshot[] baseZones,
            Map<Integer, Object> zoneById,
            List<Object> restoredBaseZones) throws Throwable {
        for (SavestateSidecar.AiBaseZoneSnapshot bz : baseZones) {
            Object zone = zoneById.get(Integer.valueOf(bz.zoneId));
            if (zone == null || !RwHandles.aiBaseZoneClass.isInstance(zone)) {
                continue;
            }
            RwHandles.aiZoneRemovedField.setBoolean(zone, bz.removed);
            RwHandles.aiBaseAccumDeltaField.setFloat(zone, bz.accumDelta);
            RwHandles.aiBaseUnderAttackField.setBoolean(zone, bz.underAttack);
            RwHandles.aiBaseUnderAttackRawField.setBoolean(zone, bz.underAttackRaw);
            RwHandles.aiBaseAttackTimerField.setFloat(zone, bz.attackTimer);
            RwHandles.aiBaseYField.setInt(zone, bz.statY);
            RwHandles.aiBaseCField.setInt(zone, bz.buildAttempts);
            RwHandles.aiBaseDField.setInt(zone, bz.buildFailures);
            RwHandles.aiBaseFField.setInt(zone, bz.emptyPlanCount);
            RwHandles.aiBaseGField.setInt(zone, bz.statG);
            RwHandles.aiBaseHField.setBoolean(zone, bz.needBuilder);
            RwHandles.aiBaseIField.setInt(zone, bz.buildingCount);
            RwHandles.aiBaseJField.setInt(zone, bz.builderCount);
            RwHandles.aiBaseKField.setInt(zone, bz.idleBuilderCount);
            RwHandles.aiBaseLField.setInt(zone, bz.reclaimUnitCount);
            RwHandles.aiBaseMField.setBoolean(zone, bz.hasReclaimables);
            restoredBaseZones.add(zone);
        }
    }

    private static void restoreAttackGroups(
            SavestateSidecar.AiAttackGroupSnapshot[] attackGroups,
            Map<Integer, Object> zoneById,
            Map<Long, Object> objectsById) throws Throwable {
        for (SavestateSidecar.AiAttackGroupSnapshot ag : attackGroups) {
            Object zone = zoneById.get(Integer.valueOf(ag.zoneId));
            if (zone == null || !RwHandles.aiAttackGroupClass.isInstance(zone)) {
                continue;
            }
            RwHandles.aiZoneRemovedField.setBoolean(zone, ag.removed);
            Object linkedBase = ag.baseZoneId >= 0 ? zoneById.get(Integer.valueOf(ag.baseZoneId)) : null;
            RwHandles.aiAtkBaseZoneField.set(
                    zone, (linkedBase != null && RwHandles.aiBaseZoneClass.isInstance(linkedBase)) ? linkedBase : null);
            RwHandles.aiAtkWaitTimerField.setFloat(zone, ag.waitTimer);
            RwHandles.aiAtkMField.setFloat(zone, ag.timerM);
            RwHandles.aiAtkPatrolTimerField.setFloat(zone, ag.patrolTimer);
            RwHandles.aiAtkDefendTimerField.setFloat(zone, ag.defendTimer);
            RwHandles.aiAtkStagingField.setBoolean(zone, ag.staging);
            RwHandles.aiAtkStageReadyField.setBoolean(zone, ag.stageReady);
            RwHandles.aiAtkStagePollField.setFloat(zone, ag.stagePollTimer);
            RwHandles.aiAtkStageElapsedField.setFloat(zone, ag.stageElapsed);
            RwHandles.aiAtkAttackingField.setBoolean(zone, ag.attacking);
            Object targetUnit = ag.targetUnitId >= 0L ? objectsById.get(Long.valueOf(ag.targetUnitId)) : null;
            RwHandles.aiAtkTargetUnitField.set(
                    zone, (targetUnit != null && RwHandles.unitClass.isInstance(targetUnit)) ? targetUnit : null);
            RwHandles.aiAtkAgeField.setFloat(zone, ag.age);
            RwHandles.aiAtkRecruitCooldownField.setFloat(zone, ag.recruitCooldown);
            RwHandles.aiAtkOrderCooldownField.setFloat(zone, ag.orderCooldown);
            RwHandles.aiAtkLastDmgMsField.setInt(zone, ag.lastDamageMs);
            Object lastAttacker = ag.lastAttackerUnitId >= 0L
                    ? objectsById.get(Long.valueOf(ag.lastAttackerUnitId))
                    : null;
            RwHandles.aiAtkLastAttackerField.set(
                    zone, (lastAttacker != null && RwHandles.unitClass.isInstance(lastAttacker)) ? lastAttacker : null);
            Object moveVal = (RwHandles.movementTypeConstants != null
                    && ag.moveTypeOrdinal >= 0
                    && ag.moveTypeOrdinal < RwHandles.movementTypeConstants.length)
                    ? RwHandles.movementTypeConstants[ag.moveTypeOrdinal]
                    : null;
            RwHandles.aiAtkMoveTypeField.set(zone, moveVal);
        }
    }

    private static void restoreTransportGroups(
            SavestateSidecar.AiTransportGroupSnapshot[] transportGroups,
            Map<Integer, Object> zoneById) throws Throwable {
        for (SavestateSidecar.AiTransportGroupSnapshot tg : transportGroups) {
            Object zone = zoneById.get(Integer.valueOf(tg.zoneId));
            if (zone == null || !RwHandles.aiTransportGroupClass.isInstance(zone)) {
                continue;
            }
            RwHandles.aiZoneRemovedField.setBoolean(zone, tg.removed);
            Object linkedBase = tg.baseZoneId >= 0 ? zoneById.get(Integer.valueOf(tg.baseZoneId)) : null;
            RwHandles.aiTransBaseZoneField.set(
                    zone, (linkedBase != null && RwHandles.aiBaseZoneClass.isInstance(linkedBase)) ? linkedBase : null);
            RwHandles.aiTransEField.setFloat(zone, tg.timerE);
            RwHandles.aiTransFField.setFloat(zone, tg.timerF);
            RwHandles.aiTransGField.setFloat(zone, tg.timerG);
            RwHandles.aiTransHField.setFloat(zone, tg.timerH);
            RwHandles.aiTransIField.setFloat(zone, tg.timerI);
            RwHandles.aiTransJField.setFloat(zone, tg.timerJ);
            RwHandles.aiTransKField.setFloat(zone, tg.timerK);
            RwHandles.aiTransDesiredCountField.setInt(zone, tg.desiredCount);
        }
    }

    static SavestateSidecar.UnitAiLinkSnapshot[] captureUnitAiLinks() throws Throwable {
        List<SavestateSidecar.UnitAiLinkSnapshot> list = new ArrayList<SavestateSidecar.UnitAiLinkSnapshot>();
        Object allObj = RwHandles.gameObjectAllListField.get(null);
        if (allObj instanceof List) {
            List<?> allList = (List<?>) allObj;
            int n = allList.size();
            for (int i = 0; i < n; i++) {
                Object obj = allList.get(i);
                if (obj == null || !RwHandles.unitClass.isInstance(obj)) {
                    continue;
                }
                boolean aiRegistered = RwHandles.unitAiRegisteredField.getBoolean(obj);
                int baseTeamId = -1;
                int baseZoneId = -1;
                boolean baseReachable = false;
                if (RwHandles.orderableUnitClass.isInstance(obj)) {
                    Object baseZone = RwHandles.unitAiBaseZoneField.get(obj);
                    baseReachable = RwHandles.unitAiBaseReachableField.getBoolean(obj);
                    if (baseZone != null) {
                        baseZoneId = RwHandles.aiZoneIdField.getInt(baseZone);
                        Object owner = RwHandles.aiZoneOwnerField.get(baseZone);
                        if (owner != null) {
                            baseTeamId = RwHandles.teamIdField.getInt(owner);
                        }
                    }
                }
                if (aiRegistered || baseZoneId >= 0 || baseReachable) {
                    long unitId = RwHandles.gameObjectIdField.getLong(obj);
                    list.add(new SavestateSidecar.UnitAiLinkSnapshot(
                            unitId, aiRegistered, baseTeamId, baseZoneId, baseReachable));
                }
            }
        }
        return list.toArray(new SavestateSidecar.UnitAiLinkSnapshot[list.size()]);
    }

    static void restoreUnitAiLinks(
            SavestateSidecar.UnitAiLinkSnapshot[] links,
            Map<Long, Object> baseZonesByKey) throws Throwable {
        Map<Long, SavestateSidecar.UnitAiLinkSnapshot> byUnitId = null;
        if (links != null && links.length > 0) {
            byUnitId = new HashMap<Long, SavestateSidecar.UnitAiLinkSnapshot>(links.length * 2);
            for (SavestateSidecar.UnitAiLinkSnapshot link : links) {
                byUnitId.put(Long.valueOf(link.unitId), link);
            }
        }
        Object allObj = RwHandles.gameObjectAllListField.get(null);
        if (!(allObj instanceof List)) {
            return;
        }
        List<?> allList = (List<?>) allObj;
        int n = allList.size();
        for (int i = 0; i < n; i++) {
            Object obj = allList.get(i);
            if (obj == null || !RwHandles.unitClass.isInstance(obj)) {
                continue;
            }
            SavestateSidecar.UnitAiLinkSnapshot snap = byUnitId != null
                    ? byUnitId.get(Long.valueOf(RwHandles.gameObjectIdField.getLong(obj)))
                    : null;
            if (snap != null) {
                RwHandles.unitAiRegisteredField.setBoolean(obj, snap.aiRegistered);
                if (RwHandles.orderableUnitClass.isInstance(obj)) {
                    Object baseZone = (snap.baseTeamId >= 0 && snap.baseZoneId >= 0)
                            ? baseZonesByKey.get(Long.valueOf(makeBaseZoneKey(snap.baseTeamId, snap.baseZoneId)))
                            : null;
                    RwHandles.unitAiBaseZoneField.set(
                            obj, (baseZone != null && RwHandles.aiBaseZoneClass.isInstance(baseZone)) ? baseZone : null);
                    RwHandles.unitAiBaseReachableField.setBoolean(obj, snap.baseReachable);
                }
            } else {
                RwHandles.unitAiRegisteredField.setBoolean(obj, false);
                if (RwHandles.orderableUnitClass.isInstance(obj)) {
                    RwHandles.unitAiBaseZoneField.set(obj, null);
                    RwHandles.unitAiBaseReachableField.setBoolean(obj, false);
                }
            }
        }
    }
}
