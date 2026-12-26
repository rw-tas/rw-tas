package rwtas.bridge;

import rwtas.core.HookHealth;
import rwtas.mappings.Rw115Mappings;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Fault-isolated, field-type-checked reflection registry for read-only Memory Watch,
 * tactical range/sight rings, fog-of-war visibility, unit trails, and 2D minimap terrain telemetry.
 */
final class TelemetryHandles {

    static volatile boolean initialized;

    static Method unitCanAttackMethod;
    static Method orderableAttackRangeMethod;
    static Method orderableSightTilesMethod;

    static Field mapTileWidthField;
    static Field mapTileHeightField;
    static Field mapInvTileWidthField;
    static Field mapInvTileHeightField;
    static Field mapWidthTilesField;
    static Field mapHeightTilesField;
    static Field mapFogEnabledField;
    static Field mapFogLosField;
    static Field mapFogRevealedField;

    static Field teamAllianceGroupField;
    static Field teamFogGridField;

    static Field unitBuildProgressField;
    static Field unitHpField;
    static Field unitMaxHpField;
    static Field unitShieldField;
    static Field unitMaxShieldField;
    static Field unitEnergyField;
    static Field unitSelectedField;
    static Field unitTransportParentField;
    static Field unitAttachedParentField;

    static Field turretReloadTimerField;
    static Field turretShootDelayField;

    static Field pathLayerWidthField;
    static Field pathLayerHeightField;
    static Field pathLayerTerrainField;

    private TelemetryHandles() {
    }

    static boolean isReady() {
        return initialized;
    }

    static void bind(ClassLoader cl, HookHealth health) throws Exception {
        initialized = false;
        Class<?> unitClass = RwHandles.loadClass(Rw115Mappings.CLASS_UNIT, cl);
        Class<?> orderableClass = RwHandles.loadClass(Rw115Mappings.CLASS_ORDERABLE_UNIT, cl);
        Class<?> turretClass = RwHandles.loadClass(Rw115Mappings.CLASS_TURRET_STATE, cl);
        Class<?> pathLayerClass = RwHandles.loadClass(Rw115Mappings.CLASS_PATH_COST_LAYER, cl);

        unitCanAttackMethod = RwHandles.method(unitClass, Rw115Mappings.METHOD_UNIT_CAN_ATTACK, boolean.class);
        orderableAttackRangeMethod = RwHandles.method(
                orderableClass, Rw115Mappings.METHOD_ORDERABLE_ATTACK_RANGE, float.class);
        orderableSightTilesMethod = RwHandles.method(
                orderableClass, Rw115Mappings.METHOD_ORDERABLE_SIGHT_TILES, int.class);

        mapTileWidthField = RwHandles.field(CoreHandles.gameMapClass, Rw115Mappings.FIELD_MAP_TILE_WIDTH, int.class);
        mapTileHeightField = RwHandles.field(CoreHandles.gameMapClass, Rw115Mappings.FIELD_MAP_TILE_HEIGHT, int.class);
        mapInvTileWidthField = RwHandles.field(
                CoreHandles.gameMapClass, Rw115Mappings.FIELD_MAP_INV_TILE_WIDTH, float.class);
        mapInvTileHeightField = RwHandles.field(
                CoreHandles.gameMapClass, Rw115Mappings.FIELD_MAP_INV_TILE_HEIGHT, float.class);
        mapWidthTilesField = RwHandles.field(CoreHandles.gameMapClass, Rw115Mappings.FIELD_MAP_WIDTH_TILES, int.class);
        mapHeightTilesField = RwHandles.field(
                CoreHandles.gameMapClass, Rw115Mappings.FIELD_MAP_HEIGHT_TILES, int.class);
        mapFogEnabledField = RwHandles.field(
                CoreHandles.gameMapClass, Rw115Mappings.FIELD_MAP_FOG_ENABLED, boolean.class);
        mapFogLosField = RwHandles.field(CoreHandles.gameMapClass, Rw115Mappings.FIELD_MAP_FOG_LOS, boolean.class);
        mapFogRevealedField = RwHandles.field(
                CoreHandles.gameMapClass, Rw115Mappings.FIELD_MAP_FOG_REVEALED, boolean.class);

        teamAllianceGroupField = RwHandles.field(
                CoreHandles.teamClass, Rw115Mappings.FIELD_TEAM_ALLIANCE_GROUP, int.class);
        teamFogGridField = RwHandles.field(CoreHandles.teamClass, Rw115Mappings.FIELD_TEAM_FOG_GRID, byte[][].class);

        unitBuildProgressField = RwHandles.field(unitClass, Rw115Mappings.FIELD_UNIT_BUILD_PROGRESS, float.class);
        unitHpField = RwHandles.field(unitClass, Rw115Mappings.FIELD_UNIT_HP, float.class);
        unitMaxHpField = RwHandles.field(unitClass, Rw115Mappings.FIELD_UNIT_MAX_HP, float.class);
        unitShieldField = RwHandles.field(unitClass, Rw115Mappings.FIELD_UNIT_SHIELD, float.class);
        unitMaxShieldField = RwHandles.field(unitClass, Rw115Mappings.FIELD_UNIT_MAX_SHIELD, float.class);
        unitEnergyField = RwHandles.field(unitClass, Rw115Mappings.FIELD_UNIT_ENERGY, float.class);
        unitSelectedField = RwHandles.field(unitClass, Rw115Mappings.FIELD_UNIT_SELECTED, boolean.class);
        unitTransportParentField = RwHandles.field(
                unitClass, Rw115Mappings.FIELD_UNIT_TRANSPORT_PARENT, unitClass);
        unitAttachedParentField = RwHandles.field(
                unitClass, Rw115Mappings.FIELD_UNIT_ATTACHED_PARENT, orderableClass);

        turretReloadTimerField = RwHandles.field(turretClass, Rw115Mappings.FIELD_TURRET_RELOAD_TIMER, float.class);
        turretShootDelayField = RwHandles.field(turretClass, Rw115Mappings.FIELD_TURRET_SHOOT_DELAY, float.class);

        pathLayerWidthField = RwHandles.field(pathLayerClass, Rw115Mappings.FIELD_PATH_LAYER_WIDTH, int.class);
        pathLayerHeightField = RwHandles.field(pathLayerClass, Rw115Mappings.FIELD_PATH_LAYER_HEIGHT, int.class);
        pathLayerTerrainField = RwHandles.field(pathLayerClass, Rw115Mappings.FIELD_PATH_LAYER_TERRAIN, byte[].class);

        initialized = true;
    }
}
