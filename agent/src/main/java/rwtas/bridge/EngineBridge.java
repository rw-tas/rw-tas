package rwtas.bridge;

import rwtas.core.HookHealth;
import rwtas.core.TasLogger;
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
 * Public façade over package-internal reflection bridges to Rusted Warfare 1.15 engine state.
 * Uses ONLY symbolic constants from {@link Rw115Mappings} (via {@link RwHandles}).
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

    private EngineBridge() {
    }

    public static boolean ensureInitialized(ClassLoader loader) {
        return RwHandles.ensureInitialized(loader);
    }

    // -------------------------------------------------------------------------
    // Core Engine, Clock, Camera & Slick2D Accessors
    // -------------------------------------------------------------------------

    public static Object getEngineInstance() {
        if (!RwHandles.initialized) {
            return null;
        }
        try {
            return RwHandles.getEngineInstanceMethod.invoke(null);
        } catch (Throwable t) {
            return null;
        }
    }

    public static Object getEngineFromSlick(Object slickGame) {
        if (!ensureInitialized(slickGame.getClass().getClassLoader())) {
            return null;
        }
        try {
            return RwHandles.slickEngineField.get(slickGame);
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean isSlickMenuOverlayActive(Object slickGame) {
        if (!ensureInitialized(slickGame.getClass().getClassLoader())) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(RwHandles.slickIsMenuActiveMethod.invoke(slickGame));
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
            Object container = RwHandles.slickContainerField.get(slickGame);
            if (container == null) {
                return false;
            }
            Object input = RwHandles.slickGetInputMethod.invoke(container);
            return input != null
                    && Boolean.TRUE.equals(RwHandles.slickInputIsKeyDownMethod.invoke(input, Integer.valueOf(keyCode)));
        } catch (Throwable t) {
            return false;
        }
    }

    public static void runSingleSimulationTick(Object gameLogic, float fixedDt) {
        try {
            RwHandles.simTickMethod.invoke(gameLogic, fixedDt);
        } catch (Throwable t) {
            TasLogger.error("Error invoking single simulation tick", t);
        }
    }

    public static int getTick(Object engine) {
        try {
            return RwHandles.tickField.getInt(engine);
        } catch (Throwable t) {
            return 0;
        }
    }

    public static int getIgtMs(Object engine) {
        try {
            return RwHandles.igtMsField.getInt(engine);
        } catch (Throwable t) {
            return 0;
        }
    }

    public static int getGlobalSeed(Object engine) {
        try {
            return RwHandles.globalSeedField.getInt(engine);
        } catch (Throwable t) {
            return 0;
        }
    }

    public static void setGlobalSeed(Object engine, int seed) {
        try {
            RwHandles.globalSeedField.setInt(engine, seed);
            Object net = RwHandles.netEngineField.get(engine);
            if (net != null) {
                Object setup = RwHandles.netGameSetupField.get(net);
                if (setup != null) {
                    RwHandles.setupSeedField.setInt(setup, seed);
                }
            }
        } catch (Throwable t) {
            TasLogger.error("Failed to set global RNG seed", t);
        }
    }

    public static boolean isLevelLoaded(Object engine) {
        try {
            return RwHandles.levelLoadedField.getBoolean(engine);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isMenuMap(Object engine) {
        try {
            return RwHandles.isMenuMapField.getBoolean(engine);
        } catch (Throwable t) {
            return true;
        }
    }

    public static boolean isLoading(Object engine) {
        try {
            return RwHandles.isLoadingField.getBoolean(engine);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isModalOpen(Object engine) {
        try {
            return RwHandles.isModalOpenField.getBoolean(engine);
        } catch (Throwable t) {
            return false;
        }
    }

    public static void clearModalOpen(Object engine) {
        try {
            RwHandles.isModalOpenField.setBoolean(engine, false);
            Object mission = RwHandles.missionEngineField.get(engine);
            if (mission != null) {
                RwHandles.missionBriefingPendingField.setBoolean(mission, false);
            }
        } catch (Throwable t) {
            TasLogger.error("Failed to clear briefing/modal flag", t);
        }
    }

    public static boolean isVictory(Object engine) {
        try {
            return RwHandles.victoryField.getBoolean(engine);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isDefeat(Object engine) {
        try {
            return RwHandles.defeatField.getBoolean(engine);
        } catch (Throwable t) {
            return false;
        }
    }

    public static String getMapPath(Object engine) {
        try {
            Object v = RwHandles.mapPathField.get(engine);
            return v != null ? v.toString() : "";
        } catch (Throwable t) {
            return "";
        }
    }

    public static float getCameraX(Object engine) {
        try {
            return RwHandles.cameraXField.getFloat(engine);
        } catch (Throwable t) {
            return 0.0f;
        }
    }

    public static float getCameraY(Object engine) {
        try {
            return RwHandles.cameraYField.getFloat(engine);
        } catch (Throwable t) {
            return 0.0f;
        }
    }

    public static float getCameraZoom(Object engine) {
        try {
            return RwHandles.cameraZoomField.getFloat(engine);
        } catch (Throwable t) {
            return 1.0f;
        }
    }

    public static float getCameraSnapX(Object engine) {
        try {
            return RwHandles.cameraSnapXField.getFloat(engine);
        } catch (Throwable t) {
            return 0.0f;
        }
    }

    public static float getCameraSnapY(Object engine) {
        try {
            return RwHandles.cameraSnapYField.getFloat(engine);
        } catch (Throwable t) {
            return 0.0f;
        }
    }

    public static float getCameraEffectiveZoom(Object engine) {
        try {
            float z = RwHandles.cameraEffZoomField.getFloat(engine);
            return z > 0.01f ? z : 1.0f;
        } catch (Throwable t) {
            return 1.0f;
        }
    }

    public static float getCameraPlayViewWidth(Object engine) {
        try {
            return RwHandles.cameraPlayViewWField.getFloat(engine);
        } catch (Throwable t) {
            return 0.0f;
        }
    }

    public static float getCameraPlayViewHeight(Object engine) {
        try {
            return RwHandles.cameraPlayViewHField.getFloat(engine);
        } catch (Throwable t) {
            return 0.0f;
        }
    }

    /**
     * Pure multiplayer/lobby classification helper over RW's {@code NetworkEngine} flags:
     * <ul>
     *   <li>{@code isNetworkGame} ({@code bX.B}) is true in any multiplayer match or lobby.</li>
     *   <li>{@code isDedicated} ({@code bX.D}) is true for dedicated/relay host sessions.</li>
     *   <li>{@code isServer && !useSinglePlayerRules} ({@code bX.C && !bX.F}) catches real MP host
     *       lobbies while still allowing offline singleplayer Skirmish (which sets {@code F = true}).</li>
     *   <li>{@code activeConnections > 0} ({@code !bX.aM.isEmpty()}) catches any connected remote peer.</li>
     * </ul>
     */
    public static boolean checkMultiplayerFlags(
            boolean isNetworkGame,
            boolean isServer,
            boolean isDedicated,
            boolean useSinglePlayerRules,
            int activeConnections) {
        return isNetworkGame
                || isDedicated
                || (isServer && !useSinglePlayerRules)
                || activeConnections > 0;
    }

    /**
     * Returns {@code true} whenever Rusted Warfare has any multiplayer match, multiplayer lobby,
     * host server, or active remote connection. Fails closed ({@code true}) if network state
     * cannot be read safely on a non-null initialized engine.
     */
    public static boolean isMultiplayer(Object engine) {
        if (engine == null || !RwHandles.initialized) {
            return false;
        }
        try {
            Object net = RwHandles.netEngineField.get(engine);
            if (net == null) {
                return false;
            }
            boolean isNetworkGame = RwHandles.netIsMultiplayerField.getBoolean(net);
            boolean isServer = RwHandles.netIsServerField.getBoolean(net);
            boolean isDedicated = RwHandles.netIsDedicatedField.getBoolean(net);
            boolean useSpRules = RwHandles.netUseSpRulesField.getBoolean(net);
            int activeConnections = 0;
            Object connObj = RwHandles.netConnectionsField.get(net);
            if (connObj instanceof Collection) {
                activeConnections = ((Collection<?>) connObj).size();
            }
            return checkMultiplayerFlags(isNetworkGame, isServer, isDedicated, useSpRules, activeConnections);
        } catch (Throwable t) {
            // Fail closed: never allow TAS hooks/IPC if multiplayer detection fails.
            return true;
        }
    }

    public static boolean isReplayActive(Object replayEngine) {
        if (replayEngine == null || !RwHandles.initialized) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(RwHandles.replayIsActiveMethod.invoke(replayEngine));
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isReplayPlaying(Object engine) {
        try {
            Object replay = RwHandles.replayEngineField.get(engine);
            return replay != null && Boolean.TRUE.equals(RwHandles.replayIsPlayingMethod.invoke(replay));
        } catch (Throwable t) {
            return false;
        }
    }

    public static long getReplayChecksum(Object engine) {
        try {
            Object replay = RwHandles.replayEngineField.get(engine);
            if (replay == null) {
                return 0L;
            }
            return ((Long) RwHandles.replayChecksumMethod.invoke(replay)).longValue();
        } catch (Throwable t) {
            return 0L;
        }
    }

    public static float getLockstepDt(Object engine) {
        try {
            Object net = RwHandles.netEngineField.get(engine);
            if (net != null) {
                float stepRate = ((Float) RwHandles.netStepRateMethod.invoke(net)).floatValue();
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
        try {
            RwHandles.speedScaleField.setFloat(engine, 1.0f);
            RwHandles.tickScaleField.setFloat(engine, 1.0f);
            RwHandles.stepAccumField.setFloat(engine, 0.0f);
            Object net = RwHandles.netEngineField.get(engine);
            if (net != null) {
                float current = ((Float) RwHandles.netStepRateMethod.invoke(net)).floatValue();
                if (current != fixedDt) {
                    RwHandles.netSetStepRateMethod.invoke(net, fixedDt, "rwtas");
                }
            }
        } catch (Throwable t) {
            TasLogger.error("Failed to enforce fixed-step invariants", t);
        }
    }

    /** Resets GameLogic's lastTickDelta field on level load so tick-0 state matches fresh JVM launches. */
    public static void resetLastTickDelta(Object engine, float fixedDt) {
        if (!RwHandles.initialized || engine == null || RwHandles.lastTickDeltaField == null) {
            return;
        }
        try {
            RwHandles.lastTickDeltaField.setFloat(engine, fixedDt);
        } catch (Throwable t) {
            TasLogger.error("Failed to reset lastTickDelta", t);
        }
    }

    /** Returns the local player's team slot ID (typically 0 in Campaign). */
    public static int getPlayerTeamId(Object engine) {
        if (!RwHandles.initialized || engine == null) {
            return 0;
        }
        try {
            Object team = RwHandles.playerTeamField.get(engine);
            return team != null ? RwHandles.teamIdField.getInt(team) : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    public static int getCorpseCounter(Object engine) {
        try {
            return RwHandles.corpseCounterField.getInt(engine);
        } catch (Throwable t) {
            return 0;
        }
    }

    /** True when the engine is actively inside a real singleplayer match (not menu map, not MP, not replay playback). */
    public static boolean isInTasEligibleMatch(Object engine) {
        if (engine == null || !RwHandles.initialized) {
            return false;
        }
        if (isMultiplayer(engine)) {
            return false;
        }
        try {
            if (RwHandles.netEngineField.get(engine) == null) {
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
        if (engine == null || health == null || !RwHandles.initialized || health.isVersionChecked()) {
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
        if (!RwHandles.initialized || mapPath == null || mapPath.isEmpty()) {
            return false;
        }
        try {
            Object scriptEngine = RwHandles.scriptEngineGetInstanceMethod.invoke(null);
            if (scriptEngine == null) {
                return false;
            }
            final Object root = RwHandles.scriptEngineGetRootNoCheckMethod.invoke(scriptEngine);
            if (root == null) {
                return false;
            }
            Runnable launchTask = new Runnable() {
                @Override
                public void run() {
                    try {
                        TasLogger.info("Auto-loading map via ScriptEngine Root.startNew: " + mapPath);
                        RwHandles.scriptRootStartNewMethod.invoke(root, mapPath);
                    } catch (Throwable t) {
                        TasLogger.error("Failed to execute Root.startNew for map: " + mapPath, t);
                    }
                }
            };
            RwHandles.scriptEngineAddRunnableMethod.invoke(scriptEngine, launchTask);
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
        return SidecarBridge.captureInMemorySaveBytes(engine, false);
    }

    public static byte[] captureInMemorySaveBytes(Object engine, boolean canonicalizeCamera) {
        return SidecarBridge.captureInMemorySaveBytes(engine, canonicalizeCamera);
    }

    public static boolean loadInMemorySaveBytes(Object engine, byte[] saveBytes) {
        return SidecarBridge.loadInMemorySaveBytes(engine, saveBytes);
    }

    public static SavestateSidecar captureSidecar(Object engine, TasRng rng) {
        return SidecarBridge.captureSidecar(engine, rng);
    }

    public static boolean restoreSidecar(Object engine, SavestateSidecar sidecar, TasRng rng) {
        return SidecarBridge.restoreSidecar(engine, sidecar, rng);
    }

    public static String capturePlainTextSave(Object engine) {
        return SidecarBridge.capturePlainTextSave(engine);
    }

    public static int getStagedCommandCount(Object engine) {
        return CommandBridge.getStagedCommandCount(engine);
    }

    public static List<Object> getPendingCommandList(Object engine) {
        return CommandBridge.getPendingCommandList(engine);
    }

    public static boolean isPlayerCommand(Object engine, Object rwCommand) {
        return CommandBridge.isPlayerCommand(engine, rwCommand);
    }

    public static TasCommand captureEngineCommand(Object rwCommand, int tick, int seq, UnitTracker tracker) {
        return CommandBridge.captureEngineCommand(rwCommand, tick, seq, tracker);
    }

    public static Object buildEngineCommand(Object engine, TasCommand cmd) {
        return CommandBridge.buildEngineCommand(engine, cmd);
    }

    public static boolean enqueuePlayerCommand(Object engine, TasCommand cmd) {
        return CommandBridge.enqueuePlayerCommand(engine, cmd);
    }

    public static List<UnitTracker.LiveUnitInfo> listLiveUnits(Object engine) {
        return CommandBridge.listLiveUnits(engine);
    }

    public static List<String> listAvailableActionIds(Object engine, long unitId) {
        return CommandBridge.listAvailableActionIds(unitId);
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
        if (engine == null || !RwHandles.initialized) {
            return;
        }
        try {
            Object settings = RwHandles.settingsField.get(engine);
            if (settings != null) {
                RwHandles.settingsAiDifficultyField.setInt(settings, difficulty);
            }
            Object net = RwHandles.netEngineField.get(engine);
            if (net != null) {
                Object setup = RwHandles.netGameSetupField.get(net);
                if (setup != null) {
                    RwHandles.setupAiDifficultyField.setInt(setup, difficulty);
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
            RwHandles.settingsAiDifficultyField.setInt(settingsEngine, difficulty);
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
            RwHandles.settingsSlickFullScreenField.setBoolean(settingsEngine, false);
            RwHandles.settingsSlickBorderlessField.setBoolean(settingsEngine, false);
            RwHandles.settingsEnableMouseCaptureField.setBoolean(settingsEngine, false);
            RwHandles.settingsRenderVsyncField.setBoolean(settingsEngine, false);
            RwHandles.settingsRenderSmoothDeltaField.setBoolean(settingsEngine, false);
            RwHandles.settingsShaderEffectsField.setBoolean(settingsEngine, false);
            RwHandles.settingsTeamShadersField.setBoolean(settingsEngine, false);
            RwHandles.settingsRenderExtraShadowsField.setBoolean(settingsEngine, false);
            RwHandles.settingsRenderFancyWaterField.setBoolean(settingsEngine, false);
            RwHandles.settingsRenderCloudsField.setBoolean(settingsEngine, false);
            RwHandles.settingsSoftFogFadingField.setBoolean(settingsEngine, false);
            RwHandles.settingsRenderAntiAliasField.setBoolean(settingsEngine, false);
            RwHandles.settingsHighGraphicsField.setBoolean(settingsEngine, false);
            TasLogger.info("Forced windowed mode and disabled VSync/heavy visual shaders in memory for silent worker.");
        } catch (Throwable t) {
            TasLogger.warn("Failed to apply forceWindowed override on SettingsEngine: " + t);
        }
    }

    public static List<MovieHeader.ModEntry> getEnabledMods(Object engine) {
        return CommandBridge.getEnabledMods(engine);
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
        return TelemetryBridge.captureTacticalRingUnits(engine);
    }

    public static List<UnitAstarPath> captureUnitAstarPaths(Object engine) {
        return IntelTelemetryBridge.captureUnitAstarPaths(engine);
    }

    public static List<UnitTrailBuffer.UnitSample> captureUnitTrailSamples(Object engine) {
        return TelemetryBridge.captureUnitTrailSamples(engine);
    }

    public static Set<Long> getSelectedUnitIds(Object engine) {
        return TelemetryBridge.getSelectedUnitIds(engine);
    }

    public static void captureSupportedActionsByUnitType(Object engine, Map<String, Set<String>> cache) {
        TelemetryBridge.captureSupportedActionsByUnitType(engine, cache);
    }

    public static List<Map<String, Object>> captureUnitTelemetry(
            Object engine,
            UnitTracker tracker,
            Integer teamFilter,
            boolean selectedOnly,
            int limit) {
        return TelemetryBridge.captureUnitTelemetry(engine, tracker, teamFilter, selectedOnly, false, false, limit);
    }

    public static List<Map<String, Object>> captureUnitTelemetry(
            Object engine,
            UnitTracker tracker,
            Integer teamFilter,
            boolean selectedOnly,
            boolean excludeTrees,
            int limit) {
        return TelemetryBridge.captureUnitTelemetry(
                engine, tracker, teamFilter, selectedOnly, excludeTrees, false, limit);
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
                engine, tracker, teamFilter, selectedOnly, excludeTrees, includeDetails, limit);
    }

    public static List<Map<String, Object>> captureTeamTelemetry(Object engine) {
        return TelemetryBridge.captureTeamTelemetry(engine);
    }

    public static Map<String, Object> captureMapTelemetry(Object engine, int maxGridDim) {
        return TelemetryBridge.captureMapTelemetry(engine, maxGridDim, false);
    }

    public static Map<String, Object> captureMapTelemetry(Object engine, int maxGridDim, boolean includeIntel) {
        return TelemetryBridge.captureMapTelemetry(engine, maxGridDim, includeIntel);
    }

    public static List<Map<String, Object>> captureAiTelemetry(Object engine, Integer teamFilter) {
        return IntelTelemetryBridge.captureAiTelemetry(engine, teamFilter);
    }

    public static List<Map<String, Object>> captureProjectileTelemetry(
            Object engine, Integer teamFilter, int limit) {
        return IntelTelemetryBridge.captureProjectileTelemetry(engine, teamFilter, limit);
    }

    public static Map<String, Object> captureTriggerTelemetry(Object engine) {
        return IntelTelemetryBridge.captureTriggerTelemetry(engine);
    }

    public static Map<String, Object> captureActionCatalog(
            Object engine, Long unitIdFilter, String unitTypeFilter, Integer teamFilter) {
        return IntelTelemetryBridge.captureActionCatalog(engine, unitIdFilter, unitTypeFilter, teamFilter);
    }
}
