package rwtas.bridge;

import rwtas.core.HookHealth;
import rwtas.mappings.Rw115Mappings;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Map;

/**
 * Mandatory core engine reflection and {@link MethodHandle} registry for {@code GameEngine},
 * {@code GameLogic}, {@code NetworkEngine} (full RW 1.15 multiplayer/lobby/LAN/relay/spectator
 * audit), {@code ReplayEngine} predicates, {@code SettingsEngine}, Slick2D, and {@code ScriptEngine}.
 */
final class CoreHandles {

    static volatile boolean initialized;

    static Class<?> gameEngineClass;
    static Class<?> gameLogicClass;
    static Class<?> slickGameClass;
    static Class<?> netEngineClass;
    static Class<?> gameSetupClass;
    static Class<?> replayEngineClass;
    static Class<?> gameMapClass;
    static Class<?> settingsClass;
    static Class<?> missionClass;
    static Class<?> teamClass;
    static Class<?> inStreamClass;
    static Class<?> outStreamClass;
    static Class<?> scriptEngineClass;
    static Class<?> scriptRootClass;
    static Class<?> steamEngineBaseClass;
    static Class<?> steamEngineJavaClass;

    static Method getEngineInstanceMethod;
    static Method engineVersionStrMethod;
    static Method engineGameCodeMethod;
    static Method engineIsMpMatchMethod;
    static Method simTickMethod;
    static MethodHandle simTickHandle;
    static MethodHandle tickGetterHandle;

    static Method netStepRateMethod;
    static Method netSetStepRateMethod;
    static Method replayIsActiveMethod;
    static Method replayIsPlayingMethod;
    static Method replayChecksumMethod;
    static Method slickIsMenuActiveMethod;
    static Method slickGetInputMethod;
    static Method slickInputIsKeyDownMethod;
    static Method teamGetByIdMethod;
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
    static Field steamInviteLobbyField;
    static Field mapPathField;
    static Field remoteMapStreamField;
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

    // NetworkEngine (ad) full multiplayer/lobby/LAN/relay/spectator/mid-game-join audit fields
    static Field netIsMultiplayerField;
    static Field netIsServerField;
    static Field netIsDedicatedField;
    static Field netUseSpRulesField;
    static Field netIsRemoteRelayFlagField;
    static Field netIsProxyControllerField;
    static Field netHasServerInfoField;
    static Field netClientHandshakeSentField;
    static Field netServerEndedGameField;
    static Field netLocalTeamField;
    static Field netSpectatorTeamField;
    static Field netAdminTeamField;
    static Field netTcpServerRunnerField;
    static Field netUdpServerRunnerField;
    static Field netLanDiscoveryRunnerField;
    static Field netConnectionsField;
    static Field netPendingPacketsField;
    static Field netAsyncJoinConnectorField;
    static Field netRemoteMapStreamField;
    static Field netGameSetupField;

    // SteamEngine optional read-only lobby/P2P presence fields
    static Field steamEngineInstanceField;
    static Field steamActiveLobbyField;
    static Field steamJoiningLobbyField;
    static Field steamActiveSocketsField;

    static Field setupFogModeField;
    static Field setupRevealedMapField;
    static Field setupSeedField;
    static Field setupAiDifficultyField;

    static Field missionBriefingPendingField;
    static Field teamMaxSlotsField;
    static Field teamIdField;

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

    private CoreHandles() {
    }

    static boolean isReady() {
        return initialized;
    }

    static void bind(ClassLoader cl, HookHealth health) throws Exception {
        initialized = false;
        gameEngineClass = RwHandles.loadClass(Rw115Mappings.CLASS_GAME_ENGINE, cl);
        gameLogicClass = RwHandles.loadClass(Rw115Mappings.CLASS_GAME_LOGIC, cl);
        netEngineClass = RwHandles.loadClass(Rw115Mappings.CLASS_NET_ENGINE, cl);
        gameSetupClass = RwHandles.loadClass(Rw115Mappings.CLASS_GAME_SETUP, cl);
        replayEngineClass = RwHandles.loadClass(Rw115Mappings.CLASS_REPLAY_ENGINE, cl);
        gameMapClass = RwHandles.loadClass(Rw115Mappings.CLASS_GAME_MAP, cl);
        settingsClass = RwHandles.loadClass(Rw115Mappings.CLASS_SETTINGS_ENGINE, cl);
        missionClass = RwHandles.loadClass(Rw115Mappings.CLASS_MISSION_ENGINE, cl);
        teamClass = RwHandles.loadClass(Rw115Mappings.CLASS_TEAM, cl);
        inStreamClass = RwHandles.loadClass(Rw115Mappings.CLASS_IN_STREAM, cl);
        outStreamClass = RwHandles.loadClass(Rw115Mappings.CLASS_OUT_STREAM, cl);

        Class<?> pathEngineClass = RwHandles.loadClass(Rw115Mappings.CLASS_PATH_ENGINE, cl);
        Class<?> modEngineClass = RwHandles.loadClass(Rw115Mappings.CLASS_MOD_ENGINE, cl);
        Class<?> gameSaverClass = RwHandles.loadClass(Rw115Mappings.CLASS_GAME_SAVER, cl);
        Class<?> geoIndexClass = RwHandles.loadClass(Rw115Mappings.CLASS_UNIT_GEO_INDEX, cl);
        Class<?> cmdCtrlClass = RwHandles.loadClass(Rw115Mappings.CLASS_CMD_CONTROLLER, cl);

        getEngineInstanceMethod = RwHandles.method(
                gameEngineClass, Rw115Mappings.METHOD_ENGINE_GET_INSTANCE, gameEngineClass);
        engineVersionStrMethod = RwHandles.method(
                gameEngineClass, Rw115Mappings.METHOD_ENGINE_VERSION_STR, String.class);
        engineGameCodeMethod = RwHandles.method(
                gameEngineClass, Rw115Mappings.METHOD_ENGINE_GAME_CODE, int.class, boolean.class);
        engineIsMpMatchMethod = RwHandles.method(
                gameEngineClass, Rw115Mappings.METHOD_ENGINE_IS_MP_MATCH, boolean.class);
        simTickMethod = RwHandles.method(
                gameLogicClass, Rw115Mappings.METHOD_LOGIC_SIM_TICK, void.class, float.class);

        tickField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_TICK, int.class);
        igtMsField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_IGT_MS, int.class);
        globalSeedField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_GLOBAL_SEED, int.class);
        speedScaleField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_SPEED_SCALE, float.class);
        levelLoadedField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_LEVEL_LOADED, boolean.class);
        isMenuMapField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_IS_MENU_MAP, boolean.class);
        isLoadingField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_IS_LOADING, boolean.class);
        isModalOpenField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_IS_MODAL_OPEN, boolean.class);
        victoryField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_VICTORY, boolean.class);
        defeatField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_DEFEAT, boolean.class);
        isDemoField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_IS_DEMO, boolean.class);
        steamInviteLobbyField = RwHandles.field(
                gameEngineClass, Rw115Mappings.FIELD_ENGINE_STEAM_INVITE_LOBBY, String.class);
        mapPathField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_MAP_PATH, String.class);
        remoteMapStreamField = RwHandles.field(
                gameEngineClass, Rw115Mappings.FIELD_ENGINE_REMOTE_MAP_STREAM, inStreamClass);
        cameraSnapXField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_CAMERA_SNAP_X, float.class);
        cameraSnapYField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_CAMERA_SNAP_Y, float.class);
        cameraXField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_CAMERA_X, float.class);
        cameraYField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_CAMERA_Y, float.class);
        cameraViewWorldWField = RwHandles.field(
                gameEngineClass, Rw115Mappings.FIELD_ENGINE_CAMERA_VIEW_WORLD_W, float.class);
        cameraViewWorldHField = RwHandles.field(
                gameEngineClass, Rw115Mappings.FIELD_ENGINE_CAMERA_VIEW_WORLD_H, float.class);
        cameraPlayViewWField = RwHandles.field(
                gameEngineClass, Rw115Mappings.FIELD_ENGINE_CAMERA_PLAY_VIEW_W, float.class);
        cameraPlayViewHField = RwHandles.field(
                gameEngineClass, Rw115Mappings.FIELD_ENGINE_CAMERA_PLAY_VIEW_H, float.class);
        cameraHalfWField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_CAMERA_HALF_W, float.class);
        cameraHalfHField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_CAMERA_HALF_H, float.class);
        cameraZoomField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_CAMERA_ZOOM, float.class);
        cameraEffZoomField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_CAMERA_EFF_ZOOM, float.class);
        playerTeamField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_PLAYER_TEAM, teamClass);
        gameMapField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_GAME_MAP, gameMapClass);
        settingsField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_SETTINGS, settingsClass);
        pathEngineField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_PATH_ENGINE, pathEngineClass);
        netEngineField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_NET_ENGINE, netEngineClass);
        modEngineField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_MOD_ENGINE, modEngineClass);
        gameSaverField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_GAME_SAVER, gameSaverClass);
        replayEngineField = RwHandles.field(
                gameEngineClass, Rw115Mappings.FIELD_ENGINE_REPLAY_ENGINE, replayEngineClass);
        unitGeoIndexField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_UNIT_GEO_INDEX, geoIndexClass);
        missionEngineField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_MISSION_ENGINE, missionClass);
        cmdControllerField = RwHandles.field(gameEngineClass, Rw115Mappings.FIELD_ENGINE_CMD_CONTROLLER, cmdCtrlClass);

        stepAccumField = RwHandles.field(gameLogicClass, Rw115Mappings.FIELD_LOGIC_STEP_ACCUM, float.class);
        tickScaleField = RwHandles.field(gameLogicClass, Rw115Mappings.FIELD_LOGIC_TICK_SCALE, float.class);
        lastTickDeltaField = RwHandles.field(gameLogicClass, Rw115Mappings.FIELD_LOGIC_LAST_TICK_DELTA, float.class);
        corpseCounterField = RwHandles.field(gameLogicClass, Rw115Mappings.FIELD_LOGIC_CORPSE_COUNTER, int.class);

        MethodHandles.Lookup lookup = MethodHandles.lookup();
        simTickHandle = lookup.unreflect(simTickMethod)
                .asType(MethodType.methodType(void.class, Object.class, float.class));
        tickGetterHandle = lookup.unreflectGetter(tickField)
                .asType(MethodType.methodType(int.class, Object.class));

        bindSlickAndSettings(cl);
        bindNetworkReplayAndSteam(cl, health);
        bindScriptsAndTeamCore(cl);
        initialized = true;
    }

    private static void bindSlickAndSettings(ClassLoader cl) throws Exception {
        settingsAiDifficultyField = RwHandles.field(
                settingsClass, Rw115Mappings.FIELD_SETTINGS_AI_DIFFICULTY, int.class);
        settingsSlickFullScreenField = RwHandles.field(
                settingsClass, Rw115Mappings.FIELD_SETTINGS_SLICK_FULLSCREEN, boolean.class);
        settingsSlickBorderlessField = RwHandles.field(
                settingsClass, Rw115Mappings.FIELD_SETTINGS_SLICK_BORDERLESS, boolean.class);
        settingsEnableMouseCaptureField = RwHandles.field(
                settingsClass, Rw115Mappings.FIELD_SETTINGS_ENABLE_MOUSE_CAPTURE, boolean.class);
        settingsRenderVsyncField = RwHandles.field(
                settingsClass, Rw115Mappings.FIELD_SETTINGS_RENDER_VSYNC, boolean.class);
        settingsRenderSmoothDeltaField = RwHandles.field(
                settingsClass, Rw115Mappings.FIELD_SETTINGS_RENDER_SMOOTH_DELTA, boolean.class);
        settingsShaderEffectsField = RwHandles.field(
                settingsClass, Rw115Mappings.FIELD_SETTINGS_SHADER_EFFECTS, boolean.class);
        settingsTeamShadersField = RwHandles.field(
                settingsClass, Rw115Mappings.FIELD_SETTINGS_TEAM_SHADERS, boolean.class);
        settingsRenderExtraShadowsField = RwHandles.field(
                settingsClass, Rw115Mappings.FIELD_SETTINGS_RENDER_EXTRA_SHADOWS, boolean.class);
        settingsRenderFancyWaterField = RwHandles.field(
                settingsClass, Rw115Mappings.FIELD_SETTINGS_RENDER_FANCY_WATER, boolean.class);
        settingsRenderCloudsField = RwHandles.field(
                settingsClass, Rw115Mappings.FIELD_SETTINGS_RENDER_CLOUDS, boolean.class);
        settingsSoftFogFadingField = RwHandles.field(
                settingsClass, Rw115Mappings.FIELD_SETTINGS_SOFT_FOG_FADING, boolean.class);
        settingsRenderAntiAliasField = RwHandles.field(
                settingsClass, Rw115Mappings.FIELD_SETTINGS_RENDER_ANTI_ALIAS, boolean.class);
        settingsHighGraphicsField = RwHandles.field(
                settingsClass, Rw115Mappings.FIELD_SETTINGS_HIGH_GRAPHICS, boolean.class);

        slickGameClass = RwHandles.loadClass(Rw115Mappings.CLASS_SLICK_GAME, cl);
        slickIsMenuActiveMethod = RwHandles.method(
                slickGameClass, Rw115Mappings.METHOD_SLICK_IS_MENU_ACTIVE, boolean.class);
        Class<?> slickContainerClass = Class.forName("org.newdawn.slick.GameContainer", false, cl);
        slickContainerField = RwHandles.field(
                slickGameClass, Rw115Mappings.FIELD_SLICK_CONTAINER, slickContainerClass);
        slickEngineField = RwHandles.field(slickGameClass, Rw115Mappings.FIELD_SLICK_ENGINE, gameEngineClass);
        Class<?> slickInputClass = Class.forName("org.newdawn.slick.Input", false, cl);
        slickGetInputMethod = RwHandles.publicMethod(slickContainerClass, "getInput", slickInputClass);
        slickInputIsKeyDownMethod = RwHandles.publicMethod(
                slickInputClass, "isKeyDown", boolean.class, int.class);
    }

    private static void bindNetworkReplayAndSteam(ClassLoader cl, HookHealth health) throws Exception {
        // Strictly bind ONLY step-rate controls on NetworkEngine (NEVER packet/command send methods).
        netStepRateMethod = RwHandles.method(netEngineClass, Rw115Mappings.METHOD_NET_STEP_RATE, float.class);
        netSetStepRateMethod = RwHandles.method(
                netEngineClass, Rw115Mappings.METHOD_NET_SET_STEP_RATE, void.class, float.class, String.class);

        replayIsActiveMethod = RwHandles.method(replayEngineClass, Rw115Mappings.METHOD_REPLAY_IS_ACTIVE, boolean.class);
        replayIsPlayingMethod = RwHandles.method(
                replayEngineClass, Rw115Mappings.METHOD_REPLAY_IS_PLAYING, boolean.class);
        replayChecksumMethod = RwHandles.method(replayEngineClass, Rw115Mappings.METHOD_REPLAY_CHECKSUM, long.class);

        netIsMultiplayerField = RwHandles.field(netEngineClass, Rw115Mappings.FIELD_NET_IS_MULTIPLAYER, boolean.class);
        netIsServerField = RwHandles.field(netEngineClass, Rw115Mappings.FIELD_NET_IS_SERVER, boolean.class);
        netIsDedicatedField = RwHandles.field(netEngineClass, Rw115Mappings.FIELD_NET_IS_DEDICATED, boolean.class);
        netUseSpRulesField = RwHandles.field(netEngineClass, Rw115Mappings.FIELD_NET_USE_SP_RULES, boolean.class);
        netIsRemoteRelayFlagField = RwHandles.field(
                netEngineClass, Rw115Mappings.FIELD_NET_IS_REMOTE_RELAY_FLAG, boolean.class);
        netIsProxyControllerField = RwHandles.field(
                netEngineClass, Rw115Mappings.FIELD_NET_IS_PROXY_CONTROLLER, boolean.class);
        netHasServerInfoField = RwHandles.field(
                netEngineClass, Rw115Mappings.FIELD_NET_HAS_SERVER_INFO, boolean.class);
        netClientHandshakeSentField = RwHandles.field(
                netEngineClass, Rw115Mappings.FIELD_NET_CLIENT_HANDSHAKE_SENT, boolean.class);
        netServerEndedGameField = RwHandles.field(
                netEngineClass, Rw115Mappings.FIELD_NET_SERVER_ENDED_GAME, boolean.class);
        netLocalTeamField = RwHandles.field(netEngineClass, Rw115Mappings.FIELD_NET_LOCAL_TEAM, teamClass);
        netSpectatorTeamField = RwHandles.field(netEngineClass, Rw115Mappings.FIELD_NET_SPECTATOR_TEAM, teamClass);
        netAdminTeamField = RwHandles.field(netEngineClass, Rw115Mappings.FIELD_NET_ADMIN_TEAM, teamClass);
        netTcpServerRunnerField = RwHandles.field(
                netEngineClass, Rw115Mappings.FIELD_NET_TCP_SERVER_RUNNER, Runnable.class);
        netUdpServerRunnerField = RwHandles.field(
                netEngineClass, Rw115Mappings.FIELD_NET_UDP_SERVER_RUNNER, Runnable.class);
        netLanDiscoveryRunnerField = RwHandles.field(
                netEngineClass, Rw115Mappings.FIELD_NET_LAN_DISCOVERY_RUNNER, Runnable.class);
        netConnectionsField = RwHandles.field(netEngineClass, Rw115Mappings.FIELD_NET_CONNECTIONS, Collection.class);
        netPendingPacketsField = RwHandles.field(
                netEngineClass, Rw115Mappings.FIELD_NET_PENDING_PACKETS, Collection.class);
        netAsyncJoinConnectorField = RwHandles.field(
                netEngineClass, Rw115Mappings.FIELD_NET_ASYNC_JOIN_CONNECTOR, Runnable.class);
        netRemoteMapStreamField = RwHandles.field(
                netEngineClass, Rw115Mappings.FIELD_NET_REMOTE_MAP_STREAM, inStreamClass);
        netGameSetupField = RwHandles.field(netEngineClass, Rw115Mappings.FIELD_NET_GAME_SETUP, gameSetupClass);

        setupFogModeField = RwHandles.field(gameSetupClass, Rw115Mappings.FIELD_SETUP_FOG_MODE, int.class);
        setupRevealedMapField = RwHandles.field(gameSetupClass, Rw115Mappings.FIELD_SETUP_REVEALED_MAP, boolean.class);
        setupSeedField = RwHandles.field(gameSetupClass, Rw115Mappings.FIELD_SETUP_SEED, int.class);
        setupAiDifficultyField = RwHandles.field(gameSetupClass, Rw115Mappings.FIELD_SETUP_AI_DIFFICULTY, int.class);

        // Optional Steam lobby/P2P presence handles (degrades gracefully if non-Steam runtime omits Steamworks)
        steamEngineBaseClass = RwHandles.optionalClass(
                "CoreHandles.steamEngineBase", Rw115Mappings.CLASS_STEAM_ENGINE_BASE, cl, health);
        steamEngineInstanceField = RwHandles.optionalField(
                "CoreHandles.steamEngineInstance",
                steamEngineBaseClass,
                Rw115Mappings.FIELD_STEAM_ENGINE_INSTANCE,
                steamEngineBaseClass,
                health);
        steamEngineJavaClass = RwHandles.optionalClass(
                "CoreHandles.steamEngineJava", Rw115Mappings.CLASS_STEAM_ENGINE_JAVA, cl, health);
        steamActiveLobbyField = RwHandles.optionalField(
                "CoreHandles.steamActiveLobby",
                steamEngineJavaClass,
                Rw115Mappings.FIELD_STEAM_ACTIVE_LOBBY,
                Object.class,
                health);
        steamJoiningLobbyField = RwHandles.optionalField(
                "CoreHandles.steamJoiningLobby",
                steamEngineJavaClass,
                Rw115Mappings.FIELD_STEAM_JOINING_LOBBY,
                Object.class,
                health);
        steamActiveSocketsField = RwHandles.optionalField(
                "CoreHandles.steamActiveSockets",
                steamEngineJavaClass,
                Rw115Mappings.FIELD_STEAM_ACTIVE_SOCKETS,
                Map.class,
                health);
    }

    private static void bindScriptsAndTeamCore(ClassLoader cl) throws Exception {
        missionBriefingPendingField = RwHandles.field(
                missionClass, Rw115Mappings.FIELD_MISSION_BRIEFING_PENDING, boolean.class);
        teamMaxSlotsField = RwHandles.field(teamClass, Rw115Mappings.FIELD_TEAM_MAX_SLOTS, int.class);
        teamIdField = RwHandles.field(teamClass, Rw115Mappings.FIELD_TEAM_ID, int.class);
        teamGetByIdMethod = RwHandles.method(teamClass, Rw115Mappings.METHOD_TEAM_GET_BY_ID, teamClass, int.class);

        scriptEngineClass = RwHandles.loadClass(Rw115Mappings.CLASS_SCRIPT_ENGINE, cl);
        scriptRootClass = RwHandles.loadClass(Rw115Mappings.CLASS_SCRIPT_ROOT, cl);
        scriptEngineGetInstanceMethod = RwHandles.method(
                scriptEngineClass, Rw115Mappings.METHOD_SCRIPT_ENGINE_GET_INSTANCE, scriptEngineClass);
        scriptEngineGetRootNoCheckMethod = RwHandles.method(
                scriptEngineClass, Rw115Mappings.METHOD_SCRIPT_ENGINE_GET_ROOT_NO_CHECK, scriptRootClass);
        scriptEngineAddRunnableMethod = RwHandles.method(
                scriptEngineClass, Rw115Mappings.METHOD_SCRIPT_ENGINE_ADD_RUNNABLE, Object.class, Runnable.class);
        scriptRootStartNewMethod = RwHandles.method(
                scriptRootClass, Rw115Mappings.METHOD_SCRIPT_ROOT_START_NEW, void.class, String.class);
    }
}
