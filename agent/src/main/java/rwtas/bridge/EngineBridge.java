package rwtas.bridge;

import rwtas.core.HookHealth;
import rwtas.core.TasLogger;
import rwtas.core.TasRuntime;
import rwtas.core.UnitTrailBuffer;
import rwtas.determinism.TasRng;
import rwtas.mappings.Rw115Mappings;
import rwtas.movie.MovieHeader;
import rwtas.movie.TasCommand;
import rwtas.movie.UnitTracker;
import rwtas.replay.ReplayImporter;
import rwtas.savestate.SavestateSidecar;

import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Public facade over package-internal reflection bridges to Rusted Warfare 1.15 engine state.
 * Uses ONLY symbolic constants from {@link Rw115Mappings} (via fault-isolated subsystem registries
 * coordinated by {@link RwHandles}).
 */
public final class EngineBridge {

    /** Immutable lightweight read-only snapshot used by the in-game Slick2D Tactical Range/Sight Overlay. */
    public static final class TacticalUnitRing {
        public final long unitId;
        public final int teamId;
        public final boolean isPlayerTeam;
        public final boolean isEnemy;
        public final boolean isNeutral;
        public final boolean selected;
        public final boolean canAttack;
        public final float attackRange;
        public final float sightRange;
        public final float x;
        public final float y;
        public final boolean fogVisible;

        public TacticalUnitRing(
                long unitId,
                int teamId,
                boolean isPlayerTeam,
                boolean isEnemy,
                boolean isNeutral,
                boolean selected,
                boolean canAttack,
                float attackRange,
                float sightRange,
                float x,
                float y,
                boolean fogVisible) {
            this.unitId = unitId;
            this.teamId = teamId;
            this.isPlayerTeam = isPlayerTeam;
            this.isEnemy = isEnemy;
            this.isNeutral = isNeutral;
            this.selected = selected;
            this.canAttack = canAttack;
            this.attackRange = attackRange;
            this.sightRange = sightRange;
            this.x = x;
            this.y = y;
            this.fogVisible = fogVisible;
        }
    }

    /** Immutable read-only solved A* path snapshot used by the in-game Slick2D A* path overlay. */
    public static final class UnitAstarPath {
        public final long unitId;
        public final int teamId;
        public final boolean isPlayerTeam;
        public final boolean isEnemy;
        public final boolean selected;
        public final boolean fogVisible;
        public final boolean ready;
        public final float unitX;
        public final float unitY;
        private final float[] worldCoords;

        public UnitAstarPath(
                long unitId,
                int teamId,
                boolean isPlayerTeam,
                boolean isEnemy,
                boolean selected,
                boolean fogVisible,
                boolean ready,
                float unitX,
                float unitY,
                float[] worldCoords) {
            this.unitId = unitId;
            this.teamId = teamId;
            this.isPlayerTeam = isPlayerTeam;
            this.isEnemy = isEnemy;
            this.selected = selected;
            this.fogVisible = fogVisible;
            this.ready = ready;
            this.unitX = unitX;
            this.unitY = unitY;
            this.worldCoords = worldCoords != null ? worldCoords.clone() : new float[0];
        }

        public int getNodeCount() {
            return worldCoords.length / 2;
        }

        public float getNodeX(int index) {
            return worldCoords[index * 2];
        }

        public float getNodeY(int index) {
            return worldCoords[index * 2 + 1];
        }
    }

    private static final class FrameSessionCache {
        final Object engine;
        final boolean multiplayer;
        final boolean eligible;
        final SingleplayerSessionGuard guard;

        FrameSessionCache(Object engine, boolean multiplayer, boolean eligible, SingleplayerSessionGuard guard) {
            this.engine = engine;
            this.multiplayer = multiplayer;
            this.eligible = eligible;
            this.guard = guard;
        }
    }

    private static final ThreadLocal<FrameSessionCache> FRAME_SESSION_CACHE =
            new ThreadLocal<FrameSessionCache>();

    private EngineBridge() {
    }

    public static boolean ensureInitialized(ClassLoader loader) {
        return RwHandles.ensureInitialized(loader);
    }

    /**
     * Caches {@link #isMultiplayer(Object)}, {@link #isInTasEligibleMatch(Object)}, and a reusable
     * {@link SingleplayerSessionGuard} once per render/simulation frame on the current thread.
     * MUST be paired with {@link #endFrameSession()} in a {@code finally} block.
     */
    public static void beginFrameSession(Object engine) {
        if (engine == null || !CoreHandles.isReady()) {
            FRAME_SESSION_CACHE.remove();
            return;
        }
        boolean mp = computeIsMultiplayer(engine);
        boolean eligible = !mp && computeIsInTasEligibleMatch(engine);
        SingleplayerSessionGuard guard = (!mp && eligible) ? new SingleplayerSessionGuard(engine) : null;
        FRAME_SESSION_CACHE.set(new FrameSessionCache(engine, mp, eligible, guard));
    }

    /** Clears the per-frame cached session check at the end of a frame callback. */
    public static void endFrameSession() {
        FRAME_SESSION_CACHE.remove();
    }

    /** Immediately invalidates any cached per-frame session state (e.g. on level load or MP disarm). */
    public static void invalidateFrameSessionCache() {
        FRAME_SESSION_CACHE.remove();
    }

    /**
     * Issues a non-null {@link SingleplayerSessionGuard} ONLY when {@code engine} is non-null,
     * initialized, not multiplayer-locked, passes every RW 1.15 multiplayer/lobby/LAN/relay/spectator/Steam
     * check, and is inside an active TAS-eligible singleplayer match. Fails closed ({@code null})
     * on any null engine, reflection error, or ineligible state.
     */
    public static SingleplayerSessionGuard verifySingleplayerSession(Object engine) {
        if (engine == null || !CoreHandles.isReady() || TasRuntime.isCurrentlyMultiplayerLocked()) {
            return null;
        }
        FrameSessionCache cache = FRAME_SESSION_CACHE.get();
        if (cache != null && cache.engine == engine) {
            return (!cache.multiplayer && cache.eligible) ? cache.guard : null;
        }
        try {
            if (!computeIsMultiplayer(engine) && computeIsInTasEligibleMatch(engine)) {
                return new SingleplayerSessionGuard(engine);
            }
        } catch (Throwable t) {
            // Fail closed on any reflection or runtime error.
            return null;
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // Core Engine, Clock, Camera & Slick2D Accessors
    // -------------------------------------------------------------------------

    public static Object getEngineInstance() {
        if (!CoreHandles.isReady()) {
            return null;
        }
        try {
            return CoreHandles.getEngineInstanceMethod.invoke(null);
        } catch (Throwable t) {
            return null;
        }
    }

    public static Object getEngineFromSlick(Object slickGame) {
        if (slickGame == null || !ensureInitialized(slickGame.getClass().getClassLoader())) {
            return null;
        }
        try {
            return CoreHandles.slickEngineField.get(slickGame);
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean isSlickMenuOverlayActive(Object slickGame) {
        if (slickGame == null || !ensureInitialized(slickGame.getClass().getClassLoader())) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(CoreHandles.slickIsMenuActiveMethod.invoke(slickGame));
        } catch (Throwable t) {
            return false;
        }
    }

    /** Queries Slick2D's live Input state for whether {@code keyCode} is currently held down. */
    public static boolean isSlickKeyDown(Object slickGame, int keyCode) {
        if (slickGame == null || !ensureInitialized(slickGame.getClass().getClassLoader())) {
            return false;
        }
        try {
            Object container = CoreHandles.slickContainerField.get(slickGame);
            if (container == null) {
                return false;
            }
            Object input = CoreHandles.slickGetInputMethod.invoke(container);
            return input != null
                    && Boolean.TRUE.equals(
                            CoreHandles.slickInputIsKeyDownMethod.invoke(input, Integer.valueOf(keyCode)));
        } catch (Throwable t) {
            return false;
        }
    }

    public static void runSingleSimulationTick(Object gameLogic, float fixedDt) {
        if (!CoreHandles.isReady() || gameLogic == null || CoreHandles.simTickHandle == null) {
            return;
        }
        try {
            CoreHandles.simTickHandle.invokeExact(gameLogic, fixedDt);
        } catch (Throwable t) {
            TasLogger.error("Error invoking single simulation tick", t);
        }
    }

    public static int getTick(Object engine) {
        if (!CoreHandles.isReady() || engine == null || CoreHandles.tickGetterHandle == null) {
            return 0;
        }
        try {
            return (int) CoreHandles.tickGetterHandle.invokeExact(engine);
        } catch (Throwable t) {
            return 0;
        }
    }

    public static int getIgtMs(Object engine) {
        if (!CoreHandles.isReady() || engine == null) {
            return 0;
        }
        try {
            return CoreHandles.igtMsField.getInt(engine);
        } catch (Throwable t) {
            return 0;
        }
    }

    public static int getGlobalSeed(Object engine) {
        if (!CoreHandles.isReady() || engine == null) {
            return 0;
        }
        try {
            return CoreHandles.globalSeedField.getInt(engine);
        } catch (Throwable t) {
            return 0;
        }
    }

    public static void setGlobalSeed(Object engine, int seed) {
        if (!CoreHandles.isReady() || engine == null) {
            return;
        }
        try {
            CoreHandles.globalSeedField.setInt(engine, seed);
            Object net = CoreHandles.netEngineField.get(engine);
            if (net != null) {
                Object setup = CoreHandles.netGameSetupField.get(net);
                if (setup != null) {
                    CoreHandles.setupSeedField.setInt(setup, seed);
                }
            }
        } catch (Throwable t) {
            TasLogger.error("Failed to set global RNG seed", t);
        }
    }

    public static boolean isLevelLoaded(Object engine) {
        if (!CoreHandles.isReady() || engine == null) {
            return false;
        }
        try {
            return CoreHandles.levelLoadedField.getBoolean(engine);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isMenuMap(Object engine) {
        if (!CoreHandles.isReady() || engine == null) {
            return true;
        }
        try {
            return CoreHandles.isMenuMapField.getBoolean(engine);
        } catch (Throwable t) {
            return true;
        }
    }

    public static boolean isLoading(Object engine) {
        if (!CoreHandles.isReady() || engine == null) {
            return false;
        }
        try {
            return CoreHandles.isLoadingField.getBoolean(engine);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isModalOpen(Object engine) {
        if (!CoreHandles.isReady() || engine == null) {
            return false;
        }
        try {
            return CoreHandles.isModalOpenField.getBoolean(engine);
        } catch (Throwable t) {
            return false;
        }
    }

    public static void clearModalOpen(Object engine) {
        if (!CoreHandles.isReady() || engine == null) {
            return;
        }
        try {
            CoreHandles.isModalOpenField.setBoolean(engine, false);
            Object mission = CoreHandles.missionEngineField.get(engine);
            if (mission != null) {
                CoreHandles.missionBriefingPendingField.setBoolean(mission, false);
            }
        } catch (Throwable t) {
            TasLogger.error("Failed to clear briefing/modal flag", t);
        }
    }

    public static boolean isVictory(Object engine) {
        if (!CoreHandles.isReady() || engine == null) {
            return false;
        }
        try {
            return CoreHandles.victoryField.getBoolean(engine);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isDefeat(Object engine) {
        if (!CoreHandles.isReady() || engine == null) {
            return false;
        }
        try {
            return CoreHandles.defeatField.getBoolean(engine);
        } catch (Throwable t) {
            return false;
        }
    }

    public static String getMapPath(Object engine) {
        if (!CoreHandles.isReady() || engine == null) {
            return "";
        }
        try {
            Object v = CoreHandles.mapPathField.get(engine);
            return v != null ? v.toString() : "";
        } catch (Throwable t) {
            return "";
        }
    }

    public static float getCameraX(Object engine) {
        if (!CoreHandles.isReady() || engine == null) {
            return 0.0f;
        }
        try {
            return CoreHandles.cameraXField.getFloat(engine);
        } catch (Throwable t) {
            return 0.0f;
        }
    }

    public static float getCameraY(Object engine) {
        if (!CoreHandles.isReady() || engine == null) {
            return 0.0f;
        }
        try {
            return CoreHandles.cameraYField.getFloat(engine);
        } catch (Throwable t) {
            return 0.0f;
        }
    }

    public static float getCameraZoom(Object engine) {
        if (!CoreHandles.isReady() || engine == null) {
            return 1.0f;
        }
        try {
            return CoreHandles.cameraZoomField.getFloat(engine);
        } catch (Throwable t) {
            return 1.0f;
        }
    }

    public static float getCameraSnapX(Object engine) {
        if (!CoreHandles.isReady() || engine == null) {
            return 0.0f;
        }
        try {
            return CoreHandles.cameraSnapXField.getFloat(engine);
        } catch (Throwable t) {
            return 0.0f;
        }
    }

    public static float getCameraSnapY(Object engine) {
        if (!CoreHandles.isReady() || engine == null) {
            return 0.0f;
        }
        try {
            return CoreHandles.cameraSnapYField.getFloat(engine);
        } catch (Throwable t) {
            return 0.0f;
        }
    }

    public static float getCameraEffectiveZoom(Object engine) {
        if (!CoreHandles.isReady() || engine == null) {
            return 1.0f;
        }
        try {
            float z = CoreHandles.cameraEffZoomField.getFloat(engine);
            return z > 0.01f ? z : 1.0f;
        } catch (Throwable t) {
            return 1.0f;
        }
    }

    public static float getCameraPlayViewWidth(Object engine) {
        if (!CoreHandles.isReady() || engine == null) {
            return 0.0f;
        }
        try {
            return CoreHandles.cameraPlayViewWField.getFloat(engine);
        } catch (Throwable t) {
            return 0.0f;
        }
    }

    public static float getCameraPlayViewHeight(Object engine) {
        if (!CoreHandles.isReady() || engine == null) {
            return 0.0f;
        }
        try {
            return CoreHandles.cameraPlayViewHField.getFloat(engine);
        } catch (Throwable t) {
            return 0.0f;
        }
    }

    /**
     * Pure multiplayer/lobby classification helper over RW's core {@code NetworkEngine} flags
     * (backwards-compatible 5-arg overload delegating to the comprehensive 17-arg audit helper).
     */
    public static boolean checkMultiplayerFlags(
            boolean isNetworkGame,
            boolean isServer,
            boolean isDedicated,
            boolean useSinglePlayerRules,
            int activeConnections) {
        return checkMultiplayerFlags(
                isNetworkGame,
                isServer,
                isDedicated,
                useSinglePlayerRules,
                activeConnections,
                0,
                false,
                false,
                false,
                false,
                false,
                false,
                false,
                false,
                false,
                false,
                false);
    }

    /**
     * Comprehensive pure multiplayer/lobby/LAN/relay/dedicated/spectator/mid-game-join/Steam
     * classification helper over every audited RW 1.15 network flag.
     */
    public static boolean checkMultiplayerFlags(
            boolean isNetworkGame,
            boolean isServer,
            boolean isDedicated,
            boolean useSinglePlayerRules,
            int activeConnections,
            int pendingNetworkPackets,
            boolean isRemoteRelayFlag,
            boolean isProxyController,
            boolean hasReceivedServerInfo,
            boolean clientHandshakeSent,
            boolean serverEndedGame,
            boolean hasActiveServerSocketOrLanDiscovery,
            boolean hasAsyncJoinConnector,
            boolean hasRemoteMapStream,
            boolean isEngineMpMatch,
            boolean isSpectatorOrAdminSlot,
            boolean hasSteamLobbyOrSockets) {
        return isNetworkGame
                || isDedicated
                || (isServer && !useSinglePlayerRules)
                || activeConnections > 0
                || pendingNetworkPackets > 0
                || isRemoteRelayFlag
                || isProxyController
                || hasReceivedServerInfo
                || clientHandshakeSent
                || serverEndedGame
                || hasActiveServerSocketOrLanDiscovery
                || hasAsyncJoinConnector
                || hasRemoteMapStream
                || isEngineMpMatch
                || isSpectatorOrAdminSlot
                || hasSteamLobbyOrSockets;
    }

    /**
     * Returns {@code true} whenever Rusted Warfare has any multiplayer match, multiplayer lobby,
     * host server, LAN discovery socket, relay/proxy state, spectator/admin slot, mid-game join
     * connector, remote map stream, Steam P2P lobby/socket, or active remote connection.
     * Fails closed ({@code true}) if network state cannot be read safely on a non-null initialized engine.
     */
    public static boolean isMultiplayer(Object engine) {
        if (engine == null || !CoreHandles.isReady()) {
            return false;
        }
        FrameSessionCache cache = FRAME_SESSION_CACHE.get();
        if (cache != null && cache.engine == engine) {
            return cache.multiplayer;
        }
        return computeIsMultiplayer(engine);
    }

    private static boolean computeIsMultiplayer(Object engine) {
        if (engine == null || !CoreHandles.isReady()) {
            return false;
        }
        try {
            boolean hasSteamInvite = false;
            Object inviteObj = CoreHandles.steamInviteLobbyField.get(engine);
            if (inviteObj instanceof String && !((String) inviteObj).isEmpty()) {
                hasSteamInvite = true;
            }
            boolean hasSteamLobbyOrSockets = hasSteamInvite || hasActiveSteamLobbyOrSockets();
            boolean hasEngineRemoteMapStream = CoreHandles.remoteMapStreamField.get(engine) != null;
            boolean isEngineMpMatch = Boolean.TRUE.equals(CoreHandles.engineIsMpMatchMethod.invoke(engine));

            Object net = CoreHandles.netEngineField.get(engine);
            if (net == null) {
                return checkMultiplayerFlags(
                        false,
                        false,
                        false,
                        false,
                        0,
                        0,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        hasEngineRemoteMapStream,
                        isEngineMpMatch,
                        false,
                        hasSteamLobbyOrSockets);
            }

            boolean isNetworkGame = CoreHandles.netIsMultiplayerField.getBoolean(net);
            boolean isServer = CoreHandles.netIsServerField.getBoolean(net);
            boolean isDedicated = CoreHandles.netIsDedicatedField.getBoolean(net);
            boolean useSpRules = CoreHandles.netUseSpRulesField.getBoolean(net);

            int activeConnections = 0;
            Object connObj = CoreHandles.netConnectionsField.get(net);
            if (connObj instanceof Collection) {
                activeConnections = ((Collection<?>) connObj).size();
            }
            int pendingNetworkPackets = 0;
            Object pktObj = CoreHandles.netPendingPacketsField.get(net);
            if (pktObj instanceof Collection) {
                pendingNetworkPackets = ((Collection<?>) pktObj).size();
            }

            boolean isRemoteRelayFlag = CoreHandles.netIsRemoteRelayFlagField.getBoolean(net);
            boolean isProxyController = CoreHandles.netIsProxyControllerField.getBoolean(net);
            boolean hasReceivedServerInfo = CoreHandles.netHasServerInfoField.getBoolean(net);
            boolean clientHandshakeSent = CoreHandles.netClientHandshakeSentField.getBoolean(net);
            boolean serverEndedGame = CoreHandles.netServerEndedGameField.getBoolean(net);
            boolean hasServerOrLanRunner = CoreHandles.netTcpServerRunnerField.get(net) != null
                    || CoreHandles.netUdpServerRunnerField.get(net) != null
                    || CoreHandles.netLanDiscoveryRunnerField.get(net) != null;
            boolean hasAsyncJoinConnector = CoreHandles.netAsyncJoinConnectorField.get(net) != null;
            boolean hasRemoteMapStream = hasEngineRemoteMapStream
                    || CoreHandles.netRemoteMapStreamField.get(net) != null;

            Object playerTeam = CoreHandles.playerTeamField.get(engine);
            Object netLocalTeam = CoreHandles.netLocalTeamField.get(net);
            Object spectatorTeam = CoreHandles.netSpectatorTeamField.get(net);
            Object adminTeam = CoreHandles.netAdminTeamField.get(net);
            boolean isAdminSlot = adminTeam != null && (playerTeam == adminTeam || netLocalTeam == adminTeam);
            boolean isSpectatorSlot = !useSpRules
                    && spectatorTeam != null
                    && (playerTeam == spectatorTeam || netLocalTeam == spectatorTeam);
            boolean isSpectatorOrAdminSlot = isAdminSlot || isSpectatorSlot;

            return checkMultiplayerFlags(
                    isNetworkGame,
                    isServer,
                    isDedicated,
                    useSpRules,
                    activeConnections,
                    pendingNetworkPackets,
                    isRemoteRelayFlag,
                    isProxyController,
                    hasReceivedServerInfo,
                    clientHandshakeSent,
                    serverEndedGame,
                    hasServerOrLanRunner,
                    hasAsyncJoinConnector,
                    hasRemoteMapStream,
                    isEngineMpMatch,
                    isSpectatorOrAdminSlot,
                    hasSteamLobbyOrSockets);
        } catch (Throwable t) {
            // Fail closed: never allow TAS hooks/IPC if multiplayer detection fails.
            return true;
        }
    }

    private static boolean hasActiveSteamLobbyOrSockets() throws Throwable {
        if (CoreHandles.steamEngineInstanceField == null || CoreHandles.steamEngineJavaClass == null) {
            return false;
        }
        Object steamInst = CoreHandles.steamEngineInstanceField.get(null);
        if (steamInst == null || !CoreHandles.steamEngineJavaClass.isInstance(steamInst)) {
            return false;
        }
        if (CoreHandles.steamActiveLobbyField != null && CoreHandles.steamActiveLobbyField.get(steamInst) != null) {
            return true;
        }
        if (CoreHandles.steamJoiningLobbyField != null && CoreHandles.steamJoiningLobbyField.get(steamInst) != null) {
            return true;
        }
        if (CoreHandles.steamActiveSocketsField != null) {
            Object socketsObj = CoreHandles.steamActiveSocketsField.get(steamInst);
            if (socketsObj instanceof Map && !((Map<?, ?>) socketsObj).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    public static boolean isReplayActive(Object replayEngine) {
        if (replayEngine == null || !CoreHandles.isReady()) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(CoreHandles.replayIsActiveMethod.invoke(replayEngine));
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isReplayPlaying(Object engine) {
        if (engine == null || !CoreHandles.isReady()) {
            return false;
        }
        try {
            Object replay = CoreHandles.replayEngineField.get(engine);
            return replay != null && Boolean.TRUE.equals(CoreHandles.replayIsPlayingMethod.invoke(replay));
        } catch (Throwable t) {
            return false;
        }
    }

    public static long getReplayChecksum(Object engine) {
        if (engine == null || !CoreHandles.isReady()) {
            return 0L;
        }
        try {
            Object replay = CoreHandles.replayEngineField.get(engine);
            if (replay == null) {
                return 0L;
            }
            return ((Long) CoreHandles.replayChecksumMethod.invoke(replay)).longValue();
        } catch (Throwable t) {
            return 0L;
        }
    }

    public static float getLockstepDt(Object engine) {
        if (engine == null || !CoreHandles.isReady()) {
            return 1.0f;
        }
        try {
            Object net = CoreHandles.netEngineField.get(engine);
            if (net != null) {
                float stepRate = ((Float) CoreHandles.netStepRateMethod.invoke(net)).floatValue();
                if (stepRate >= 0.1f) {
                    return stepRate;
                }
            }
        } catch (Throwable ignored) {
            // Fall back to default fixed timestep 1.0f.
        }
        return 1.0f;
    }

    /** Enforces fixed-step invariants on the engine before ticking in TAS mode. */
    public static void enforceFixedStepInvariants(Object engine, float fixedDt) {
        if (engine == null || !CoreHandles.isReady()) {
            return;
        }
        try {
            CoreHandles.speedScaleField.setFloat(engine, 1.0f);
            CoreHandles.tickScaleField.setFloat(engine, 1.0f);
            CoreHandles.stepAccumField.setFloat(engine, 0.0f);
            Object net = CoreHandles.netEngineField.get(engine);
            if (net != null) {
                float current = ((Float) CoreHandles.netStepRateMethod.invoke(net)).floatValue();
                if (current != fixedDt) {
                    CoreHandles.netSetStepRateMethod.invoke(net, Float.valueOf(fixedDt), "rwtas");
                }
            }
        } catch (Throwable t) {
            TasLogger.error("Failed to enforce fixed-step invariants", t);
        }
    }

    /** Resets GameLogic's lastTickDelta field on level load so tick-0 state matches fresh JVM launches. */
    public static void resetLastTickDelta(Object engine, float fixedDt) {
        if (!CoreHandles.isReady() || engine == null || CoreHandles.lastTickDeltaField == null) {
            return;
        }
        try {
            CoreHandles.lastTickDeltaField.setFloat(engine, fixedDt);
        } catch (Throwable t) {
            TasLogger.error("Failed to reset lastTickDelta", t);
        }
    }

    /** Returns the local player's team slot ID (typically 0 in Campaign). */
    public static int getPlayerTeamId(Object engine) {
        if (!CoreHandles.isReady() || engine == null) {
            return 0;
        }
        try {
            Object team = CoreHandles.playerTeamField.get(engine);
            return team != null ? CoreHandles.teamIdField.getInt(team) : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    public static int getCorpseCounter(Object engine) {
        if (!CoreHandles.isReady() || engine == null) {
            return 0;
        }
        try {
            return CoreHandles.corpseCounterField.getInt(engine);
        } catch (Throwable t) {
            return 0;
        }
    }

    /** True when the engine is actively inside a real singleplayer match (not menu map, not MP, not replay playback). */
    public static boolean isInTasEligibleMatch(Object engine) {
        if (engine == null || !CoreHandles.isReady()) {
            return false;
        }
        FrameSessionCache cache = FRAME_SESSION_CACHE.get();
        if (cache != null && cache.engine == engine) {
            return cache.eligible;
        }
        return !computeIsMultiplayer(engine) && computeIsInTasEligibleMatch(engine);
    }

    private static boolean computeIsInTasEligibleMatch(Object engine) {
        try {
            if (CoreHandles.netEngineField.get(engine) == null) {
                return false;
            }
        } catch (Throwable t) {
            return false;
        }
        String map = getMapPath(engine);
        if (map != null && map.startsWith("maps/menu_background/")) {
            return false;
        }
        return isLevelLoaded(engine)
                && !isMenuMap(engine)
                && !isLoading(engine)
                && !isReplayPlaying(engine);
    }

    /**
     * Checks the live RW engine's version string and game code once and records them into {@link HookHealth},
     * emitting a loud warning banner if they do not match Steam RW v1.15 (gameCode 176).
     */
    public static void checkAndRecordEngineVersion(Object engine, HookHealth health) {
        if (engine == null || health == null || !CoreHandles.isReady() || health.isVersionChecked()) {
            return;
        }
        String version = CommandBridge.getDetectedRwVersionString(engine);
        int gameCode = CommandBridge.getDetectedGameCode(engine);
        health.recordDetectedEngineVersion(version, gameCode);
        if (health.hasWarnings()) {
            health.logLoudWarningIfUnhealthy();
        }
    }

    /**
     * Queues a singleplayer map launch via RW's libRocket {@code ScriptEngine} main script queue.
     *
     * @return {@code true} if the launch task was queued; {@code false} if ScriptEngine is not ready yet.
     */
    public static boolean tryAutoLoadMap(final String mapPath) {
        if (!CoreHandles.isReady() || mapPath == null || mapPath.isEmpty()) {
            return false;
        }
        try {
            Object scriptEngine = CoreHandles.scriptEngineGetInstanceMethod.invoke(null);
            if (scriptEngine == null) {
                return false;
            }
            final Object root = CoreHandles.scriptEngineGetRootNoCheckMethod.invoke(scriptEngine);
            if (root == null) {
                return false;
            }
            Runnable launchTask = new Runnable() {
                @Override
                public void run() {
                    try {
                        TasLogger.info("Auto-loading map via ScriptEngine Root.startNew: " + mapPath);
                        CoreHandles.scriptRootStartNewMethod.invoke(root, mapPath);
                    } catch (Throwable t) {
                        TasLogger.error("Failed to execute Root.startNew for map: " + mapPath, t);
                    }
                }
            };
            CoreHandles.scriptEngineAddRunnableMethod.invoke(scriptEngine, launchTask);
            return true;
        } catch (Throwable t) {
            TasLogger.error("Failed to queue autoLoadMap via ScriptEngine", t);
            return false;
        }
    }

    // -------------------------------------------------------------------------
    // Delegations to Cohesive Bridge Collaborators
    // -------------------------------------------------------------------------

    public static void enforceSynchronousPathfinding(Object engine) {
        PathSidecarBridge.enforceSynchronousPathfinding(engine);
    }

    public static void resetPathRequestIdCounter() {
        PathSidecarBridge.resetPathRequestIdCounter();
    }

    public static void clearAllTeamSlots() {
        TeamAiSidecarBridge.clearAllTeamSlots();
    }

    /**
     * Synchronizes every live team's cached unit-cap ({@code TeamStats.unitCap}) with the engine's
     * configured unit cap immediately after level load so Tick-0 multi-unit queues match RW's
     * {@code GameSaver}/{@code ReplayEngine} behavior instead of hitting the uninitialized cap of 5.
     */
    public static void syncTeamUnitCaps() {
        TeamAiSidecarBridge.syncTeamUnitCaps();
    }

    public static void syncUnlockedAiDifficulty(Object engine) {
        TeamAiSidecarBridge.syncUnlockedAiDifficulty(engine);
    }

    public static void syncUnlockedAiDifficulty(Object engine, int defaultDifficulty) {
        TeamAiSidecarBridge.syncUnlockedAiDifficulty(engine, defaultDifficulty);
    }

    public static void canonicalizeAiUnitMixList(List<?> list) {
        TeamAiSidecarBridge.canonicalizeAiUnitMixList(list);
    }

    public static byte[] captureInMemorySaveBytes(Object engine) {
        return SidecarBridge.captureInMemorySaveBytes(verifySingleplayerSession(engine), engine, false);
    }

    public static byte[] captureInMemorySaveBytes(Object engine, boolean canonicalizeCamera) {
        return SidecarBridge.captureInMemorySaveBytes(
                verifySingleplayerSession(engine), engine, canonicalizeCamera);
    }

    public static boolean loadInMemorySaveBytes(Object engine, byte[] saveBytes) {
        return SidecarBridge.loadInMemorySaveBytes(verifySingleplayerSession(engine), engine, saveBytes);
    }

    public static SavestateSidecar captureSidecar(Object engine, TasRng rng) {
        return SidecarBridge.captureSidecar(verifySingleplayerSession(engine), engine, rng);
    }

    public static boolean restoreSidecar(Object engine, SavestateSidecar sidecar, TasRng rng) {
        return SidecarBridge.restoreSidecar(verifySingleplayerSession(engine), engine, sidecar, rng);
    }

    public static String capturePlainTextSave(Object engine) {
        return SidecarBridge.capturePlainTextSave(verifySingleplayerSession(engine), engine);
    }

    public static int getStagedCommandCount(Object engine) {
        return CommandBridge.getStagedCommandCount(verifySingleplayerSession(engine), engine);
    }

    public static List<Object> getPendingCommandList(Object engine) {
        return CommandBridge.getPendingCommandList(verifySingleplayerSession(engine), engine);
    }

    public static boolean isPlayerCommand(Object engine, Object rwCommand) {
        return CommandBridge.isPlayerCommand(verifySingleplayerSession(engine), engine, rwCommand);
    }

    public static TasCommand captureEngineCommand(Object rwCommand, int tick, int seq, UnitTracker tracker) {
        return CommandBridge.captureEngineCommand(
                verifySingleplayerSession(getEngineInstance()), rwCommand, tick, seq, tracker);
    }

    public static Object buildEngineCommand(Object engine, TasCommand cmd) {
        return CommandBridge.buildEngineCommand(verifySingleplayerSession(engine), engine, cmd);
    }

    public static boolean enqueuePlayerCommand(Object engine, TasCommand cmd) {
        return CommandBridge.enqueuePlayerCommand(verifySingleplayerSession(engine), engine, cmd);
    }

    public static List<UnitTracker.LiveUnitInfo> listLiveUnits(Object engine) {
        return CommandBridge.listLiveUnits(verifySingleplayerSession(engine), engine);
    }

    public static List<String> listAvailableActionIds(Object engine, long unitId) {
        return CommandBridge.listAvailableActionIds(verifySingleplayerSession(engine), engine, unitId);
    }

    public static String getRwVersionString(Object engine) {
        return CommandBridge.getRwVersionString(engine);
    }

    public static String getGameModeName(Object engine) {
        return CommandBridge.getGameModeName(engine);
    }

    public static int getSettingsAiDifficulty(Object engine) {
        return CommandBridge.getSettingsAiDifficulty(engine);
    }

    /** Updates {@code SettingsEngine.aiDifficulty} (and {@code GameSetup} if present) strictly in RAM. */
    public static void setSettingsAiDifficulty(Object engine, int difficulty) {
        if (engine == null || !CoreHandles.isReady()) {
            return;
        }
        try {
            Object settings = CoreHandles.settingsField.get(engine);
            if (settings != null) {
                CoreHandles.settingsAiDifficultyField.setInt(settings, difficulty);
            }
            Object net = CoreHandles.netEngineField.get(engine);
            if (net != null) {
                Object setup = CoreHandles.netGameSetupField.get(net);
                if (setup != null) {
                    CoreHandles.setupAiDifficultyField.setInt(setup, difficulty);
                }
            }
        } catch (Throwable t) {
            TasLogger.warn("Failed to set aiDifficulty in memory: " + t);
        }
    }

    /** Updates {@code SettingsEngine.aiDifficulty} directly in RAM during {@code loadFromFileSystem}. */
    public static void setAiDifficultyOnSettings(Object settingsEngine, int difficulty) {
        if (settingsEngine == null || !ensureInitialized(settingsEngine.getClass().getClassLoader())) {
            return;
        }
        try {
            CoreHandles.settingsAiDifficultyField.setInt(settingsEngine, difficulty);
            TasLogger.info("Applied aiDifficulty=" + difficulty + " in memory on SettingsEngine.");
        } catch (Throwable t) {
            TasLogger.warn("Failed to apply aiDifficulty override on SettingsEngine: " + t);
        }
    }

    /**
     * Forces windowed display and disables VSync, mouse capture, and heavy visual shaders
     * strictly in memory on {@code SettingsEngine} for silent background workers
     * (never persisted when {@code suppressSettingsSave=true}).
     */
    public static void forceWindowedOnSettings(Object settingsEngine) {
        if (settingsEngine == null || !ensureInitialized(settingsEngine.getClass().getClassLoader())) {
            return;
        }
        try {
            CoreHandles.settingsSlickFullScreenField.setBoolean(settingsEngine, false);
            CoreHandles.settingsSlickBorderlessField.setBoolean(settingsEngine, false);
            CoreHandles.settingsEnableMouseCaptureField.setBoolean(settingsEngine, false);
            CoreHandles.settingsRenderVsyncField.setBoolean(settingsEngine, false);
            CoreHandles.settingsRenderSmoothDeltaField.setBoolean(settingsEngine, false);
            CoreHandles.settingsShaderEffectsField.setBoolean(settingsEngine, false);
            CoreHandles.settingsTeamShadersField.setBoolean(settingsEngine, false);
            CoreHandles.settingsRenderExtraShadowsField.setBoolean(settingsEngine, false);
            CoreHandles.settingsRenderFancyWaterField.setBoolean(settingsEngine, false);
            CoreHandles.settingsRenderCloudsField.setBoolean(settingsEngine, false);
            CoreHandles.settingsSoftFogFadingField.setBoolean(settingsEngine, false);
            CoreHandles.settingsRenderAntiAliasField.setBoolean(settingsEngine, false);
            CoreHandles.settingsHighGraphicsField.setBoolean(settingsEngine, false);
            TasLogger.info("Forced windowed mode and disabled VSync/heavy visual shaders in memory for silent worker.");
        } catch (Throwable t) {
            TasLogger.warn("Failed to apply forceWindowed override on SettingsEngine: " + t);
        }
    }

    public static List<MovieHeader.ModEntry> getEnabledMods(Object engine) {
        return CommandBridge.getEnabledMods(engine);
    }

    /** Fast O(1) count of currently live units in the match without allocating {@code LiveUnitInfo} snapshots. */
    public static int getLiveUnitCount(Object engine) {
        return CommandBridge.getLiveUnitCount(verifySingleplayerSession(engine), engine);
    }

    public static String computeMapResourceSha256(Object engine) {
        return CommandBridge.computeMapResourceSha256(engine);
    }

    public static Object createReplayOutputStream(DataOutputStream dataOut) throws IOException {
        return ReplayBridge.createReplayOutputStream(dataOut);
    }

    public static int writeReplayHeaderAndTickZeroSave(Object outStream, Object engine, int aiDifficulty)
            throws IOException {
        return ReplayBridge.writeReplayHeaderAndTickZeroSave(outStream, engine, aiDifficulty);
    }

    public static void writeReplayCommandBlock(Object outStream, int tick, Object rwCommand) throws IOException {
        ReplayBridge.writeReplayCommandBlock(outStream, tick, rwCommand);
    }

    public static void writeReplayChecksumBlock(Object outStream, int tick, long checksum) throws IOException {
        ReplayBridge.writeReplayChecksumBlock(outStream, tick, checksum);
    }

    public static void writeReplayWaitBlock(Object outStream, int targetTick) throws IOException {
        ReplayBridge.writeReplayWaitBlock(outStream, targetTick);
    }

    public static void writeReplayEndAndMetaData(
            Object outStream,
            int endTick,
            int endIgtMs,
            int commandCount,
            int resyncCount) throws IOException {
        ReplayBridge.writeReplayEndAndMetaData(outStream, endTick, endIgtMs, commandCount, resyncCount);
    }

    public static int getReplayDesyncCount(Object engine) {
        return ReplayBridge.getReplayDesyncCount(engine);
    }

    public static boolean isReplayHasGameSetup(Object engine) {
        return ReplayBridge.isReplayHasGameSetup(engine);
    }

    public static ReplayImporter.ParsedReplay parseReplayFile(
            File replayFile,
            Integer filterTeamOverride,
            boolean includeAllTeams,
            boolean includeSystemCommands) throws IOException {
        return ReplayBridge.parseReplayFile(
                replayFile, filterTeamOverride, includeAllTeams, includeSystemCommands);
    }

    public static List<TacticalUnitRing> captureTacticalRingUnits(Object engine) {
        return TelemetryBridge.captureTacticalRingUnits(verifySingleplayerSession(engine), engine);
    }

    public static List<UnitAstarPath> captureUnitAstarPaths(Object engine) {
        return IntelTelemetryBridge.captureUnitAstarPaths(verifySingleplayerSession(engine), engine);
    }

    public static List<UnitTrailBuffer.UnitSample> captureUnitTrailSamples(Object engine) {
        return TelemetryBridge.captureUnitTrailSamples(verifySingleplayerSession(engine), engine);
    }

    public static Set<Long> getSelectedUnitIds(Object engine) {
        return TelemetryBridge.getSelectedUnitIds(verifySingleplayerSession(engine), engine);
    }

    public static void captureSupportedActionsByUnitType(Object engine, Map<String, Set<String>> cache) {
        TelemetryBridge.captureSupportedActionsByUnitType(verifySingleplayerSession(engine), engine, cache);
    }

    public static List<Map<String, Object>> captureUnitTelemetry(
            Object engine,
            UnitTracker tracker,
            Integer teamFilter,
            boolean selectedOnly,
            int limit) {
        return TelemetryBridge.captureUnitTelemetry(
                verifySingleplayerSession(engine), engine, tracker, teamFilter, selectedOnly, false, false, limit);
    }

    public static List<Map<String, Object>> captureUnitTelemetry(
            Object engine,
            UnitTracker tracker,
            Integer teamFilter,
            boolean selectedOnly,
            boolean excludeTrees,
            int limit) {
        return TelemetryBridge.captureUnitTelemetry(
                verifySingleplayerSession(engine),
                engine,
                tracker,
                teamFilter,
                selectedOnly,
                excludeTrees,
                false,
                limit);
    }

    public static List<Map<String, Object>> captureUnitTelemetry(
            Object engine,
            UnitTracker tracker,
            Integer teamFilter,
            boolean selectedOnly,
            boolean excludeTrees,
            boolean includeDetails,
            int limit) {
        return TelemetryBridge.captureUnitTelemetry(
                verifySingleplayerSession(engine),
                engine,
                tracker,
                teamFilter,
                selectedOnly,
                excludeTrees,
                includeDetails,
                limit);
    }

    public static List<Map<String, Object>> captureTeamTelemetry(Object engine) {
        return TelemetryBridge.captureTeamTelemetry(verifySingleplayerSession(engine), engine);
    }

    public static Map<String, Object> captureMapTelemetry(Object engine, int maxGridDim) {
        return TelemetryBridge.captureMapTelemetry(verifySingleplayerSession(engine), engine, maxGridDim, false);
    }

    public static Map<String, Object> captureMapTelemetry(Object engine, int maxGridDim, boolean includeIntel) {
        return TelemetryBridge.captureMapTelemetry(
                verifySingleplayerSession(engine), engine, maxGridDim, includeIntel);
    }

    public static List<Map<String, Object>> captureAiTelemetry(Object engine, Integer teamFilter) {
        return IntelTelemetryBridge.captureAiTelemetry(verifySingleplayerSession(engine), engine, teamFilter);
    }

    public static List<Map<String, Object>> captureProjectileTelemetry(
            Object engine, Integer teamFilter, int limit) {
        return IntelTelemetryBridge.captureProjectileTelemetry(
                verifySingleplayerSession(engine), engine, teamFilter, limit);
    }

    public static Map<String, Object> captureTriggerTelemetry(Object engine) {
        return IntelTelemetryBridge.captureTriggerTelemetry(verifySingleplayerSession(engine), engine);
    }

    public static Map<String, Object> captureActionCatalog(
            Object engine, Long unitIdFilter, String unitTypeFilter, Integer teamFilter) {
        return IntelTelemetryBridge.captureActionCatalog(
                verifySingleplayerSession(engine), engine, unitIdFilter, unitTypeFilter, teamFilter);
    }
}
