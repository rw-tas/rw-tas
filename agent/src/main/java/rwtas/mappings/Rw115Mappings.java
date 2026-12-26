package rwtas.mappings;

/**
 * Isolated ProGuard symbol and JVM descriptor mappings for Steam Rusted Warfare v1.15
 * (Build #28, Game Code 176, Save Version 96).
 *
 * <p>All ProGuard-obfuscated class, field, and method names MUST remain strictly isolated
 * inside this package.</p>
 */
public final class Rw115Mappings {

    private Rw115Mappings() {
    }

    // -------------------------------------------------------------------------
    // Target RW Binary Version Constants
    // -------------------------------------------------------------------------
    public static final String EXPECTED_RW_VERSION_PREFIX = "1.15";
    public static final int EXPECTED_RW_GAME_CODE = 176;

    // -------------------------------------------------------------------------
    // Core GameEngine & GameLogic
    // -------------------------------------------------------------------------
    public static final String CLASS_GAME_ENGINE = "com/corrodinggames/rts/gameFramework/l";
    public static final String CLASS_GAME_LOGIC = "com/corrodinggames/rts/game/i";

    public static final String METHOD_ENGINE_GET_INSTANCE = "B";
    public static final String DESC_ENGINE_GET_INSTANCE = "()Lcom/corrodinggames/rts/gameFramework/l;";
    public static final String METHOD_ENGINE_VERSION_STR = "u";
    public static final String DESC_ENGINE_VERSION_STR = "()Ljava/lang/String;";
    public static final String METHOD_ENGINE_GAME_CODE = "c";
    public static final String DESC_ENGINE_GAME_CODE = "(Z)I";
    public static final String METHOD_ENGINE_IS_MP_MATCH = "M";
    public static final String DESC_ENGINE_IS_MP_MATCH = "()Z";

    public static final String METHOD_LOGIC_FRAME_UPDATE = "b";
    public static final String DESC_LOGIC_FRAME_UPDATE = "(FI)V";

    public static final String METHOD_LOGIC_SIM_TICK = "a";
    public static final String DESC_LOGIC_SIM_TICK = "(F)V";

    public static final String METHOD_LOGIC_LOAD_LEVEL = "a";
    public static final String DESC_LOGIC_LOAD_LEVEL = "(ZZLcom/corrodinggames/rts/gameFramework/s;)V";

    public static final String FIELD_ENGINE_TICK = "bx";
    public static final String FIELD_ENGINE_IGT_MS = "by";
    public static final String FIELD_ENGINE_GLOBAL_SEED = "bJ";
    public static final String FIELD_ENGINE_SPEED_SCALE = "bt";
    public static final String FIELD_ENGINE_LEVEL_LOADED = "bG";
    public static final String FIELD_ENGINE_IS_MENU_MAP = "bH";
    public static final String FIELD_ENGINE_IS_LOADING = "bI";
    public static final String FIELD_ENGINE_IS_MODAL_OPEN = "bp";
    public static final String FIELD_ENGINE_VICTORY = "dq";
    public static final String FIELD_ENGINE_DEFEAT = "dt";
    public static final String FIELD_ENGINE_IS_DEMO = "ar";
    public static final String FIELD_ENGINE_STEAM_INVITE_LOBBY = "aK";
    public static final String FIELD_ENGINE_MAP_PATH = "dl";
    public static final String FIELD_ENGINE_REMOTE_MAP_STREAM = "dm";
    public static final String FIELD_ENGINE_CAMERA_SNAP_X = "cw";
    public static final String FIELD_ENGINE_CAMERA_SNAP_Y = "cx";
    public static final String FIELD_ENGINE_CAMERA_X = "cy";
    public static final String FIELD_ENGINE_CAMERA_Y = "cz";
    public static final String FIELD_ENGINE_CAMERA_VIEW_WORLD_W = "cA";
    public static final String FIELD_ENGINE_CAMERA_VIEW_WORLD_H = "cB";
    public static final String FIELD_ENGINE_CAMERA_PLAY_VIEW_W = "cG";
    public static final String FIELD_ENGINE_CAMERA_PLAY_VIEW_H = "cH";
    public static final String FIELD_ENGINE_CAMERA_HALF_W = "cI";
    public static final String FIELD_ENGINE_CAMERA_HALF_H = "cJ";
    public static final String FIELD_ENGINE_CAMERA_ZOOM = "cV";
    public static final String FIELD_ENGINE_CAMERA_EFF_ZOOM = "cX";
    public static final String FIELD_ENGINE_PLAYER_TEAM = "bs";
    public static final String FIELD_ENGINE_GAME_MAP = "bL";
    public static final String FIELD_ENGINE_SETTINGS = "bQ";
    public static final String FIELD_ENGINE_PATH_ENGINE = "bU";
    public static final String FIELD_ENGINE_NET_ENGINE = "bX";
    public static final String FIELD_ENGINE_MOD_ENGINE = "bZ";
    public static final String FIELD_ENGINE_GAME_SAVER = "ca";
    public static final String FIELD_ENGINE_REPLAY_ENGINE = "cb";
    public static final String FIELD_ENGINE_UNIT_GEO_INDEX = "cc";
    public static final String FIELD_ENGINE_MISSION_ENGINE = "ce";
    public static final String FIELD_ENGINE_CMD_CONTROLLER = "cf";

    public static final String FIELD_LOGIC_STEP_ACCUM = "G";
    public static final String FIELD_LOGIC_TICK_SCALE = "H";
    public static final String FIELD_LOGIC_LAST_TICK_DELTA = "J";
    public static final String FIELD_LOGIC_CORPSE_COUNTER = "j";

    // -------------------------------------------------------------------------
    // Desktop Slick2D Game Wrapper
    // -------------------------------------------------------------------------
    public static final String CLASS_SLICK_GAME = "com/corrodinggames/rts/java/u";
    public static final String METHOD_SLICK_RENDER = "render";
    public static final String DESC_SLICK_RENDER = "(Lorg/newdawn/slick/GameContainer;Lorg/newdawn/slick/Graphics;)V";
    public static final String METHOD_SLICK_KEY_PRESSED = "keyPressed";
    public static final String DESC_SLICK_KEY_PRESSED = "(IC)V";
    public static final String METHOD_SLICK_KEY_RELEASED = "keyReleased";
    public static final String DESC_SLICK_KEY_RELEASED = "(IC)V";
    public static final String METHOD_SLICK_IS_MENU_ACTIVE = "d";
    public static final String FIELD_SLICK_CONTAINER = "a";
    public static final String FIELD_SLICK_ENGINE = "e";

    // -------------------------------------------------------------------------
    // NetworkEngine & GameSetup
    // -------------------------------------------------------------------------
    public static final String CLASS_NET_ENGINE = "com/corrodinggames/rts/gameFramework/j/ad";
    public static final String METHOD_NET_STEP_RATE = "c";
    public static final String DESC_NET_STEP_RATE = "()F";
    public static final String METHOD_NET_SET_STEP_RATE = "a";
    public static final String DESC_NET_SET_STEP_RATE = "(FLjava/lang/String;)V";
    public static final String FIELD_NET_IS_MULTIPLAYER = "B";
    public static final String FIELD_NET_IS_SERVER = "C";
    public static final String FIELD_NET_IS_DEDICATED = "D";
    public static final String FIELD_NET_USE_SP_RULES = "F";
    public static final String FIELD_NET_IS_REMOTE_RELAY_FLAG = "G";
    public static final String FIELD_NET_IS_PROXY_CONTROLLER = "H";
    public static final String FIELD_NET_HAS_SERVER_INFO = "av";
    public static final String FIELD_NET_CLIENT_HANDSHAKE_SENT = "bz";
    public static final String FIELD_NET_SERVER_ENDED_GAME = "be";
    public static final String FIELD_NET_LOCAL_TEAM = "z";
    public static final String FIELD_NET_SPECTATOR_TEAM = "bj";
    public static final String FIELD_NET_ADMIN_TEAM = "bk";
    public static final String FIELD_NET_TCP_SERVER_RUNNER = "aE";
    public static final String FIELD_NET_UDP_SERVER_RUNNER = "aG";
    public static final String FIELD_NET_LAN_DISCOVERY_RUNNER = "aK";
    public static final String FIELD_NET_CONNECTIONS = "aM";
    public static final String FIELD_NET_PENDING_PACKETS = "aN";
    public static final String FIELD_NET_ASYNC_JOIN_CONNECTOR = "bF";
    public static final String FIELD_NET_REMOTE_MAP_STREAM = "aB";
    public static final String FIELD_NET_GAME_SETUP = "ay";

    // SteamEngine (read-only lobby/P2P presence audit for multiplayer lock)
    public static final String CLASS_STEAM_ENGINE_BASE = "com/corrodinggames/rts/gameFramework/o/a";
    public static final String FIELD_STEAM_ENGINE_INSTANCE = "a";
    public static final String CLASS_STEAM_ENGINE_JAVA = "com/corrodinggames/rts/java/c/b";
    public static final String FIELD_STEAM_ACTIVE_LOBBY = "n";
    public static final String FIELD_STEAM_JOINING_LOBBY = "p";
    public static final String FIELD_STEAM_ACTIVE_SOCKETS = "l";
    public static final String CLASS_GAME_SETUP = "com/corrodinggames/rts/gameFramework/j/ah";
    public static final String METHOD_SETUP_READ_STREAM = "a";
    public static final String FIELD_SETUP_FOG_MODE = "d";
    public static final String FIELD_SETUP_REVEALED_MAP = "e";
    public static final String FIELD_SETUP_SEED = "q";
    public static final String FIELD_SETUP_AI_DIFFICULTY = "f";

    public static final String CLASS_GAME_MAP = "com/corrodinggames/rts/game/b/b";
    public static final String FIELD_MAP_TILE_WIDTH = "n";
    public static final String FIELD_MAP_TILE_HEIGHT = "o";
    public static final String FIELD_MAP_INV_TILE_WIDTH = "r";
    public static final String FIELD_MAP_INV_TILE_HEIGHT = "s";
    public static final String FIELD_MAP_RESOURCE_POOLS = "A";
    public static final String FIELD_MAP_WIDTH_TILES = "C";
    public static final String FIELD_MAP_HEIGHT_TILES = "D";
    public static final String FIELD_MAP_FOG_ENABLED = "E";
    public static final String FIELD_MAP_FOG_LOS = "F";
    public static final String FIELD_MAP_FOG_REVEALED = "G";
    public static final String FIELD_MAP_FOG_REFRESH_TIMER = "ar";

    // -------------------------------------------------------------------------
    // ReplayEngine
    // -------------------------------------------------------------------------
    public static final String CLASS_REPLAY_ENGINE = "com/corrodinggames/rts/gameFramework/ba";
    public static final String METHOD_REPLAY_IS_ACTIVE = "i";
    public static final String DESC_REPLAY_IS_ACTIVE = "()Z";
    public static final String METHOD_REPLAY_IS_PLAYING = "j";
    public static final String DESC_REPLAY_IS_PLAYING = "()Z";
    public static final String METHOD_REPLAY_CHECKSUM = "f";
    public static final String DESC_REPLAY_CHECKSUM = "()J";
    public static final String FIELD_REPLAY_DESYNC_COUNT = "l";
    public static final String FIELD_REPLAY_HAS_GAME_SETUP = "O";

    // -------------------------------------------------------------------------
    // CommandController, Command, Waypoints, Actions, UnitTypes & PointF
    // -------------------------------------------------------------------------
    public static final String CLASS_CMD_CONTROLLER = "com/corrodinggames/rts/gameFramework/c";
    public static final String FIELD_CMD_PENDING_SP = "b";
    public static final String METHOD_CMD_CLEAR_ALL = "a";
    public static final String METHOD_CMD_CREATE_EMPTY = "b";
    public static final String METHOD_CMD_DISPATCH_SP = "d";
    public static final String DESC_CMD_DISPATCH_SP = "()V";

    public static final String CLASS_COMMAND = "com/corrodinggames/rts/gameFramework/e";
    public static final String FIELD_CMD_ISSUED_IGT = "d";
    public static final String FIELD_CMD_ADD_TO_QUEUE = "e";
    public static final String FIELD_CMD_REPLACE_ACTIVE = "f";
    public static final String FIELD_CMD_STOP_OR_UNDO = "g";
    public static final String FIELD_CMD_DEDUP_WAYPOINT = "h";
    public static final String FIELD_CMD_TEAM = "i";
    public static final String FIELD_CMD_WAYPOINT = "j";
    public static final String FIELD_CMD_ACTION_ID = "k";
    public static final String FIELD_CMD_ACTION_POS = "l";
    public static final String FIELD_CMD_ACTION_TARGET_UNIT = "m";
    public static final String FIELD_CMD_ATTACK_MODE = "n";
    public static final String FIELD_CMD_RALLY_POINT = "z";
    public static final String FIELD_CMD_STOP = "o";
    public static final String FIELD_CMD_PLAYER = "p";
    public static final String FIELD_CMD_SHARED_MASK = "q";
    public static final String FIELD_CMD_IS_SYSTEM = "r";
    public static final String FIELD_CMD_SYS_STEP_RATE = "s";
    public static final String FIELD_CMD_SYS_FLOAT_T = "t";
    public static final String FIELD_CMD_SYS_ACTION = "u";
    public static final String FIELD_CMD_UNIT_REFS = "v";
    public static final String FIELD_CMD_UNIT_IDS = "A";
    public static final String METHOD_CMD_WRITE_STREAM = "a";
    public static final String METHOD_CMD_READ_STREAM = "a";
    public static final String METHOD_CMD_PREPARE_SERVER = "l";

    public static final String CLASS_WAYPOINT = "com/corrodinggames/rts/game/units/au";
    public static final String METHOD_WP_READ_STREAM = "a";
    public static final String FIELD_WP_TYPE = "a";
    public static final String FIELD_WP_BUILD_TYPE = "b";
    public static final String FIELD_WP_ACTION_ID = "c";
    public static final String FIELD_WP_BUILD_QUEUE = "d";
    public static final String FIELD_WP_X = "e";
    public static final String FIELD_WP_Y = "f";
    public static final String FIELD_WP_TARGET_ID = "g";
    public static final String FIELD_WP_TARGET_UNIT = "h";
    public static final String FIELD_WP_FORCE = "j";
    public static final String FIELD_WP_EXTRA_X = "k";
    public static final String FIELD_WP_EXTRA_Y = "l";
    public static final String FIELD_WP_FLAG_M = "m";
    public static final String FIELD_WP_ADDED_BY_ACTION = "n";

    public static final String CLASS_WAYPOINT_TYPE = "com/corrodinggames/rts/game/units/av";
    public static final String CLASS_ATTACK_MODE = "com/corrodinggames/rts/game/units/a";

    public static final String CLASS_ACTION_ID = "com/corrodinggames/rts/game/units/a/c";
    public static final String METHOD_ACTION_ID_OF = "a";
    public static final String METHOD_ACTION_ID_VALUE = "a";

    public static final String CLASS_UNIT_ACTION = "com/corrodinggames/rts/game/units/a/s";
    public static final String FIELD_ACTION_EMPTY = "i";
    public static final String METHOD_ACTION_GET_ID = "N";
    public static final String METHOD_ACTION_IS_AVAILABLE = "a";
    public static final String METHOD_ACTION_DESCRIPTION = "a";
    public static final String METHOD_ACTION_TITLE = "b";
    public static final String METHOD_ACTION_CREDITS_COST = "c";
    public static final String METHOD_ACTION_BUILD_UNIT_TYPE = "i";
    public static final String METHOD_ACTION_IS_QUEUE = "u";

    public static final String CLASS_QUEUE_UNIT_ACTION = "com/corrodinggames/rts/game/units/a/w";
    public static final String METHOD_QUEUE_ACTION_BUILD_SPEED = "K";

    public static final String CLASS_CUSTOM_COST = "com/corrodinggames/rts/game/units/custom/d/b";
    public static final String FIELD_CUSTOM_COST_CREDITS = "b";

    public static final String CLASS_LOCALE_STRING = "com/corrodinggames/rts/game/units/custom/bb";
    public static final String FIELD_LOCALE_STRING_ENTRIES = "b";
    public static final String FIELD_LOCALE_STRING_CACHED = "c";
    public static final String FIELD_LOCALE_STRING_KEY = "e";

    public static final String CLASS_LOCALE_STRING_ENTRY = "com/corrodinggames/rts/game/units/custom/bc";
    public static final String FIELD_LOCALE_ENTRY_LANG = "a";
    public static final String FIELD_LOCALE_ENTRY_TEXT = "b";

    public static final String CLASS_UNIT_TYPE = "com/corrodinggames/rts/game/units/as";
    public static final String METHOD_UNIT_TYPE_ID = "i";

    public static final String CLASS_UNIT_TYPE_ENUM = "com/corrodinggames/rts/game/units/ar";
    public static final String METHOD_UNIT_TYPE_BY_NAME = "a";

    public static final String CLASS_POINT = "android/graphics/Point";
    public static final String FIELD_POINT_X = "a";
    public static final String FIELD_POINT_Y = "b";

    public static final String CLASS_POINTF = "android/graphics/PointF";
    public static final String FIELD_POINTF_X = "a";
    public static final String FIELD_POINTF_Y = "b";

    public static final String CLASS_MOD_ENGINE = "com/corrodinggames/rts/gameFramework/i/a";
    public static final String METHOD_MOD_GET_ENABLED = "j";
    public static final String CLASS_MOD_INFO = "com/corrodinggames/rts/gameFramework/i/b";
    public static final String METHOD_MOD_GET_NAME = "a";
    public static final String METHOD_MOD_GET_HASH_CODE = "d";
    public static final String FIELD_MOD_ID = "c";

    // -------------------------------------------------------------------------
    // GameSaver & Binary Streams
    // -------------------------------------------------------------------------
    public static final String CLASS_GAME_SAVER = "com/corrodinggames/rts/gameFramework/y";
    public static final String METHOD_SAVER_WRITE_STREAM = "a";
    public static final String DESC_SAVER_WRITE_STREAM = "(Lcom/corrodinggames/rts/gameFramework/j/as;)V";
    public static final String METHOD_SAVER_READ_STREAM = "a";
    public static final String DESC_SAVER_READ_STREAM = "(Lcom/corrodinggames/rts/gameFramework/j/k;ZZZ)Z";
    public static final String METHOD_SAVER_AUTOSAVE_TICK = "b";
    public static final String DESC_SAVER_AUTOSAVE_TICK = "()V";

    public static final String CLASS_OUT_STREAM = "com/corrodinggames/rts/gameFramework/j/as";
    public static final String CLASS_IN_STREAM = "com/corrodinggames/rts/gameFramework/j/k";
    public static final String CLASS_DEBUG_OUT_STREAM = "com/corrodinggames/rts/gameFramework/j/aw";
    public static final String METHOD_OUT_STREAM_TO_BYTES = "d";
    public static final String METHOD_OUT_STREAM_TO_STRING = "c";
    public static final String METHOD_OUT_STREAM_FLUSH = "a";
    public static final String METHOD_OUT_STREAM_WRITE_INT = "a";
    public static final String METHOD_OUT_STREAM_WRITE_LONG = "a";
    public static final String METHOD_OUT_STREAM_WRITE_FLOAT = "a";
    public static final String METHOD_OUT_STREAM_WRITE_BOOL = "a";
    public static final String METHOD_OUT_STREAM_WRITE_BYTES = "a";
    public static final String METHOD_OUT_STREAM_WRITE_BYTE = "c";
    public static final String METHOD_OUT_STREAM_WRITE_UTF = "c";
    public static final String METHOD_OUT_STREAM_START_BLOCK = "e";
    public static final String METHOD_OUT_STREAM_END_BLOCK = "a";
    public static final String METHOD_IN_STREAM_SET_VERSION = "a";
    public static final String METHOD_IN_STREAM_GET_VERSION = "b";
    public static final String METHOD_IN_STREAM_READ_BYTE = "d";
    public static final String METHOD_IN_STREAM_READ_BOOL = "e";
    public static final String METHOD_IN_STREAM_READ_INT = "f";
    public static final String METHOD_IN_STREAM_READ_FLOAT = "g";
    public static final String METHOD_IN_STREAM_READ_LONG = "i";
    public static final String METHOD_IN_STREAM_READ_UTF = "l";
    public static final String METHOD_IN_STREAM_READ_UNIT_ID = "n";
    public static final String METHOD_IN_STREAM_READ_ENUM = "b";
    public static final String METHOD_IN_STREAM_READ_SHORT = "v";
    public static final String METHOD_IN_STREAM_READ_SUBSTREAM = "u";
    public static final String METHOD_IN_STREAM_START_BLOCK = "b";
    public static final String METHOD_IN_STREAM_START_BLOCK_COMP = "a";
    public static final String METHOD_IN_STREAM_NEXT_BLOCK = "x";
    public static final String METHOD_IN_STREAM_END_BLOCK = "d";
    public static final String METHOD_IN_STREAM_CHECK_MARK = "a";

    // -------------------------------------------------------------------------
    // Projectile (Render-Gated Cosmetic Smoke/Spark Timers Serialized by GameSaver)
    // -------------------------------------------------------------------------
    public static final String CLASS_PROJECTILE = "com/corrodinggames/rts/game/f";
    public static final String FIELD_PROJECTILE_ACTIVE_LIST = "a";
    public static final String METHOD_PROJECTILE_WRITE_STREAM = "a";
    public static final String FIELD_PROJECTILE_REMAINING_LIFE = "h";
    public static final String FIELD_PROJECTILE_SOURCE_UNIT = "j";
    public static final String FIELD_PROJECTILE_TARGET_UNIT = "l";
    public static final String FIELD_PROJECTILE_TARGET_GROUND = "m";
    public static final String FIELD_PROJECTILE_SPEED = "t";
    public static final String FIELD_PROJECTILE_SMOKE_TIMER = "aN";
    public static final String FIELD_PROJECTILE_SPARK_TIMER = "aO";
    public static final String FIELD_PROJECTILE_VEL_X = "u";
    public static final String FIELD_PROJECTILE_VEL_Y = "v";
    public static final String FIELD_PROJECTILE_VEL_Z = "w";
    public static final String FIELD_PROJECTILE_WOBBLE_PHASE = "I";
    public static final String FIELD_PROJECTILE_DIRECT_DAMAGE = "U";
    public static final String FIELD_PROJECTILE_AREA_DAMAGE = "Y";
    public static final String FIELD_PROJECTILE_SPLASH_RADIUS = "Z";
    public static final String FIELD_PROJECTILE_HEADING = "az";
    public static final String FIELD_PROJECTILE_BALLISTIC = "aC";

    // -------------------------------------------------------------------------
    // PathEngine, PathCostLayer, PathRequest & PathNode
    // -------------------------------------------------------------------------
    public static final String CLASS_PATH_ENGINE = "com/corrodinggames/rts/gameFramework/k/l";
    public static final String FIELD_PATH_ASYNC_ENABLED = "n";
    public static final String FIELD_PATH_IN_FLIGHT_LIST = "I";
    public static final String FIELD_PATH_PENDING_QUEUE = "J";
    public static final String FIELD_PATH_COST_LAYERS = "v";
    public static final String METHOD_PATH_SUBMIT = "a";
    public static final String DESC_PATH_SUBMIT = "(Lcom/corrodinggames/rts/gameFramework/k/k;ZZ)V";

    public static final String CLASS_PATH_COST_LAYER = "com/corrodinggames/rts/gameFramework/k/i";
    public static final String FIELD_PATH_LAYER_MOVEMENT_TYPE = "a";
    public static final String FIELD_PATH_LAYER_WIDTH = "b";
    public static final String FIELD_PATH_LAYER_HEIGHT = "c";
    public static final String FIELD_PATH_LAYER_TERRAIN = "d";
    public static final String FIELD_PATH_LAYER_LAST_REBUILD_TICK = "k";
    public static final String FIELD_PATH_LAYER_SKIP_COUNT = "l";
    public static final String FIELD_PATH_LAYER_SKIP_PENDING = "m";
    public static final String FIELD_PATH_LAYER_DIRTY = "o";
    public static final String FIELD_PATH_LAYER_REBUILD_COUNT = "p";

    public static final String CLASS_PATH_REQUEST = "com/corrodinggames/rts/gameFramework/k/k";
    public static final String METHOD_PATH_GET_RESULT = "a";
    public static final String DESC_PATH_GET_RESULT = "()Ljava/util/LinkedList;";
    public static final String FIELD_PATH_REQ_ID = "e";
    public static final String FIELD_PATH_REQ_NEXT_ID = "f";
    public static final String FIELD_PATH_REQ_CREATED_TICK = "g";
    public static final String FIELD_PATH_REQ_START_X = "h";
    public static final String FIELD_PATH_REQ_START_Y = "i";
    public static final String FIELD_PATH_REQ_START_DIR = "j";
    public static final String FIELD_PATH_REQ_START_FLAG = "k";
    public static final String FIELD_PATH_REQ_END_X = "l";
    public static final String FIELD_PATH_REQ_END_Y = "m";
    public static final String FIELD_PATH_REQ_END_RADIUS = "n";
    public static final String FIELD_PATH_REQ_MOVEMENT_TYPE = "o";
    public static final String FIELD_PATH_REQ_P_FLAG = "p";
    public static final String FIELD_PATH_REQ_Q_INT = "q";
    public static final String FIELD_PATH_REQ_LOW_PRIORITY = "r";
    public static final String FIELD_PATH_REQ_INITIAL_DELAY = "s";
    public static final String FIELD_PATH_REQ_REMAINING_DELAY = "t";
    public static final String FIELD_PATH_REQ_READY = "u";
    public static final String FIELD_PATH_REQ_STARTED = "v";
    public static final String FIELD_PATH_REQ_CANCELLED = "w";
    public static final String FIELD_PATH_REQ_SOLVED_NODES = "x";

    public static final String CLASS_PATH_NODE = "com/corrodinggames/rts/gameFramework/k/p";
    public static final String FIELD_PATH_NODE_X = "a";
    public static final String FIELD_PATH_NODE_Y = "b";

    // -------------------------------------------------------------------------
    // GameObject, Unit, OrderableUnit, Tree & MovementType
    // -------------------------------------------------------------------------
    public static final String CLASS_GAME_OBJECT = "com/corrodinggames/rts/gameFramework/w";
    public static final String FIELD_GAME_OBJECT_ID = "eh";
    public static final String FIELD_GAME_OBJECT_DELETED = "ej";
    public static final String FIELD_GAME_OBJECT_X = "eo";
    public static final String FIELD_GAME_OBJECT_Y = "ep";
    public static final String FIELD_GAME_OBJECT_Z = "eq";
    public static final String FIELD_GAME_OBJECT_ALL_LIST = "er";
    public static final String METHOD_GAME_OBJECT_FIND_UNIT = "a";

    public static final String CLASS_UNIT = "com/corrodinggames/rts/game/units/am";
    public static final String FIELD_UNIT_AI_REGISTERED = "bD";
    public static final String FIELD_UNIT_LIVE_LIST = "bE";
    public static final String CLASS_UNIT_LIST = "com/corrodinggames/rts/gameFramework/utility/u";
    public static final String METHOD_UNIT_LIST_ADD = "a";
    public static final String FIELD_UNIT_IS_DEAD = "bV";
    public static final String FIELD_UNIT_TEAM = "bX";
    public static final String FIELD_UNIT_SEPARATION_DIRTY = "cb";
    public static final String FIELD_UNIT_VEL_X = "cc";
    public static final String FIELD_UNIT_VEL_Y = "cd";
    public static final String FIELD_UNIT_FACING = "cg";
    public static final String FIELD_UNIT_BUILD_PROGRESS = "cm";
    public static final String FIELD_UNIT_HP = "cu";
    public static final String FIELD_UNIT_MAX_HP = "cv";
    public static final String FIELD_UNIT_SHIELD = "cx";
    public static final String FIELD_UNIT_MAX_SHIELD = "cA";
    public static final String FIELD_UNIT_ENERGY = "cB";
    public static final String FIELD_UNIT_SELECTED = "cG";
    public static final String FIELD_UNIT_TURRETS = "cL";
    public static final String FIELD_UNIT_TRANSPORT_PARENT = "cN";
    public static final String FIELD_UNIT_ATTACHED_PARENT = "cO";
    public static final String FIELD_UNIT_GEO_X = "dl";
    public static final String FIELD_UNIT_GEO_Y = "dm";
    public static final String FIELD_UNIT_GEO_TEAM = "dn";
    public static final String METHOD_UNIT_CAN_ATTACK = "l";
    public static final String METHOD_UNIT_GET_TYPE = "r";
    public static final String METHOD_UNIT_GET_ACTIONS = "N";
    public static final String METHOD_UNIT_IS_BUILDING = "bI";
    public static final String METHOD_UNIT_CANNOT_BE_ORDERED = "cW";

    public static final String CLASS_UNIT_GEO_INDEX = "com/corrodinggames/rts/game/units/f/c";
    public static final String FIELD_GEO_INDEX_GRID = "e";
    public static final String FIELD_GEO_INDEX_MAX_TEAM = "m";
    public static final String CLASS_UNIT_GEO_CELL = "com/corrodinggames/rts/game/units/f/a";
    public static final String FIELD_GEO_CELL_ALL = "a";
    public static final String FIELD_GEO_CELL_MAX_RADIUS = "e";
    public static final String METHOD_GEO_CELL_ADD = "a";
    public static final String CLASS_UNIT_GEO_BUCKET = "com/corrodinggames/rts/game/units/f/b";
    public static final String FIELD_GEO_BUCKET_SIZE = "b";
    public static final String FIELD_GEO_BUCKET_ARRAY = "c";

    public static final String CLASS_TURRET_STATE = "com/corrodinggames/rts/game/units/ap";
    public static final String FIELD_TURRET_ANGLE = "a";
    public static final String FIELD_TURRET_IDLE_ANGLE = "b";
    public static final String FIELD_TURRET_RELOAD_TIMER = "e";
    public static final String FIELD_TURRET_SHOOT_DELAY = "f";
    public static final String FIELD_TURRET_FLAG_G = "g";
    public static final String FIELD_TURRET_SWEEP_TIMER = "k";
    public static final String FIELD_TURRET_SWEEP_TARGET = "l";
    public static final String FIELD_TURRET_FLAG_M = "m";

    public static final String CLASS_ORDERABLE_UNIT = "com/corrodinggames/rts/game/units/y";
    public static final String METHOD_ORDERABLE_ATTACK_RANGE = "m";
    public static final String METHOD_ORDERABLE_SIGHT_TILES = "s";
    public static final String FIELD_UNIT_WAYPOINT_COUNT = "f";
    public static final String FIELD_UNIT_WAYPOINT_ARRAY = "g";
    public static final String FIELD_UNIT_ACTIVE_PATH_REQUEST = "aU";
    public static final String FIELD_UNIT_AI_BASE_ZONE = "aC";
    public static final String FIELD_UNIT_AI_BASE_REACHABLE = "aD";
    public static final String FIELD_UNIT_TARGET_SCAN_TIMER = "T";
    public static final String FIELD_UNIT_STUCK_TIMER = "Y";
    public static final String FIELD_UNIT_FIRST_TICK_INIT = "ax";
    public static final String FIELD_UNIT_NEIGHBOR_ACTIVE = "ay";
    public static final String FIELD_UNIT_NEIGHBOR_COUNT = "aI";
    public static final String FIELD_UNIT_NEIGHBOR_UNITS = "aJ";
    public static final String FIELD_UNIT_NEIGHBOR_DISTS = "aK";
    public static final String FIELD_UNIT_NEIGHBOR_NEXT_MS = "aL";
    public static final String FIELD_UNIT_COLLISION_UNIT = "Z";
    public static final String FIELD_UNIT_COLLISION_TICK = "aa";
    public static final String FIELD_UNIT_FORMATION_GROUP = "ag";
    public static final String FIELD_UNIT_REPAIR_ACTIVE = "aN";
    public static final String FIELD_UNIT_BLOCKED_MOVE = "aO";

    public static final String CLASS_TREE = "com/corrodinggames/rts/game/units/al";
    public static final String FIELD_TREE_SCALE = "l";
    public static final String FIELD_TREE_FRAME_Y = "k";

    public static final String CLASS_HOVER_EXP_TANK = "com/corrodinggames/rts/game/units/e/c";
    public static final String FIELD_HOVER_EXP_PHASE = "h";
    public static final String CLASS_HOVER_HEAVY_TANK = "com/corrodinggames/rts/game/units/e/e";
    public static final String FIELD_HOVER_HEAVY_PHASE = "a";
    public static final String CLASS_HOVER_TANK = "com/corrodinggames/rts/game/units/e/g";
    public static final String FIELD_HOVER_TANK_PHASE = "a";
    public static final String CLASS_HOVER_CRAFT = "com/corrodinggames/rts/game/units/e/i";
    public static final String FIELD_HOVER_CRAFT_PHASE = "e";
    public static final String CLASS_AIR_GUNSHIP = "com/corrodinggames/rts/game/units/b/e";
    public static final String FIELD_AIR_GUNSHIP_PHASE = "f";
    public static final String CLASS_AIR_AMPHIB_JET = "com/corrodinggames/rts/game/units/b/c";
    public static final String FIELD_AIR_AMPHIB_JET_PHASE = "q";

    public static final String CLASS_MOVEMENT_TYPE = "com/corrodinggames/rts/game/units/ao";

    // -------------------------------------------------------------------------
    // Factory Production Queue & Rally Point
    // -------------------------------------------------------------------------
    public static final String CLASS_FACTORY_INTERFACE = "com/corrodinggames/rts/game/units/d/l";
    public static final String METHOD_FACTORY_GET_ACTIVE_ITEM = "dw";
    public static final String METHOD_FACTORY_GET_QUEUE = "dx";

    public static final String CLASS_FACTORY_BUILDING = "com/corrodinggames/rts/game/units/d/i";
    public static final String FIELD_FACTORY_BUILDING_MANAGER = "z";

    public static final String PACKAGE_CUSTOM_UNITS_PREFIX = "com/corrodinggames/rts/game/units/custom/";
    public static final String CLASS_CUSTOM_UNIT = "com/corrodinggames/rts/game/units/custom/j";
    public static final String FIELD_CUSTOM_UNIT_FACTORY_MANAGER = "dL";

    public static final String CLASS_FACTORY_QUEUE_MANAGER = "com/corrodinggames/rts/game/units/d/k";
    public static final String FIELD_FACTORY_MGR_RALLY_POINT = "b";
    public static final String FIELD_FACTORY_MGR_QUEUE = "c";
    public static final String FIELD_FACTORY_MGR_ACTIVE_PROGRESS = "e";
    public static final String FIELD_FACTORY_MGR_ACTIVE_ITEM = "f";

    public static final String CLASS_FACTORY_QUEUE_ITEM = "com/corrodinggames/rts/game/units/d/j";
    public static final String FIELD_QUEUE_ITEM_COUNT = "a";
    public static final String FIELD_QUEUE_ITEM_BUILD_SPEED = "b";
    public static final String FIELD_QUEUE_ITEM_UNIT_TYPE = "g";
    public static final String FIELD_QUEUE_ITEM_ACTION_ID = "j";
    public static final String FIELD_QUEUE_ITEM_PROGRESS = "m";

    // -------------------------------------------------------------------------
    // CommonUtils (Unseeded Random Methods Used by AI)
    // -------------------------------------------------------------------------
    public static final String CLASS_COMMON_UTILS = "com/corrodinggames/rts/gameFramework/f";
    public static final String METHOD_RAND_FLOAT_1 = "c";
    public static final String METHOD_RAND_FLOAT_2 = "d";
    public static final String DESC_RAND_FLOAT_RANGE = "(FF)F";
    public static final String METHOD_RAND_INT_MAX = "c";
    public static final String DESC_RAND_INT_MAX = "(I)I";
    public static final String METHOD_RAND_INT_RANGE = "a";
    public static final String DESC_RAND_INT_RANGE = "(II)I";

    // -------------------------------------------------------------------------
    // Team, AI & MissionEngine
    // -------------------------------------------------------------------------
    public static final String CLASS_TEAM = "com/corrodinggames/rts/game/n";
    public static final String CLASS_PLAYER_TEAM = "com/corrodinggames/rts/game/e";
    public static final String FIELD_TEAM_MAX_SLOTS = "c";
    public static final String FIELD_TEAM_ID = "k";
    public static final String METHOD_TEAM_GET_BY_ID = "k";
    public static final String METHOD_TEAM_CLEAR_ALL = "F";
    public static final String METHOD_TEAM_SYNC_UNIT_CAPS = "X";
    public static final String FIELD_TEAM_CREDITS = "o";
    public static final String FIELD_TEAM_CREDITS_PREV = "p";
    public static final String FIELD_TEAM_CREDITS_CHANGE = "q";
    public static final String FIELD_TEAM_ALLIANCE_GROUP = "r";
    public static final String FIELD_TEAM_FOG_GRID = "N";
    public static final String FIELD_TEAM_LAST_PING_TIME = "X";
    public static final String FIELD_TEAM_RESOURCE_TIMER = "an";
    public static final String FIELD_TEAM_DEFEAT_START_MS = "av";
    public static final String FIELD_TEAM_STATS_DIRTY = "S";
    public static final String FIELD_TEAM_STATS_CACHE = "T";
    public static final String CLASS_TEAM_STATS = "com/corrodinggames/rts/game/s";
    public static final String FIELD_TEAM_STATS_UNIT_CAP = "a";
    public static final String FIELD_TEAM_STATS_UNIT_COUNT = "b";
    public static final String FIELD_TEAM_HAS_HAD_UNITS = "m";
    public static final String FIELD_TEAM_HAS_HAD_CC = "n";
    public static final String FIELD_TEAM_PEAK_UNITS = "R";
    public static final String FIELD_TEAM_IS_AI = "w";
    public static final String FIELD_TEAM_AI_DIFFICULTY = "x";
    public static final String FIELD_TEAM_AI_DIFF_LOCKED = "y";
    public static final String FIELD_TEAM_AI_DIFF_OVERRIDE = "z";

    public static final String PACKAGE_AI_PREFIX = "com/corrodinggames/rts/game/a/";
    public static final String CLASS_AI_CONTROLLER = "com/corrodinggames/rts/game/a/a";
    public static final String METHOD_AI_REFRESH_COUNTS = "ak";
    public static final String FIELD_AI_BASE_ACCUM = "aP";
    public static final String FIELD_AI_BASE_ELAPSED = "aQ";
    public static final String FIELD_AI_STRAT_COOLDOWN = "aR";
    public static final String FIELD_AI_STRAT_ELAPSED = "aS";
    public static final String FIELD_AI_DEFEATED = "aZ";
    public static final String FIELD_AI_DEFENSE_COUNT = "bb";
    public static final String FIELD_AI_WATER_COUNT = "bc";
    public static final String FIELD_AI_FIRST_RUN_DELAYED = "be";
    public static final String FIELD_AI_FIRST_RUN_POOLS = "bf";
    public static final String FIELD_AI_DAMAGING_BORDER = "bg";
    public static final String FIELD_AI_CACHED_DIFFICULTY = "bF";
    public static final String FIELD_AI_START_DELAY = "bG";
    public static final String FIELD_AI_ZONES_QUEUE = "bm";

    public static final String CLASS_AI_ZONE_BASE = "com/corrodinggames/rts/game/a/o";
    public static final String CLASS_AI_GROUP_BASE = "com/corrodinggames/rts/game/a/h";
    public static final String FIELD_AI_GROUP_MEMBERS = "F";
    public static final String CLASS_AI_UNIT_MIX_ENTRY = "com/corrodinggames/rts/game/a/e";
    public static final String FIELD_AI_MIX_ENTRY_UNIT_TYPE = "a";
    public static final String FIELD_AI_ZONE_ID = "Q";
    public static final String FIELD_AI_ZONE_OWNER = "R";
    public static final String FIELD_AI_ZONE_X = "S";
    public static final String FIELD_AI_ZONE_Y = "T";
    public static final String FIELD_AI_ZONE_RADIUS = "U";
    public static final String FIELD_AI_ZONE_REMOVED = "V";

    public static final String CLASS_AI_BASE_ZONE = "com/corrodinggames/rts/game/a/i";
    public static final String METHOD_AI_BASE_REFRESH_CACHE = "b";
    public static final String FIELD_AI_BASE_ACCUM_DELTA = "a";
    public static final String FIELD_AI_BASE_STATE = "b";
    public static final String FIELD_AI_BASE_BUILD_DELAY = "e";
    public static final String FIELD_AI_BASE_UNITS_CACHE = "q";
    public static final String FIELD_AI_BASE_UNDER_ATTACK = "s";
    public static final String FIELD_AI_BASE_UNDER_ATTACK_RAW = "t";
    public static final String FIELD_AI_BASE_ATTACK_TIMER = "u";
    public static final String FIELD_AI_BASE_Y = "y";
    public static final String FIELD_AI_BASE_TARGET_BUILDING = "z";
    public static final String FIELD_AI_BASE_UNAFFORDABLE_BUILDING_COST = "A";
    public static final String FIELD_AI_BASE_UNAFFORDABLE_SHORTFALL = "B";
    public static final String FIELD_AI_BASE_C = "C";
    public static final String FIELD_AI_BASE_D = "D";
    public static final String FIELD_AI_BASE_F = "F";
    public static final String FIELD_AI_BASE_G = "G";
    public static final String FIELD_AI_BASE_H = "H";
    public static final String FIELD_AI_BASE_I = "I";
    public static final String FIELD_AI_BASE_J = "J";
    public static final String FIELD_AI_BASE_K = "K";
    public static final String FIELD_AI_BASE_L = "L";
    public static final String FIELD_AI_BASE_M = "M";
    public static final String FIELD_AI_BASE_TARGET_FACTORY_UNIT = "O";
    public static final String FIELD_AI_BASE_UNAFFORDABLE_FACTORY_COST = "P";

    public static final String CLASS_AI_ATTACK_GROUP = "com/corrodinggames/rts/game/a/g";
    public static final String FIELD_AI_ATK_BASE_ZONE = "k";
    public static final String FIELD_AI_ATK_WAIT_TIMER = "l";
    public static final String FIELD_AI_ATK_M = "m";
    public static final String FIELD_AI_ATK_PATROL_TIMER = "n";
    public static final String FIELD_AI_ATK_DEFEND_TIMER = "p";
    public static final String FIELD_AI_ATK_STAGING = "q";
    public static final String FIELD_AI_ATK_STAGE_READY = "r";
    public static final String FIELD_AI_ATK_STAGE_POLL = "t";
    public static final String FIELD_AI_ATK_STAGE_ELAPSED = "u";
    public static final String FIELD_AI_ATK_ATTACKING = "v";
    public static final String FIELD_AI_ATK_TARGET_UNIT = "w";
    public static final String FIELD_AI_ATK_AGE = "x";
    public static final String FIELD_AI_ATK_RECRUIT_COOLDOWN = "y";
    public static final String FIELD_AI_ATK_ORDER_COOLDOWN = "z";
    public static final String FIELD_AI_ATK_DESIRED_SIZE = "A";
    public static final String FIELD_AI_ATK_LAST_DMG_MS = "C";
    public static final String FIELD_AI_ATK_LAST_ATTACKER = "D";
    public static final String FIELD_AI_ATK_MOVE_TYPE = "E";

    public static final String CLASS_AI_TRANSPORT_GROUP = "com/corrodinggames/rts/game/a/n";
    public static final String FIELD_AI_TRANS_BASE_ZONE = "d";
    public static final String FIELD_AI_TRANS_E = "e";
    public static final String FIELD_AI_TRANS_F = "f";
    public static final String FIELD_AI_TRANS_G = "g";
    public static final String FIELD_AI_TRANS_H = "h";
    public static final String FIELD_AI_TRANS_I = "i";
    public static final String FIELD_AI_TRANS_J = "j";
    public static final String FIELD_AI_TRANS_K = "k";
    public static final String FIELD_AI_TRANS_DESIRED_COUNT = "l";
    public static final String FIELD_AI_TRANS_TARGET_UNIT = "n";
    public static final String FIELD_AI_TRANS_READY = "q";
    public static final String FIELD_AI_TRANS_TARGET_X = "r";
    public static final String FIELD_AI_TRANS_TARGET_Y = "s";

    public static final String CLASS_SETTINGS_ENGINE = "com/corrodinggames/rts/gameFramework/SettingsEngine";
    public static final String METHOD_SETTINGS_SAVE_TO_FS = "saveToFileSystem";
    public static final String DESC_SETTINGS_SAVE_TO_FS = "()Z";
    public static final String METHOD_SETTINGS_LOAD_FROM_FS = "loadFromFileSystem";
    public static final String DESC_SETTINGS_LOAD_FROM_FS = "()V";
    public static final String FIELD_SETTINGS_AI_DIFFICULTY = "aiDifficulty";
    public static final String FIELD_SETTINGS_SLICK_FULLSCREEN = "slick2dFullScreen";
    public static final String FIELD_SETTINGS_SLICK_BORDERLESS = "slick2dBorderless";
    public static final String FIELD_SETTINGS_ENABLE_MOUSE_CAPTURE = "enableMouseCapture";
    public static final String FIELD_SETTINGS_RENDER_VSYNC = "renderVsync";
    public static final String FIELD_SETTINGS_RENDER_SMOOTH_DELTA = "renderSmoothDelta";
    public static final String FIELD_SETTINGS_SHADER_EFFECTS = "shaderEffects";
    public static final String FIELD_SETTINGS_TEAM_SHADERS = "teamShaders";
    public static final String FIELD_SETTINGS_RENDER_EXTRA_SHADOWS = "renderExtraShadows";
    public static final String FIELD_SETTINGS_RENDER_FANCY_WATER = "renderFancyWater";
    public static final String FIELD_SETTINGS_RENDER_CLOUDS = "renderClouds";
    public static final String FIELD_SETTINGS_SOFT_FOG_FADING = "softFogFading";
    public static final String FIELD_SETTINGS_RENDER_ANTI_ALIAS = "renderAntiAlias";
    public static final String FIELD_SETTINGS_HIGH_GRAPHICS = "highGraphics";

    public static final String CLASS_MISSION_ENGINE = "com/corrodinggames/rts/gameFramework/n/f";
    public static final String FIELD_MISSION_BRIEFING_PENDING = "j";
    public static final String FIELD_MISSION_SURVIVAL_ACTIVE = "k";
    public static final String FIELD_MISSION_IS_SKIRMISH = "n";
    public static final String FIELD_MISSION_WAVE_NUMBER = "r";
    public static final String FIELD_MISSION_WAVE_TIMER = "z";
    public static final String FIELD_MISSION_TRIGGERS_LIST = "J";
    public static final String FIELD_MISSION_TRIGGER_TIME = "b";
    public static final String FIELD_MISSION_VICTORY_TIME = "c";
    public static final String FIELD_MISSION_CAMERA_PAN_COOLDOWN = "M";

    public static final String CLASS_MAP_TRIGGER = "com/corrodinggames/rts/gameFramework/n/a";
    public static final String FIELD_TRIGGER_NAME = "a";
    public static final String FIELD_TRIGGER_RAW_ID = "b";
    public static final String FIELD_TRIGGER_ID = "c";
    public static final String FIELD_TRIGGER_TYPE = "g";
    public static final String FIELD_TRIGGER_ACTIVATED = "j";
    public static final String FIELD_TRIGGER_ACTIVATED_MS = "k";
    public static final String FIELD_TRIGGER_WARMUP_START_MS = "n";
    public static final String FIELD_TRIGGER_REPEAT_COUNT = "o";
    public static final String FIELD_TRIGGER_REPEAT_DELAY_MS = "p";
    public static final String FIELD_TRIGGER_DELAY_MS = "r";
    public static final String FIELD_TRIGGER_WARMUP_MS = "s";
    public static final String FIELD_TRIGGER_TEAM = "y";
    public static final String FIELD_TRIGGER_TEXT = "z";
    public static final String FIELD_TRIGGER_GLOBAL_MSG = "A";

    // -------------------------------------------------------------------------
    // libRocket ScriptEngine & Root (Automated Map Launch / Verification)
    // -------------------------------------------------------------------------
    public static final String CLASS_SCRIPT_ENGINE = "com/corrodinggames/librocket/scripts/ScriptEngine";
    public static final String METHOD_SCRIPT_ENGINE_GET_INSTANCE = "getInstance";
    public static final String METHOD_SCRIPT_ENGINE_GET_ROOT_NO_CHECK = "getRootNoCheck";
    public static final String METHOD_SCRIPT_ENGINE_ADD_RUNNABLE = "addRunnableToQueue";
    public static final String CLASS_SCRIPT_ROOT = "com/corrodinggames/librocket/scripts/Root";
    public static final String METHOD_SCRIPT_ROOT_START_NEW = "startNew";

    /** Converts a JVM internal class name ({@code a/b/C}) into a binary Java class name ({@code a.b.C}). */
    public static String toBinaryName(String internalName) {
        return internalName.replace('/', '.');
    }
}
