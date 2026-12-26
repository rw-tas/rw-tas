package rwtas.hooks;

import rwtas.bridge.EngineBridge;
import rwtas.core.TasConfig;
import rwtas.core.TasLogger;
import rwtas.core.TasRuntime;
import rwtas.core.TickController;
import rwtas.determinism.TasRng;
import rwtas.movie.MovieMode;
import rwtas.movie.TasMovie;
import rwtas.replay.ReplayExporter;

import java.io.File;
import java.util.Random;

/**
 * Runtime static callback entrypoints invoked directly by ASM-instrumented RW classes.
 * All methods MUST remain public, static, fast, and exception-safe so they never crash the host JVM.
 */
public final class EngineHooks {

    private EngineHooks() {
    }

    /**
     * Replaces the singleplayer simulation step call inside {@code GameLogic}'s per-frame update.
     * Keeps camera, UI, and unit order staging running smoothly every render frame while gating
     * simulation behind {@link TickController}.
     */
    public static void onSingleplayerFrameStep(final Object gameLogic, float frameDelta) {
        if (!EngineBridge.ensureInitialized(gameLogic.getClass().getClassLoader())) {
            return;
        }
        EngineBridge.beginFrameSession(gameLogic);
        try {
            TasRuntime rt = TasRuntime.get();
            EngineBridge.checkAndRecordEngineVersion(gameLogic, rt.getHookHealth());
            if (EngineBridge.isMultiplayer(gameLogic)) {
                rt.disarmForMultiplayer();
                EngineBridge.runSingleSimulationTick(gameLogic, frameDelta);
                return;
            }
            rt.clearMultiplayerLock();
            if (!rt.getConfig().isEnabled() || !EngineBridge.isInTasEligibleMatch(gameLogic)) {
                rt.setTasActiveInMatch(false);
                EngineBridge.runSingleSimulationTick(gameLogic, frameDelta);
                return;
            }

            rt.setTasActiveInMatch(true);
            final TickController clock = rt.getTickController();
            final float fixedDt = clock.getFixedTickDt();

            if (rt.getIpcServer() != null) {
                rt.getIpcServer().drainPendingRequests(gameLogic, rt);
            }
            if (rt.getSavestateManager().processPendingActions(gameLogic, rt)) {
                return;
            }
            if (clock.isPaused() && rt.getMovieManager().discardManualPlayerCommandsIfPlayback(gameLogic) > 0) {
                rt.setStatusToast("READ-ONLY PLAYBACK ([F10] -> R+W)");
            }

            int maxTicks = rt.getVerifier().beforeFrame(gameLogic, clock);
            int svMaxTicks = rt.getSavestateVerifier().beforeFrame(
                    gameLogic, clock, rt.getTasRng(), rt.getSavestateManager());
            if (svMaxTicks >= 0) {
                maxTicks = (maxTicks < 0) ? svMaxTicks : Math.min(maxTicks, svMaxTicks);
            }
            int mvMaxTicks = rt.getMovieVerifier().beforeFrame(gameLogic, rt);
            if (mvMaxTicks >= 0) {
                maxTicks = (maxTicks < 0) ? mvMaxTicks : Math.min(maxTicks, mvMaxTicks);
            }
            int rvMaxTicks = rt.getReplayVerifier().beforeFrame(gameLogic, rt);
            if (rvMaxTicks >= 0) {
                maxTicks = (maxTicks < 0) ? rvMaxTicks : Math.min(maxTicks, rvMaxTicks);
            }
            int seekMaxTicks = rt.getSeekController().beforeFrame(gameLogic, rt);
            if (seekMaxTicks >= 0) {
                maxTicks = (maxTicks < 0) ? seekMaxTicks : Math.min(maxTicks, seekMaxTicks);
            }
            int lintMaxTicks = rt.getMovieLinter().beforeFrame(gameLogic, rt);
            if (lintMaxTicks >= 0) {
                maxTicks = (maxTicks < 0) ? lintMaxTicks : Math.min(maxTicks, lintMaxTicks);
            }
            if (maxTicks == 0) {
                return;
            }

            clock.runFrame(frameDelta, maxTicks, new Runnable() {
                @Override
                public void run() {
                    EngineBridge.enforceFixedStepInvariants(gameLogic, fixedDt);
                    EngineBridge.runSingleSimulationTick(gameLogic, fixedDt);
                    rt.getMovieManager().onAfterSimTick(gameLogic);
                    ReplayExporter.ExportSummary exportDone = rt.getReplayExporter().onAfterSimTick(gameLogic);
                    if (exportDone != null) {
                        clock.pauseAtExactBoundary();
                        rt.setStatusToast("EXPORTED " + exportDone.outputFile.getName()
                                + " (T" + exportDone.endTick + ", " + exportDone.totalCommands + " cmds)");
                    }
                    boolean trial = rt.isTrialMode();
                    boolean preserveGz = rt.getSeekController().isActive() || rt.getMovieLinter().isActive();
                    rt.getSavestateManager().onAfterSimTick(gameLogic, rt.getTasRng(), preserveGz, trial);
                    if (!trial && rt.getUnitTrailBuffer().isEnabled()) {
                        int afterTick = EngineBridge.getTick(gameLogic);
                        if (rt.getUnitTrailBuffer().shouldSampleAtTick(afterTick)) {
                            rt.getUnitTrailBuffer().recordSample(
                                    afterTick, EngineBridge.captureUnitTrailSamples(gameLogic));
                        }
                    }
                    rt.getSeekController().onAfterSimTick(gameLogic, rt);
                    rt.getMovieLinter().onAfterSimTick(gameLogic, rt);
                }
            });

            rt.getSeekController().afterFrame(gameLogic, rt);
            rt.getMovieLinter().afterFrame(gameLogic, rt);
            rt.getVerifier().afterFrame(gameLogic, clock, rt.getTasRng());
            rt.getSavestateVerifier().afterFrame(gameLogic, clock, rt.getTasRng(), rt.getSavestateManager());
            rt.getMovieVerifier().afterFrame(gameLogic, rt);
            rt.getReplayVerifier().afterFrame(gameLogic, rt);
        } finally {
            EngineBridge.endFrameSession();
        }
    }

    /**
     * Hook 2 (entry): Invoked at entry of RW's singleplayer {@code CommandController} dispatch method
     * on the exact current simulation tick, right before pending commands execute.
     */
    public static void onCommandControllerDispatch(Object commandController) {
        TasRuntime rt = TasRuntime.get();
        if (!rt.isTasActiveInMatch()) {
            return;
        }
        Object engine = EngineBridge.getEngineInstance();
        if (engine == null || EngineBridge.isMultiplayer(engine)) {
            if (engine != null) {
                rt.disarmForMultiplayer();
            }
            return;
        }
        if (!EngineBridge.isInTasEligibleMatch(engine)) {
            rt.setTasActiveInMatch(false);
            return;
        }
        if (rt.getMovieLinter().isActive()) {
            rt.getMovieLinter().onBeforeCommandDispatch(engine, rt);
        }
        int blocked = rt.getMovieManager().onBeforeCommandDispatch(engine, rt.getTickController());
        if (blocked > 0) {
            rt.setStatusToast("READ-ONLY PLAYBACK ([F10] -> R+W)");
        }
        rt.getReplayExporter().onBeforeCommandExecute(engine);
    }

    /**
     * Hook 2 (exit): Invoked right before {@code CommandController} singleplayer dispatch returns,
     * after all commands for the current tick have executed and before the simulation tick counter increments.
     */
    public static void onCommandControllerDispatchExit(Object commandController) {
        TasRuntime rt = TasRuntime.get();
        if (!rt.isTasActiveInMatch() || !rt.getReplayExporter().isExporting()) {
            return;
        }
        Object engine = EngineBridge.getEngineInstance();
        if (engine == null || EngineBridge.isMultiplayer(engine)) {
            if (engine != null) {
                rt.disarmForMultiplayer();
            }
            return;
        }
        rt.getReplayExporter().onAfterCommandExecute(engine);
    }

    /**
     * Invoked at the start of {@code GameLogic}'s single simulation tick method.
     * Enters deterministic tick scope and locks {@code dt} to exact {@code fixedTickDt} when TAS is active.
     */
    public static float onSimTickEnter(Object gameLogic, float dt) {
        TasRuntime rt = TasRuntime.get();
        if (EngineBridge.isMultiplayer(gameLogic)) {
            rt.disarmForMultiplayer();
            return dt;
        }
        if (rt.isTasActiveInMatch()) {
            TasRng.enterSimTick();
            return rt.getTickController().getFixedTickDt();
        }
        return dt;
    }

    /**
     * Invoked in {@code finally} of {@code GameLogic}'s simulation tick to guarantee {@code inSimTick} never leaks.
     */
    public static void onSimTickExit(Object gameLogic) {
        if (TasRng.isInSimTick()) {
            TasRng.exitSimTick();
        }
    }

    /**
     * Invoked inside {@code GameLogic}'s level loader immediately before Campaign singleplayer
     * creates Player slot 0 and AI slots 1..7, wiping stale slots 8..9 left over from the main-menu
     * background map or a prior match.
     */
    public static void onBeforeCampaignTeamsInit(Object gameLogic) {
        if (!EngineBridge.ensureInitialized(gameLogic.getClass().getClassLoader())) {
            return;
        }
        TasRuntime rt = TasRuntime.get();
        if (!rt.getConfig().isEnabled() || EngineBridge.isMultiplayer(gameLogic)) {
            if (EngineBridge.isMultiplayer(gameLogic)) {
                rt.disarmForMultiplayer();
            }
            return;
        }
        EngineBridge.clearAllTeamSlots();
        TasLogger.info("Cleared stale team slots prior to campaign team initialization.");
    }

    /**
     * Invoked on return of {@code GameLogic}'s level initialization method.
     */
    public static void onLevelLoaded(Object gameLogic, boolean isNewGame, boolean isReload) {
        if (!EngineBridge.ensureInitialized(gameLogic.getClass().getClassLoader())) {
            return;
        }
        EngineBridge.invalidateFrameSessionCache();
        TasRuntime rt = TasRuntime.get();
        EngineBridge.checkAndRecordEngineVersion(gameLogic, rt.getHookHealth());
        TasConfig cfg = rt.getConfig();
        if (!cfg.isEnabled()) {
            return;
        }
        if (EngineBridge.isMultiplayer(gameLogic)) {
            rt.disarmForMultiplayer();
            return;
        }
        rt.clearMultiplayerLock();
        // Guard against resync reloads triggered inside GameSaver in-RAM load:
        // SavestateManager restores the full TAS sidecar immediately after GameSaver returns.
        if (rt.getSavestateManager().isRestoringSavestate()) {
            return;
        }

        boolean eligible = EngineBridge.isInTasEligibleMatch(gameLogic);
        rt.setTasActiveInMatch(eligible);
        if (!eligible) {
            return;
        }

        if (cfg.getFixedSeed() != null) {
            EngineBridge.setGlobalSeed(gameLogic, cfg.getFixedSeed().intValue());
        }
        int activeSeed = EngineBridge.getGlobalSeed(gameLogic);
        rt.getTasRng().seed(activeSeed);

        EngineBridge.enforceFixedStepInvariants(gameLogic, cfg.getFixedTickDt());
        EngineBridge.resetLastTickDelta(gameLogic, cfg.getFixedTickDt());
        EngineBridge.enforceSynchronousPathfinding(gameLogic);
        EngineBridge.resetPathRequestIdCounter();
        if (cfg.getAiDifficulty() != null) {
            int aiDiff = cfg.getAiDifficulty().intValue();
            EngineBridge.setSettingsAiDifficulty(gameLogic, aiDiff);
            EngineBridge.syncUnlockedAiDifficulty(gameLogic, aiDiff);
        } else {
            EngineBridge.syncUnlockedAiDifficulty(gameLogic);
        }
        EngineBridge.syncTeamUnitCaps();

        if (cfg.isAutoDismissBriefing()) {
            EngineBridge.clearModalOpen(gameLogic);
        }

        rt.getReplayExporter().abortExport("level_loaded");
        rt.getReplayExporter().clearPendingMovieExport();
        rt.getSeekController().resetForNewLevel();
        rt.getMovieLinter().resetForNewLevel();
        rt.getSavestateManager().resetForNewLevel();
        rt.getUnitTrailBuffer().resetForNewLevel();
        if (!rt.isTrialMode() && rt.getUnitTrailBuffer().isEnabled()) {
            rt.getUnitTrailBuffer().recordSample(
                    EngineBridge.getTick(gameLogic), EngineBridge.captureUnitTrailSamples(gameLogic));
        }
        rt.getTickController().resetForNewLevel(cfg.isStartPaused());
        rt.getMovieManager().onLevelLoaded(gameLogic, cfg, rt.getTasRng());
        rt.getVerifier().onLevelLoaded(gameLogic, rt.getTickController());
        rt.getSavestateVerifier().onLevelLoaded(gameLogic, rt.getTickController());
        rt.getMovieVerifier().onLevelLoaded(gameLogic, rt);
        rt.getReplayVerifier().onLevelLoaded(gameLogic, rt);
        rt.getSavestateManager().captureTickZeroAnchor(gameLogic, rt.getTasRng());

        // Standalone CLI export: -Drwtas.exportReplay=<out.replay> (without verifyMode)
        if (!rt.getReplayVerifier().isActive()
                && cfg.getExportReplayPath() != null
                && !cfg.getExportReplayPath().isEmpty()
                && !rt.getReplayExporter().isExporting()) {
            TasMovie movie = rt.getMovieManager().getActiveMovie();
            int aiDiff = movie != null ? movie.getHeader().getAiDifficulty() : EngineBridge.getSettingsAiDifficulty(gameLogic);
            int endTick = cfg.getExportEndTick();
            if (endTick <= 0 && movie != null) {
                endTick = Math.max(movie.getHeader().getTotalTicks(), movie.getLastCommandTick() + 1);
            }
            boolean ok = rt.getReplayExporter().startExport(
                    gameLogic,
                    new File(cfg.getExportReplayPath()),
                    aiDiff,
                    endTick,
                    true,
                    true);
            if (ok && rt.getMovieManager().getMode() == MovieMode.PLAYBACK) {
                rt.getMovieManager().setPauseAtMovieEnd(false);
                rt.getTickController().setTurbo(true);
                rt.getTickController().setPaused(false);
                rt.setStatusToast("EXPORTING .replay -> " + new File(cfg.getExportReplayPath()).getName());
            }
        }

        int effectiveSeed = EngineBridge.getGlobalSeed(gameLogic);
        TasLogger.info("TAS armed for level: map=" + EngineBridge.getMapPath(gameLogic)
                + " seed=" + effectiveSeed
                + " tick=" + EngineBridge.getTick(gameLogic)
                + " startPaused=" + rt.getTickController().isPaused()
                + " movieMode=" + rt.getMovieManager().getMode()
                + " fixedDt=" + cfg.getFixedTickDt());
    }

    /**
     * Replaces {@code ReplayEngine} active checks inside {@code PathEngine} and {@code PathRequest}
     * so singleplayer TAS uses RW's exact deterministic lockstep path arrival delays.
     */
    public static boolean isLockstepPathingActive(Object replayEngine) {
        return TasRuntime.get().isTasActiveInMatch() || EngineBridge.isReplayActive(replayEngine);
    }

    /**
     * Suppresses RW's 5-minute automatic disk autosave ({@code saves/autosave.rwsave}) during TAS mode.
     */
    public static boolean shouldSuppressAutosave() {
        TasRuntime rt = TasRuntime.get();
        return rt.isTasActiveInMatch() && rt.getConfig().isSuppressAutosave();
    }

    /**
     * Suppresses writes to RW's {@code preferences.ini} inside the read-only Steam directory
     * (enabled automatically in automated verification modes or via {@code -Drwtas.suppressSettingsSave=true}).
     */
    public static boolean shouldSuppressSettingsSave() {
        TasRuntime rt = TasRuntime.get();
        return rt.getConfig().isEnabled() && rt.getConfig().isSuppressSettingsSave();
    }

    /**
     * Invoked at the end of {@code SettingsEngine.loadFromFileSystem()} so silent background
     * workers stay windowed at {@code 320x240} even when the user plays RW fullscreen.
     */
    public static void onSettingsLoaded(Object settingsEngine) {
        TasRuntime rt = TasRuntime.get();
        if (!rt.getConfig().isEnabled()) {
            return;
        }
        if (rt.getConfig().isForceWindowed()) {
            EngineBridge.forceWindowedOnSettings(settingsEngine);
        }
        if (rt.getConfig().getAiDifficulty() != null) {
            EngineBridge.setAiDifficultyOnSettings(settingsEngine, rt.getConfig().getAiDifficulty().intValue());
        }
    }

    /**
     * Canonicalizes render-frame-gated cosmetic projectile particle timers during {@code GameSaver}
     * serialization when TAS mode is active, so camera movement and multi-tick frames (10x/turbo)
     * never perturb deterministic state hashes or savestate parity.
     */
    public static float canonicalizeCosmeticTimer(float value) {
        return TasRuntime.get().isTasActiveInMatch() ? 0.0f : value;
    }

    // -------------------------------------------------------------------------
    // Deterministic AI RNG Hooks (Hook 4 — strictly isolated to the AI package)
    // -------------------------------------------------------------------------

    private static final Random NON_TAS_FALLBACK_RNG = new Random();

    public static boolean isInSimTick() {
        return TasRng.isInSimTick();
    }

    public static float aiRngFloatRange(float min, float max) {
        TasRuntime rt = TasRuntime.get();
        if (rt.isTasActiveInMatch() && TasRng.isInSimTick()) {
            return rt.getTasRng().nextFloatRange(min, max);
        }
        return NON_TAS_FALLBACK_RNG.nextFloat() * (max - min) + min;
    }

    public static int aiRngIntMax(int max) {
        if (max == 0) {
            return 0;
        }
        TasRuntime rt = TasRuntime.get();
        if (rt.isTasActiveInMatch() && TasRng.isInSimTick()) {
            return rt.getTasRng().nextInt(max);
        }
        return NON_TAS_FALLBACK_RNG.nextInt(max);
    }

    public static int aiRngIntRangeInclusive(int min, int max) {
        if (max <= min) {
            return min;
        }
        TasRuntime rt = TasRuntime.get();
        if (rt.isTasActiveInMatch() && TasRng.isInSimTick()) {
            return rt.getTasRng().nextIntRangeInclusive(min, max);
        }
        return min + NON_TAS_FALLBACK_RNG.nextInt(max - min + 1);
    }

    public static double deterministicMathRandom() {
        TasRuntime rt = TasRuntime.get();
        if (rt.isTasActiveInMatch() && TasRng.isInSimTick()) {
            return rt.getTasRng().nextDouble();
        }
        return Math.random();
    }

    public static int deterministicRandomNextInt(Random rand, int bound) {
        TasRuntime rt = TasRuntime.get();
        if (rt.isTasActiveInMatch() && TasRng.isInSimTick()) {
            return rt.getTasRng().nextInt(bound);
        }
        return rand.nextInt(bound);
    }

    public static void deterministicShuffle(java.util.List<?> list) {
        if (list == null || list.size() <= 1) {
            return;
        }
        TasRuntime rt = TasRuntime.get();
        if (rt.isTasActiveInMatch() && TasRng.isInSimTick()) {
            EngineBridge.canonicalizeAiUnitMixList(list);
            rwtas.determinism.TasRng rng = rt.getTasRng();
            for (int i = list.size(); i > 1; i--) {
                java.util.Collections.swap(list, i - 1, rng.nextInt(i));
            }
            return;
        }
        java.util.Collections.shuffle(list);
    }

    // -------------------------------------------------------------------------
    // Slick2D Input & HUD Overlay Hooks (Hook 5)
    // -------------------------------------------------------------------------

    public static boolean onKeyPressed(Object slickGame, int keyCode, char ch) {
        return TasRuntime.get().getHotkeyManager().handleKeyPressed(slickGame, keyCode, ch);
    }

    public static boolean onKeyReleased(Object slickGame, int keyCode, char ch) {
        return TasRuntime.get().getHotkeyManager().handleKeyReleased(slickGame, keyCode, ch);
    }

    public static void onSlickRenderOverlay(Object slickGame, Object container, Object graphics) {
        TasRuntime rt = TasRuntime.get();
        if (!rt.getConfig().isEnabled()) {
            rt.getHudOverlay().render(slickGame, container, graphics, rt);
            return;
        }
        Object engine = EngineBridge.getEngineFromSlick(slickGame);
        if (engine != null) {
            EngineBridge.beginFrameSession(engine);
        }
        try {
            if (engine != null) {
                EngineBridge.checkAndRecordEngineVersion(engine, rt.getHookHealth());
                if (EngineBridge.isMultiplayer(engine)) {
                    rt.disarmForMultiplayer();
                    if (rt.getIpcServer() != null) {
                        rt.getIpcServer().drainPendingRequests(engine, rt);
                    }
                    return;
                }
                rt.clearMultiplayerLock();
            }
            rt.tickAutoLoadIfNeeded(slickGame);
            boolean inMatch = EngineBridge.isInTasEligibleMatch(engine);
            boolean modalOpen = inMatch && EngineBridge.isModalOpen(engine);
            if (rt.getIpcServer() != null && (!inMatch || modalOpen)) {
                rt.getIpcServer().drainPendingRequests(engine, rt);
            }
            if (inMatch && modalOpen && rt.getSeekController().isActive()) {
                EngineBridge.clearModalOpen(engine);
            }
            if (rt.getSavestateManager().hasPendingRequest() && modalOpen) {
                rt.getSavestateManager().processPendingActions(engine, rt);
            }
            rt.getHudOverlay().render(slickGame, container, graphics, rt);
        } finally {
            if (engine != null) {
                EngineBridge.endFrameSession();
            }
        }
    }
}
