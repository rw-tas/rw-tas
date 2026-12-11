package rwtas.core;

import rwtas.bridge.EngineBridge;
import rwtas.movie.MovieManager;
import rwtas.movie.MovieMode;
import rwtas.savestate.Savestate;
import rwtas.savestate.SavestateManager;

/**
 * Phase 6 TAStudio Exact-Tick Seek Controller.
 *
 * <p>Seeks cleanly to any {@code targetTick >= 0}: loads the closest valid Greenzone snapshot
 * (or Tick-0 Anchor) {@code <= targetTick} without truncating the active movie, then fast-forwards
 * in Turbo with an exact per-frame tick cap until {@code tick == targetTick} and pauses on the
 * exact tick boundary.</p>
 */
public final class SeekController {

    /** Result returned synchronously when starting a seek request. */
    public static final class SeekStartResult {
        public final boolean ok;
        public final boolean reachedImmediately;
        public final int currentTick;
        public final int targetTick;
        public final int loadedSnapshotTick;
        public final String error;

        public SeekStartResult(
                boolean ok,
                boolean reachedImmediately,
                int currentTick,
                int targetTick,
                int loadedSnapshotTick,
                String error) {
            this.ok = ok;
            this.reachedImmediately = reachedImmediately;
            this.currentTick = currentTick;
            this.targetTick = targetTick;
            this.loadedSnapshotTick = loadedSnapshotTick;
            this.error = error;
        }
    }

    private volatile boolean active;
    private volatile int targetTick;
    private volatile boolean stopOnOutcome;
    private boolean prevTurbo;
    private boolean prevPauseAtMovieEnd;
    private MovieMode prevMovieMode;
    private boolean restoredMovieModePending;

    public boolean isActive() {
        return active;
    }

    public int getTargetTick() {
        return targetTick;
    }

    public synchronized SeekStartResult startSeek(
            int requestedTargetTick,
            Object engine,
            TasRuntime runtime,
            boolean forceReloadSnapshot,
            int reloadBeforeTick) {
        return startSeek(requestedTargetTick, engine, runtime, forceReloadSnapshot, reloadBeforeTick, false);
    }

    /**
     * Initiates an exact-tick seek on the main Slick2D thread.
     *
     * @param requestedTargetTick exact destination simulation tick ({@code >= 0})
     * @param engine              live RW {@code GameEngine}
     * @param runtime             active {@link TasRuntime}
     * @param forceReloadSnapshot when {@code true} (e.g. after editing an earlier tick), forces loading
     *                            the closest valid Greenzone snapshot {@code <= reloadBeforeTick} first
     * @param reloadBeforeTick    earliest edited tick (only used when {@code forceReloadSnapshot} is {@code true})
     * @param stopOnOutcome       when {@code true}, completes and pauses immediately on the exact Victory/Defeat tick
     */
    public synchronized SeekStartResult startSeek(
            int requestedTargetTick,
            Object engine,
            TasRuntime runtime,
            boolean forceReloadSnapshot,
            int reloadBeforeTick,
            boolean stopOnOutcome) {
        if (requestedTargetTick < 0) {
            return new SeekStartResult(false, false, 0, requestedTargetTick, -1, "targetTick must be >= 0");
        }
        if (engine == null || runtime == null) {
            return new SeekStartResult(false, false, 0, requestedTargetTick, -1, "Not in a match");
        }

        TickController clock = runtime.getTickController();
        SavestateManager sm = runtime.getSavestateManager();
        MovieManager mm = runtime.getMovieManager();

        int currentTick = EngineBridge.getTick(engine);
        if (!forceReloadSnapshot && currentTick == requestedTargetTick) {
            finishOrRestoreIfActive(clock, mm);
            clock.pauseAtExactBoundary();
            runtime.setStatusToast("AT T" + currentTick);
            return new SeekStartResult(true, true, currentTick, requestedTargetTick, -1, null);
        }

        int lookupTick = forceReloadSnapshot
                ? Math.min(requestedTargetTick, Math.max(0, reloadBeforeTick))
                : requestedTargetTick;
        Savestate bestSnap = sm.getGreenzone().getAtOrBefore(lookupTick);
        if (bestSnap == null) {
            bestSnap = sm.getTickZeroAnchor();
        }

        boolean needLoad = forceReloadSnapshot
                || requestedTargetTick < currentTick
                || (bestSnap != null && bestSnap.getTick() > currentTick && bestSnap.getTick() <= requestedTargetTick);

        int loadedTick = -1;
        if (needLoad) {
            if (bestSnap == null || bestSnap.getTick() > lookupTick) {
                return new SeekStartResult(
                        false,
                        false,
                        currentTick,
                        requestedTargetTick,
                        -1,
                        "No Greenzone snapshot or Tick-0 anchor available at/before T" + lookupTick);
            }
            boolean loaded = sm.restoreNow(engine, bestSnap, runtime.getTasRng(), clock, true, runtime, true);
            if (!loaded) {
                return new SeekStartResult(
                        false,
                        false,
                        EngineBridge.getTick(engine),
                        requestedTargetTick,
                        -1,
                        "Failed to restore Greenzone snapshot @T" + bestSnap.getTick());
            }
            loadedTick = bestSnap.getTick();
            currentTick = EngineBridge.getTick(engine);
        }

        // Dismiss any open or pending mission-start briefing modal so seeks & optimizer trials
        // never stall waiting for manual click confirmation.
        EngineBridge.clearModalOpen(engine);

        if (currentTick == requestedTargetTick
                || (stopOnOutcome && (EngineBridge.isVictory(engine) || EngineBridge.isDefeat(engine)))) {
            finishOrRestoreIfActive(clock, mm);
            clock.pauseAtExactBoundary();
            runtime.setStatusToast("SEEK -> T" + currentTick);
            return new SeekStartResult(true, true, currentTick, requestedTargetTick, loadedTick, null);
        }

        if (!active) {
            prevTurbo = clock.isTurbo();
            prevPauseAtMovieEnd = mm.isPauseAtMovieEnd();
            prevMovieMode = mm.getMode();
            // Never let RECORD mode truncate future commands while fast-forwarding through an existing movie.
            if (prevMovieMode == MovieMode.RECORD && mm.getActiveMovie() != null) {
                mm.setModeForSeek(MovieMode.PLAYBACK);
                restoredMovieModePending = true;
            } else {
                restoredMovieModePending = false;
            }
            mm.setPauseAtMovieEnd(false);
        }

        this.targetTick = requestedTargetTick;
        this.stopOnOutcome = stopOnOutcome;
        this.active = true;
        clock.setTurbo(true);
        clock.setPaused(false);
        runtime.setStatusToast("SEEKING -> T" + requestedTargetTick + "...");
        TasLogger.info("Seek started: T" + currentTick + " -> T" + requestedTargetTick
                + (loadedTick >= 0 ? (" (loaded GZ @T" + loadedTick + ")") : "")
                + (stopOnOutcome ? " [stopOnOutcome]" : ""));
        return new SeekStartResult(true, false, currentTick, requestedTargetTick, loadedTick, null);
    }

    /**
     * Called at the start of {@code onSingleplayerFrameStep} to cap executed ticks so Turbo
     * never overshoots {@code targetTick}.
     *
     * @return remaining ticks cap ({@code >= 0}) when seeking, or {@code -1} when inactive
     */
    public synchronized int beforeFrame(Object engine, TasRuntime runtime) {
        if (!active || engine == null || runtime == null) {
            return -1;
        }
        if (EngineBridge.isModalOpen(engine)) {
            EngineBridge.clearModalOpen(engine);
        }
        int currentTick = EngineBridge.getTick(engine);
        if (currentTick >= targetTick
                || (stopOnOutcome && (EngineBridge.isVictory(engine) || EngineBridge.isDefeat(engine)))) {
            completeSeek(currentTick, runtime);
            return 0;
        }
        return targetTick - currentTick;
    }

    /** Called immediately after each simulation tick so {@code stopOnOutcome} pauses on exact Victory/Defeat tick. */
    public synchronized void onAfterSimTick(Object engine, TasRuntime runtime) {
        if (!active || !stopOnOutcome || engine == null || runtime == null) {
            return;
        }
        if (EngineBridge.isVictory(engine) || EngineBridge.isDefeat(engine)) {
            completeSeek(EngineBridge.getTick(engine), runtime);
        }
    }

    /** Called immediately after {@code TickController.runFrame} to finalize on the exact arrival frame. */
    public synchronized void afterFrame(Object engine, TasRuntime runtime) {
        if (!active || engine == null || runtime == null) {
            return;
        }
        int currentTick = EngineBridge.getTick(engine);
        if (currentTick >= targetTick
                || (stopOnOutcome && (EngineBridge.isVictory(engine) || EngineBridge.isDefeat(engine)))) {
            completeSeek(currentTick, runtime);
        }
    }

    public synchronized boolean cancel(TasRuntime runtime, String reason) {
        if (!active) {
            return false;
        }
        TickController clock = runtime != null ? runtime.getTickController() : null;
        MovieManager mm = runtime != null ? runtime.getMovieManager() : null;
        finishOrRestoreIfActive(clock, mm);
        if (clock != null) {
            clock.pauseAtExactBoundary();
        }
        if (runtime != null && reason != null && !reason.isEmpty()) {
            runtime.setStatusToast("SEEK CANCELLED (" + reason + ")");
        }
        TasLogger.info("Seek cancelled (" + reason + ").");
        return true;
    }

    public synchronized void resetForNewLevel() {
        active = false;
        targetTick = -1;
        restoredMovieModePending = false;
    }

    private void completeSeek(int arrivedTick, TasRuntime runtime) {
        TickController clock = runtime.getTickController();
        MovieManager mm = runtime.getMovieManager();
        finishOrRestoreIfActive(clock, mm);
        clock.pauseAtExactBoundary();
        runtime.setStatusToast("SEEK -> T" + arrivedTick);
        TasLogger.info("Seek completed cleanly at exact T" + arrivedTick + ".");
    }

    private void finishOrRestoreIfActive(TickController clock, MovieManager mm) {
        if (!active) {
            return;
        }
        active = false;
        targetTick = -1;
        if (clock != null) {
            clock.setTurbo(prevTurbo);
        }
        if (mm != null) {
            mm.setPauseAtMovieEnd(prevPauseAtMovieEnd);
            if (restoredMovieModePending) {
                mm.setModeForSeek(prevMovieMode);
                restoredMovieModePending = false;
            }
        }
    }
}
