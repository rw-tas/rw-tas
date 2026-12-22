package rwtas.bridge;

import rwtas.core.HookHealth;
import rwtas.core.TasLogger;
import rwtas.mappings.Rw115Mappings;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/**
 * Package-internal reflection handle registry bound once against Rusted Warfare 1.15 classes
 * using exclusively symbolic constants from {@link Rw115Mappings}.
 */
final class RwHandles {

    private static final Object INIT_LOCK = new Object();
    static volatile boolean initialized;
    private static volatile boolean initFailed;
    private static volatile ClassLoader boundClassLoader;

    static Class<?> gameEngineClass;
    static Class<?> gameLogicClass;
    static Class<?> slickGameClass;
    static Class<?> netEngineClass;
    static Class<?> gameSetupClass;
    static Class<?> replayEngineClass;
    static Class<?> cmdControllerClass;
    static Class<?> commandClass;
    static Class<?> waypointClass;
    static Class<?> waypointTypeClass;
    static Map<String, Object> waypointTypeByName;
    static Class<?> attackModeClass;
    static Map<String, Object> attackModeByName;
    static Class<?> actionIdClass;
    static Class<?> unitActionClass;
    static Class<?> queueUnitActionClass;
    static Class<?> customCostClass;
    static Class<?> localeStringClass;
    static Class<?> localeStringEntryClass;
    static Class<?> unitTypeClass;
    static Class<?> unitTypeEnumClass;
    static Class<?> pointClass;
    static Class<?> pointFClass;
    static Class<?> modEngineClass;
    static Class<?> modInfoClass;
    static Class<?> gameSaverClass;
    static Class<?> outStreamClass;
    static Class<?> inStreamClass;
    static Class<?> pathEngineClass;
    static Class<?> pathCostLayerClass;
    static Class<?> pathRequestClass;
    static Class<?> pathNodeClass;
    static Class<?> gameObjectClass;
    static Class<?> unitClass;
    static Class<?> turretStateClass;
    static Class<?> orderableUnitClass;
    static Class<?> treeClass;
    static Class<?> hoverExpTankClass;
    static Class<?> hoverHeavyTankClass;
    static Class<?> hoverTankClass;
    static Class<?> hoverCraftClass;
    static Class<?> airGunshipClass;
    static Class<?> airAmphibJetClass;
    static Class<?> movementTypeClass;
    static Object[] movementTypeConstants;
    static Class<?> factoryInterfaceClass;
    static Class<?> factoryBuildingClass;
    static Class<?> customUnitClass;
    static Class<?> factoryQueueManagerClass;
    static Class<?> factoryQueueItemClass;
    static Class<?> teamClass;
    static Class<?> aiControllerClass;
    static Class<?> aiZoneBaseClass;
    static Class<?> aiGroupBaseClass;
    static Class<?> aiUnitMixEntryClass;
    static Field aiMixEntryUnitTypeField;
    static Class<?> aiBaseZoneClass;
    static Class<?> aiAttackGroupClass;
    static Class<?> aiTransportGroupClass;
    static Class<?> mapTriggerClass;
    static Class<?> scriptEngineClass;
    static Class<?> scriptRootClass;
    static Class<?> projectileClass;

    static Method getEngineInstanceMethod;
    static Method engineVersionStrMethod;
    static Method engineGameCodeMethod;
    static Method simTickMethod;
    static Method cmdClearAllMethod;
    static Method cmdCreateEmptyMethod;
    static Method cmdWriteStreamMethod;
    static Method cmdReadStreamMethod;
    static Method cmdPrepareServerMethod;
    static Constructor<?> waypointCtor;
    static Method wpReadStreamMethod;
    static Constructor<?> pointFCtor;
    static Method actionIdOfMethod;
    static Method actionIdValueMethod;
    static Method actionGetIdMethod;
    static Method actionIsAvailableMethod;
    static Method actionDescriptionMethod;
    static Method actionTitleMethod;
    static Method actionCreditsCostMethod;
    static Method actionBuildUnitTypeMethod;
    static Method actionIsQueueMethod;
    static Method queueActionBuildSpeedMethod;
    static Method factoryGetActiveItemMethod;
    static Method factoryGetQueueMethod;
    static Method unitTypeIdMethod;
    static Method unitTypeByNameMethod;
    static Method gameObjectFindUnitMethod;
    static Method unitCanAttackMethod;
    static Method unitGetTypeMethod;
    static Method unitGetActionsMethod;
    static Method unitIsBuildingMethod;
    static Method unitCannotBeOrderedMethod;
    static Method orderableAttackRangeMethod;
    static Method orderableSightTilesMethod;
    static Method unitListAddMethod;
    static Method modGetEnabledMethod;
    static Method modInfoGetNameMethod;
    static Method modInfoGetHashMethod;
    static Method netStepRateMethod;
    static Method netSetStepRateMethod;
    static Method replayIsActiveMethod;
    static Method replayIsPlayingMethod;
    static Method replayChecksumMethod;
    static Method saverWriteStreamMethod;
    static Method saverReadStreamMethod;
    static Method outStreamToBytesMethod;
    static Method outStreamToStringMethod;
    static Method outStreamFlushMethod;
    static Method outStreamWriteIntMethod;
    static Method outStreamWriteLongMethod;
    static Method outStreamWriteFloatMethod;
    static Method outStreamWriteBoolMethod;
    static Method outStreamWriteBytesMethod;
    static Method outStreamWriteByteMethod;
    static Method outStreamWriteUtfMethod;
    static Method outStreamStartBlockMethod;
    static Method outStreamEndBlockMethod;
    static Constructor<?> outStreamCtor;
    static Constructor<?> outStreamDataCtor;
    static Constructor<?> inStreamBytesCtor;
    static Constructor<?> inStreamDataCtor;
    static Method inStreamSetVersionMethod;
    static Method inStreamGetVersionMethod;
    static Method inStreamReadByteMethod;
    static Method inStreamReadBoolMethod;
    static Method inStreamReadIntMethod;
    static Method inStreamReadFloatMethod;
    static Method inStreamReadLongMethod;
    static Method inStreamReadUtfMethod;
    static Method inStreamReadUnitIdMethod;
    static Method inStreamReadEnumMethod;
    static Method inStreamReadShortMethod;
    static Method inStreamReadSubStreamMethod;
    static Method inStreamStartBlockMethod;
    static Method inStreamStartBlockCompMethod;
    static Method inStreamNextBlockMethod;
    static Method inStreamEndBlockMethod;
    static Method inStreamCheckMarkMethod;
    static Constructor<?> gameSetupCtor;
    static Method gameSetupReadStreamMethod;
    static Constructor<?> debugOutStreamCtor;
    static Constructor<?> pathRequestCtor;
    static Constructor<?> pathNodeCtor;
    static Method slickIsMenuActiveMethod;
    static Method slickGetInputMethod;
    static Method slickInputIsKeyDownMethod;
    static Method teamGetByIdMethod;
    static Method teamClearAllMethod;
    static Method teamSyncUnitCapsMethod;
    static Method aiRefreshCountsMethod;
    static Method aiBaseRefreshCacheMethod;
    static Method scriptEngineGetInstanceMethod;
    static Method scriptEngineGetRootNoCheckMethod;
    static Method scriptEngineAddRunnableMethod;
    static Method scriptRootStartNewMethod;

    static Field tickField;
    static Field igtMsField;
    static Field globalSeedField;
    static Field speedScaleField;
    static Field levelLoadedField;
    static Field isMenuMapField;
    static Field isLoadingField;
    static Field isModalOpenField;
    static Field victoryField;
    static Field defeatField;
    static Field isDemoField;
    static Field mapPathField;
    static Field cameraSnapXField;
    static Field cameraSnapYField;
    static Field cameraXField;
    static Field cameraYField;
    static Field cameraViewWorldWField;
    static Field cameraViewWorldHField;
    static Field cameraPlayViewWField;
    static Field cameraPlayViewHField;
    static Field cameraHalfWField;
    static Field cameraHalfHField;
    static Field cameraZoomField;
    static Field cameraEffZoomField;
    static Field playerTeamField;
    static Field gameMapField;
    static Field settingsField;
    static Field pathEngineField;
    static Field netEngineField;
    static Field modEngineField;
    static Field gameSaverField;
    static Field replayEngineField;
    static Field unitGeoIndexField;
    static Field missionEngineField;
    static Field cmdControllerField;

    static Field stepAccumField;
    static Field tickScaleField;
    static Field lastTickDeltaField;
    static Field corpseCounterField;

    static Field slickContainerField;
    static Field slickEngineField;

    static Field netIsMultiplayerField;
    static Field netIsServerField;
    static Field netIsDedicatedField;
    static Field netUseSpRulesField;
    static Field netConnectionsField;
    static Field netGameSetupField;
    static Field setupFogModeField;
    static Field setupRevealedMapField;
    static Field setupSeedField;
    static Field setupAiDifficultyField;
    static Field mapTileWidthField;
    static Field mapTileHeightField;
    static Field mapInvTileWidthField;
    static Field mapInvTileHeightField;
    static Field mapResourcePoolsField;
    static Field mapWidthTilesField;
    static Field mapHeightTilesField;
    static Field mapFogEnabledField;
    static Field mapFogLosField;
    static Field mapFogRevealedField;
    static Field mapFogRefreshTimerField;
    static Field projActiveListField;
    static Field projRemainingLifeField;
    static Field projSourceUnitField;
    static Field projTargetUnitField;
    static Field projTargetGroundField;
    static Field projSpeedField;
    static Field projVelXField;
    static Field projVelYField;
    static Field projVelZField;
    static Field projWobblePhaseField;
    static Field projDirectDamageField;
    static Field projAreaDamageField;
    static Field projSplashRadiusField;
    static Field projHeadingField;
    static Field projBallisticField;
    static Field replayDesyncCountField;
    static Field replayHasGameSetupField;

    static Field cmdPendingSpField;
    static Field cmdIssuedIgtField;
    static Field cmdAddToQueueField;
    static Field cmdReplaceActiveField;
    static Field cmdStopOrUndoField;
    static Field cmdDedupWaypointField;
    static Field cmdTeamField;
    static Field cmdWaypointField;
    static Field cmdActionIdField;
    static Field cmdActionPosField;
    static Field cmdActionTargetUnitField;
    static Field cmdAttackModeField;
    static Field cmdRallyPointField;
    static Field cmdStopField;
    static Field cmdPlayerField;
    static Field cmdSharedMaskField;
    static Field cmdIsSystemField;
    static Field cmdSysStepRateField;
    static Field cmdSysFloatTField;
    static Field cmdSysActionField;
    static Field cmdUnitRefsField;
    static Field cmdUnitIdsField;

    static Field wpTypeField;
    static Field wpBuildTypeField;
    static Field wpActionIdField;
    static Field wpBuildQueueField;
    static Field wpXField;
    static Field wpYField;
    static Field wpTargetIdField;
    static Field wpTargetUnitField;
    static Field wpForceField;
    static Field wpExtraXField;
    static Field wpExtraYField;
    static Field wpFlagMField;
    static Field wpAddedByActionField;

    static Field actionEmptyField;
    static Field customCostCreditsField;
    static Field localeStringEntriesField;
    static Field localeStringCachedField;
    static Field localeStringKeyField;
    static Field localeEntryLangField;
    static Field localeEntryTextField;
    static Field pointXField;
    static Field pointYField;
    static Field pointFXField;
    static Field pointFYField;
    static Field modInfoIdField;
    static Field pathAsyncEnabledField;
    static Field pathInFlightListField;
    static Field pathPendingQueueField;
    static Field pathCostLayersField;

    static Field pathLayerMovementTypeField;
    static Field pathLayerWidthField;
    static Field pathLayerHeightField;
    static Field pathLayerTerrainField;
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

    static Field gameObjectIdField;
    static Field gameObjectDeletedField;
    static Field gameObjectXField;
    static Field gameObjectYField;
    static Field gameObjectZField;
    static Field gameObjectAllListField;
    static Field unitAiRegisteredField;
    static Field unitLiveListField;
    static Field unitIsDeadField;
    static Field unitTeamField;
    static Field unitSeparationDirtyField;
    static Field unitVelXField;
    static Field unitVelYField;
    static Field unitFacingField;
    static Field unitBuildProgressField;
    static Field unitHpField;
    static Field unitMaxHpField;
    static Field unitShieldField;
    static Field unitMaxShieldField;
    static Field unitEnergyField;
    static Field unitSelectedField;
    static Field unitTurretsField;
    static Field unitTransportParentField;
    static Field unitAttachedParentField;
    static Field unitGeoXField;
    static Field unitGeoYField;
    static Field unitGeoTeamField;
    static Field geoIndexGridField;
    static Field geoIndexMaxTeamField;
    static Field geoCellAllField;
    static Field geoCellMaxRadiusField;
    static Method geoCellAddMethod;
    static Constructor<?> geoCellCtor;
    static Field geoBucketSizeField;
    static Field geoBucketArrayField;
    static Field turretAngleField;
    static Field turretIdleAngleField;
    static Field turretReloadTimerField;
    static Field turretShootDelayField;
    static Field turretFlagGField;
    static Field turretSweepTimerField;
    static Field turretSweepTargetField;
    static Field turretFlagMField;
    static Field unitWaypointCountField;
    static Field unitWaypointArrayField;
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

    static Field factoryBuildingManagerField;
    static Field customUnitFactoryManagerField;
    static Field factoryMgrRallyPointField;
    static Field factoryMgrQueueField;
    static Field factoryMgrActiveProgressField;
    static Field factoryMgrActiveItemField;
    static Field queueItemCountField;
    static Field queueItemBuildSpeedField;
    static Field queueItemUnitTypeField;
    static Field queueItemActionIdField;
    static Field queueItemProgressField;

    static Field teamMaxSlotsField;
    static Field teamIdField;
    static Field teamCreditsField;
    static Field teamCreditsPrevField;
    static Field teamCreditsChangeField;
    static Field teamAllianceGroupField;
    static Field teamFogGridField;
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
    static Field teamIsAiField;
    static Field teamAiDifficultyField;
    static Field teamAiDiffLockedField;
    static Field teamAiDiffOverrideField;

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
    static Field aiZoneXField;
    static Field aiZoneYField;
    static Field aiZoneRadiusField;
    static Field aiZoneRemovedField;
    static Field aiGroupMembersField;

    static Field aiBaseAccumDeltaField;
    static Field aiBaseStateField;
    static Field aiBaseBuildDelayField;
    static Field aiBaseUnitsCacheField;
    static Field aiBaseUnderAttackField;
    static Field aiBaseUnderAttackRawField;
    static Field aiBaseAttackTimerField;
    static Field aiBaseYField;
    static Field aiBaseTargetBuildingField;
    static Field aiBaseUnaffordableBuildingCostField;
    static Field aiBaseUnaffordableShortfallField;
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
    static Field aiBaseTargetFactoryUnitField;
    static Field aiBaseUnaffordableFactoryCostField;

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
    static Field aiAtkDesiredSizeField;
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
    static Field aiTransTargetUnitField;
    static Field aiTransReadyField;
    static Field aiTransTargetXField;
    static Field aiTransTargetYField;
    static Field settingsAiDifficultyField;
    static Field settingsSlickFullScreenField;
    static Field settingsSlickBorderlessField;
    static Field settingsEnableMouseCaptureField;
    static Field settingsRenderVsyncField;
    static Field settingsRenderSmoothDeltaField;
    static Field settingsShaderEffectsField;
    static Field settingsTeamShadersField;
    static Field settingsRenderExtraShadowsField;
    static Field settingsRenderFancyWaterField;
    static Field settingsRenderCloudsField;
    static Field settingsSoftFogFadingField;
    static Field settingsRenderAntiAliasField;
    static Field settingsHighGraphicsField;
    static Field missionBriefingPendingField;
    static Field missionSurvivalActiveField;
    static Field missionIsSkirmishField;
    static Field missionWaveNumberField;
    static Field missionWaveTimerField;
    static Field missionTriggersListField;
    static Field missionTriggerTimeField;
    static Field missionVictoryTimeField;
    static Field missionCameraPanCooldownField;
    static Field triggerNameField;
    static Field triggerRawIdField;
    static Field triggerIdField;
    static Field triggerTypeField;
    static Field triggerActivatedField;
    static Field triggerActivatedMsField;
    static Field triggerWarmupStartMsField;
    static Field triggerRepeatCountField;
    static Field triggerRepeatDelayMsField;
    static Field triggerDelayMsField;
    static Field triggerWarmupMsField;
    static Field triggerTeamField;
    static Field triggerTextField;
    static Field triggerGlobalMsgField;

    private RwHandles() {
    }

    static boolean ensureInitialized(ClassLoader loader) {
        if (initialized && (loader == null || loader == boundClassLoader)) {
            return true;
        }
        if (initFailed && (loader == null || loader == boundClassLoader)) {
            return false;
        }
        synchronized (INIT_LOCK) {
            if (initialized && (loader == null || loader == boundClassLoader)) {
                return true;
            }
            if (initFailed && (loader == null || loader == boundClassLoader)) {
                return false;
            }
            try {
                ClassLoader cl = loader != null ? loader : ClassLoader.getSystemClassLoader();
                bindCoreEngine(cl);
                bindSlickAndInput(cl);
                bindNetMapAndReplay(cl);
                bindCommandsAndMods(cl);
                bindGameSaverAndStreams(cl);
                bindPathfinding(cl);
                bindUnitsAndGeometry(cl);
                bindTeamsAndAi(cl);
                bindMissionAndScripts(cl);

                boundClassLoader = cl;
                initFailed = false;
                initialized = true;
                HookHealth.global().recordBridgeInit(true, "");
                TasLogger.info("EngineBridge initialized cleanly against RW 1.15.");
                return true;
            } catch (Throwable t) {
                boundClassLoader = loader;
                initialized = false;
                initFailed = true;
                String msg = t.getClass().getSimpleName() + (t.getMessage() != null ? (": " + t.getMessage()) : "");
                HookHealth.global().recordBridgeInit(false, msg);
                HookHealth.global().logLoudWarningIfUnhealthy();
                TasLogger.error("Failed to initialize EngineBridge — verify RW 1.15 mappings", t);
                return false;
            }
        }
    }

    private static void bindCoreEngine(ClassLoader cl) throws Exception {
        gameEngineClass = loadClass(Rw115Mappings.CLASS_GAME_ENGINE, cl);
        gameLogicClass = loadClass(Rw115Mappings.CLASS_GAME_LOGIC, cl);

        getEngineInstanceMethod = method(gameEngineClass, Rw115Mappings.METHOD_ENGINE_GET_INSTANCE);
        engineVersionStrMethod = method(gameEngineClass, Rw115Mappings.METHOD_ENGINE_VERSION_STR);
        engineGameCodeMethod = method(gameEngineClass, Rw115Mappings.METHOD_ENGINE_GAME_CODE, boolean.class);
        simTickMethod = method(gameLogicClass, Rw115Mappings.METHOD_LOGIC_SIM_TICK, float.class);

        tickField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_TICK);
        igtMsField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_IGT_MS);
        globalSeedField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_GLOBAL_SEED);
        speedScaleField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_SPEED_SCALE);
        levelLoadedField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_LEVEL_LOADED);
        isMenuMapField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_IS_MENU_MAP);
        isLoadingField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_IS_LOADING);
        isModalOpenField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_IS_MODAL_OPEN);
        victoryField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_VICTORY);
        defeatField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_DEFEAT);
        isDemoField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_IS_DEMO);
        mapPathField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_MAP_PATH);
        cameraSnapXField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_CAMERA_SNAP_X);
        cameraSnapYField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_CAMERA_SNAP_Y);
        cameraXField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_CAMERA_X);
        cameraYField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_CAMERA_Y);
        cameraViewWorldWField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_CAMERA_VIEW_WORLD_W);
        cameraViewWorldHField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_CAMERA_VIEW_WORLD_H);
        cameraPlayViewWField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_CAMERA_PLAY_VIEW_W);
        cameraPlayViewHField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_CAMERA_PLAY_VIEW_H);
        cameraHalfWField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_CAMERA_HALF_W);
        cameraHalfHField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_CAMERA_HALF_H);
        cameraZoomField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_CAMERA_ZOOM);
        cameraEffZoomField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_CAMERA_EFF_ZOOM);
        playerTeamField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_PLAYER_TEAM);
        gameMapField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_GAME_MAP);
        settingsField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_SETTINGS);
        pathEngineField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_PATH_ENGINE);
        netEngineField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_NET_ENGINE);
        modEngineField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_MOD_ENGINE);
        gameSaverField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_GAME_SAVER);
        replayEngineField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_REPLAY_ENGINE);
        unitGeoIndexField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_UNIT_GEO_INDEX);
        missionEngineField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_MISSION_ENGINE);
        cmdControllerField = field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_CMD_CONTROLLER);

        stepAccumField = field(gameLogicClass, Rw115Mappings.FIELD_LOGIC_STEP_ACCUM);
        tickScaleField = field(gameLogicClass, Rw115Mappings.FIELD_LOGIC_TICK_SCALE);
        lastTickDeltaField = field(gameLogicClass, Rw115Mappings.FIELD_LOGIC_LAST_TICK_DELTA);
        corpseCounterField = field(gameLogicClass, Rw115Mappings.FIELD_LOGIC_CORPSE_COUNTER);
        Class<?> settingsClass = settingsField.getType();
        settingsAiDifficultyField = field(settingsClass, Rw115Mappings.FIELD_SETTINGS_AI_DIFFICULTY);
        settingsSlickFullScreenField = field(settingsClass, Rw115Mappings.FIELD_SETTINGS_SLICK_FULLSCREEN);
        settingsSlickBorderlessField = field(settingsClass, Rw115Mappings.FIELD_SETTINGS_SLICK_BORDERLESS);
        settingsEnableMouseCaptureField = field(settingsClass, Rw115Mappings.FIELD_SETTINGS_ENABLE_MOUSE_CAPTURE);
        settingsRenderVsyncField = field(settingsClass, Rw115Mappings.FIELD_SETTINGS_RENDER_VSYNC);
        settingsRenderSmoothDeltaField = field(settingsClass, Rw115Mappings.FIELD_SETTINGS_RENDER_SMOOTH_DELTA);
        settingsShaderEffectsField = field(settingsClass, Rw115Mappings.FIELD_SETTINGS_SHADER_EFFECTS);
        settingsTeamShadersField = field(settingsClass, Rw115Mappings.FIELD_SETTINGS_TEAM_SHADERS);
        settingsRenderExtraShadowsField = field(settingsClass, Rw115Mappings.FIELD_SETTINGS_RENDER_EXTRA_SHADOWS);
        settingsRenderFancyWaterField = field(settingsClass, Rw115Mappings.FIELD_SETTINGS_RENDER_FANCY_WATER);
        settingsRenderCloudsField = field(settingsClass, Rw115Mappings.FIELD_SETTINGS_RENDER_CLOUDS);
        settingsSoftFogFadingField = field(settingsClass, Rw115Mappings.FIELD_SETTINGS_SOFT_FOG_FADING);
        settingsRenderAntiAliasField = field(settingsClass, Rw115Mappings.FIELD_SETTINGS_RENDER_ANTI_ALIAS);
        settingsHighGraphicsField = field(settingsClass, Rw115Mappings.FIELD_SETTINGS_HIGH_GRAPHICS);
    }

    private static void bindSlickAndInput(ClassLoader cl) throws Exception {
        slickGameClass = loadClass(Rw115Mappings.CLASS_SLICK_GAME, cl);
        slickIsMenuActiveMethod = method(slickGameClass, Rw115Mappings.METHOD_SLICK_IS_MENU_ACTIVE);
        slickContainerField = field(slickGameClass, Rw115Mappings.FIELD_SLICK_CONTAINER);
        slickEngineField = field(slickGameClass, Rw115Mappings.FIELD_SLICK_ENGINE);

        Class<?> slickContainerClass = Class.forName("org.newdawn.slick.GameContainer", false, cl);
        slickGetInputMethod = accessible(slickContainerClass.getMethod("getInput"));
        Class<?> slickInputClass = Class.forName("org.newdawn.slick.Input", false, cl);
        slickInputIsKeyDownMethod = accessible(slickInputClass.getMethod("isKeyDown", int.class));
    }

    private static void bindNetMapAndReplay(ClassLoader cl) throws Exception {
        netEngineClass = loadClass(Rw115Mappings.CLASS_NET_ENGINE, cl);
        replayEngineClass = loadClass(Rw115Mappings.CLASS_REPLAY_ENGINE, cl);

        netStepRateMethod = method(netEngineClass, Rw115Mappings.METHOD_NET_STEP_RATE);
        netSetStepRateMethod = method(netEngineClass, Rw115Mappings.METHOD_NET_SET_STEP_RATE, float.class, String.class);
        replayIsActiveMethod = method(replayEngineClass, Rw115Mappings.METHOD_REPLAY_IS_ACTIVE);
        replayIsPlayingMethod = method(replayEngineClass, Rw115Mappings.METHOD_REPLAY_IS_PLAYING);
        replayChecksumMethod = method(replayEngineClass, Rw115Mappings.METHOD_REPLAY_CHECKSUM);

        netIsMultiplayerField = field(netEngineClass, Rw115Mappings.FIELD_NET_IS_MULTIPLAYER);
        netIsServerField = field(netEngineClass, Rw115Mappings.FIELD_NET_IS_SERVER);
        netIsDedicatedField = field(netEngineClass, Rw115Mappings.FIELD_NET_IS_DEDICATED);
        netUseSpRulesField = field(netEngineClass, Rw115Mappings.FIELD_NET_USE_SP_RULES);
        netConnectionsField = field(netEngineClass, Rw115Mappings.FIELD_NET_CONNECTIONS);
        netGameSetupField = field(netEngineClass, Rw115Mappings.FIELD_NET_GAME_SETUP);
        gameSetupClass = loadClass(Rw115Mappings.CLASS_GAME_SETUP, cl);
        gameSetupCtor = ctor(gameSetupClass);
        setupFogModeField = field(gameSetupClass, Rw115Mappings.FIELD_SETUP_FOG_MODE);
        setupRevealedMapField = field(gameSetupClass, Rw115Mappings.FIELD_SETUP_REVEALED_MAP);
        setupSeedField = field(gameSetupClass, Rw115Mappings.FIELD_SETUP_SEED);
        setupAiDifficultyField = field(gameSetupClass, Rw115Mappings.FIELD_SETUP_AI_DIFFICULTY);

        Class<?> gameMapClass = loadClass(Rw115Mappings.CLASS_GAME_MAP, cl);
        mapTileWidthField = field(gameMapClass, Rw115Mappings.FIELD_MAP_TILE_WIDTH);
        mapTileHeightField = field(gameMapClass, Rw115Mappings.FIELD_MAP_TILE_HEIGHT);
        mapInvTileWidthField = field(gameMapClass, Rw115Mappings.FIELD_MAP_INV_TILE_WIDTH);
        mapInvTileHeightField = field(gameMapClass, Rw115Mappings.FIELD_MAP_INV_TILE_HEIGHT);
        mapResourcePoolsField = field(gameMapClass, Rw115Mappings.FIELD_MAP_RESOURCE_POOLS);
        mapWidthTilesField = field(gameMapClass, Rw115Mappings.FIELD_MAP_WIDTH_TILES);
        mapHeightTilesField = field(gameMapClass, Rw115Mappings.FIELD_MAP_HEIGHT_TILES);
        mapFogEnabledField = field(gameMapClass, Rw115Mappings.FIELD_MAP_FOG_ENABLED);
        mapFogLosField = field(gameMapClass, Rw115Mappings.FIELD_MAP_FOG_LOS);
        mapFogRevealedField = field(gameMapClass, Rw115Mappings.FIELD_MAP_FOG_REVEALED);
        mapFogRefreshTimerField = field(gameMapClass, Rw115Mappings.FIELD_MAP_FOG_REFRESH_TIMER);

        projectileClass = loadClass(Rw115Mappings.CLASS_PROJECTILE, cl);
        projActiveListField = field(projectileClass, Rw115Mappings.FIELD_PROJECTILE_ACTIVE_LIST);
        projRemainingLifeField = field(projectileClass, Rw115Mappings.FIELD_PROJECTILE_REMAINING_LIFE);
        projSourceUnitField = field(projectileClass, Rw115Mappings.FIELD_PROJECTILE_SOURCE_UNIT);
        projTargetUnitField = field(projectileClass, Rw115Mappings.FIELD_PROJECTILE_TARGET_UNIT);
        projTargetGroundField = field(projectileClass, Rw115Mappings.FIELD_PROJECTILE_TARGET_GROUND);
        projSpeedField = field(projectileClass, Rw115Mappings.FIELD_PROJECTILE_SPEED);
        projVelXField = field(projectileClass, Rw115Mappings.FIELD_PROJECTILE_VEL_X);
        projVelYField = field(projectileClass, Rw115Mappings.FIELD_PROJECTILE_VEL_Y);
        projVelZField = field(projectileClass, Rw115Mappings.FIELD_PROJECTILE_VEL_Z);
        projWobblePhaseField = field(projectileClass, Rw115Mappings.FIELD_PROJECTILE_WOBBLE_PHASE);
        projDirectDamageField = field(projectileClass, Rw115Mappings.FIELD_PROJECTILE_DIRECT_DAMAGE);
        projAreaDamageField = field(projectileClass, Rw115Mappings.FIELD_PROJECTILE_AREA_DAMAGE);
        projSplashRadiusField = field(projectileClass, Rw115Mappings.FIELD_PROJECTILE_SPLASH_RADIUS);
        projHeadingField = field(projectileClass, Rw115Mappings.FIELD_PROJECTILE_HEADING);
        projBallisticField = field(projectileClass, Rw115Mappings.FIELD_PROJECTILE_BALLISTIC);

        replayDesyncCountField = field(replayEngineClass, Rw115Mappings.FIELD_REPLAY_DESYNC_COUNT);
        replayHasGameSetupField = field(replayEngineClass, Rw115Mappings.FIELD_REPLAY_HAS_GAME_SETUP);
    }

    private static void bindCommandsAndMods(ClassLoader cl) throws Exception {
        cmdControllerClass = loadClass(Rw115Mappings.CLASS_CMD_CONTROLLER, cl);
        commandClass = loadClass(Rw115Mappings.CLASS_COMMAND, cl);
        waypointClass = loadClass(Rw115Mappings.CLASS_WAYPOINT, cl);
        waypointTypeClass = loadClass(Rw115Mappings.CLASS_WAYPOINT_TYPE, cl);
        waypointTypeByName = indexEnumByName(waypointTypeClass);
        attackModeClass = loadClass(Rw115Mappings.CLASS_ATTACK_MODE, cl);
        attackModeByName = indexEnumByName(attackModeClass);
        actionIdClass = loadClass(Rw115Mappings.CLASS_ACTION_ID, cl);
        unitActionClass = loadClass(Rw115Mappings.CLASS_UNIT_ACTION, cl);
        queueUnitActionClass = loadClass(Rw115Mappings.CLASS_QUEUE_UNIT_ACTION, cl);
        customCostClass = loadClass(Rw115Mappings.CLASS_CUSTOM_COST, cl);
        localeStringClass = loadClass(Rw115Mappings.CLASS_LOCALE_STRING, cl);
        localeStringEntryClass = loadClass(Rw115Mappings.CLASS_LOCALE_STRING_ENTRY, cl);
        unitTypeClass = loadClass(Rw115Mappings.CLASS_UNIT_TYPE, cl);
        unitTypeEnumClass = loadClass(Rw115Mappings.CLASS_UNIT_TYPE_ENUM, cl);
        pointClass = loadClass(Rw115Mappings.CLASS_POINT, cl);
        pointFClass = loadClass(Rw115Mappings.CLASS_POINTF, cl);
        modEngineClass = loadClass(Rw115Mappings.CLASS_MOD_ENGINE, cl);
        modInfoClass = loadClass(Rw115Mappings.CLASS_MOD_INFO, cl);
        outStreamClass = loadClass(Rw115Mappings.CLASS_OUT_STREAM, cl);
        inStreamClass = loadClass(Rw115Mappings.CLASS_IN_STREAM, cl);
        unitClass = loadClass(Rw115Mappings.CLASS_UNIT, cl);

        cmdClearAllMethod = method(cmdControllerClass, Rw115Mappings.METHOD_CMD_CLEAR_ALL);
        cmdCreateEmptyMethod = method(cmdControllerClass, Rw115Mappings.METHOD_CMD_CREATE_EMPTY);
        cmdWriteStreamMethod = method(commandClass, Rw115Mappings.METHOD_CMD_WRITE_STREAM, outStreamClass);
        cmdReadStreamMethod = method(commandClass, Rw115Mappings.METHOD_CMD_READ_STREAM, inStreamClass);
        cmdPrepareServerMethod = method(commandClass, Rw115Mappings.METHOD_CMD_PREPARE_SERVER);
        waypointCtor = ctor(waypointClass);
        wpReadStreamMethod = method(waypointClass, Rw115Mappings.METHOD_WP_READ_STREAM, inStreamClass);
        pointFCtor = ctor(pointFClass, float.class, float.class);
        actionIdOfMethod = method(actionIdClass, Rw115Mappings.METHOD_ACTION_ID_OF, String.class);
        actionIdValueMethod = method(actionIdClass, Rw115Mappings.METHOD_ACTION_ID_VALUE);
        actionGetIdMethod = method(unitActionClass, Rw115Mappings.METHOD_ACTION_GET_ID);
        actionIsAvailableMethod = method(
                unitActionClass, Rw115Mappings.METHOD_ACTION_IS_AVAILABLE, unitClass, boolean.class);
        actionDescriptionMethod = method(unitActionClass, Rw115Mappings.METHOD_ACTION_DESCRIPTION);
        actionTitleMethod = method(unitActionClass, Rw115Mappings.METHOD_ACTION_TITLE);
        actionCreditsCostMethod = method(unitActionClass, Rw115Mappings.METHOD_ACTION_CREDITS_COST);
        actionBuildUnitTypeMethod = method(unitActionClass, Rw115Mappings.METHOD_ACTION_BUILD_UNIT_TYPE);
        actionIsQueueMethod = method(unitActionClass, Rw115Mappings.METHOD_ACTION_IS_QUEUE);
        queueActionBuildSpeedMethod = method(queueUnitActionClass, Rw115Mappings.METHOD_QUEUE_ACTION_BUILD_SPEED);
        unitTypeIdMethod = method(unitTypeClass, Rw115Mappings.METHOD_UNIT_TYPE_ID);
        unitTypeByNameMethod = method(unitTypeEnumClass, Rw115Mappings.METHOD_UNIT_TYPE_BY_NAME, String.class);
        modGetEnabledMethod = method(modEngineClass, Rw115Mappings.METHOD_MOD_GET_ENABLED);
        modInfoGetNameMethod = method(modInfoClass, Rw115Mappings.METHOD_MOD_GET_NAME);
        modInfoGetHashMethod = method(modInfoClass, Rw115Mappings.METHOD_MOD_GET_HASH_CODE);

        cmdPendingSpField = field(cmdControllerClass, Rw115Mappings.FIELD_CMD_PENDING_SP);
        cmdIssuedIgtField = field(commandClass, Rw115Mappings.FIELD_CMD_ISSUED_IGT);
        cmdAddToQueueField = field(commandClass, Rw115Mappings.FIELD_CMD_ADD_TO_QUEUE);
        cmdReplaceActiveField = field(commandClass, Rw115Mappings.FIELD_CMD_REPLACE_ACTIVE);
        cmdStopOrUndoField = field(commandClass, Rw115Mappings.FIELD_CMD_STOP_OR_UNDO);
        cmdDedupWaypointField = field(commandClass, Rw115Mappings.FIELD_CMD_DEDUP_WAYPOINT);
        cmdTeamField = field(commandClass, Rw115Mappings.FIELD_CMD_TEAM);
        cmdWaypointField = field(commandClass, Rw115Mappings.FIELD_CMD_WAYPOINT);
        cmdActionIdField = field(commandClass, Rw115Mappings.FIELD_CMD_ACTION_ID);
        cmdActionPosField = field(commandClass, Rw115Mappings.FIELD_CMD_ACTION_POS);
        cmdActionTargetUnitField = field(commandClass, Rw115Mappings.FIELD_CMD_ACTION_TARGET_UNIT);
        cmdAttackModeField = field(commandClass, Rw115Mappings.FIELD_CMD_ATTACK_MODE);
        cmdRallyPointField = field(commandClass, Rw115Mappings.FIELD_CMD_RALLY_POINT);
        cmdStopField = field(commandClass, Rw115Mappings.FIELD_CMD_STOP);
        cmdPlayerField = field(commandClass, Rw115Mappings.FIELD_CMD_PLAYER);
        cmdSharedMaskField = field(commandClass, Rw115Mappings.FIELD_CMD_SHARED_MASK);
        cmdIsSystemField = field(commandClass, Rw115Mappings.FIELD_CMD_IS_SYSTEM);
        cmdSysStepRateField = field(commandClass, Rw115Mappings.FIELD_CMD_SYS_STEP_RATE);
        cmdSysFloatTField = field(commandClass, Rw115Mappings.FIELD_CMD_SYS_FLOAT_T);
        cmdSysActionField = field(commandClass, Rw115Mappings.FIELD_CMD_SYS_ACTION);
        cmdUnitRefsField = field(commandClass, Rw115Mappings.FIELD_CMD_UNIT_REFS);
        cmdUnitIdsField = field(commandClass, Rw115Mappings.FIELD_CMD_UNIT_IDS);

        wpTypeField = field(waypointClass, Rw115Mappings.FIELD_WP_TYPE);
        wpBuildTypeField = field(waypointClass, Rw115Mappings.FIELD_WP_BUILD_TYPE);
        wpActionIdField = field(waypointClass, Rw115Mappings.FIELD_WP_ACTION_ID);
        wpBuildQueueField = field(waypointClass, Rw115Mappings.FIELD_WP_BUILD_QUEUE);
        wpXField = field(waypointClass, Rw115Mappings.FIELD_WP_X);
        wpYField = field(waypointClass, Rw115Mappings.FIELD_WP_Y);
        wpTargetIdField = field(waypointClass, Rw115Mappings.FIELD_WP_TARGET_ID);
        wpTargetUnitField = field(waypointClass, Rw115Mappings.FIELD_WP_TARGET_UNIT);
        wpForceField = field(waypointClass, Rw115Mappings.FIELD_WP_FORCE);
        wpExtraXField = field(waypointClass, Rw115Mappings.FIELD_WP_EXTRA_X);
        wpExtraYField = field(waypointClass, Rw115Mappings.FIELD_WP_EXTRA_Y);
        wpFlagMField = field(waypointClass, Rw115Mappings.FIELD_WP_FLAG_M);
        wpAddedByActionField = field(waypointClass, Rw115Mappings.FIELD_WP_ADDED_BY_ACTION);

        actionEmptyField = field(unitActionClass, Rw115Mappings.FIELD_ACTION_EMPTY);
        customCostCreditsField = field(customCostClass, Rw115Mappings.FIELD_CUSTOM_COST_CREDITS);
        localeStringEntriesField = field(localeStringClass, Rw115Mappings.FIELD_LOCALE_STRING_ENTRIES);
        localeStringCachedField = field(localeStringClass, Rw115Mappings.FIELD_LOCALE_STRING_CACHED);
        localeStringKeyField = field(localeStringClass, Rw115Mappings.FIELD_LOCALE_STRING_KEY);
        localeEntryLangField = field(localeStringEntryClass, Rw115Mappings.FIELD_LOCALE_ENTRY_LANG);
        localeEntryTextField = field(localeStringEntryClass, Rw115Mappings.FIELD_LOCALE_ENTRY_TEXT);
        pointXField = field(pointClass, Rw115Mappings.FIELD_POINT_X);
        pointYField = field(pointClass, Rw115Mappings.FIELD_POINT_Y);
        pointFXField = field(pointFClass, Rw115Mappings.FIELD_POINTF_X);
        pointFYField = field(pointFClass, Rw115Mappings.FIELD_POINTF_Y);
        modInfoIdField = field(modInfoClass, Rw115Mappings.FIELD_MOD_ID);
    }

    private static void bindGameSaverAndStreams(ClassLoader cl) throws Exception {
        gameSaverClass = loadClass(Rw115Mappings.CLASS_GAME_SAVER, cl);
        saverWriteStreamMethod = method(gameSaverClass, Rw115Mappings.METHOD_SAVER_WRITE_STREAM, outStreamClass);
        saverReadStreamMethod = method(
                gameSaverClass, Rw115Mappings.METHOD_SAVER_READ_STREAM,
                inStreamClass, boolean.class, boolean.class, boolean.class);

        outStreamCtor = ctor(outStreamClass);
        outStreamDataCtor = ctor(outStreamClass, DataOutputStream.class);
        inStreamBytesCtor = ctor(inStreamClass, byte[].class);
        inStreamDataCtor = ctor(inStreamClass, DataInputStream.class);
        inStreamSetVersionMethod = method(inStreamClass, Rw115Mappings.METHOD_IN_STREAM_SET_VERSION, int.class);
        inStreamGetVersionMethod = method(inStreamClass, Rw115Mappings.METHOD_IN_STREAM_GET_VERSION);
        inStreamReadByteMethod = method(inStreamClass, Rw115Mappings.METHOD_IN_STREAM_READ_BYTE);
        inStreamReadBoolMethod = method(inStreamClass, Rw115Mappings.METHOD_IN_STREAM_READ_BOOL);
        inStreamReadIntMethod = method(inStreamClass, Rw115Mappings.METHOD_IN_STREAM_READ_INT);
        inStreamReadFloatMethod = method(inStreamClass, Rw115Mappings.METHOD_IN_STREAM_READ_FLOAT);
        inStreamReadLongMethod = method(inStreamClass, Rw115Mappings.METHOD_IN_STREAM_READ_LONG);
        inStreamReadUtfMethod = method(inStreamClass, Rw115Mappings.METHOD_IN_STREAM_READ_UTF);
        inStreamReadUnitIdMethod = method(inStreamClass, Rw115Mappings.METHOD_IN_STREAM_READ_UNIT_ID);
        inStreamReadEnumMethod = method(inStreamClass, Rw115Mappings.METHOD_IN_STREAM_READ_ENUM, Class.class);
        inStreamReadShortMethod = method(inStreamClass, Rw115Mappings.METHOD_IN_STREAM_READ_SHORT);
        inStreamReadSubStreamMethod = method(inStreamClass, Rw115Mappings.METHOD_IN_STREAM_READ_SUBSTREAM);
        inStreamStartBlockMethod = method(inStreamClass, Rw115Mappings.METHOD_IN_STREAM_START_BLOCK, String.class);
        inStreamStartBlockCompMethod = method(
                inStreamClass, Rw115Mappings.METHOD_IN_STREAM_START_BLOCK_COMP, String.class, boolean.class);
        inStreamNextBlockMethod = method(inStreamClass, Rw115Mappings.METHOD_IN_STREAM_NEXT_BLOCK);
        inStreamEndBlockMethod = method(inStreamClass, Rw115Mappings.METHOD_IN_STREAM_END_BLOCK, String.class);
        inStreamCheckMarkMethod = method(inStreamClass, Rw115Mappings.METHOD_IN_STREAM_CHECK_MARK, String.class);
        gameSetupReadStreamMethod = method(gameSetupClass, Rw115Mappings.METHOD_SETUP_READ_STREAM, inStreamClass);
        outStreamToBytesMethod = method(outStreamClass, Rw115Mappings.METHOD_OUT_STREAM_TO_BYTES);
        outStreamFlushMethod = method(outStreamClass, Rw115Mappings.METHOD_OUT_STREAM_FLUSH);
        outStreamWriteIntMethod = method(outStreamClass, Rw115Mappings.METHOD_OUT_STREAM_WRITE_INT, int.class);
        outStreamWriteLongMethod = method(outStreamClass, Rw115Mappings.METHOD_OUT_STREAM_WRITE_LONG, long.class);
        outStreamWriteFloatMethod = method(outStreamClass, Rw115Mappings.METHOD_OUT_STREAM_WRITE_FLOAT, float.class);
        outStreamWriteBoolMethod = method(outStreamClass, Rw115Mappings.METHOD_OUT_STREAM_WRITE_BOOL, boolean.class);
        outStreamWriteBytesMethod = method(outStreamClass, Rw115Mappings.METHOD_OUT_STREAM_WRITE_BYTES, byte[].class);
        outStreamWriteByteMethod = method(outStreamClass, Rw115Mappings.METHOD_OUT_STREAM_WRITE_BYTE, int.class);
        outStreamWriteUtfMethod = method(outStreamClass, Rw115Mappings.METHOD_OUT_STREAM_WRITE_UTF, String.class);
        outStreamStartBlockMethod = method(outStreamClass, Rw115Mappings.METHOD_OUT_STREAM_START_BLOCK, String.class);
        outStreamEndBlockMethod = method(outStreamClass, Rw115Mappings.METHOD_OUT_STREAM_END_BLOCK, String.class);

        Class<?> debugOutStreamClass = loadClass(Rw115Mappings.CLASS_DEBUG_OUT_STREAM, cl);
        debugOutStreamCtor = ctor(debugOutStreamClass);
        outStreamToStringMethod = method(debugOutStreamClass, Rw115Mappings.METHOD_OUT_STREAM_TO_STRING);
    }

    private static void bindPathfinding(ClassLoader cl) throws Exception {
        pathEngineClass = loadClass(Rw115Mappings.CLASS_PATH_ENGINE, cl);
        pathCostLayerClass = loadClass(Rw115Mappings.CLASS_PATH_COST_LAYER, cl);
        pathRequestClass = loadClass(Rw115Mappings.CLASS_PATH_REQUEST, cl);
        pathNodeClass = loadClass(Rw115Mappings.CLASS_PATH_NODE, cl);
        movementTypeClass = loadClass(Rw115Mappings.CLASS_MOVEMENT_TYPE, cl);
        movementTypeConstants = movementTypeClass.getEnumConstants();

        pathRequestCtor = ctor(pathRequestClass, pathEngineClass, boolean.class);
        pathNodeCtor = ctor(pathNodeClass, short.class, short.class);

        pathAsyncEnabledField = field(pathEngineClass, Rw115Mappings.FIELD_PATH_ASYNC_ENABLED);
        pathInFlightListField = field(pathEngineClass, Rw115Mappings.FIELD_PATH_IN_FLIGHT_LIST);
        pathPendingQueueField = field(pathEngineClass, Rw115Mappings.FIELD_PATH_PENDING_QUEUE);
        pathCostLayersField = field(pathEngineClass, Rw115Mappings.FIELD_PATH_COST_LAYERS);

        pathLayerMovementTypeField = field(pathCostLayerClass, Rw115Mappings.FIELD_PATH_LAYER_MOVEMENT_TYPE);
        pathLayerWidthField = field(pathCostLayerClass, Rw115Mappings.FIELD_PATH_LAYER_WIDTH);
        pathLayerHeightField = field(pathCostLayerClass, Rw115Mappings.FIELD_PATH_LAYER_HEIGHT);
        pathLayerTerrainField = field(pathCostLayerClass, Rw115Mappings.FIELD_PATH_LAYER_TERRAIN);
        pathLayerLastRebuildTickField = field(pathCostLayerClass, Rw115Mappings.FIELD_PATH_LAYER_LAST_REBUILD_TICK);
        pathLayerSkipCountField = field(pathCostLayerClass, Rw115Mappings.FIELD_PATH_LAYER_SKIP_COUNT);
        pathLayerSkipPendingField = field(pathCostLayerClass, Rw115Mappings.FIELD_PATH_LAYER_SKIP_PENDING);
        pathLayerDirtyField = field(pathCostLayerClass, Rw115Mappings.FIELD_PATH_LAYER_DIRTY);
        pathLayerRebuildCountField = field(pathCostLayerClass, Rw115Mappings.FIELD_PATH_LAYER_REBUILD_COUNT);

        pathReqIdField = field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_ID);
        pathReqNextIdField = field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_NEXT_ID);
        pathReqCreatedTickField = field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_CREATED_TICK);
        pathReqStartXField = field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_START_X);
        pathReqStartYField = field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_START_Y);
        pathReqStartDirField = field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_START_DIR);
        pathReqStartFlagField = field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_START_FLAG);
        pathReqEndXField = field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_END_X);
        pathReqEndYField = field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_END_Y);
        pathReqEndRadiusField = field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_END_RADIUS);
        pathReqMovementTypeField = field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_MOVEMENT_TYPE);
        pathReqPFlagField = field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_P_FLAG);
        pathReqQIntField = field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_Q_INT);
        pathReqLowPriorityField = field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_LOW_PRIORITY);
        pathReqInitialDelayField = field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_INITIAL_DELAY);
        pathReqRemainingDelayField = field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_REMAINING_DELAY);
        pathReqReadyField = field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_READY);
        pathReqStartedField = field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_STARTED);
        pathReqCancelledField = field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_CANCELLED);
        pathReqSolvedNodesField = field(pathRequestClass, Rw115Mappings.FIELD_PATH_REQ_SOLVED_NODES);

        pathNodeXField = field(pathNodeClass, Rw115Mappings.FIELD_PATH_NODE_X);
        pathNodeYField = field(pathNodeClass, Rw115Mappings.FIELD_PATH_NODE_Y);
    }

    private static void bindUnitsAndGeometry(ClassLoader cl) throws Exception {
        gameObjectClass = loadClass(Rw115Mappings.CLASS_GAME_OBJECT, cl);
        turretStateClass = loadClass(Rw115Mappings.CLASS_TURRET_STATE, cl);
        orderableUnitClass = loadClass(Rw115Mappings.CLASS_ORDERABLE_UNIT, cl);
        treeClass = loadClass(Rw115Mappings.CLASS_TREE, cl);

        gameObjectFindUnitMethod = method(
                gameObjectClass, Rw115Mappings.METHOD_GAME_OBJECT_FIND_UNIT, long.class, boolean.class);
        unitCanAttackMethod = method(unitClass, Rw115Mappings.METHOD_UNIT_CAN_ATTACK);
        unitGetTypeMethod = method(unitClass, Rw115Mappings.METHOD_UNIT_GET_TYPE);
        unitGetActionsMethod = method(unitClass, Rw115Mappings.METHOD_UNIT_GET_ACTIONS);
        unitIsBuildingMethod = method(unitClass, Rw115Mappings.METHOD_UNIT_IS_BUILDING);
        unitCannotBeOrderedMethod = method(unitClass, Rw115Mappings.METHOD_UNIT_CANNOT_BE_ORDERED);
        orderableAttackRangeMethod = method(orderableUnitClass, Rw115Mappings.METHOD_ORDERABLE_ATTACK_RANGE);
        orderableSightTilesMethod = method(orderableUnitClass, Rw115Mappings.METHOD_ORDERABLE_SIGHT_TILES);

        gameObjectIdField = field(gameObjectClass, Rw115Mappings.FIELD_GAME_OBJECT_ID);
        gameObjectDeletedField = field(gameObjectClass, Rw115Mappings.FIELD_GAME_OBJECT_DELETED);
        gameObjectXField = field(gameObjectClass, Rw115Mappings.FIELD_GAME_OBJECT_X);
        gameObjectYField = field(gameObjectClass, Rw115Mappings.FIELD_GAME_OBJECT_Y);
        gameObjectZField = field(gameObjectClass, Rw115Mappings.FIELD_GAME_OBJECT_Z);
        gameObjectAllListField = field(gameObjectClass, Rw115Mappings.FIELD_GAME_OBJECT_ALL_LIST);
        unitAiRegisteredField = field(unitClass, Rw115Mappings.FIELD_UNIT_AI_REGISTERED);
        unitLiveListField = field(unitClass, Rw115Mappings.FIELD_UNIT_LIVE_LIST);
        Class<?> unitListClass = loadClass(Rw115Mappings.CLASS_UNIT_LIST, cl);
        unitListAddMethod = method(unitListClass, Rw115Mappings.METHOD_UNIT_LIST_ADD, unitClass);
        unitIsDeadField = field(unitClass, Rw115Mappings.FIELD_UNIT_IS_DEAD);
        unitTeamField = field(unitClass, Rw115Mappings.FIELD_UNIT_TEAM);
        unitSeparationDirtyField = field(unitClass, Rw115Mappings.FIELD_UNIT_SEPARATION_DIRTY);
        unitVelXField = field(unitClass, Rw115Mappings.FIELD_UNIT_VEL_X);
        unitVelYField = field(unitClass, Rw115Mappings.FIELD_UNIT_VEL_Y);
        unitFacingField = field(unitClass, Rw115Mappings.FIELD_UNIT_FACING);
        unitBuildProgressField = field(unitClass, Rw115Mappings.FIELD_UNIT_BUILD_PROGRESS);
        unitHpField = field(unitClass, Rw115Mappings.FIELD_UNIT_HP);
        unitMaxHpField = field(unitClass, Rw115Mappings.FIELD_UNIT_MAX_HP);
        unitShieldField = field(unitClass, Rw115Mappings.FIELD_UNIT_SHIELD);
        unitMaxShieldField = field(unitClass, Rw115Mappings.FIELD_UNIT_MAX_SHIELD);
        unitEnergyField = field(unitClass, Rw115Mappings.FIELD_UNIT_ENERGY);
        unitSelectedField = field(unitClass, Rw115Mappings.FIELD_UNIT_SELECTED);
        unitTurretsField = field(unitClass, Rw115Mappings.FIELD_UNIT_TURRETS);
        unitTransportParentField = field(unitClass, Rw115Mappings.FIELD_UNIT_TRANSPORT_PARENT);
        unitAttachedParentField = field(unitClass, Rw115Mappings.FIELD_UNIT_ATTACHED_PARENT);
        unitGeoXField = field(unitClass, Rw115Mappings.FIELD_UNIT_GEO_X);
        unitGeoYField = field(unitClass, Rw115Mappings.FIELD_UNIT_GEO_Y);
        unitGeoTeamField = field(unitClass, Rw115Mappings.FIELD_UNIT_GEO_TEAM);

        Class<?> geoIndexClass = loadClass(Rw115Mappings.CLASS_UNIT_GEO_INDEX, cl);
        geoIndexGridField = field(geoIndexClass, Rw115Mappings.FIELD_GEO_INDEX_GRID);
        geoIndexMaxTeamField = field(geoIndexClass, Rw115Mappings.FIELD_GEO_INDEX_MAX_TEAM);
        Class<?> geoCellClass = loadClass(Rw115Mappings.CLASS_UNIT_GEO_CELL, cl);
        geoCellAllField = field(geoCellClass, Rw115Mappings.FIELD_GEO_CELL_ALL);
        geoCellMaxRadiusField = field(geoCellClass, Rw115Mappings.FIELD_GEO_CELL_MAX_RADIUS);
        geoCellAddMethod = method(geoCellClass, Rw115Mappings.METHOD_GEO_CELL_ADD, unitClass);
        geoCellCtor = ctor(geoCellClass);
        Class<?> geoBucketClass = loadClass(Rw115Mappings.CLASS_UNIT_GEO_BUCKET, cl);
        geoBucketSizeField = field(geoBucketClass, Rw115Mappings.FIELD_GEO_BUCKET_SIZE);
        geoBucketArrayField = field(geoBucketClass, Rw115Mappings.FIELD_GEO_BUCKET_ARRAY);

        turretAngleField = field(turretStateClass, Rw115Mappings.FIELD_TURRET_ANGLE);
        turretIdleAngleField = field(turretStateClass, Rw115Mappings.FIELD_TURRET_IDLE_ANGLE);
        turretReloadTimerField = field(turretStateClass, Rw115Mappings.FIELD_TURRET_RELOAD_TIMER);
        turretShootDelayField = field(turretStateClass, Rw115Mappings.FIELD_TURRET_SHOOT_DELAY);
        turretFlagGField = field(turretStateClass, Rw115Mappings.FIELD_TURRET_FLAG_G);
        turretSweepTimerField = field(turretStateClass, Rw115Mappings.FIELD_TURRET_SWEEP_TIMER);
        turretSweepTargetField = field(turretStateClass, Rw115Mappings.FIELD_TURRET_SWEEP_TARGET);
        turretFlagMField = field(turretStateClass, Rw115Mappings.FIELD_TURRET_FLAG_M);

        unitWaypointCountField = field(orderableUnitClass, Rw115Mappings.FIELD_UNIT_WAYPOINT_COUNT);
        unitWaypointArrayField = field(orderableUnitClass, Rw115Mappings.FIELD_UNIT_WAYPOINT_ARRAY);
        unitActivePathRequestField = field(orderableUnitClass, Rw115Mappings.FIELD_UNIT_ACTIVE_PATH_REQUEST);
        unitAiBaseZoneField = field(orderableUnitClass, Rw115Mappings.FIELD_UNIT_AI_BASE_ZONE);
        unitAiBaseReachableField = field(orderableUnitClass, Rw115Mappings.FIELD_UNIT_AI_BASE_REACHABLE);
        unitTargetScanTimerField = field(orderableUnitClass, Rw115Mappings.FIELD_UNIT_TARGET_SCAN_TIMER);
        unitStuckTimerField = field(orderableUnitClass, Rw115Mappings.FIELD_UNIT_STUCK_TIMER);
        unitFirstTickInitField = field(orderableUnitClass, Rw115Mappings.FIELD_UNIT_FIRST_TICK_INIT);
        unitNeighborActiveField = field(orderableUnitClass, Rw115Mappings.FIELD_UNIT_NEIGHBOR_ACTIVE);
        unitNeighborCountField = field(orderableUnitClass, Rw115Mappings.FIELD_UNIT_NEIGHBOR_COUNT);
        unitNeighborUnitsField = field(orderableUnitClass, Rw115Mappings.FIELD_UNIT_NEIGHBOR_UNITS);
        unitNeighborDistsField = field(orderableUnitClass, Rw115Mappings.FIELD_UNIT_NEIGHBOR_DISTS);
        unitNeighborNextMsField = field(orderableUnitClass, Rw115Mappings.FIELD_UNIT_NEIGHBOR_NEXT_MS);
        unitCollisionUnitField = field(orderableUnitClass, Rw115Mappings.FIELD_UNIT_COLLISION_UNIT);
        unitCollisionTickField = field(orderableUnitClass, Rw115Mappings.FIELD_UNIT_COLLISION_TICK);
        unitFormationGroupField = field(orderableUnitClass, Rw115Mappings.FIELD_UNIT_FORMATION_GROUP);
        unitRepairActiveField = field(orderableUnitClass, Rw115Mappings.FIELD_UNIT_REPAIR_ACTIVE);
        unitBlockedMoveField = field(orderableUnitClass, Rw115Mappings.FIELD_UNIT_BLOCKED_MOVE);

        treeScaleField = field(treeClass, Rw115Mappings.FIELD_TREE_SCALE);
        treeFrameYField = field(treeClass, Rw115Mappings.FIELD_TREE_FRAME_Y);

        hoverExpTankClass = loadClass(Rw115Mappings.CLASS_HOVER_EXP_TANK, cl);
        hoverExpPhaseField = field(hoverExpTankClass, Rw115Mappings.FIELD_HOVER_EXP_PHASE);
        hoverHeavyTankClass = loadClass(Rw115Mappings.CLASS_HOVER_HEAVY_TANK, cl);
        hoverHeavyPhaseField = field(hoverHeavyTankClass, Rw115Mappings.FIELD_HOVER_HEAVY_PHASE);
        hoverTankClass = loadClass(Rw115Mappings.CLASS_HOVER_TANK, cl);
        hoverTankPhaseField = field(hoverTankClass, Rw115Mappings.FIELD_HOVER_TANK_PHASE);
        hoverCraftClass = loadClass(Rw115Mappings.CLASS_HOVER_CRAFT, cl);
        hoverCraftPhaseField = field(hoverCraftClass, Rw115Mappings.FIELD_HOVER_CRAFT_PHASE);
        airGunshipClass = loadClass(Rw115Mappings.CLASS_AIR_GUNSHIP, cl);
        airGunshipPhaseField = field(airGunshipClass, Rw115Mappings.FIELD_AIR_GUNSHIP_PHASE);
        airAmphibJetClass = loadClass(Rw115Mappings.CLASS_AIR_AMPHIB_JET, cl);
        airAmphibJetPhaseField = field(airAmphibJetClass, Rw115Mappings.FIELD_AIR_AMPHIB_JET_PHASE);

        factoryInterfaceClass = loadClass(Rw115Mappings.CLASS_FACTORY_INTERFACE, cl);
        factoryGetActiveItemMethod = method(factoryInterfaceClass, Rw115Mappings.METHOD_FACTORY_GET_ACTIVE_ITEM);
        factoryGetQueueMethod = method(factoryInterfaceClass, Rw115Mappings.METHOD_FACTORY_GET_QUEUE);
        factoryBuildingClass = loadClass(Rw115Mappings.CLASS_FACTORY_BUILDING, cl);
        factoryBuildingManagerField = field(factoryBuildingClass, Rw115Mappings.FIELD_FACTORY_BUILDING_MANAGER);
        customUnitClass = loadClass(Rw115Mappings.CLASS_CUSTOM_UNIT, cl);
        customUnitFactoryManagerField = field(customUnitClass, Rw115Mappings.FIELD_CUSTOM_UNIT_FACTORY_MANAGER);
        factoryQueueManagerClass = loadClass(Rw115Mappings.CLASS_FACTORY_QUEUE_MANAGER, cl);
        factoryMgrRallyPointField = field(factoryQueueManagerClass, Rw115Mappings.FIELD_FACTORY_MGR_RALLY_POINT);
        factoryMgrQueueField = field(factoryQueueManagerClass, Rw115Mappings.FIELD_FACTORY_MGR_QUEUE);
        factoryMgrActiveProgressField = field(
                factoryQueueManagerClass, Rw115Mappings.FIELD_FACTORY_MGR_ACTIVE_PROGRESS);
        factoryMgrActiveItemField = field(factoryQueueManagerClass, Rw115Mappings.FIELD_FACTORY_MGR_ACTIVE_ITEM);
        factoryQueueItemClass = loadClass(Rw115Mappings.CLASS_FACTORY_QUEUE_ITEM, cl);
        queueItemCountField = field(factoryQueueItemClass, Rw115Mappings.FIELD_QUEUE_ITEM_COUNT);
        queueItemBuildSpeedField = field(factoryQueueItemClass, Rw115Mappings.FIELD_QUEUE_ITEM_BUILD_SPEED);
        queueItemUnitTypeField = field(factoryQueueItemClass, Rw115Mappings.FIELD_QUEUE_ITEM_UNIT_TYPE);
        queueItemActionIdField = field(factoryQueueItemClass, Rw115Mappings.FIELD_QUEUE_ITEM_ACTION_ID);
        queueItemProgressField = field(factoryQueueItemClass, Rw115Mappings.FIELD_QUEUE_ITEM_PROGRESS);
    }

    private static void bindTeamsAndAi(ClassLoader cl) throws Exception {
        teamClass = loadClass(Rw115Mappings.CLASS_TEAM, cl);
        aiControllerClass = loadClass(Rw115Mappings.CLASS_AI_CONTROLLER, cl);
        aiZoneBaseClass = loadClass(Rw115Mappings.CLASS_AI_ZONE_BASE, cl);
        aiGroupBaseClass = loadClass(Rw115Mappings.CLASS_AI_GROUP_BASE, cl);
        aiUnitMixEntryClass = loadClass(Rw115Mappings.CLASS_AI_UNIT_MIX_ENTRY, cl);
        aiMixEntryUnitTypeField = field(aiUnitMixEntryClass, Rw115Mappings.FIELD_AI_MIX_ENTRY_UNIT_TYPE);
        aiBaseZoneClass = loadClass(Rw115Mappings.CLASS_AI_BASE_ZONE, cl);
        aiAttackGroupClass = loadClass(Rw115Mappings.CLASS_AI_ATTACK_GROUP, cl);
        aiTransportGroupClass = loadClass(Rw115Mappings.CLASS_AI_TRANSPORT_GROUP, cl);

        teamGetByIdMethod = method(teamClass, Rw115Mappings.METHOD_TEAM_GET_BY_ID, int.class);
        teamClearAllMethod = method(teamClass, Rw115Mappings.METHOD_TEAM_CLEAR_ALL);
        teamSyncUnitCapsMethod = method(teamClass, Rw115Mappings.METHOD_TEAM_SYNC_UNIT_CAPS);
        aiRefreshCountsMethod = method(aiControllerClass, Rw115Mappings.METHOD_AI_REFRESH_COUNTS);
        aiBaseRefreshCacheMethod = method(aiBaseZoneClass, Rw115Mappings.METHOD_AI_BASE_REFRESH_CACHE);

        teamMaxSlotsField = field(teamClass, Rw115Mappings.FIELD_TEAM_MAX_SLOTS);
        teamIdField = field(teamClass, Rw115Mappings.FIELD_TEAM_ID);
        teamCreditsField = field(teamClass, Rw115Mappings.FIELD_TEAM_CREDITS);
        teamCreditsPrevField = field(teamClass, Rw115Mappings.FIELD_TEAM_CREDITS_PREV);
        teamCreditsChangeField = field(teamClass, Rw115Mappings.FIELD_TEAM_CREDITS_CHANGE);
        teamAllianceGroupField = field(teamClass, Rw115Mappings.FIELD_TEAM_ALLIANCE_GROUP);
        teamFogGridField = field(teamClass, Rw115Mappings.FIELD_TEAM_FOG_GRID);
        teamLastPingTimeField = field(teamClass, Rw115Mappings.FIELD_TEAM_LAST_PING_TIME);
        teamResourceTimerField = field(teamClass, Rw115Mappings.FIELD_TEAM_RESOURCE_TIMER);
        teamDefeatStartMsField = field(teamClass, Rw115Mappings.FIELD_TEAM_DEFEAT_START_MS);
        teamStatsDirtyField = field(teamClass, Rw115Mappings.FIELD_TEAM_STATS_DIRTY);
        teamStatsCacheField = field(teamClass, Rw115Mappings.FIELD_TEAM_STATS_CACHE);
        Class<?> teamStatsClass = teamStatsCacheField.getType();
        teamStatsUnitCapField = field(teamStatsClass, Rw115Mappings.FIELD_TEAM_STATS_UNIT_CAP);
        teamStatsUnitCountField = field(teamStatsClass, Rw115Mappings.FIELD_TEAM_STATS_UNIT_COUNT);
        teamHasHadUnitsField = field(teamClass, Rw115Mappings.FIELD_TEAM_HAS_HAD_UNITS);
        teamHasHadCcField = field(teamClass, Rw115Mappings.FIELD_TEAM_HAS_HAD_CC);
        teamPeakUnitsField = field(teamClass, Rw115Mappings.FIELD_TEAM_PEAK_UNITS);
        teamIsAiField = field(teamClass, Rw115Mappings.FIELD_TEAM_IS_AI);
        teamAiDifficultyField = field(teamClass, Rw115Mappings.FIELD_TEAM_AI_DIFFICULTY);
        teamAiDiffLockedField = field(teamClass, Rw115Mappings.FIELD_TEAM_AI_DIFF_LOCKED);
        teamAiDiffOverrideField = field(teamClass, Rw115Mappings.FIELD_TEAM_AI_DIFF_OVERRIDE);

        aiBaseAccumField = field(aiControllerClass, Rw115Mappings.FIELD_AI_BASE_ACCUM);
        aiBaseElapsedField = field(aiControllerClass, Rw115Mappings.FIELD_AI_BASE_ELAPSED);
        aiStratCooldownField = field(aiControllerClass, Rw115Mappings.FIELD_AI_STRAT_COOLDOWN);
        aiStratElapsedField = field(aiControllerClass, Rw115Mappings.FIELD_AI_STRAT_ELAPSED);
        aiDefeatedField = field(aiControllerClass, Rw115Mappings.FIELD_AI_DEFEATED);
        aiDefenseCountField = field(aiControllerClass, Rw115Mappings.FIELD_AI_DEFENSE_COUNT);
        aiWaterCountField = field(aiControllerClass, Rw115Mappings.FIELD_AI_WATER_COUNT);
        aiFirstRunDelayedField = field(aiControllerClass, Rw115Mappings.FIELD_AI_FIRST_RUN_DELAYED);
        aiFirstRunPoolsField = field(aiControllerClass, Rw115Mappings.FIELD_AI_FIRST_RUN_POOLS);
        aiDamagingBorderField = field(aiControllerClass, Rw115Mappings.FIELD_AI_DAMAGING_BORDER);
        aiCachedDifficultyField = field(aiControllerClass, Rw115Mappings.FIELD_AI_CACHED_DIFFICULTY);
        aiStartDelayField = field(aiControllerClass, Rw115Mappings.FIELD_AI_START_DELAY);
        aiZonesQueueField = field(aiControllerClass, Rw115Mappings.FIELD_AI_ZONES_QUEUE);

        aiZoneIdField = field(aiZoneBaseClass, Rw115Mappings.FIELD_AI_ZONE_ID);
        aiZoneOwnerField = field(aiZoneBaseClass, Rw115Mappings.FIELD_AI_ZONE_OWNER);
        aiZoneXField = field(aiZoneBaseClass, Rw115Mappings.FIELD_AI_ZONE_X);
        aiZoneYField = field(aiZoneBaseClass, Rw115Mappings.FIELD_AI_ZONE_Y);
        aiZoneRadiusField = field(aiZoneBaseClass, Rw115Mappings.FIELD_AI_ZONE_RADIUS);
        aiZoneRemovedField = field(aiZoneBaseClass, Rw115Mappings.FIELD_AI_ZONE_REMOVED);
        aiGroupMembersField = field(aiGroupBaseClass, Rw115Mappings.FIELD_AI_GROUP_MEMBERS);

        aiBaseAccumDeltaField = field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_ACCUM_DELTA);
        aiBaseStateField = field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_STATE);
        aiBaseBuildDelayField = field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_BUILD_DELAY);
        aiBaseUnitsCacheField = field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_UNITS_CACHE);
        aiBaseUnderAttackField = field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_UNDER_ATTACK);
        aiBaseUnderAttackRawField = field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_UNDER_ATTACK_RAW);
        aiBaseAttackTimerField = field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_ATTACK_TIMER);
        aiBaseYField = field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_Y);
        aiBaseTargetBuildingField = field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_TARGET_BUILDING);
        aiBaseUnaffordableBuildingCostField = field(
                aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_UNAFFORDABLE_BUILDING_COST);
        aiBaseUnaffordableShortfallField = field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_UNAFFORDABLE_SHORTFALL);
        aiBaseCField = field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_C);
        aiBaseDField = field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_D);
        aiBaseFField = field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_F);
        aiBaseGField = field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_G);
        aiBaseHField = field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_H);
        aiBaseIField = field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_I);
        aiBaseJField = field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_J);
        aiBaseKField = field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_K);
        aiBaseLField = field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_L);
        aiBaseMField = field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_M);
        aiBaseTargetFactoryUnitField = field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_TARGET_FACTORY_UNIT);
        aiBaseUnaffordableFactoryCostField = field(
                aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_UNAFFORDABLE_FACTORY_COST);

        aiAtkBaseZoneField = field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_BASE_ZONE);
        aiAtkWaitTimerField = field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_WAIT_TIMER);
        aiAtkMField = field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_M);
        aiAtkPatrolTimerField = field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_PATROL_TIMER);
        aiAtkDefendTimerField = field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_DEFEND_TIMER);
        aiAtkStagingField = field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_STAGING);
        aiAtkStageReadyField = field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_STAGE_READY);
        aiAtkStagePollField = field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_STAGE_POLL);
        aiAtkStageElapsedField = field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_STAGE_ELAPSED);
        aiAtkAttackingField = field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_ATTACKING);
        aiAtkTargetUnitField = field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_TARGET_UNIT);
        aiAtkAgeField = field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_AGE);
        aiAtkRecruitCooldownField = field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_RECRUIT_COOLDOWN);
        aiAtkOrderCooldownField = field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_ORDER_COOLDOWN);
        aiAtkDesiredSizeField = field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_DESIRED_SIZE);
        aiAtkLastDmgMsField = field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_LAST_DMG_MS);
        aiAtkLastAttackerField = field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_LAST_ATTACKER);
        aiAtkMoveTypeField = field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_MOVE_TYPE);

        aiTransBaseZoneField = field(aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_BASE_ZONE);
        aiTransEField = field(aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_E);
        aiTransFField = field(aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_F);
        aiTransGField = field(aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_G);
        aiTransHField = field(aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_H);
        aiTransIField = field(aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_I);
        aiTransJField = field(aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_J);
        aiTransKField = field(aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_K);
        aiTransDesiredCountField = field(aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_DESIRED_COUNT);
        aiTransTargetUnitField = field(aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_TARGET_UNIT);
        aiTransReadyField = field(aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_READY);
        aiTransTargetXField = field(aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_TARGET_X);
        aiTransTargetYField = field(aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_TARGET_Y);
    }

    private static void bindMissionAndScripts(ClassLoader cl) throws Exception {
        Class<?> missionClass = loadClass(Rw115Mappings.CLASS_MISSION_ENGINE, cl);
        missionBriefingPendingField = field(missionClass, Rw115Mappings.FIELD_MISSION_BRIEFING_PENDING);
        missionSurvivalActiveField = field(missionClass, Rw115Mappings.FIELD_MISSION_SURVIVAL_ACTIVE);
        missionIsSkirmishField = field(missionClass, Rw115Mappings.FIELD_MISSION_IS_SKIRMISH);
        missionWaveNumberField = field(missionClass, Rw115Mappings.FIELD_MISSION_WAVE_NUMBER);
        missionWaveTimerField = field(missionClass, Rw115Mappings.FIELD_MISSION_WAVE_TIMER);
        missionTriggersListField = field(missionClass, Rw115Mappings.FIELD_MISSION_TRIGGERS_LIST);
        missionTriggerTimeField = field(missionClass, Rw115Mappings.FIELD_MISSION_TRIGGER_TIME);
        missionVictoryTimeField = field(missionClass, Rw115Mappings.FIELD_MISSION_VICTORY_TIME);
        missionCameraPanCooldownField = field(missionClass, Rw115Mappings.FIELD_MISSION_CAMERA_PAN_COOLDOWN);

        mapTriggerClass = loadClass(Rw115Mappings.CLASS_MAP_TRIGGER, cl);
        triggerNameField = field(mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_NAME);
        triggerRawIdField = field(mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_RAW_ID);
        triggerIdField = field(mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_ID);
        triggerTypeField = field(mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_TYPE);
        triggerActivatedField = field(mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_ACTIVATED);
        triggerActivatedMsField = field(mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_ACTIVATED_MS);
        triggerWarmupStartMsField = field(mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_WARMUP_START_MS);
        triggerRepeatCountField = field(mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_REPEAT_COUNT);
        triggerRepeatDelayMsField = field(mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_REPEAT_DELAY_MS);
        triggerDelayMsField = field(mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_DELAY_MS);
        triggerWarmupMsField = field(mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_WARMUP_MS);
        triggerTeamField = field(mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_TEAM);
        triggerTextField = field(mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_TEXT);
        triggerGlobalMsgField = field(mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_GLOBAL_MSG);

        scriptEngineClass = loadClass(Rw115Mappings.CLASS_SCRIPT_ENGINE, cl);
        scriptRootClass = loadClass(Rw115Mappings.CLASS_SCRIPT_ROOT, cl);
        scriptEngineGetInstanceMethod = method(scriptEngineClass, Rw115Mappings.METHOD_SCRIPT_ENGINE_GET_INSTANCE);
        scriptEngineGetRootNoCheckMethod = method(
                scriptEngineClass, Rw115Mappings.METHOD_SCRIPT_ENGINE_GET_ROOT_NO_CHECK);
        scriptEngineAddRunnableMethod = method(
                scriptEngineClass, Rw115Mappings.METHOD_SCRIPT_ENGINE_ADD_RUNNABLE, Runnable.class);
        scriptRootStartNewMethod = method(scriptRootClass, Rw115Mappings.METHOD_SCRIPT_ROOT_START_NEW, String.class);
    }

    private static Class<?> loadClass(String internalName, ClassLoader cl) throws ClassNotFoundException {
        return Class.forName(Rw115Mappings.toBinaryName(internalName), false, cl);
    }

    private static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        return accessible(owner.getDeclaredField(name));
    }

    private static Method method(Class<?> owner, String name, Class<?>... params) throws NoSuchMethodException {
        return accessible(owner.getDeclaredMethod(name, params));
    }

    private static Constructor<?> ctor(Class<?> owner, Class<?>... params) throws NoSuchMethodException {
        Constructor<?> c = owner.getDeclaredConstructor(params);
        c.setAccessible(true);
        return c;
    }

    private static Field accessible(Field f) {
        f.setAccessible(true);
        return f;
    }

    private static Method accessible(Method m) {
        m.setAccessible(true);
        return m;
    }

    private static Map<String, Object> indexEnumByName(Class<?> enumClass) {
        Map<String, Object> map = new HashMap<String, Object>();
        Object[] vals = enumClass.getEnumConstants();
        if (vals != null) {
            for (Object val : vals) {
                if (val instanceof Enum) {
                    map.put(((Enum<?>) val).name(), val);
                }
            }
        }
        return map;
    }
}
