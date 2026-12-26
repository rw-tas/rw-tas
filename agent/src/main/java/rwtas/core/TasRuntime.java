package rwtas.core;

import rwtas.bridge.EngineBridge;
import rwtas.determinism.StateHasher;
import rwtas.determinism.TasRng;
import rwtas.hud.HotkeyManager;
import rwtas.hud.SlickHudOverlay;
import rwtas.ipc.TasIpcServer;
import rwtas.movie.MovieLinter;
import rwtas.movie.MovieManager;
import rwtas.replay.ReplayExporter;
import rwtas.replay.ReplayImporter;
import rwtas.savestate.GreenzoneBuffer;
import rwtas.savestate.SavestateManager;
import rwtas.verify.MovieReplayVerifier;
import rwtas.verify.ReplayExportVerifier;
import rwtas.verify.SavestateConsistencyVerifier;
import rwtas.verify.StepEquivalenceVerifier;

/**
 * Central singleton coordinating TAS runtime subsystems inside the target JVM.
 */
public final class TasRuntime {

    private static final Object INIT_LOCK = new Object();
    private static volatile TasRuntime instance;

    private final TasConfig config;
    private final TickController tickController;
    private final TasRng tasRng;
    private final SavestateManager savestateManager;
    private final MovieManager movieManager;
    private final ReplayExporter replayExporter;
    private final ReplayImporter replayImporter;
    private final UnitTrailBuffer unitTrailBuffer;
    private final SlickHudOverlay hudOverlay;
    private final HotkeyManager hotkeyManager;
    private final StepEquivalenceVerifier verifier;
    private final SavestateConsistencyVerifier savestateVerifier;
    private final MovieReplayVerifier movieVerifier;
    private final ReplayExportVerifier replayVerifier;
    private final SeekController seekController;
    private final MovieLinter movieLinter;
    private final HookHealth hookHealth;
    private final TasIpcServer ipcServer;

    private volatile boolean tasActiveInMatch;
    private volatile boolean multiplayerLocked;
    private volatile boolean trialMode;
    private volatile String lastStatusMessage;
    private volatile long lastStatusTimestampMs;
    private volatile StateHasher.Snapshot lastSnapshot;
    private boolean autoLoadTriggered;
    private int autoLoadReadyFrames;

    private TasRuntime(TasConfig config) {
        this.config = config;
        this.tickController = new TickController(
                config.getFixedTickDt(),
                config.getMaxTurboTicksPerFrame(),
                config.getTurboFrameBudgetNanos(),
                config.isStartPaused());
        long initialSeed = config.getFixedSeed() != null ? config.getFixedSeed().longValue() : 1L;
        this.tasRng = new TasRng(initialSeed);
        this.savestateManager = new SavestateManager(config);
        this.movieManager = new MovieManager(config);
        this.replayExporter = new ReplayExporter(config);
        this.replayImporter = new ReplayImporter();
        this.unitTrailBuffer = new UnitTrailBuffer(config);
        this.hudOverlay = new SlickHudOverlay();
        this.hotkeyManager = new HotkeyManager(this);
        this.verifier = new StepEquivalenceVerifier(config);
        this.savestateVerifier = new SavestateConsistencyVerifier(config);
        this.movieVerifier = new MovieReplayVerifier(config);
        this.replayVerifier = new ReplayExportVerifier(config);
        this.seekController = new SeekController();
        this.movieLinter = new MovieLinter();
        this.hookHealth = HookHealth.global();
        this.ipcServer = (config.isEnabled() && config.getIpcPort() > 0)
                ? new TasIpcServer(config.getIpcPort())
                : null;
        if (this.ipcServer != null) {
            this.ipcServer.start();
        }
        this.tasActiveInMatch = false;
        this.multiplayerLocked = false;
    }

    public static TasRuntime initialize(String agentArgs) {
        TasRuntime current = instance;
        if (current != null) {
            return current;
        }
        synchronized (INIT_LOCK) {
            if (instance == null) {
                TasConfig cfg = TasConfig.load(agentArgs);
                TasLogger.initFile(cfg.getLogFilePath());
                instance = new TasRuntime(cfg);
                TasLogger.info("RW-TAS Runtime initialized (enabled=" + cfg.isEnabled()
                        + ", startPaused=" + cfg.isStartPaused()
                        + ", fixedDt=" + cfg.getFixedTickDt()
                        + ", fixedSeed=" + cfg.getFixedSeed()
                        + ", aiDifficulty=" + cfg.getAiDifficulty()
                        + ", autoLoadMap=" + cfg.getAutoLoadMap()
                        + ", movieMode=" + cfg.getStartupMovieMode()
                        + ", movieFile=" + cfg.getMovieFilePath()
                        + ", verifyMode=" + cfg.getVerifyMode()
                        + ", arch=" + (GreenzoneBuffer.is32BitJvm() ? "32-bit" : "64-bit")
                        + ", greenzoneInterval=" + cfg.getGreenzoneIntervalTicks()
                        + ", greenzoneMaxSlots=" + cfg.getGreenzoneMaxSnapshots()
                        + ", greenzoneMaxMb=" + (cfg.getGreenzoneMaxMemoryBytes() / (1024L * 1024L))
                        + ", ipcPort=" + (instance.ipcServer != null ? instance.ipcServer.getBoundPort() : 0) + ").");
            }
            return instance;
        }
    }

    public static TasRuntime get() {
        TasRuntime current = instance;
        if (current == null) {
            return initialize(null);
        }
        return current;
    }

    public TasConfig getConfig() {
        return config;
    }

    public TickController getTickController() {
        return tickController;
    }

    public TasRng getTasRng() {
        return tasRng;
    }

    public SavestateManager getSavestateManager() {
        return savestateManager;
    }

    public MovieManager getMovieManager() {
        return movieManager;
    }

    public ReplayExporter getReplayExporter() {
        return replayExporter;
    }

    public ReplayImporter getReplayImporter() {
        return replayImporter;
    }

    public UnitTrailBuffer getUnitTrailBuffer() {
        return unitTrailBuffer;
    }

    public SlickHudOverlay getHudOverlay() {
        return hudOverlay;
    }

    public HotkeyManager getHotkeyManager() {
        return hotkeyManager;
    }

    public StepEquivalenceVerifier getVerifier() {
        return verifier;
    }

    public SavestateConsistencyVerifier getSavestateVerifier() {
        return savestateVerifier;
    }

    public MovieReplayVerifier getMovieVerifier() {
        return movieVerifier;
    }

    public ReplayExportVerifier getReplayVerifier() {
        return replayVerifier;
    }

    public SeekController getSeekController() {
        return seekController;
    }

    public MovieLinter getMovieLinter() {
        return movieLinter;
    }

    public HookHealth getHookHealth() {
        return hookHealth;
    }

    public TasIpcServer getIpcServer() {
        return ipcServer;
    }

    public boolean isTasActiveInMatch() {
        return config.isEnabled() && !multiplayerLocked && tasActiveInMatch;
    }

    public void setTasActiveInMatch(boolean active) {
        this.tasActiveInMatch = !multiplayerLocked && active;
    }

    public boolean isMultiplayerLocked() {
        return multiplayerLocked;
    }

    /** Side-effect-free static check for multiplayer lock without forcing runtime initialization. */
    public static boolean isCurrentlyMultiplayerLocked() {
        TasRuntime current = instance;
        return current != null && current.multiplayerLocked;
    }

    /** Side-effect-free static check for trial mode without forcing runtime initialization. */
    public static boolean isCurrentlyTrialMode() {
        TasRuntime current = instance;
        return current != null && !current.multiplayerLocked && current.trialMode;
    }

    public boolean isTrialMode() {
        return !multiplayerLocked && trialMode;
    }

    /** Enables or disables lightweight trial mode (suppresses throwaway auto-Greenzone & trails during Workers=1 sweeps). */
    public void setTrialMode(boolean enabled) {
        this.trialMode = !multiplayerLocked && enabled;
    }

    /**
     * Immediately disarms all TAS hooks, seeks, linters, replay exports, pending savestates,
     * trial mode, unit trails, and speed/pause overrides whenever multiplayer or a network lobby is active.
     */
    public void disarmForMultiplayer() {
        boolean firstEntry = !this.multiplayerLocked;
        this.tasActiveInMatch = false;
        this.multiplayerLocked = true;
        this.trialMode = false;
        EngineBridge.invalidateFrameSessionCache();
        if (this.seekController.isActive()) {
            this.seekController.cancel(this, "multiplayer_lock");
        }
        if (this.movieLinter.isActive()) {
            this.movieLinter.cancel(this, "multiplayer_lock");
        }
        if (this.replayExporter.isExporting() || this.replayExporter.isPendingMovieExportFromT0()) {
            this.replayExporter.clearPendingMovieExport();
            this.replayExporter.abortExport("multiplayer_lock");
        }
        this.savestateManager.clearPendingRequest();
        this.unitTrailBuffer.clear();
        this.tickController.setTurbo(false);
        this.tickController.setSpeedMultiplier(1.0f);
        this.tickController.setPaused(false);
        this.tickController.clearAccumulatorAndPending();
        if (firstEntry) {
            TasLogger.warn("Multiplayer / network lobby detected — RW-TAS strictly disabled (singleplayer only).");
        }
    }

    /** Clears the multiplayer lockout once RW has returned to offline singleplayer/menu state. */
    public void clearMultiplayerLock() {
        if (this.multiplayerLocked) {
            this.multiplayerLocked = false;
            TasLogger.info("Exited multiplayer / network lobby — RW-TAS singleplayer mode available.");
        }
    }

    public void setStatusToast(String message) {
        this.lastStatusMessage = message;
        this.lastStatusTimestampMs = System.currentTimeMillis();
        TasLogger.info("HUD toast: " + message);
    }

    public String getActiveStatusToast() {
        String msg = this.lastStatusMessage;
        if (msg == null) {
            return null;
        }
        if (System.currentTimeMillis() - this.lastStatusTimestampMs > 5000L) {
            return null;
        }
        return msg;
    }

    public void setLastSnapshot(StateHasher.Snapshot snapshot) {
        this.lastSnapshot = snapshot;
    }

    public StateHasher.Snapshot getLastSnapshot() {
        return lastSnapshot;
    }

    /**
     * When {@code -Drwtas.autoLoadMap} is set, waits briefly for the main menu to settle and queues
     * a singleplayer map launch through RW's official libRocket {@code ScriptEngine}.
     */
    public void tickAutoLoadIfNeeded(Object slickGame) {
        String mapPath = config.getAutoLoadMap();
        if (autoLoadTriggered || mapPath == null || mapPath.isEmpty() || !config.isEnabled()) {
            return;
        }
        Object engine = EngineBridge.getEngineFromSlick(slickGame);
        if (engine == null) {
            return;
        }
        if (EngineBridge.isInTasEligibleMatch(engine)) {
            autoLoadTriggered = true;
            return;
        }
        if (EngineBridge.isLoading(engine) || !EngineBridge.isSlickMenuOverlayActive(slickGame)) {
            autoLoadReadyFrames = 0;
            return;
        }
        autoLoadReadyFrames++;
        if (autoLoadReadyFrames < 10) {
            return;
        }
        if (EngineBridge.tryAutoLoadMap(mapPath)) {
            autoLoadTriggered = true;
            TasLogger.info("Queued hands-free autoLoadMap after " + autoLoadReadyFrames
                    + " ready menu frames: " + mapPath);
        }
    }
}
