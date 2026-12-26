package rwtas.bridge;

import rwtas.core.HookHealth;
import rwtas.mappings.Rw115Mappings;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

/**
 * Fault-isolated, field-type-checked reflection registry for singleplayer {@code CommandController}
 * staging/capture/injection, {@code UnitWaypoint}, {@code UnitAction}, {@code UnitType}, live unit
 * enumeration, and {@code ModEngine}.
 *
 * <p>NEVER binds RW's multiplayer outgoing command queue ({@code CommandController.d}) or
 * multiplayer dispatch ({@code CommandController.e}).</p>
 */
final class CommandHandles {

    static volatile boolean initialized;

    static Class<?> cmdControllerClass;
    static Class<?> commandClass;
    static Class<?> waypointClass;
    static Class<?> waypointTypeClass;
    static Map<String, Object> waypointTypeByName;
    static Class<?> attackModeClass;
    static Map<String, Object> attackModeByName;
    static Class<?> actionIdClass;
    static Class<?> unitActionClass;
    static Class<?> unitTypeClass;
    static Class<?> unitTypeEnumClass;
    static Class<?> pointFClass;
    static Class<?> modEngineClass;
    static Class<?> modInfoClass;
    static Class<?> gameObjectClass;
    static Class<?> unitClass;
    static Class<?> orderableUnitClass;
    static Class<?> treeClass;

    static Method cmdClearAllMethod;
    static Method cmdCreateEmptyMethod;
    static Method cmdWriteStreamMethod;
    static Method cmdReadStreamMethod;
    static Method cmdPrepareServerMethod;
    static Constructor<?> waypointCtor;
    static Constructor<?> pointFCtor;
    static Method actionIdOfMethod;
    static Method actionIdValueMethod;
    static Method actionGetIdMethod;
    static Method actionIsAvailableMethod;
    static Method unitTypeIdMethod;
    static Method unitTypeByNameMethod;
    static Method gameObjectFindUnitMethod;
    static Method unitGetTypeMethod;
    static Method unitGetActionsMethod;
    static Method unitIsBuildingMethod;
    static Method unitCannotBeOrderedMethod;
    static Method modGetEnabledMethod;
    static Method modInfoGetNameMethod;
    static Method modInfoGetHashMethod;

    // Singleplayer-only pending queue (NEVER binds multiplayer outgoing queue 'd'!)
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
    static Field pointFXField;
    static Field pointFYField;
    static Field modInfoIdField;

    static Field gameObjectIdField;
    static Field gameObjectXField;
    static Field gameObjectYField;
    static Field unitLiveListField;
    static Field unitIsDeadField;
    static Field unitTeamField;
    static Field teamIsAiField;

    private CommandHandles() {
    }

    static boolean isReady() {
        return initialized;
    }

    static void bind(ClassLoader cl, HookHealth health) throws Exception {
        initialized = false;
        cmdControllerClass = RwHandles.loadClass(Rw115Mappings.CLASS_CMD_CONTROLLER, cl);
        commandClass = RwHandles.loadClass(Rw115Mappings.CLASS_COMMAND, cl);
        waypointClass = RwHandles.loadClass(Rw115Mappings.CLASS_WAYPOINT, cl);
        waypointTypeClass = RwHandles.loadClass(Rw115Mappings.CLASS_WAYPOINT_TYPE, cl);
        waypointTypeByName = RwHandles.indexEnumByName(waypointTypeClass);
        attackModeClass = RwHandles.loadClass(Rw115Mappings.CLASS_ATTACK_MODE, cl);
        attackModeByName = RwHandles.indexEnumByName(attackModeClass);
        actionIdClass = RwHandles.loadClass(Rw115Mappings.CLASS_ACTION_ID, cl);
        unitActionClass = RwHandles.loadClass(Rw115Mappings.CLASS_UNIT_ACTION, cl);
        unitTypeClass = RwHandles.loadClass(Rw115Mappings.CLASS_UNIT_TYPE, cl);
        unitTypeEnumClass = RwHandles.loadClass(Rw115Mappings.CLASS_UNIT_TYPE_ENUM, cl);
        pointFClass = RwHandles.loadClass(Rw115Mappings.CLASS_POINTF, cl);
        modEngineClass = RwHandles.loadClass(Rw115Mappings.CLASS_MOD_ENGINE, cl);
        modInfoClass = RwHandles.loadClass(Rw115Mappings.CLASS_MOD_INFO, cl);
        gameObjectClass = RwHandles.loadClass(Rw115Mappings.CLASS_GAME_OBJECT, cl);
        unitClass = RwHandles.loadClass(Rw115Mappings.CLASS_UNIT, cl);
        orderableUnitClass = RwHandles.loadClass(Rw115Mappings.CLASS_ORDERABLE_UNIT, cl);
        treeClass = RwHandles.loadClass(Rw115Mappings.CLASS_TREE, cl);

        cmdClearAllMethod = RwHandles.method(cmdControllerClass, Rw115Mappings.METHOD_CMD_CLEAR_ALL, void.class);
        cmdCreateEmptyMethod = RwHandles.method(cmdControllerClass, Rw115Mappings.METHOD_CMD_CREATE_EMPTY, commandClass);
        cmdWriteStreamMethod = RwHandles.method(
                commandClass, Rw115Mappings.METHOD_CMD_WRITE_STREAM, void.class, CoreHandles.outStreamClass);
        cmdReadStreamMethod = RwHandles.method(
                commandClass, Rw115Mappings.METHOD_CMD_READ_STREAM, void.class, CoreHandles.inStreamClass);
        cmdPrepareServerMethod = RwHandles.method(
                commandClass, Rw115Mappings.METHOD_CMD_PREPARE_SERVER, boolean.class);
        waypointCtor = RwHandles.ctor(waypointClass);
        pointFCtor = RwHandles.ctor(pointFClass, float.class, float.class);
        actionIdOfMethod = RwHandles.method(
                actionIdClass, Rw115Mappings.METHOD_ACTION_ID_OF, actionIdClass, String.class);
        actionIdValueMethod = RwHandles.method(actionIdClass, Rw115Mappings.METHOD_ACTION_ID_VALUE, String.class);
        actionGetIdMethod = RwHandles.method(unitActionClass, Rw115Mappings.METHOD_ACTION_GET_ID, actionIdClass);
        actionIsAvailableMethod = RwHandles.method(
                unitActionClass, Rw115Mappings.METHOD_ACTION_IS_AVAILABLE, boolean.class, unitClass, boolean.class);
        unitTypeIdMethod = RwHandles.method(unitTypeClass, Rw115Mappings.METHOD_UNIT_TYPE_ID, String.class);
        unitTypeByNameMethod = RwHandles.method(
                unitTypeEnumClass, Rw115Mappings.METHOD_UNIT_TYPE_BY_NAME, unitTypeClass, String.class);
        gameObjectFindUnitMethod = RwHandles.method(
                gameObjectClass, Rw115Mappings.METHOD_GAME_OBJECT_FIND_UNIT, unitClass, long.class, boolean.class);
        unitGetTypeMethod = RwHandles.method(unitClass, Rw115Mappings.METHOD_UNIT_GET_TYPE, unitTypeClass);
        unitGetActionsMethod = RwHandles.method(unitClass, Rw115Mappings.METHOD_UNIT_GET_ACTIONS, List.class);
        unitIsBuildingMethod = RwHandles.method(unitClass, Rw115Mappings.METHOD_UNIT_IS_BUILDING, boolean.class);
        unitCannotBeOrderedMethod = RwHandles.method(
                unitClass, Rw115Mappings.METHOD_UNIT_CANNOT_BE_ORDERED, boolean.class);
        modGetEnabledMethod = RwHandles.method(modEngineClass, Rw115Mappings.METHOD_MOD_GET_ENABLED, List.class);
        modInfoGetNameMethod = RwHandles.method(modInfoClass, Rw115Mappings.METHOD_MOD_GET_NAME, String.class);
        modInfoGetHashMethod = RwHandles.method(modInfoClass, Rw115Mappings.METHOD_MOD_GET_HASH_CODE, int.class);

        cmdPendingSpField = RwHandles.field(cmdControllerClass, Rw115Mappings.FIELD_CMD_PENDING_SP, List.class);
        cmdIssuedIgtField = RwHandles.field(commandClass, Rw115Mappings.FIELD_CMD_ISSUED_IGT, int.class);
        cmdAddToQueueField = RwHandles.field(commandClass, Rw115Mappings.FIELD_CMD_ADD_TO_QUEUE, boolean.class);
        cmdReplaceActiveField = RwHandles.field(commandClass, Rw115Mappings.FIELD_CMD_REPLACE_ACTIVE, boolean.class);
        cmdStopOrUndoField = RwHandles.field(commandClass, Rw115Mappings.FIELD_CMD_STOP_OR_UNDO, boolean.class);
        cmdDedupWaypointField = RwHandles.field(commandClass, Rw115Mappings.FIELD_CMD_DEDUP_WAYPOINT, boolean.class);
        cmdTeamField = RwHandles.field(commandClass, Rw115Mappings.FIELD_CMD_TEAM, CoreHandles.teamClass);
        cmdWaypointField = RwHandles.field(commandClass, Rw115Mappings.FIELD_CMD_WAYPOINT, waypointClass);
        cmdActionIdField = RwHandles.field(commandClass, Rw115Mappings.FIELD_CMD_ACTION_ID, actionIdClass);
        cmdActionPosField = RwHandles.field(commandClass, Rw115Mappings.FIELD_CMD_ACTION_POS, pointFClass);
        cmdActionTargetUnitField = RwHandles.field(commandClass, Rw115Mappings.FIELD_CMD_ACTION_TARGET_UNIT, unitClass);
        cmdAttackModeField = RwHandles.field(commandClass, Rw115Mappings.FIELD_CMD_ATTACK_MODE, attackModeClass);
        cmdRallyPointField = RwHandles.field(commandClass, Rw115Mappings.FIELD_CMD_RALLY_POINT, pointFClass);
        cmdStopField = RwHandles.field(commandClass, Rw115Mappings.FIELD_CMD_STOP, boolean.class);
        cmdPlayerField = RwHandles.field(commandClass, Rw115Mappings.FIELD_CMD_PLAYER, CoreHandles.teamClass);
        cmdSharedMaskField = RwHandles.field(commandClass, Rw115Mappings.FIELD_CMD_SHARED_MASK, short.class);
        cmdIsSystemField = RwHandles.field(commandClass, Rw115Mappings.FIELD_CMD_IS_SYSTEM, boolean.class);
        cmdSysStepRateField = RwHandles.field(commandClass, Rw115Mappings.FIELD_CMD_SYS_STEP_RATE, float.class);
        cmdSysFloatTField = RwHandles.field(commandClass, Rw115Mappings.FIELD_CMD_SYS_FLOAT_T, float.class);
        cmdSysActionField = RwHandles.field(commandClass, Rw115Mappings.FIELD_CMD_SYS_ACTION, int.class);
        cmdUnitRefsField = RwHandles.field(commandClass, Rw115Mappings.FIELD_CMD_UNIT_REFS, List.class);
        cmdUnitIdsField = RwHandles.field(commandClass, Rw115Mappings.FIELD_CMD_UNIT_IDS, List.class);

        wpTypeField = RwHandles.field(waypointClass, Rw115Mappings.FIELD_WP_TYPE, waypointTypeClass);
        wpBuildTypeField = RwHandles.field(waypointClass, Rw115Mappings.FIELD_WP_BUILD_TYPE, unitTypeClass);
        wpActionIdField = RwHandles.field(waypointClass, Rw115Mappings.FIELD_WP_ACTION_ID, actionIdClass);
        wpBuildQueueField = RwHandles.field(waypointClass, Rw115Mappings.FIELD_WP_BUILD_QUEUE, int.class);
        wpXField = RwHandles.field(waypointClass, Rw115Mappings.FIELD_WP_X, float.class);
        wpYField = RwHandles.field(waypointClass, Rw115Mappings.FIELD_WP_Y, float.class);
        wpTargetIdField = RwHandles.field(waypointClass, Rw115Mappings.FIELD_WP_TARGET_ID, long.class);
        wpTargetUnitField = RwHandles.field(waypointClass, Rw115Mappings.FIELD_WP_TARGET_UNIT, unitClass);
        wpForceField = RwHandles.field(waypointClass, Rw115Mappings.FIELD_WP_FORCE, boolean.class);
        wpExtraXField = RwHandles.field(waypointClass, Rw115Mappings.FIELD_WP_EXTRA_X, float.class);
        wpExtraYField = RwHandles.field(waypointClass, Rw115Mappings.FIELD_WP_EXTRA_Y, float.class);
        wpFlagMField = RwHandles.field(waypointClass, Rw115Mappings.FIELD_WP_FLAG_M, boolean.class);
        wpAddedByActionField = RwHandles.field(waypointClass, Rw115Mappings.FIELD_WP_ADDED_BY_ACTION, boolean.class);

        actionEmptyField = RwHandles.field(unitActionClass, Rw115Mappings.FIELD_ACTION_EMPTY, actionIdClass);
        pointFXField = RwHandles.field(pointFClass, Rw115Mappings.FIELD_POINTF_X, float.class);
        pointFYField = RwHandles.field(pointFClass, Rw115Mappings.FIELD_POINTF_Y, float.class);
        modInfoIdField = RwHandles.field(modInfoClass, Rw115Mappings.FIELD_MOD_ID, String.class);

        gameObjectIdField = RwHandles.field(gameObjectClass, Rw115Mappings.FIELD_GAME_OBJECT_ID, long.class);
        gameObjectXField = RwHandles.field(gameObjectClass, Rw115Mappings.FIELD_GAME_OBJECT_X, float.class);
        gameObjectYField = RwHandles.field(gameObjectClass, Rw115Mappings.FIELD_GAME_OBJECT_Y, float.class);
        unitLiveListField = RwHandles.field(unitClass, Rw115Mappings.FIELD_UNIT_LIVE_LIST, List.class);
        unitIsDeadField = RwHandles.field(unitClass, Rw115Mappings.FIELD_UNIT_IS_DEAD, boolean.class);
        unitTeamField = RwHandles.field(unitClass, Rw115Mappings.FIELD_UNIT_TEAM, CoreHandles.teamClass);
        teamIsAiField = RwHandles.field(CoreHandles.teamClass, Rw115Mappings.FIELD_TEAM_IS_AI, boolean.class);

        initialized = true;
    }
}
