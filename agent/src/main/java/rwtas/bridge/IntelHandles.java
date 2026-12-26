package rwtas.bridge;

import rwtas.core.HookHealth;
import rwtas.mappings.Rw115Mappings;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.List;

/**
 * Fault-isolated, field-type-checked reflection registry for strictly read-only Pillar 1 engine
 * intel ({@code memory.ai}, {@code memory.projectiles}, {@code memory.triggers},
 * {@code memory.actions}, extended {@code memory.units}, extended {@code memory.map}, and A* paths).
 */
final class IntelHandles {

    static volatile boolean initialized;

    static Class<?> queueUnitActionClass;
    static Class<?> customCostClass;
    static Class<?> localeStringClass;
    static Class<?> localeStringEntryClass;
    static Class<?> pointClass;
    static Class<?> factoryInterfaceClass;
    static Class<?> factoryBuildingClass;
    static Class<?> customUnitClass;
    static Class<?> factoryQueueManagerClass;
    static Class<?> factoryQueueItemClass;
    static Class<?> aiGroupBaseClass;
    static Class<?> mapTriggerClass;

    static Method actionDescriptionMethod;
    static Method actionTitleMethod;
    static Method actionCreditsCostMethod;
    static Method actionBuildUnitTypeMethod;
    static Method actionIsQueueMethod;
    static Method queueActionBuildSpeedMethod;
    static Method factoryGetActiveItemMethod;
    static Method factoryGetQueueMethod;

    static Field mapResourcePoolsField;
    static Field pointXField;
    static Field pointYField;

    static Field customCostCreditsField;
    static Field localeStringEntriesField;
    static Field localeStringCachedField;
    static Field localeStringKeyField;
    static Field localeEntryLangField;
    static Field localeEntryTextField;

    static Field gameObjectDeletedField;
    static Field gameObjectZField;

    static Field projActiveListField;
    static Field projRemainingLifeField;
    static Field projSourceUnitField;
    static Field projTargetUnitField;
    static Field projTargetGroundField;
    static Field projSpeedField;
    static Field projDirectDamageField;
    static Field projAreaDamageField;
    static Field projSplashRadiusField;
    static Field projHeadingField;
    static Field projBallisticField;

    static Field unitVelXField;
    static Field unitVelYField;
    static Field unitFacingField;
    static Field turretAngleField;
    static Field unitWaypointCountField;
    static Field unitWaypointArrayField;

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

    static Field aiZoneXField;
    static Field aiZoneYField;
    static Field aiZoneRadiusField;
    static Field aiGroupMembersField;
    static Field aiBaseStateField;
    static Field aiBaseBuildDelayField;
    static Field aiBaseUnitsCacheField;
    static Field aiBaseTargetBuildingField;
    static Field aiBaseUnaffordableBuildingCostField;
    static Field aiBaseUnaffordableShortfallField;
    static Field aiBaseTargetFactoryUnitField;
    static Field aiBaseUnaffordableFactoryCostField;
    static Field aiAtkDesiredSizeField;
    static Field aiTransTargetUnitField;
    static Field aiTransReadyField;
    static Field aiTransTargetXField;
    static Field aiTransTargetYField;

    static Field missionSurvivalActiveField;
    static Field missionIsSkirmishField;
    static Field missionWaveNumberField;
    static Field missionWaveTimerField;
    static Field missionTriggersListField;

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

    private IntelHandles() {
    }

    static boolean isReady() {
        return initialized;
    }

    static void bind(ClassLoader cl, HookHealth health) throws Exception {
        initialized = false;
        Class<?> unitActionClass = RwHandles.loadClass(Rw115Mappings.CLASS_UNIT_ACTION, cl);
        Class<?> unitTypeClass = RwHandles.loadClass(Rw115Mappings.CLASS_UNIT_TYPE, cl);
        Class<?> actionIdClass = RwHandles.loadClass(Rw115Mappings.CLASS_ACTION_ID, cl);
        Class<?> pointFClass = RwHandles.loadClass(Rw115Mappings.CLASS_POINTF, cl);
        Class<?> gameObjectClass = RwHandles.loadClass(Rw115Mappings.CLASS_GAME_OBJECT, cl);
        Class<?> unitClass = RwHandles.loadClass(Rw115Mappings.CLASS_UNIT, cl);
        Class<?> orderableClass = RwHandles.loadClass(Rw115Mappings.CLASS_ORDERABLE_UNIT, cl);
        Class<?> turretClass = RwHandles.loadClass(Rw115Mappings.CLASS_TURRET_STATE, cl);
        Class<?> waypointClass = RwHandles.loadClass(Rw115Mappings.CLASS_WAYPOINT, cl);
        Class<?> projClass = RwHandles.loadClass(Rw115Mappings.CLASS_PROJECTILE, cl);
        Class<?> aiZoneBaseClass = RwHandles.loadClass(Rw115Mappings.CLASS_AI_ZONE_BASE, cl);
        Class<?> aiBaseZoneClass = RwHandles.loadClass(Rw115Mappings.CLASS_AI_BASE_ZONE, cl);
        Class<?> aiAttackGroupClass = RwHandles.loadClass(Rw115Mappings.CLASS_AI_ATTACK_GROUP, cl);
        Class<?> aiTransportGroupClass = RwHandles.loadClass(Rw115Mappings.CLASS_AI_TRANSPORT_GROUP, cl);

        queueUnitActionClass = RwHandles.loadClass(Rw115Mappings.CLASS_QUEUE_UNIT_ACTION, cl);
        customCostClass = RwHandles.loadClass(Rw115Mappings.CLASS_CUSTOM_COST, cl);
        localeStringClass = RwHandles.loadClass(Rw115Mappings.CLASS_LOCALE_STRING, cl);
        localeStringEntryClass = RwHandles.loadClass(Rw115Mappings.CLASS_LOCALE_STRING_ENTRY, cl);
        pointClass = RwHandles.loadClass(Rw115Mappings.CLASS_POINT, cl);
        factoryInterfaceClass = RwHandles.loadClass(Rw115Mappings.CLASS_FACTORY_INTERFACE, cl);
        factoryBuildingClass = RwHandles.loadClass(Rw115Mappings.CLASS_FACTORY_BUILDING, cl);
        customUnitClass = RwHandles.loadClass(Rw115Mappings.CLASS_CUSTOM_UNIT, cl);
        factoryQueueManagerClass = RwHandles.loadClass(Rw115Mappings.CLASS_FACTORY_QUEUE_MANAGER, cl);
        factoryQueueItemClass = RwHandles.loadClass(Rw115Mappings.CLASS_FACTORY_QUEUE_ITEM, cl);
        aiGroupBaseClass = RwHandles.loadClass(Rw115Mappings.CLASS_AI_GROUP_BASE, cl);
        mapTriggerClass = RwHandles.loadClass(Rw115Mappings.CLASS_MAP_TRIGGER, cl);

        actionDescriptionMethod = RwHandles.method(
                unitActionClass, Rw115Mappings.METHOD_ACTION_DESCRIPTION, String.class);
        actionTitleMethod = RwHandles.method(unitActionClass, Rw115Mappings.METHOD_ACTION_TITLE, String.class);
        actionCreditsCostMethod = RwHandles.method(
                unitActionClass, Rw115Mappings.METHOD_ACTION_CREDITS_COST, int.class);
        actionBuildUnitTypeMethod = RwHandles.method(
                unitActionClass, Rw115Mappings.METHOD_ACTION_BUILD_UNIT_TYPE, unitTypeClass);
        actionIsQueueMethod = RwHandles.method(unitActionClass, Rw115Mappings.METHOD_ACTION_IS_QUEUE, boolean.class);
        queueActionBuildSpeedMethod = RwHandles.method(
                queueUnitActionClass, Rw115Mappings.METHOD_QUEUE_ACTION_BUILD_SPEED, float.class);
        factoryGetActiveItemMethod = RwHandles.method(
                factoryInterfaceClass, Rw115Mappings.METHOD_FACTORY_GET_ACTIVE_ITEM, factoryQueueItemClass);
        factoryGetQueueMethod = RwHandles.method(
                factoryInterfaceClass, Rw115Mappings.METHOD_FACTORY_GET_QUEUE, List.class);

        mapResourcePoolsField = RwHandles.field(
                CoreHandles.gameMapClass, Rw115Mappings.FIELD_MAP_RESOURCE_POOLS, List.class);
        pointXField = RwHandles.field(pointClass, Rw115Mappings.FIELD_POINT_X, int.class);
        pointYField = RwHandles.field(pointClass, Rw115Mappings.FIELD_POINT_Y, int.class);

        customCostCreditsField = RwHandles.field(customCostClass, Rw115Mappings.FIELD_CUSTOM_COST_CREDITS, int.class);
        localeStringEntriesField = RwHandles.arrayField(
                localeStringClass, Rw115Mappings.FIELD_LOCALE_STRING_ENTRIES, localeStringEntryClass);
        localeStringCachedField = RwHandles.field(
                localeStringClass, Rw115Mappings.FIELD_LOCALE_STRING_CACHED, String.class);
        localeStringKeyField = RwHandles.field(localeStringClass, Rw115Mappings.FIELD_LOCALE_STRING_KEY, String.class);
        localeEntryLangField = RwHandles.field(
                localeStringEntryClass, Rw115Mappings.FIELD_LOCALE_ENTRY_LANG, String.class);
        localeEntryTextField = RwHandles.field(
                localeStringEntryClass, Rw115Mappings.FIELD_LOCALE_ENTRY_TEXT, String.class);

        gameObjectDeletedField = RwHandles.field(gameObjectClass, Rw115Mappings.FIELD_GAME_OBJECT_DELETED, boolean.class);
        gameObjectZField = RwHandles.field(gameObjectClass, Rw115Mappings.FIELD_GAME_OBJECT_Z, float.class);

        projActiveListField = RwHandles.field(projClass, Rw115Mappings.FIELD_PROJECTILE_ACTIVE_LIST, Iterable.class);
        projRemainingLifeField = RwHandles.field(projClass, Rw115Mappings.FIELD_PROJECTILE_REMAINING_LIFE, float.class);
        projSourceUnitField = RwHandles.field(projClass, Rw115Mappings.FIELD_PROJECTILE_SOURCE_UNIT, unitClass);
        projTargetUnitField = RwHandles.field(projClass, Rw115Mappings.FIELD_PROJECTILE_TARGET_UNIT, unitClass);
        projTargetGroundField = RwHandles.field(projClass, Rw115Mappings.FIELD_PROJECTILE_TARGET_GROUND, boolean.class);
        projSpeedField = RwHandles.field(projClass, Rw115Mappings.FIELD_PROJECTILE_SPEED, float.class);
        projDirectDamageField = RwHandles.field(projClass, Rw115Mappings.FIELD_PROJECTILE_DIRECT_DAMAGE, float.class);
        projAreaDamageField = RwHandles.field(projClass, Rw115Mappings.FIELD_PROJECTILE_AREA_DAMAGE, float.class);
        projSplashRadiusField = RwHandles.field(projClass, Rw115Mappings.FIELD_PROJECTILE_SPLASH_RADIUS, float.class);
        projHeadingField = RwHandles.field(projClass, Rw115Mappings.FIELD_PROJECTILE_HEADING, float.class);
        projBallisticField = RwHandles.field(projClass, Rw115Mappings.FIELD_PROJECTILE_BALLISTIC, boolean.class);

        unitVelXField = RwHandles.field(unitClass, Rw115Mappings.FIELD_UNIT_VEL_X, float.class);
        unitVelYField = RwHandles.field(unitClass, Rw115Mappings.FIELD_UNIT_VEL_Y, float.class);
        unitFacingField = RwHandles.field(unitClass, Rw115Mappings.FIELD_UNIT_FACING, float.class);
        turretAngleField = RwHandles.field(turretClass, Rw115Mappings.FIELD_TURRET_ANGLE, float.class);
        unitWaypointCountField = RwHandles.field(orderableClass, Rw115Mappings.FIELD_UNIT_WAYPOINT_COUNT, int.class);
        unitWaypointArrayField = RwHandles.arrayField(
                orderableClass, Rw115Mappings.FIELD_UNIT_WAYPOINT_ARRAY, waypointClass);

        factoryBuildingManagerField = RwHandles.field(
                factoryBuildingClass, Rw115Mappings.FIELD_FACTORY_BUILDING_MANAGER, factoryQueueManagerClass);
        customUnitFactoryManagerField = RwHandles.field(
                customUnitClass, Rw115Mappings.FIELD_CUSTOM_UNIT_FACTORY_MANAGER, factoryQueueManagerClass);
        factoryMgrRallyPointField = RwHandles.field(
                factoryQueueManagerClass, Rw115Mappings.FIELD_FACTORY_MGR_RALLY_POINT, pointFClass);
        factoryMgrQueueField = RwHandles.field(
                factoryQueueManagerClass, Rw115Mappings.FIELD_FACTORY_MGR_QUEUE, List.class);
        factoryMgrActiveProgressField = RwHandles.field(
                factoryQueueManagerClass, Rw115Mappings.FIELD_FACTORY_MGR_ACTIVE_PROGRESS, float.class);
        factoryMgrActiveItemField = RwHandles.field(
                factoryQueueManagerClass, Rw115Mappings.FIELD_FACTORY_MGR_ACTIVE_ITEM, factoryQueueItemClass);
        queueItemCountField = RwHandles.field(factoryQueueItemClass, Rw115Mappings.FIELD_QUEUE_ITEM_COUNT, int.class);
        queueItemBuildSpeedField = RwHandles.field(
                factoryQueueItemClass, Rw115Mappings.FIELD_QUEUE_ITEM_BUILD_SPEED, float.class);
        queueItemUnitTypeField = RwHandles.field(
                factoryQueueItemClass, Rw115Mappings.FIELD_QUEUE_ITEM_UNIT_TYPE, unitTypeClass);
        queueItemActionIdField = RwHandles.field(
                factoryQueueItemClass, Rw115Mappings.FIELD_QUEUE_ITEM_ACTION_ID, actionIdClass);
        queueItemProgressField = RwHandles.field(
                factoryQueueItemClass, Rw115Mappings.FIELD_QUEUE_ITEM_PROGRESS, float.class);

        aiZoneXField = RwHandles.field(aiZoneBaseClass, Rw115Mappings.FIELD_AI_ZONE_X, float.class);
        aiZoneYField = RwHandles.field(aiZoneBaseClass, Rw115Mappings.FIELD_AI_ZONE_Y, float.class);
        aiZoneRadiusField = RwHandles.field(aiZoneBaseClass, Rw115Mappings.FIELD_AI_ZONE_RADIUS, float.class);
        aiGroupMembersField = RwHandles.field(aiGroupBaseClass, Rw115Mappings.FIELD_AI_GROUP_MEMBERS, List.class);
        aiBaseStateField = RwHandles.field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_STATE, Enum.class);
        aiBaseBuildDelayField = RwHandles.field(aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_BUILD_DELAY, float.class);
        aiBaseUnitsCacheField = RwHandles.field(
                aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_UNITS_CACHE, Collection.class);
        aiBaseTargetBuildingField = RwHandles.field(
                aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_TARGET_BUILDING, unitTypeClass);
        aiBaseUnaffordableBuildingCostField = RwHandles.field(
                aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_UNAFFORDABLE_BUILDING_COST, customCostClass);
        aiBaseUnaffordableShortfallField = RwHandles.field(
                aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_UNAFFORDABLE_SHORTFALL, customCostClass);
        aiBaseTargetFactoryUnitField = RwHandles.field(
                aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_TARGET_FACTORY_UNIT, unitTypeClass);
        aiBaseUnaffordableFactoryCostField = RwHandles.field(
                aiBaseZoneClass, Rw115Mappings.FIELD_AI_BASE_UNAFFORDABLE_FACTORY_COST, customCostClass);
        aiAtkDesiredSizeField = RwHandles.field(aiAttackGroupClass, Rw115Mappings.FIELD_AI_ATK_DESIRED_SIZE, int.class);
        aiTransTargetUnitField = RwHandles.field(
                aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_TARGET_UNIT, orderableClass);
        aiTransReadyField = RwHandles.field(aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_READY, boolean.class);
        aiTransTargetXField = RwHandles.field(
                aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_TARGET_X, float.class);
        aiTransTargetYField = RwHandles.field(
                aiTransportGroupClass, Rw115Mappings.FIELD_AI_TRANS_TARGET_Y, float.class);

        missionSurvivalActiveField = RwHandles.field(
                CoreHandles.missionClass, Rw115Mappings.FIELD_MISSION_SURVIVAL_ACTIVE, boolean.class);
        missionIsSkirmishField = RwHandles.field(
                CoreHandles.missionClass, Rw115Mappings.FIELD_MISSION_IS_SKIRMISH, boolean.class);
        missionWaveNumberField = RwHandles.field(
                CoreHandles.missionClass, Rw115Mappings.FIELD_MISSION_WAVE_NUMBER, int.class);
        missionWaveTimerField = RwHandles.field(
                CoreHandles.missionClass, Rw115Mappings.FIELD_MISSION_WAVE_TIMER, float.class);
        missionTriggersListField = RwHandles.field(
                CoreHandles.missionClass, Rw115Mappings.FIELD_MISSION_TRIGGERS_LIST, List.class);

        triggerNameField = RwHandles.field(mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_NAME, String.class);
        triggerRawIdField = RwHandles.field(mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_RAW_ID, String.class);
        triggerIdField = RwHandles.field(mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_ID, String.class);
        triggerTypeField = RwHandles.field(mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_TYPE, Enum.class);
        triggerActivatedField = RwHandles.field(mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_ACTIVATED, boolean.class);
        triggerActivatedMsField = RwHandles.field(mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_ACTIVATED_MS, int.class);
        triggerWarmupStartMsField = RwHandles.field(
                mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_WARMUP_START_MS, int.class);
        triggerRepeatCountField = RwHandles.field(
                mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_REPEAT_COUNT, int.class);
        triggerRepeatDelayMsField = RwHandles.field(
                mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_REPEAT_DELAY_MS, int.class);
        triggerDelayMsField = RwHandles.field(mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_DELAY_MS, int.class);
        triggerWarmupMsField = RwHandles.field(mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_WARMUP_MS, int.class);
        triggerTeamField = RwHandles.field(mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_TEAM, CoreHandles.teamClass);
        triggerTextField = RwHandles.field(mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_TEXT, localeStringClass);
        triggerGlobalMsgField = RwHandles.field(
                mapTriggerClass, Rw115Mappings.FIELD_TRIGGER_GLOBAL_MSG, localeStringClass);

        initialized = true;
    }
}
