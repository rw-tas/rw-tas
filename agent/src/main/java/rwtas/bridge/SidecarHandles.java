package rwtas.bridge;

import rwtas.core.HookHealth;
import rwtas.mappings.Rw115Mappings;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.List;

/**
 * Fault-isolated, field-type-checked reflection registry for in-RAM {@code GameSaver}
 * serialization/deserialization and full {@code SavestateSidecar} capture/restoration
 * (teams, AI zones/groups, pathfinding, spatial-hash geometry, unit runtimes, projectiles, trees).
 */
final class SidecarHandles {

    static volatile boolean initialized;

    static Class<?> gameSaverClass;
    static Class<?> pathEngineClass;
    static Class<?> pathCostLayerClass;
    static Class<?> pathRequestClass;
    static Class<?> pathNodeClass;
    static Class<?> movementTypeClass;
    static Object[] movementTypeConstants;
    static Class<?> turretStateClass;
    static Class<?> projectileClass;
    static Class<?> aiControllerClass;
    static Class<?> aiZoneBaseClass;
    static Class<?> aiUnitMixEntryClass;
    static Class<?> aiBaseZoneClass;
    static Class<?> aiAttackGroupClass;
    static Class<?> aiTransportGroupClass;

    // Optional cosmetic hover/air bobbing classes & fields (degrade individually via HookHealth)
    static Class<?> hoverExpTankClass;
    static Class<?> hoverHeavyTankClass;
    static Class<?> hoverTankClass;
    static Class<?> hoverCraftClass;
    static Class<?> airGunshipClass;
    static Class<?> airAmphibJetClass;

    static Method saverWriteStreamMethod;
    static Method saverReadStreamMethod;
    static Constructor<?> outStreamCtor;
    static Constructor<?> inStreamBytesCtor;
    static Constructor<?> debugOutStreamCtor;
    static Method outStreamToBytesMethod;
    static Method outStreamToStringMethod;
    static Constructor<?> pathRequestCtor;
    static Constructor<?> pathNodeCtor;
    static Method unitListAddMethod;
    static Method geoCellAddMethod;
    static Constructor<?> geoCellCtor;
    static Method teamClearAllMethod;
    static Method teamSyncUnitCapsMethod;
    static Method aiRefreshCountsMethod;
    static Method aiBaseRefreshCacheMethod;

    static Field mapFogRefreshTimerField;
    static Field projVelXField;
    static Field projVelYField;
    static Field projVelZField;
    static Field projWobblePhaseField;

    static Field pathAsyncEnabledField;
    static Field pathInFlightListField;
    static Field pathPendingQueueField;
    static Field pathCostLayersField;
    static Field pathLayerMovementTypeField;
    static Field pathLayerLastRebuildTickField;
    static Field pathLayerSkipCountField;
    static Field pathLayerSkipPendingField;
    static Field pathLayerDirtyField;
    static Field pathLayerRebuildCountField;

    static Field pathReqIdField;
    static Field pathReqNextIdField;
    static Field pathReqCreatedTickField;
    static Field pathReqStartXField;
    static Field pathReqStartYField;
    static Field pathReqStartDirField;
    static Field pathReqStartFlagField;
    static Field pathReqEndXField;
    static Field pathReqEndYField;
    static Field pathReqEndRadiusField;
    static Field pathReqMovementTypeField;
    static Field pathReqPFlagField;
    static Field pathReqQIntField;
    static Field pathReqLowPriorityField;
    static Field pathReqInitialDelayField;
    static Field pathReqRemainingDelayField;
    static Field pathReqReadyField;
    static Field pathReqStartedField;
    static Field pathReqCancelledField;
    static Field pathReqSolvedNodesField;
    static Field pathNodeXField;
    static Field pathNodeYField;

    static Field gameObjectAllListField;
    static Field unitAiRegisteredField;
    static Field unitSeparationDirtyField;
    static Field unitTurretsField;
    static Field unitGeoXField;
    static Field unitGeoYField;
    static Field unitGeoTeamField;
    static Field geoIndexGridField;
    static Field geoIndexMaxTeamField;
    static Field geoCellAllField;
    static Field geoCellMaxRadiusField;
    static Field geoBucketSizeField;
    static Field geoBucketArrayField;

    static Field turretIdleAngleField;
    static Field turretFlagGField;
    static Field turretSweepTimerField;
    static Field turretSweepTargetField;
    static Field turretFlagMField;

    static Field unitActivePathRequestField;
    static Field unitAiBaseZoneField;
    static Field unitAiBaseReachableField;
    static Field unitTargetScanTimerField;
    static Field unitStuckTimerField;
    static Field unitFirstTickInitField;
    static Field unitNeighborActiveField;
    static Field unitNeighborCountField;
    static Field unitNeighborUnitsField;
    static Field unitNeighborDistsField;
    static Field unitNeighborNextMsField;
    static Field unitCollisionUnitField;
    static Field unitCollisionTickField;
    static Field unitFormationGroupField;
    static Field unitRepairActiveField;
    static Field unitBlockedMoveField;

    static Field treeScaleField;
    static Field treeFrameYField;
    static Field hoverExpPhaseField;
    static Field hoverHeavyPhaseField;
    static Field hoverTankPhaseField;
    static Field hoverCraftPhaseField;
    static Field airGunshipPhaseField;
    static Field airAmphibJetPhaseField;

    static Field teamCreditsField;
    static Field teamCreditsPrevField;
    static Field teamCreditsChangeField;
    static Field teamLastPingTimeField;
    static Field teamResourceTimerField;
    static Field teamDefeatStartMsField;
    static Field teamStatsDirtyField;
    static Field teamStatsCacheField;
    static Field teamStatsUnitCapField;
    static Field teamStatsUnitCountField;
    static Field teamHasHadUnitsField;
    static Field teamHasHadCcField;
    static Field teamPeakUnitsField;
    static Field teamAiDifficultyField;
    static Field teamAiDiffLockedField;
    static Field teamAiDiffOverrideField;

    static Field aiMixEntryUnitTypeField;
    static Field aiBaseAccumField;
    static Field aiBaseElapsedField;
    static Field aiStratCooldownField;
    static Field aiStratElapsedField;
    static Field aiDefeatedField;
    static Field aiDefenseCountField;
    static Field aiWaterCountField;
    static Field aiFirstRunDelayedField;
    static Field aiFirstRunPoolsField;
    static Field aiDamagingBorderField;
    static Field aiCachedDifficultyField;
    static Field aiStartDelayField;
    static Field aiZonesQueueField;

    static Field aiZoneIdField;
    static Field aiZoneOwnerField;
    static Field aiZoneRemovedField;

    static Field aiBaseAccumDeltaField;
    static Field aiBaseUnderAttackField;
    static Field aiBaseUnderAttackRawField;
    static Field aiBaseAttackTimerField;
    static Field aiBaseYField;
    static Field aiBaseCField;
    static Field aiBaseDField;
    static Field aiBaseFField;
    static Field aiBaseGField;
    static Field aiBaseHField;
    static Field aiBaseIField;
    static Field aiBaseJField;
    static Field aiBaseKField;
    static Field aiBaseLField;
    static Field aiBaseMField;

    static Field aiAtkBaseZoneField;
    static Field aiAtkWaitTimerField;
    static Field aiAtkMField;
    static Field aiAtkPatrolTimerField;
    static Field aiAtkDefendTimerField;
    static Field aiAtkStagingField;
    static Field aiAtkStageReadyField;
    static Field aiAtkStagePollField;
    static Field aiAtkStageElapsedField;
    static Field aiAtkAttackingField;
    static Field aiAtkTargetUnitField;
    static Field aiAtkAgeField;
    static Field aiAtkRecruitCooldownField;
    static Field aiAtkOrderCooldownField;
    static Field aiAtkLastDmgMsField;
    static Field aiAtkLastAttackerField;
    static Field aiAtkMoveTypeField;

    static Field aiTransBaseZoneField;
    static Field aiTransEField;
    static Field aiTransFField;
    static Field aiTransGField;
    static Field aiTransHField;
    static Field aiTransIField;
    static Field aiTransJField;
    static Field aiTransKField;
    static Field aiTransDesiredCountField;

    static Field missionTriggerTimeField;
    static Field missionVictoryTimeField;
    static Field missionCameraPanCooldownField;

    private SidecarHandles() {
    }

    static boolean isReady() {
        return initialized;
    }

    static void bind(ClassLoader cl, HookHealth health) throws Exception {
        initialized = false;
        bindSaverAndStreams(cl);
        bindPathfinding(cl);
        bindUnitsGeoAndCosmetics(cl, health);
        bindTeamsAiAndMission(cl);
        initialized = true;
    }

    private static void bindSaverAndStreams(ClassLoader cl) throws Exception {
        gameSaverClass = RwHandles.loadClass(Rw115Mappings.CLASS_GAME_SAVER, cl);
        saverWriteStreamMethod = RwHandles.method(
                gameSaverClass, Rw115Mappings.METHOD_SAVER_WRITE_STREAM, void.class, CoreHandles.outStreamClass);
        saverReadStreamMethod = RwHandles.method(
                gameSaverClass,
                Rw115Mappings.METHOD_SAVER_READ_STREAM,
                boolean.class,
                CoreHandles.inStreamClass,
                boolean.class,
                boolean.class,
                boolean.class);

        outStreamCtor = RwHandles.ctor(CoreHandles.outStreamClass);
        inStreamBytesCtor = RwHandles.ctor(CoreHandles.inStreamClass, byte[].class);
        outStreamToBytesMethod = RwHandles.method(
                CoreHandles.outStreamClass, Rw115Mappings.METHOD_OUT_STREAM_TO_BYTES, byte[].class);

        Class<?> debugOutStreamClass = RwHandles.loadClass(Rw115Mappings.CLASS_DEBUG_OUT_STREAM, cl);
        debugOutStreamCtor = RwHandles.ctor(debugOutStreamClass);
        outStreamToStringMethod = RwHandles.method(
                debugOutStreamClass, Rw115Mappings.METHOD_OUT_STREAM_TO_STRING, String.class);

        mapFogRefreshTimerField = RwHandles.field(
                CoreHandles.gameMapClass, Rw115Mappings.FIELD_MAP_FOG_REFRESH_TIMER, float.class);

        projectileClass = RwHandles.loadClass(Rw115Mappings.CLASS_PROJECTILE, cl);
        projVelXField = RwHandles.field(projectileClass, Rw115Mappings.FIELD_PROJECTILE_VEL_X, float.class);
        projVelYField = RwHandles.field(projectileClass, Rw115Mappings.FIELD_PROJECTILE_VEL_Y, float.class);
        projVelZField = RwHandles.field(projectileClass, Rw115Mappings.FIELD_PROJECTILE_VEL_Z, float.class);
        projWobblePhaseField = RwHandles.field(
                projectileClass, Rw115Mappings.FIELD_PROJECTILE_WOBBLE_PHASE, float.class);
    }

    private static void bindPathfinding(ClassLoader cl) throws Exception {
        pathEngineClass = RwHandles.loadClass(Rw115Mappings.CLASS_PATH_ENGINE, cl);
        pathCostLayerClass = RwHandles.loadClass(Rw115Mappings.CLASS_PATH_COST_LAYER, cl);
        pathRequestClass = RwHandles.loadClass(Rw115Mappings.CLASS_PATH_REQUEST, cl);
        pathNodeClass = RwHandles.loadClass(Rw115Mappings.CLASS_PATH_NODE, cl);
        movementTypeClass = RwHandles.loadClass(Rw115Mappings.CLASS_MOVEMENT_TYPE, cl);
        movementTypeConstants = movementTypeClass.getEnumConstants();

        pathRequestCtor = RwHandles.ctor(pathRequestClass, pathEngineClass, boolean.class);
        pathNodeCtor = RwHandles.ctor(pathNodeClass, short.class, short.class);

        pathAsyncEnabledField = RwHandles.field(
                pathEngineClass, Rw115Mappings.FIELD_PATH_ASYNC_ENABLED, boolean.class);
        pathInFlightListField = RwHandles.field(
                pathEngineClass, Rw115Mappings.FIELD_PATH_IN_FLIGHT_LIST, Collection.class);
        pathPendingQueueField = RwHandles.field(
                pathEngineClass, Rw115Mappings.FIELD_PATH_PENDING_QUEUE, Collection.class);
        pathCostLayersField = RwHandles.arrayField(
                pathEngineClass, Rw115Mappings.FIELD_PATH_COST_LAYERS, pathCostLayerClass);

        pathLayerMovementTypeField = RwHandles.field(
                pathCostLayerClass, Rw115Mappings.FIELD_PATH_LAYER_MOVEMENT_TYPE, movementTypeClass);
        pathLayerLastRebuildTickField = RwHandles.field(
                pathCostLayerClass, Rw115Mappings.FIELD_PATH_LAYER_LAST_REBUILD_TICK, int.class);
        pathLayerSkipCountField = RwHandles.field(
                pathCostLayerClass, Rw115Mappings.FIELD_PATH_LAYER_SKIP_COUNT, int.class);
        pathLayerSkipPendingField = RwHandles.field(
                pathCostLayerClass, Rw115Mappings.FIELD_PATH_LAYER_SKIP_PENDING, boolean.class);
        pathLayerDirtyField = RwHandles.field(
                pathCostLayerClass, Rw115Mappings.FIELD_PATH_LAYER_DIRTY, boolean.class);
        pathLayerRebuildCountField = RwHandles.field(
                pathCostLayerClass, Rw115Mappings.FIELD_PATH_LAYER_REBUILD_COUNT, int.class);

        pathReqIdField = RwHandles.field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_ID, int.class);
        pathReqNextIdField = RwHandles.field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_NEXT_ID, int.class);
        pathReqCreatedTickField = RwHandles.field(
                pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_CREATED_TICK, int.class);
        pathReqStartXField = RwHandles.field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_START_X, short.class);
        pathReqStartYField = RwHandles.field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_START_Y, short.class);
        pathReqStartDirField = RwHandles.field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_START_DIR, Float.class);
        pathReqStartFlagField = RwHandles.field(
                pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_START_FLAG, boolean.class);
        pathReqEndXField = RwHandles.field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_END_X, short.class);
        pathReqEndYField = RwHandles.field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_END_Y, short.class);
        pathReqEndRadiusField = RwHandles.field(
                pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_END_RADIUS, short.class);
        pathReqMovementTypeField = RwHandles.field(
                pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_MOVEMENT_TYPE, movementTypeClass);
        pathReqPFlagField = RwHandles.field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_P_FLAG, boolean.class);
        pathReqQIntField = RwHandles.field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_Q_INT, int.class);
        pathReqLowPriorityField = RwHandles.field(
                pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_LOW_PRIORITY, boolean.class);
        pathReqInitialDelayField = RwHandles.field(
                pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_INITIAL_DELAY, float.class);
        pathReqRemainingDelayField = RwHandles.field(
                pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_REMAINING_DELAY, float.class);
        pathReqReadyField = RwHandles.field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_READY, boolean.class);
        pathReqStartedField = RwHandles.field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_STARTED, boolean.class);
        pathReqCancelledField = RwHandles.field(
                pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_CANCELLED, boolean.class);
        pathReqSolvedNodesField = RwHandles.field(
                pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_SOLVED_NODES, List.class);

        pathNodeXField = RwHandles.field(pathNodeClass, Rw115Mappings.FIELD_PATH_NODE_X, short.class);
        pathNodeYField = RwHandles.field(pathNodeClass, Rw115Mappings.FIELD_PATH_NODE_Y, short.class);
    }

    private static void bindUnitsGeoAndCosmetics(ClassLoader cl, HookHealth health) throws Exception {
        Class<?> gameObjectClass = RwHandles.loadClass(Rw115Mappings.CLASS_GAME_OBJECT, cl);
        Class<?> unitClass = RwHandles.loadClass(Rw115Mappings.CLASS_UNIT, cl);
        Class<?> orderableClass = RwHandles.loadClass(Rw115Mappings.CLASS_ORDERABLE_UNIT, cl);
        Class<?> treeClass = RwHandles.loadClass(Rw115Mappings.CLASS_TREE, cl);
        turretStateClass = RwHandles.loadClass(Rw115Mappings.CLASS_TURRET_STATE, cl);
        aiBaseZoneClass = RwHandles.loadClass(Rw115Mappings.CLASS_AI_BASE_ZONE, cl);

        gameObjectAllListField = RwHandles.field(
                gameObjectClass, Rw115Mappings.FIELD_GAME_OBJECT_ALL_LIST, List.class);
        unitAiRegisteredField = RwHandles.field(unitClass, Rw115Mappings.FIELD_UNIT_AI_REGISTERED, boolean.class);
        Class<?> unitListClass = RwHandles.loadClass(Rw115Mappings.CLASS_UNIT_LIST, cl);
        unitListAddMethod = RwHandles.method(
                unitListClass, Rw115Mappings.METHOD_UNIT_LIST_ADD, boolean.class, unitClass);
        unitSeparationDirtyField = RwHandles.field(
                unitClass, Rw115Mappings.FIELD_UNIT_SEPARATION_DIRTY, boolean.class);
        unitTurretsField = RwHandles.arrayField(unitClass, Rw115Mappings.FIELD_UNIT_TURRETS, turretStateClass);
        unitGeoXField = RwHandles.field(unitClass, Rw115Mappings.FIELD_UNIT_GEO_X, int.class);
        unitGeoYField = RwHandles.field(unitClass, Rw115Mappings.FIELD_UNIT_GEO_Y, int.class);
        unitGeoTeamField = RwHandles.field(unitClass, Rw115Mappings.FIELD_UNIT_GEO_TEAM, int.class);

        Class<?> geoIndexClass = RwHandles.loadClass(Rw115Mappings.CLASS_UNIT_GEO_INDEX, cl);
        Class<?> geoCellClass = RwHandles.loadClass(Rw115Mappings.CLASS_UNIT_GEO_CELL, cl);
        Class<?> geoBucketClass = RwHandles.loadClass(Rw115Mappings.CLASS_UNIT_GEO_BUCKET, cl);
        geoIndexGridField = RwHandles.field(geoIndexClass, Rw115Mappings.FIELD_GEO_INDEX_GRID, Object[].class);
        geoIndexMaxTeamField = RwHandles.field(geoIndexClass, Rw115Mappings.FIELD_GEO_INDEX_MAX_TEAM, int.class);
        geoCellAllField = RwHandles.field(geoCellClass, Rw115Mappings.FIELD_GEO_CELL_ALL, geoBucketClass);
        geoCellMaxRadiusField = RwHandles.field(geoCellClass, Rw115Mappings.FIELD_GEO_CELL_MAX_RADIUS, float.class);
        geoCellAddMethod = RwHandles.method(geoCellClass, Rw115Mappings.METHOD_GEO_CELL_ADD, void.class, unitClass);
        geoCellCtor = RwHandles.ctor(geoCellClass);
        geoBucketSizeField = RwHandles.field(geoBucketClass, Rw115Mappings.FIELD_GEO_BUCKET_SIZE, int.class);
        geoBucketArrayField = RwHandles.arrayField(geoBucketClass, Rw115Mappings.FIELD_GEO_BUCKET_ARRAY, unitClass);

        turretIdleAngleField = RwHandles.field(turretStateClass, Rw115Mappings.FIELD_TURRET_IDLE_ANGLE, float.class);
        turretFlagGField = RwHandles.field(turretStateClass, Rw115Mappings.FIELD_TURRET_FLAG_G, boolean.class);
        turretSweepTimerField = RwHandles.field(turretStateClass, Rw115Mappings.FIELD_TURRET_SWEEP_TIMER, float.class);
        turretSweepTargetField = RwHandles.field(
                turretStateClass, Rw115Mappings.FIELD_TURRET_SWEEP_TARGET, float.class);
        turretFlagMField = RwHandles.field(turretStateClass, Rw115Mappings.FIELD_TURRET_FLAG_M, boolean.class);

        unitActivePathRequestField = RwHandles.field(
                orderableClass, Rw115Mappings.FIELD_UNIT_ACTIVE_PATH_REQUEST, pathRequestClass);
        unitAiBaseZoneField = RwHandles.field(orderableClass, Rw115Mappings.FIELD_UNIT_AI_BASE_ZONE, aiBaseZoneClass);
        unitAiBaseReachableField = RwHandles.field(
                orderableClass, Rw115Mappings.FIELD_UNIT_AI_BASE_REACHABLE, boolean.class);
        unitTargetScanTimerField = RwHandles.field(
                orderableClass, Rw115Mappings.FIELD_UNIT_TARGET_SCAN_TIMER, float.class);
        unitStuckTimerField = RwHandles.field(orderableClass, Rw115Mappings.FIELD_UNIT_STUCK_TIMER, float.class);
        unitFirstTickInitField = RwHandles.field(
                orderableClass, Rw115Mappings.FIELD_UNIT_FIRST_TICK_INIT, boolean.class);
        unitNeighborActiveField = RwHandles.field(
                orderableClass, Rw115Mappings.FIELD_UNIT_NEIGHBOR_ACTIVE, boolean.class);
        unitNeighborCountField = RwHandles.field(orderableClass, Rw115Mappings.FIELD_UNIT_NEIGHBOR_COUNT, byte.class);
        unitNeighborUnitsField = RwHandles.arrayField(
                orderableClass, Rw115Mappings.FIELD_UNIT_NEIGHBOR_UNITS, unitClass);
        unitNeighborDistsField = RwHandles.field(
                orderableClass, Rw115Mappings.FIELD_UNIT_NEIGHBOR_DISTS, float[].class);
        unitNeighborNextMsField = RwHandles.field(
                orderableClass, Rw115Mappings.FIELD_UNIT_NEIGHBOR_NEXT_MS, int.class);
        unitCollisionUnitField = RwHandles.field(
                orderableClass, Rw115Mappings.FIELD_UNIT_COLLISION_UNIT, unitClass);
        unitCollisionTickField = RwHandles.field(orderableClass, Rw115Mappings.FIELD_UNIT_COLLISION_TICK, int.class);
        unitFormationGroupField = RwHandles.field(
                orderableClass, Rw115Mappings.FIELD_UNIT_FORMATION_GROUP, int.class);
        unitRepairActiveField = RwHandles.field(
                orderableClass, Rw115Mappings.FIELD_UNIT_REPAIR_ACTIVE, boolean.class);
        unitBlockedMoveField = RwHandles.field(orderableClass, Rw115Mappings.FIELD_UNIT_BLOCKED_MOVE, boolean.class);

        treeScaleField = RwHandles.field(treeClass, Rw115Mappings.FIELD_TREE_SCALE, float.class);
        treeFrameYField = RwHandles.field(treeClass, Rw115Mappings.FIELD_TREE_FRAME_Y, int.class);

        // Optional cosmetic bobbing-phase handles: degrade individually into HookHealth without breaking SidecarHandles
        hoverExpTankClass = RwHandles.optionalClass(
                "SidecarHandles.hoverExpTank", Rw115Mappings.CLASS_HOVER_EXP_TANK, cl, health);
        hoverExpPhaseField = RwHandles.optionalField(
                "SidecarHandles.hoverExpPhase",
                hoverExpTankClass, Rw115Mappings.FIELD_HOVER_EXP_PHASE, float.class, health);
        hoverHeavyTankClass = RwHandles.optionalClass(
                "SidecarHandles.hoverHeavyTank", Rw115Mappings.CLASS_HOVER_HEAVY_TANK, cl, health);
        hoverHeavyPhaseField = RwHandles.optionalField(
                "SidecarHandles.hoverHeavyPhase",
                hoverHeavyTankClass, Rw115Mappings.FIELD_HOVER_HEAVY_PHASE, float.class, health);
        hoverTankClass = RwHandles.optionalClass(
                "SidecarHandles.hoverTank", Rw115Mappings.CLASS_HOVER_TANK, cl, health);
        hoverTankPhaseField = RwHandles.optionalField(
                "SidecarHandles.hoverTankPhase",
                hoverTankClass, Rw115Mappings.FIELD_HOVER_TANK_PHASE, float.class, health);
        hoverCraftClass = RwHandles.optionalClass(
                "SidecarHandles.hoverCraft", Rw115Mappings.CLASS_HOVER_CRAFT, cl, health);
        hoverCraftPhaseField = RwHandles.optionalField(
                "SidecarHandles.hoverCraftPhase",
                hoverCraftClass, Rw115Mappings.FIELD_HOVER_CRAFT_PHASE, float.class, health);
        airGunshipClass = RwHandles.optionalClass(
                "SidecarHandles.airGunship", Rw115Mappings.CLASS_AIR_GUNSHIP, cl, health);
        airGunshipPhaseField = RwHandles.optionalField(
                "SidecarHandles.airGunshipPhase",
                airGunshipClass, Rw115Mappings.FIELD_AIR_GUNSHIP_PHASE, float.class, health);
        airAmphibJetClass = RwHandles.optionalClass(
                "SidecarHandles.airAmphibJet", Rw115Mappings.CLASS_AIR_AMPHIB_JET, cl, health);
        airAmphibJetPhaseField = RwHandles.optionalField(
                "SidecarHandles.airAmphibJetPhase",
                airAmphibJetClass, Rw115Mappings.FIELD_AIR_AMPHIB_JET_PHASE, float.class, health);
    }

    private static void bindTeamsAiAndMission(ClassLoader cl) throws Exception {
        Class<?> teamClass = CoreHandles.teamClass;
        Class<?> unitClass = RwHandles.loadClass(Rw115Mappings.CLASS_UNIT, cl);
        Class<?> unitTypeClass = RwHandles.loadClass(Rw115Mappings.CLASS_UNIT_TYPE, cl);

        aiControllerClass = RwHandles.loadClass(Rw115Mappings.CLASS_AI_CONTROLLER, cl);
        aiZoneBaseClass = RwHandles.loadClass(Rw115Mappings.CLASS_AI_ZONE_BASE, cl);
        aiUnitMixEntryClass = RwHandles.loadClass(Rw115Mappings.CLASS_AI_UNIT_MIX_ENTRY, cl);
        aiMixEntryUnitTypeField = RwHandles.field(
                aiUnitMixEntryClass, Rw115Mappings.FIELD_AI_MIX_ENTRY_UNIT_TYPE, unitTypeClass);
        aiAttackGroupClass = RwHandles.loadClass(Rw115Mappings.CLASS_AI_ATTACK_GROUP, cl);
        aiTransportGroupClass = RwHandles.loadClass(Rw115Mappings.CLASS_AI_TRANSPORT_GROUP, cl);

        teamClearAllMethod = RwHandles.method(teamClass, Rw115Mappings.METHOD_TEAM_CLEAR_ALL, void.class);
        teamSyncUnitCapsMethod = RwHandles.method(teamClass, Rw115Mappings.METHOD_TEAM_SYNC_UNIT_CAPS, void.class);
        aiRefreshCountsMethod = RwHandles.method(aiControllerClass, Rw115Mappings.METHOD_AI_REFRESH_COUNTS, void.class);
        aiBaseRefreshCacheMethod = RwHandles.method(
                aiBaseZoneClass, Rw115Mappings.METHOD_AI_BASE_REFRESH_CACHE, void.class);

        teamCreditsField = RwHandles.field(teamClass, Rw115Mappings.FIELD_TEAM_CREDITS, double.class);
        teamCreditsPrevField = RwHandles.field(teamClass, Rw115Mappings.FIELD_TEAM_CREDITS_PREV, double.class);
        teamCreditsChangeField = RwHandles.field(teamClass, Rw115Mappings.FIELD_TEAM_CREDITS_CHANGE, int.class);
        teamLastPingTimeField = RwHandles.field(teamClass, Rw115Mappings.FIELD_TEAM_LAST_PING_TIME, long.class);
        teamResourceTimerField = RwHandles.field(teamClass, Rw115Mappings.FIELD_TEAM_RESOURCE_TIMER, float.class);
        teamDefeatStartMsField = RwHandles.field(teamClass, Rw115Mappings.FIELD_TEAM_DEFEAT_START_MS, int.class);
        teamStatsDirtyField = RwHandles.field(teamClass, Rw115Mappings.FIELD_TEAM_STATS_DIRTY, boolean.class);
        Class<?> teamStatsClass = RwHandles.loadClass(Rw115Mappings.CLASS_TEAM_STATS, cl);
        teamStatsCacheField = RwHandles.field(teamClass, Rw115Mappings.FIELD_TEAM_STATS_CACHE, teamStatsClass);
        teamStatsUnitCapField = RwHandles.field(
                teamStatsClass, Rw115Mappings.FIELD_TEAM_STATS_UNIT_CAP, int.class);
        teamStatsUnitCountField = RwHandles.field(
                teamStatsClass, Rw115Mappings.FIELD_TEAM_STATS_UNIT_COUNT, int.class);
        teamHasHadUnitsField = RwHandles.field(teamClass, Rw115Mappings.FIELD_TEAM_HAS_HAD_UNITS, boolean.class);
        teamHasHadCcField = RwHandles.field(teamClass, Rw115Mappings.FIELD_TEAM_HAS_HAD_CC, boolean.class);
        teamPeakUnitsField = RwHandles.field(teamClass, Rw115Mappings.FIELD_TEAM_PEAK_UNITS, int.class);
        teamAiDifficultyField = RwHandles.field(teamClass, Rw115Mappings.FIELD_TEAM_AI_DIFFICULTY, int.class);
        teamAiDiffLockedField = RwHandles.field(teamClass, Rw115Mappings.FIELD_TEAM_AI_DIFF_LOCKED, boolean.class);
        teamAiDiffOverrideField = RwHandles.field(teamClass, Rw115Mappings.FIELD_TEAM_AI_DIFF_OVERRIDE, Integer.class);

        aiBaseAccumField = RwHandles.field(aiControllerClass, Rw115Mappings.FIELD_AI_BASE_ACCUM, float.class);
        aiBaseElapsedField = RwHandles.field(aiControllerClass, Rw115Mappings.FIELD_AI_BASE_ELAPSED, float.class);
        aiStratCooldownField = RwHandles.field(aiControllerClass, Rw115Mappings.FIELD_AI_STRAT_COOLDOWN, float.class);
        aiStratElapsedField = RwHandles.field(aiControllerClass, Rw115Mappings.FIELD_AI_STRAT_ELAPSED, float.class);
        aiDefeatedField = RwHandles.field(aiControllerClass, Rw115Mappings.FIELD_AI_DEFEATED, boolean.class);
        aiDefenseCountField = RwHandles.field(aiControllerClass, Rw115Mappings.FIELD_AI_DEFENSE_COUNT, int.class);
        aiWaterCountField = RwHandles.field(aiControllerClass, Rw115Mappings.FIELD_AI_WATER_COUNT, int.class);
        aiFirstRunDelayedField = RwHandles.field(
                aiControllerClass, Rw115Mappings.FIELD_AI_FIRST_RUN_DELAYED, boolean.class);
        aiFirstRunPoolsField = RwHandles.field(
                aiControllerClass, Rw115Mappings.FIELD_AI_FIRST_RUN_POOLS, boolean.class);
        aiDamagingBorderField = RwHandles.field(
                aiControllerClass, Rw115Mappings.FIELD_AI_DAMAGING_BORDER, unitClass);
        aiCachedDifficultyField = RwHandles.field(
                aiControllerClass, Rw115Mappings.FIELD_AI_CACHED_DIFFICULTY, int.class);
        aiStartDelayField = RwHandles.field(aiControllerClass, Rw115Mappings.FIELD_AI_START_DELAY, float.class);
        aiZonesQueueField = RwHandles.field(aiControllerClass, Rw115Mappings.FIELD_AI_ZONES_QUEUE, Collection.class);

        aiZoneIdField = RwHandles.field(aiZoneBaseClass, Rw115Mappings.FIELD_AI_ZONE_ID, int.class);
        aiZoneOwnerField = RwHandles.field(aiZoneBaseClass, Rw115Mappings.FIELD_AI_ZONE_OWNER, aiControllerClass);
        aiZoneRemovedField = RwHandles.field(aiZoneBaseClass, Rw115Mappings.FIELD_AI_ZONE_REMOVED, boolean.class);

        aiBaseAccumDeltaField = RwHandles.field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_ACCUM_DELTA, float.class);
        aiBaseUnderAttackField = RwHandles.field(
                aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_UNDER_ATTACK, boolean.class);
        aiBaseUnderAttackRawField = RwHandles.field(
                aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_UNDER_ATTACK_RAW, boolean.class);
        aiBaseAttackTimerField = RwHandles.field(
                aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_ATTACK_TIMER, float.class);
        aiBaseYField = RwHandles.field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_Y, int.class);
        aiBaseCField = RwHandles.field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_C, int.class);
        aiBaseDField = RwHandles.field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_D, int.class);
        aiBaseFField = RwHandles.field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_F, int.class);
        aiBaseGField = RwHandles.field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_G, int.class);
        aiBaseHField = RwHandles.field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_H, boolean.class);
        aiBaseIField = RwHandles.field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_I, int.class);
        aiBaseJField = RwHandles.field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_J, int.class);
        aiBaseKField = RwHandles.field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_K, int.class);
        aiBaseLField = RwHandles.field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_L, int.class);
        aiBaseMField = RwHandles.field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_M, boolean.class);

        aiAtkBaseZoneField = RwHandles.field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_BASE_ZONE, aiBaseZoneClass);
        aiAtkWaitTimerField = RwHandles.field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_WAIT_TIMER, float.class);
        aiAtkMField = RwHandles.field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_M, float.class);
        aiAtkPatrolTimerField = RwHandles.field(
                aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_PATROL_TIMER, float.class);
        aiAtkDefendTimerField = RwHandles.field(
                aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_DEFEND_TIMER, float.class);
        aiAtkStagingField = RwHandles.field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_STAGING, boolean.class);
        aiAtkStageReadyField = RwHandles.field(
                aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_STAGE_READY, boolean.class);
        aiAtkStagePollField = RwHandles.field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_STAGE_POLL, float.class);
        aiAtkStageElapsedField = RwHandles.field(
                aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_STAGE_ELAPSED, float.class);
        aiAtkAttackingField = RwHandles.field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_ATTACKING, boolean.class);
        aiAtkTargetUnitField = RwHandles.field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_TARGET_UNIT, unitClass);
        aiAtkAgeField = RwHandles.field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_AGE, float.class);
        aiAtkRecruitCooldownField = RwHandles.field(
                aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_RECRUIT_COOLDOWN, float.class);
        aiAtkOrderCooldownField = RwHandles.field(
                aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_ORDER_COOLDOWN, float.class);
        aiAtkLastDmgMsField = RwHandles.field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_LAST_DMG_MS, int.class);
        aiAtkLastAttackerField = RwHandles.field(
                aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_LAST_ATTACKER, unitClass);
        aiAtkMoveTypeField = RwHandles.field(
                aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_MOVE_TYPE, movementTypeClass);

        aiTransBaseZoneField = RwHandles.field(
                aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_BASE_ZONE, aiBaseZoneClass);
        aiTransEField = RwHandles.field(aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_E, float.class);
        aiTransFField = RwHandles.field(aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_F, float.class);
        aiTransGField = RwHandles.field(aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_G, float.class);
        aiTransHField = RwHandles.field(aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_H, float.class);
        aiTransIField = RwHandles.field(aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_I, float.class);
        aiTransJField = RwHandles.field(aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_J, float.class);
        aiTransKField = RwHandles.field(aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_K, float.class);
        aiTransDesiredCountField = RwHandles.field(
                aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_DESIRED_COUNT, int.class);

        missionTriggerTimeField = RwHandles.field(
                CoreHandles.missionClass, Rw115Mappings.FIELD_MISSION_TRIGGER_TIME, int.class);
        missionVictoryTimeField = RwHandles.field(
                CoreHandles.missionClass, Rw115Mappings.FIELD_MISSION_VICTORY_TIME, int.class);
        missionCameraPanCooldownField = RwHandles.field(
                CoreHandles.missionClass, Rw115Mappings.FIELD_MISSION_CAMERA_PAN_COOLDOWN, float.class);
    }
}
