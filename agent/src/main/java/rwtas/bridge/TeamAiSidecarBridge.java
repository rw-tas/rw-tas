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
        if (!SidecarHandles.isReady() || SidecarHandles.teamClearAllMethod == null) {
            return;
        }
        try {
            SidecarHandles.teamClearAllMethod.invoke(null);
        } catch (Throwable t) {
            TasLogger.error("Failed to clear stale team slots", t);
        }
    }

    static void syncTeamUnitCaps() {
        if (!SidecarHandles.isReady() || SidecarHandles.teamSyncUnitCapsMethod == null) {
            return;
        }
        try {
            SidecarHandles.teamSyncUnitCapsMethod.invoke(null);
        } catch (Throwable t) {
            TasLogger.error("Failed to sync Tick-0 team unit caps", t);
        }
    }

    static void syncUnlockedAiDifficulty(Object engine) {
        if (!CoreHandles.isReady() || !SidecarHandles.isReady() || engine == null) {
            return;
        }
        try {
            Object settings = CoreHandles.settingsField.get(engine);
            if (settings == null) {
                return;
            }
            int globalDiff = CoreHandles.settingsAiDifficultyField.getInt(settings);
            syncUnlockedAiDifficulty(engine, globalDiff);
        } catch (Throwable t) {
            TasLogger.error("Failed to sync AI difficulty across teams", t);
        }
    }

    static void syncUnlockedAiDifficulty(Object engine, int defaultDifficulty) {
        if (!CoreHandles.isReady() || !SidecarHandles.isReady() || !CommandHandles.isReady() || engine == null) {
            return;
        }
        try {
            int maxSlots = CoreHandles.teamMaxSlotsField.getInt(null);
            for (int i = 0; i < maxSlots; i++) {
                Object team = CoreHandles.teamGetByIdMethod.invoke(null, Integer.valueOf(i));
                if (team != null
                        && CommandHandles.teamIsAiField.getBoolean(team)
                        && !SidecarHandles.teamAiDiffLockedField.getBoolean(team)) {
                    Object override = SidecarHandles.teamAiDiffOverrideField.get(team);
                    int target = (override instanceof Integer) ? ((Integer) override).intValue() : defaultDifficulty;
                    SidecarHandles.teamAiDifficultyField.setInt(team, target);
                }
            }
        } catch (Throwable t) {
            TasLogger.error("Failed to sync AI difficulty across teams", t);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    static void canonicalizeAiUnitMixList(List<?> list) {
        if (!SidecarHandles.isReady()
                || !CommandHandles.isReady()
                || list == null
                || list.size() <= 1
                || SidecarHandles.aiUnitMixEntryClass == null) {
            return;
        }
        Object first = list.get(0);
        if (first == null || !SidecarHandles.aiUnitMixEntryClass.isInstance(first)) {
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
            Object ut = SidecarHandles.aiMixEntryUnitTypeField.get(entry);
            if (ut == null) {
                return "";
            }
            Object id = CommandHandles.unitTypeIdMethod.invoke(ut);
            return id != null ? id.toString() : "";
        } catch (Throwable t) {
            return "";
        }
    }

    static long makeBaseZoneKey(int teamId, int zoneId) {
        return (((long) teamId) << 32) | (zoneId & 0xFFFFFFFFL);
    }

    static SavestateSidecar.TeamSnapshot[] captureTeamSnapshots() throws Throwable {
        int maxSlots = CoreHandles.teamMaxSlotsField.getInt(null);
        List<SavestateSidecar.TeamSnapshot> list = new ArrayList<SavestateSidecar.TeamSnapshot>();
        for (int i = 0; i < maxSlots; i++) {
            Object team = CoreHandles.teamGetByIdMethod.invoke(null, Integer.valueOf(i));
            if (team == null) {
                continue;
            }
            SavestateSidecar.AiTeamSnapshot aiState = SidecarHandles.aiControllerClass.isInstance(team)
                    ? captureAiTeamSnapshot(team)
                    : null;
            Object statsCache = SidecarHandles.teamStatsCacheField.get(team);
            int cachedCap = statsCache != null ? SidecarHandles.teamStatsUnitCapField.getInt(statsCache) : -1;
            int cachedCnt = statsCache != null ? SidecarHandles.teamStatsUnitCountField.getInt(statsCache) : -1;
            list.add(new SavestateSidecar.TeamSnapshot(
                    i,
                    SidecarHandles.teamCreditsField.getDouble(team),
                    SidecarHandles.teamCreditsPrevField.getDouble(team),
                    SidecarHandles.teamCreditsChangeField.getInt(team),
                    SidecarHandles.teamLastPingTimeField.getLong(team),
                    SidecarHandles.teamResourceTimerField.getFloat(team),
                    SidecarHandles.teamDefeatStartMsField.getInt(team),
                    SidecarHandles.teamStatsDirtyField.getBoolean(team),
                    SidecarHandles.teamHasHadUnitsField.getBoolean(team),
                    SidecarHandles.teamHasHadCcField.getBoolean(team),
                    SidecarHandles.teamPeakUnitsField.getInt(team),
                    cachedCap,
                    cachedCnt,
                    aiState));
        }
        return list.toArray(new SavestateSidecar.TeamSnapshot[list.size()]);
    }

    private static SavestateSidecar.AiTeamSnapshot captureAiTeamSnapshot(Object aiTeam) throws Throwable {
        Object borderUnit = SidecarHandles.aiDamagingBorderField.get(aiTeam);
        long damagingBorderId = borderUnit != null ? CommandHandles.gameObjectIdField.getLong(borderUnit) : -1L;

        List<SavestateSidecar.AiBaseZoneSnapshot> baseZones = new ArrayList<SavestateSidecar.AiBaseZoneSnapshot>();
        List<SavestateSidecar.AiAttackGroupSnapshot> attackGroups =
                new ArrayList<SavestateSidecar.AiAttackGroupSnapshot>();
        List<SavestateSidecar.AiTransportGroupSnapshot> transportGroups =
                new ArrayList<SavestateSidecar.AiTransportGroupSnapshot>();

        Object zonesObj = SidecarHandles.aiZonesQueueField.get(aiTeam);
        if (zonesObj instanceof Collection) {
            for (Object zone : (Collection<?>) zonesObj) {
                if (zone == null) {
                    continue;
                }
                int zoneId = SidecarHandles.aiZoneIdField.getInt(zone);
                boolean removed = SidecarHandles.aiZoneRemovedField.getBoolean(zone);
                if (SidecarHandles.aiBaseZoneClass.isInstance(zone)) {
                    baseZones.add(captureBaseZoneSnapshot(zone, zoneId, removed));
                } else if (SidecarHandles.aiAttackGroupClass.isInstance(zone)) {
                    attackGroups.add(captureAttackGroupSnapshot(zone, zoneId, removed));
                } else if (SidecarHandles.aiTransportGroupClass.isInstance(zone)) {
                    transportGroups.add(captureTransportGroupSnapshot(zone, zoneId, removed));
                }
            }
        }

        return new SavestateSidecar.AiTeamSnapshot(
                SidecarHandles.aiBaseAccumField.getFloat(aiTeam),
                SidecarHandles.aiBaseElapsedField.getFloat(aiTeam),
                SidecarHandles.aiStratCooldownField.getFloat(aiTeam),
                SidecarHandles.aiStratElapsedField.getFloat(aiTeam),
                SidecarHandles.aiDefeatedField.getBoolean(aiTeam),
                SidecarHandles.aiDefenseCountField.getInt(aiTeam),
                SidecarHandles.aiWaterCountField.getInt(aiTeam),
                SidecarHandles.aiFirstRunDelayedField.getBoolean(aiTeam),
                SidecarHandles.aiFirstRunPoolsField.getBoolean(aiTeam),
                damagingBorderId,
                SidecarHandles.aiCachedDifficultyField.getInt(aiTeam),
                SidecarHandles.aiStartDelayField.getFloat(aiTeam),
                baseZones.toArray(new SavestateSidecar.AiBaseZoneSnapshot[baseZones.size()]),
                attackGroups.toArray(new SavestateSidecar.AiAttackGroupSnapshot[attackGroups.size()]),
                transportGroups.toArray(new SavestateSidecar.AiTransportGroupSnapshot[transportGroups.size()]));
    }

    private static SavestateSidecar.AiBaseZoneSnapshot captureBaseZoneSnapshot(
            Object zone, int zoneId, boolean removed) throws Throwable {
        return new SavestateSidecar.AiBaseZoneSnapshot(
                zoneId,
                removed,
                SidecarHandles.aiBaseAccumDeltaField.getFloat(zone),
                SidecarHandles.aiBaseUnderAttackField.getBoolean(zone),
                SidecarHandles.aiBaseUnderAttackRawField.getBoolean(zone),
                SidecarHandles.aiBaseAttackTimerField.getFloat(zone),
                SidecarHandles.aiBaseYField.getInt(zone),
                SidecarHandles.aiBaseCField.getInt(zone),
                SidecarHandles.aiBaseDField.getInt(zone),
                SidecarHandles.aiBaseFField.getInt(zone),
                SidecarHandles.aiBaseGField.getInt(zone),
                SidecarHandles.aiBaseHField.getBoolean(zone),
                SidecarHandles.aiBaseIField.getInt(zone),
                SidecarHandles.aiBaseJField.getInt(zone),
                SidecarHandles.aiBaseKField.getInt(zone),
                SidecarHandles.aiBaseLField.getInt(zone),
                SidecarHandles.aiBaseMField.getBoolean(zone));
    }

    private static SavestateSidecar.AiAttackGroupSnapshot captureAttackGroupSnapshot(
            Object zone, int zoneId, boolean removed) throws Throwable {
        Object linkedBase = SidecarHandles.aiAtkBaseZoneField.get(zone);
        int linkedBaseId = linkedBase != null ? SidecarHandles.aiZoneIdField.getInt(linkedBase) : -1;
        Object targetUnit = SidecarHandles.aiAtkTargetUnitField.get(zone);
        long targetUnitId = targetUnit != null ? CommandHandles.gameObjectIdField.getLong(targetUnit) : -1L;
        Object lastAttacker = SidecarHandles.aiAtkLastAttackerField.get(zone);
        long lastAttackerId = lastAttacker != null ? CommandHandles.gameObjectIdField.getLong(lastAttacker) : -1L;
        Object moveType = SidecarHandles.aiAtkMoveTypeField.get(zone);
        int moveTypeOrd = (moveType instanceof Enum) ? ((Enum<?>) moveType).ordinal() : -1;
        return new SavestateSidecar.AiAttackGroupSnapshot(
                zoneId,
                removed,
                linkedBaseId,
                SidecarHandles.aiAtkWaitTimerField.getFloat(zone),
                SidecarHandles.aiAtkMField.getFloat(zone),
                SidecarHandles.aiAtkPatrolTimerField.getFloat(zone),
                SidecarHandles.aiAtkDefendTimerField.getFloat(zone),
                SidecarHandles.aiAtkStagingField.getBoolean(zone),
                SidecarHandles.aiAtkStageReadyField.getBoolean(zone),
                SidecarHandles.aiAtkStagePollField.getFloat(zone),
                SidecarHandles.aiAtkStageElapsedField.getFloat(zone),
                SidecarHandles.aiAtkAttackingField.getBoolean(zone),
                targetUnitId,
                SidecarHandles.aiAtkAgeField.getFloat(zone),
                SidecarHandles.aiAtkRecruitCooldownField.getFloat(zone),
                SidecarHandles.aiAtkOrderCooldownField.getFloat(zone),
                SidecarHandles.aiAtkLastDmgMsField.getInt(zone),
                lastAttackerId,
                moveTypeOrd);
    }

    private static SavestateSidecar.AiTransportGroupSnapshot captureTransportGroupSnapshot(
            Object zone, int zoneId, boolean removed) throws Throwable {
        Object linkedBase = SidecarHandles.aiTransBaseZoneField.get(zone);
        int linkedBaseId = linkedBase != null ? SidecarHandles.aiZoneIdField.getInt(linkedBase) : -1;
        return new SavestateSidecar.AiTransportGroupSnapshot(
                zoneId,
                removed,
                linkedBaseId,
                SidecarHandles.aiTransEField.getFloat(zone),
                SidecarHandles.aiTransFField.getFloat(zone),
                SidecarHandles.aiTransGField.getFloat(zone),
                SidecarHandles.aiTransHField.getFloat(zone),
                SidecarHandles.aiTransIField.getFloat(zone),
                SidecarHandles.aiTransJField.getFloat(zone),
                SidecarHandles.aiTransKField.getFloat(zone),
                SidecarHandles.aiTransDesiredCountField.getInt(zone));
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
            Object team = CoreHandles.teamGetByIdMethod.invoke(null, Integer.valueOf(snap.teamId));
            if (team == null) {
                continue;
            }
            SidecarHandles.teamCreditsField.setDouble(team, snap.exactCredits);
            SidecarHandles.teamCreditsPrevField.setDouble(team, snap.creditsPrev);
            SidecarHandles.teamCreditsChangeField.setInt(team, snap.creditsChange);
            SidecarHandles.teamLastPingTimeField.setLong(team, snap.lastPingTime);
            SidecarHandles.teamResourceTimerField.setFloat(team, snap.resourceTimer);
            SidecarHandles.teamDefeatStartMsField.setInt(team, snap.defeatStartMs);
            SidecarHandles.teamStatsDirtyField.setBoolean(team, snap.statsDirty);
            Object statsCache = SidecarHandles.teamStatsCacheField.get(team);
            if (statsCache != null && snap.cachedUnitCap >= 0) {
                SidecarHandles.teamStatsUnitCapField.setInt(statsCache, snap.cachedUnitCap);
            }
            if (statsCache != null && snap.cachedUnitCount >= 0) {
                SidecarHandles.teamStatsUnitCountField.setInt(statsCache, snap.cachedUnitCount);
            }
            SidecarHandles.teamHasHadUnitsField.setBoolean(team, snap.hasEverHadUnits);
            SidecarHandles.teamHasHadCcField.setBoolean(team, snap.hasEverHadCommandCenter);
            SidecarHandles.teamPeakUnitsField.setInt(team, snap.peakUnitCount);

            if (snap.aiState != null && SidecarHandles.aiControllerClass.isInstance(team)) {
                restoreAiTeamSnapshot(
                        team, snap.teamId, snap.aiState, objectsById, baseZonesByKey, restoredBaseZones);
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
        SidecarHandles.aiBaseAccumField.setFloat(aiTeam, ai.baseAccum);
        SidecarHandles.aiBaseElapsedField.setFloat(aiTeam, ai.baseElapsed);
        SidecarHandles.aiStratCooldownField.setFloat(aiTeam, ai.stratCooldown);
        SidecarHandles.aiStratElapsedField.setFloat(aiTeam, ai.stratElapsed);
        SidecarHandles.aiDefeatedField.setBoolean(aiTeam, ai.defeated);
        SidecarHandles.aiDefenseCountField.setInt(aiTeam, ai.defenseCount);
        SidecarHandles.aiWaterCountField.setInt(aiTeam, ai.waterCount);
        SidecarHandles.aiFirstRunDelayedField.setBoolean(aiTeam, ai.firstRunDelayed);
        SidecarHandles.aiFirstRunPoolsField.setBoolean(aiTeam, ai.firstRunPools);
        Object borderUnit = ai.damagingBorderUnitId >= 0L
                ? objectsById.get(Long.valueOf(ai.damagingBorderUnitId))
                : null;
        if (borderUnit == null || SidecarHandles.aiDamagingBorderField.getType().isInstance(borderUnit)) {
            SidecarHandles.aiDamagingBorderField.set(aiTeam, borderUnit);
        }
        SidecarHandles.aiCachedDifficultyField.setInt(aiTeam, ai.cachedDifficulty);
        SidecarHandles.aiStartDelayField.setFloat(aiTeam, ai.startDelay);

        Map<Integer, Object> zoneById = indexAiZones(aiTeam, teamId, baseZonesByKey);
        restoreBaseZones(ai.baseZones, zoneById, restoredBaseZones);
        restoreAttackGroups(ai.attackGroups, zoneById, objectsById);
        restoreTransportGroups(ai.transportGroups, zoneById);
    }

    private static Map<Integer, Object> indexAiZones(
            Object aiTeam, int teamId, Map<Long, Object> baseZonesByKey) throws Throwable {
        Map<Integer, Object> zoneById = new HashMap<Integer, Object>();
        Object zonesObj = SidecarHandles.aiZonesQueueField.get(aiTeam);
        if (zonesObj instanceof Collection) {
            for (Object zone : (Collection<?>) zonesObj) {
                if (zone != null) {
                    int zId = SidecarHandles.aiZoneIdField.getInt(zone);
                    zoneById.put(Integer.valueOf(zId), zone);
                    if (SidecarHandles.aiBaseZoneClass.isInstance(zone)) {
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
            if (zone == null || !SidecarHandles.aiBaseZoneClass.isInstance(zone)) {
                continue;
            }
            SidecarHandles.aiZoneRemovedField.setBoolean(zone, bz.removed);
            SidecarHandles.aiBaseAccumDeltaField.setFloat(zone, bz.accumDelta);
            SidecarHandles.aiBaseUnderAttackField.setBoolean(zone, bz.underAttack);
            SidecarHandles.aiBaseUnderAttackRawField.setBoolean(zone, bz.underAttackRaw);
            SidecarHandles.aiBaseAttackTimerField.setFloat(zone, bz.attackTimer);
            SidecarHandles.aiBaseYField.setInt(zone, bz.statY);
            SidecarHandles.aiBaseCField.setInt(zone, bz.buildAttempts);
            SidecarHandles.aiBaseDField.setInt(zone, bz.buildFailures);
            SidecarHandles.aiBaseFField.setInt(zone, bz.emptyPlanCount);
            SidecarHandles.aiBaseGField.setInt(zone, bz.statG);
            SidecarHandles.aiBaseHField.setBoolean(zone, bz.needBuilder);
            SidecarHandles.aiBaseIField.setInt(zone, bz.buildingCount);
            SidecarHandles.aiBaseJField.setInt(zone, bz.builderCount);
            SidecarHandles.aiBaseKField.setInt(zone, bz.idleBuilderCount);
            SidecarHandles.aiBaseLField.setInt(zone, bz.reclaimUnitCount);
            SidecarHandles.aiBaseMField.setBoolean(zone, bz.hasReclaimables);
            restoredBaseZones.add(zone);
        }
    }

    private static void restoreAttackGroups(
            SavestateSidecar.AiAttackGroupSnapshot[] attackGroups,
            Map<Integer, Object> zoneById,
            Map<Long, Object> objectsById) throws Throwable {
        for (SavestateSidecar.AiAttackGroupSnapshot ag : attackGroups) {
            Object zone = zoneById.get(Integer.valueOf(ag.zoneId));
            if (zone == null || !SidecarHandles.aiAttackGroupClass.isInstance(zone)) {
                continue;
            }
            SidecarHandles.aiZoneRemovedField.setBoolean(zone, ag.removed);
            Object linkedBase = ag.baseZoneId >= 0 ? zoneById.get(Integer.valueOf(ag.baseZoneId)) : null;
            SidecarHandles.aiAtkBaseZoneField.set(
                    zone,
                    (linkedBase != null && SidecarHandles.aiBaseZoneClass.isInstance(linkedBase))
                            ? linkedBase
                            : null);
            SidecarHandles.aiAtkWaitTimerField.setFloat(zone, ag.waitTimer);
            SidecarHandles.aiAtkMField.setFloat(zone, ag.timerM);
            SidecarHandles.aiAtkPatrolTimerField.setFloat(zone, ag.patrolTimer);
            SidecarHandles.aiAtkDefendTimerField.setFloat(zone, ag.defendTimer);
            SidecarHandles.aiAtkStagingField.setBoolean(zone, ag.staging);
            SidecarHandles.aiAtkStageReadyField.setBoolean(zone, ag.stageReady);
            SidecarHandles.aiAtkStagePollField.setFloat(zone, ag.stagePollTimer);
            SidecarHandles.aiAtkStageElapsedField.setFloat(zone, ag.stageElapsed);
            SidecarHandles.aiAtkAttackingField.setBoolean(zone, ag.attacking);
            Object targetUnit = ag.targetUnitId >= 0L ? objectsById.get(Long.valueOf(ag.targetUnitId)) : null;
            SidecarHandles.aiAtkTargetUnitField.set(
                    zone,
                    (targetUnit != null && CommandHandles.unitClass.isInstance(targetUnit)) ? targetUnit : null);
            SidecarHandles.aiAtkAgeField.setFloat(zone, ag.age);
            SidecarHandles.aiAtkRecruitCooldownField.setFloat(zone, ag.recruitCooldown);
            SidecarHandles.aiAtkOrderCooldownField.setFloat(zone, ag.orderCooldown);
            SidecarHandles.aiAtkLastDmgMsField.setInt(zone, ag.lastDamageMs);
            Object lastAttacker = ag.lastAttackerUnitId >= 0L
                    ? objectsById.get(Long.valueOf(ag.lastAttackerUnitId))
                    : null;
            SidecarHandles.aiAtkLastAttackerField.set(
                    zone,
                    (lastAttacker != null && CommandHandles.unitClass.isInstance(lastAttacker))
                            ? lastAttacker
                            : null);
            Object moveVal = (SidecarHandles.movementTypeConstants != null
                    && ag.moveTypeOrdinal >= 0
                    && ag.moveTypeOrdinal < SidecarHandles.movementTypeConstants.length)
                    ? SidecarHandles.movementTypeConstants[ag.moveTypeOrdinal]
                    : null;
            SidecarHandles.aiAtkMoveTypeField.set(zone, moveVal);
        }
    }

    private static void restoreTransportGroups(
            SavestateSidecar.AiTransportGroupSnapshot[] transportGroups,
            Map<Integer, Object> zoneById) throws Throwable {
        for (SavestateSidecar.AiTransportGroupSnapshot tg : transportGroups) {
            Object zone = zoneById.get(Integer.valueOf(tg.zoneId));
            if (zone == null || !SidecarHandles.aiTransportGroupClass.isInstance(zone)) {
                continue;
            }
            SidecarHandles.aiZoneRemovedField.setBoolean(zone, tg.removed);
            Object linkedBase = tg.baseZoneId >= 0 ? zoneById.get(Integer.valueOf(tg.baseZoneId)) : null;
            SidecarHandles.aiTransBaseZoneField.set(
                    zone,
                    (linkedBase != null && SidecarHandles.aiBaseZoneClass.isInstance(linkedBase))
                            ? linkedBase
                            : null);
            SidecarHandles.aiTransEField.setFloat(zone, tg.timerE);
            SidecarHandles.aiTransFField.setFloat(zone, tg.timerF);
            SidecarHandles.aiTransGField.setFloat(zone, tg.timerG);
            SidecarHandles.aiTransHField.setFloat(zone, tg.timerH);
            SidecarHandles.aiTransIField.setFloat(zone, tg.timerI);
            SidecarHandles.aiTransJField.setFloat(zone, tg.timerJ);
            SidecarHandles.aiTransKField.setFloat(zone, tg.timerK);
            SidecarHandles.aiTransDesiredCountField.setInt(zone, tg.desiredCount);
        }
    }

    static SavestateSidecar.UnitAiLinkSnapshot[] captureUnitAiLinks() throws Throwable {
        List<SavestateSidecar.UnitAiLinkSnapshot> list = new ArrayList<SavestateSidecar.UnitAiLinkSnapshot>();
        Object allObj = SidecarHandles.gameObjectAllListField.get(null);
        if (allObj instanceof List) {
            List<?> allList = (List<?>) allObj;
            int n = allList.size();
            for (int i = 0; i < n; i++) {
                Object obj = allList.get(i);
                if (obj == null || !CommandHandles.unitClass.isInstance(obj)) {
                    continue;
                }
                boolean aiRegistered = SidecarHandles.unitAiRegisteredField.getBoolean(obj);
                int baseTeamId = -1;
                int baseZoneId = -1;
                boolean baseReachable = false;
                if (CommandHandles.orderableUnitClass.isInstance(obj)) {
                    Object baseZone = SidecarHandles.unitAiBaseZoneField.get(obj);
                    baseReachable = SidecarHandles.unitAiBaseReachableField.getBoolean(obj);
                    if (baseZone != null) {
                        baseZoneId = SidecarHandles.aiZoneIdField.getInt(baseZone);
                        Object owner = SidecarHandles.aiZoneOwnerField.get(baseZone);
                        if (owner != null) {
                            baseTeamId = CoreHandles.teamIdField.getInt(owner);
                        }
                    }
                }
                if (aiRegistered || baseZoneId >= 0 || baseReachable) {
                    long unitId = CommandHandles.gameObjectIdField.getLong(obj);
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
        Object allObj = SidecarHandles.gameObjectAllListField.get(null);
        if (!(allObj instanceof List)) {
            return;
        }
        List<?> allList = (List<?>) allObj;
        int n = allList.size();
        for (int i = 0; i < n; i++) {
            Object obj = allList.get(i);
            if (obj == null || !CommandHandles.unitClass.isInstance(obj)) {
                continue;
            }
            SavestateSidecar.UnitAiLinkSnapshot snap = byUnitId != null
                    ? byUnitId.get(Long.valueOf(CommandHandles.gameObjectIdField.getLong(obj)))
                    : null;
            if (snap != null) {
                SidecarHandles.unitAiRegisteredField.setBoolean(obj, snap.aiRegistered);
                if (CommandHandles.orderableUnitClass.isInstance(obj)) {
                    Object baseZone = (snap.baseTeamId >= 0 && snap.baseZoneId >= 0)
                            ? baseZonesByKey.get(Long.valueOf(makeBaseZoneKey(snap.baseTeamId, snap.baseZoneId)))
                            : null;
                    SidecarHandles.unitAiBaseZoneField.set(
                            obj,
                            (baseZone != null && SidecarHandles.aiBaseZoneClass.isInstance(baseZone))
                                    ? baseZone
                                    : null);
                    SidecarHandles.unitAiBaseReachableField.setBoolean(obj, snap.baseReachable);
                }
            } else {
                SidecarHandles.unitAiRegisteredField.setBoolean(obj, false);
                if (CommandHandles.orderableUnitClass.isInstance(obj)) {
                    SidecarHandles.unitAiBaseZoneField.set(obj, null);
                    SidecarHandles.unitAiBaseReachableField.setBoolean(obj, false);
                }
            }
        }
    }
}
