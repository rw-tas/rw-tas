package rwtas.savestate;

import rwtas.bridge.EngineBridge;
import rwtas.core.TasConfig;
import rwtas.core.TasLogger;
import rwtas.core.TasRuntime;
import rwtas.core.TickController;
import rwtas.determinism.TasRng;

import java.util.Locale;

/**
 * Manages Phase 2 in-RAM manual savestate slots ({@code F1-F6} / {@code Shift+F1-F6}),
 * rolling auto-{@link GreenzoneBuffer}, safe deferred execution on tick boundaries,
 * the {@code isRestoringSavestate} guard for {@code onLevelLoaded}, and save/load latency stats.
 */
public final class SavestateManager {

    public static final int SLOT_COUNT = 6;

    /** Abstraction over RW engine reflection calls so unit tests can mock save/load cleanly. */
    public interface EngineAccessor {
        boolean isTasEligibleMatch(Object engine);
        String getMapPath(Object engine);
        int getTick(Object engine);
        byte[] captureSaveBytes(Object engine);
        SavestateSidecar captureSidecar(Object engine, TasRng rng);
        boolean loadSaveBytes(Object engine, byte[] bytes);
        boolean restoreSidecar(Object engine, SavestateSidecar sidecar, TasRng rng);
        void enforcePostLoadInvariants(Object engine, float fixedDt);

        EngineAccessor LIVE = new EngineAccessor() {
            @Override
            public boolean isTasEligibleMatch(Object engine) {
                return EngineBridge.isInTasEligibleMatch(engine);
            }

            @Override
            public String getMapPath(Object engine) {
                return EngineBridge.getMapPath(engine);
            }

            @Override
            public int getTick(Object engine) {
                return EngineBridge.getTick(engine);
            }

            @Override
            public byte[] captureSaveBytes(Object engine) {
                return EngineBridge.captureInMemorySaveBytes(engine);
            }

            @Override
            public SavestateSidecar captureSidecar(Object engine, TasRng rng) {
                return EngineBridge.captureSidecar(engine, rng);
            }

            @Override
            public boolean loadSaveBytes(Object engine, byte[] bytes) {
                return EngineBridge.loadInMemorySaveBytes(engine, bytes);
            }

            @Override
            public boolean restoreSidecar(Object engine, SavestateSidecar sidecar, TasRng rng) {
                return EngineBridge.restoreSidecar(engine, sidecar, rng);
            }

            @Override
            public void enforcePostLoadInvariants(Object engine, float fixedDt) {
                EngineBridge.enforceSynchronousPathfinding(engine);
                EngineBridge.enforceFixedStepInvariants(engine, fixedDt);
            }
        };
    }

    private enum PendingType {
        SAVE_SLOT,
        LOAD_SLOT,
        REWIND_GREENZONE,
        REWIND_TICK_ZERO,
        LOAD_GREENZONE_TICK
    }

    private static final class PendingRequest {
        final PendingType type;
        final int slotIndex;
        final int targetTick;

        PendingRequest(PendingType type, int slotIndex) {
            this(type, slotIndex, -1);
        }

        PendingRequest(PendingType type, int slotIndex, int targetTick) {
            this.type = type;
            this.slotIndex = slotIndex;
            this.targetTick = targetTick;
        }
    }

    private final Savestate[] manualSlots = new Savestate[SLOT_COUNT];
    private final GreenzoneBuffer greenzone;
    private final EngineAccessor accessor;

    private volatile boolean restoringSavestate;
    private Savestate tickZeroAnchor;
    private PendingRequest pendingRequest;

    private long saveCount;
    private long totalSaveNanos;
    private long lastSaveLatencyNanos;
    private long maxSaveLatencyNanos;

    private long loadCount;
    private long totalLoadNanos;
    private long lastLoadLatencyNanos;
    private long maxLoadLatencyNanos;

    public SavestateManager(TasConfig config) {
        this(new GreenzoneBuffer(
                config.getGreenzoneIntervalTicks(),
                config.getGreenzoneMaxSnapshots(),
                config.getGreenzoneMaxMemoryBytes()),
                EngineAccessor.LIVE);
    }

    public SavestateManager(GreenzoneBuffer greenzone, EngineAccessor accessor) {
        this.greenzone = greenzone;
        this.accessor = accessor != null ? accessor : EngineAccessor.LIVE;
        this.restoringSavestate = false;
    }

    public boolean isRestoringSavestate() {
        return restoringSavestate;
    }

    public GreenzoneBuffer getGreenzone() {
        return greenzone;
    }

    public synchronized void resetForNewLevel() {
        for (int i = 0; i < SLOT_COUNT; i++) {
            manualSlots[i] = null;
        }
        tickZeroAnchor = null;
        greenzone.clear();
        pendingRequest = null;
    }

    /**
     * Captures an immutable Tick-0 anchor savestate immediately after a level finishes loading,
     * enabling instant same-session rewind/replay from tick 0 ({@code Shift+Backspace}) without
     * altering manual save/load latency statistics.
     */
    public Savestate captureTickZeroAnchor(Object engine, TasRng rng) {
        if (engine == null || !accessor.isTasEligibleMatch(engine)) {
            return null;
        }
        long startNanos = System.nanoTime();
        byte[] saveBytes = accessor.captureSaveBytes(engine);
        if (saveBytes == null || saveBytes.length == 0) {
            return null;
        }
        SavestateSidecar sidecar = accessor.captureSidecar(engine, rng);
        if (sidecar == null) {
            return null;
        }
        String mapPath = accessor.getMapPath(engine);
        long elapsedNanos = Math.max(0L, System.nanoTime() - startNanos);
        Savestate anchor = new Savestate(saveBytes, sidecar, mapPath, System.currentTimeMillis(), elapsedNanos);
        synchronized (this) {
            this.tickZeroAnchor = anchor;
        }
        if (greenzone.isAutoCaptureEnabled() || greenzone.getExact(0) != null) {
            greenzone.record(anchor);
        }
        TasLogger.info(String.format(
                Locale.ROOT,
                "Captured Tick-0 anchor: %s bytes=%d latencyMs=%.2f",
                sidecar.toSummaryString(),
                Integer.valueOf(anchor.getSaveByteCount()),
                Double.valueOf(anchor.getCaptureLatencyMs())));
        return anchor;
    }

    public synchronized Savestate getTickZeroAnchor() {
        return tickZeroAnchor;
    }

    public synchronized Savestate getSlot(int slotIndex) {
        if (slotIndex < 0 || slotIndex >= SLOT_COUNT) {
            return null;
        }
        return manualSlots[slotIndex];
    }

    public synchronized int getOccupiedSlotCount() {
        int count = 0;
        for (int i = 0; i < SLOT_COUNT; i++) {
            if (manualSlots[i] != null) {
                count++;
            }
        }
        return count;
    }

    public synchronized void requestSaveSlot(int slotIndex) {
        if (slotIndex >= 0 && slotIndex < SLOT_COUNT) {
            pendingRequest = new PendingRequest(PendingType.SAVE_SLOT, slotIndex);
        }
    }

    public synchronized void requestLoadSlot(int slotIndex) {
        if (slotIndex >= 0 && slotIndex < SLOT_COUNT) {
            pendingRequest = new PendingRequest(PendingType.LOAD_SLOT, slotIndex);
        }
    }

    public synchronized void requestRewindGreenzone() {
        pendingRequest = new PendingRequest(PendingType.REWIND_GREENZONE, -1);
    }

    public synchronized void requestRewindToTickZero() {
        pendingRequest = new PendingRequest(PendingType.REWIND_TICK_ZERO, -1);
    }

    public synchronized void requestLoadGreenzoneTick(int targetTick) {
        if (targetTick >= 0) {
            pendingRequest = new PendingRequest(PendingType.LOAD_GREENZONE_TICK, -1, targetTick);
        }
    }

    public synchronized boolean hasPendingRequest() {
        return pendingRequest != null;
    }

    public synchronized void clearPendingRequest() {
        pendingRequest = null;
    }

    /**
     * Executes any queued hotkey savestate action on the main engine thread at a clean tick boundary.
     *
     * @return {@code true} if a savestate load was performed (caller should skip stepping ticks this frame)
     */
    public boolean processPendingActions(Object engine, TasRuntime runtime) {
        PendingRequest req;
        synchronized (this) {
            req = pendingRequest;
            pendingRequest = null;
        }
        if (req == null || engine == null || !accessor.isTasEligibleMatch(engine)) {
            return false;
        }

        TasRng rng = runtime.getTasRng();
        TickController clock = runtime.getTickController();

        if (req.type == PendingType.SAVE_SLOT) {
            Savestate saved = saveToSlot(req.slotIndex, engine, rng);
            if (saved != null) {
                runtime.setStatusToast(String.format(
                        Locale.ROOT,
                        "SAVED Slot %d @T%d (%d B, %.2f ms)",
                        Integer.valueOf(req.slotIndex + 1),
                        Integer.valueOf(saved.getTick()),
                        Integer.valueOf(saved.getSaveByteCount()),
                        Double.valueOf(saved.getCaptureLatencyMs())));
            } else {
                runtime.setStatusToast("SAVE FAILED (Slot " + (req.slotIndex + 1) + ")");
            }
            return false;
        }

        if (req.type == PendingType.LOAD_SLOT) {
            Savestate target = getSlot(req.slotIndex);
            if (target == null) {
                runtime.setStatusToast("Slot " + (req.slotIndex + 1) + " is empty");
                return false;
            }
            boolean ok = restoreNow(engine, target, rng, clock, true, runtime);
            if (ok) {
                runtime.setStatusToast(String.format(
                        Locale.ROOT,
                        "LOADED Slot %d @T%d (%.2f ms)",
                        Integer.valueOf(req.slotIndex + 1),
                        Integer.valueOf(target.getTick()),
                        Double.valueOf(getLastLoadLatencyMs())));
            } else {
                runtime.setStatusToast("LOAD FAILED (Slot " + (req.slotIndex + 1) + ")");
            }
            return ok;
        }

        if (req.type == PendingType.REWIND_GREENZONE) {
            int currentTick = accessor.getTick(engine);
            Savestate target = greenzone.getPreviousBefore(currentTick);
            if (target == null && currentTick > 0) {
                target = getTickZeroAnchor();
            }
            if (target == null) {
                runtime.setStatusToast("No earlier Greenzone snapshot before T" + currentTick);
                return false;
            }
            boolean ok = restoreNow(engine, target, rng, clock, true, runtime);
            if (ok) {
                runtime.setStatusToast(String.format(
                        Locale.ROOT,
                        "GREENZONE -> T%d (%.2f ms)",
                        Integer.valueOf(target.getTick()),
                        Double.valueOf(getLastLoadLatencyMs())));
            } else {
                runtime.setStatusToast("GREENZONE LOAD FAILED");
            }
            return ok;
        }

        if (req.type == PendingType.REWIND_TICK_ZERO) {
            Savestate target = getTickZeroAnchor();
            if (target == null) {
                target = greenzone.getExact(0);
            }
            if (target == null) {
                runtime.setStatusToast("No Tick-0 anchor available (restart map)");
                return false;
            }
            boolean ok = restoreNow(engine, target, rng, clock, true, runtime);
            if (ok) {
                if (runtime.getReplayExporter().isPendingMovieExportFromT0()) {
                    if (runtime.getReplayExporter().startPendingMovieExportIfArmed(engine)) {
                        clock.setTurbo(true);
                        clock.setPaused(false);
                        runtime.setStatusToast("EXPORTING " + runtime.getReplayExporter().getTargetFile().getName()
                                + " (0 -> T" + runtime.getReplayExporter().getTargetEndTick() + ")...");
                    } else {
                        runtime.setStatusToast("EXPORT FAILED: " + runtime.getReplayExporter().getLastError());
                    }
                    return true;
                }
                String label = runtime.getMovieManager().getMode() == rwtas.movie.MovieMode.PLAYBACK
                        ? "REPLAY READY @T0"
                        : "REWOUND -> T0";
                runtime.setStatusToast(String.format(
                        Locale.ROOT,
                        "%s (%.2f ms)",
                        label,
                        Double.valueOf(getLastLoadLatencyMs())));
            } else {
                runtime.getReplayExporter().clearPendingMovieExport();
                runtime.setStatusToast("REWIND TO T0 FAILED");
            }
            return ok;
        }

        if (req.type == PendingType.LOAD_GREENZONE_TICK) {
            Savestate target = greenzone.getAtOrBefore(req.targetTick);
            if (target == null && req.targetTick == 0) {
                target = getTickZeroAnchor();
            }
            if (target == null) {
                runtime.setStatusToast("No Greenzone snapshot at/before T" + req.targetTick);
                return false;
            }
            boolean ok = restoreNow(engine, target, rng, clock, true, runtime);
            if (ok) {
                runtime.setStatusToast(String.format(
                        Locale.ROOT,
                        "GREENZONE -> T%d (%.2f ms)",
                        Integer.valueOf(target.getTick()),
                        Double.valueOf(getLastLoadLatencyMs())));
            } else {
                runtime.setStatusToast("GREENZONE LOAD FAILED (@T" + req.targetTick + ")");
            }
            return ok;
        }

        return false;
    }

    /** Captures a full immutable in-RAM savestate + sidecar and records latency stats. */
    public Savestate captureNow(Object engine, TasRng rng) {
        if (engine == null || !accessor.isTasEligibleMatch(engine)) {
            return null;
        }
        long startNanos = System.nanoTime();
        byte[] saveBytes = accessor.captureSaveBytes(engine);
        if (saveBytes == null || saveBytes.length == 0) {
            TasLogger.warn("Savestate capture produced empty GameSaver buffer.");
            return null;
        }
        SavestateSidecar sidecar = accessor.captureSidecar(engine, rng);
        if (sidecar == null) {
            TasLogger.warn("Savestate capture failed to build sidecar.");
            return null;
        }
        String mapPath = accessor.getMapPath(engine);
        long elapsedNanos = Math.max(0L, System.nanoTime() - startNanos);

        synchronized (this) {
            saveCount++;
            totalSaveNanos += elapsedNanos;
            lastSaveLatencyNanos = elapsedNanos;
            if (elapsedNanos > maxSaveLatencyNanos) {
                maxSaveLatencyNanos = elapsedNanos;
            }
        }
        return new Savestate(saveBytes, sidecar, mapPath, System.currentTimeMillis(), elapsedNanos);
    }

    public Savestate saveToSlot(int slotIndex, Object engine, TasRng rng) {
        if (slotIndex < 0 || slotIndex >= SLOT_COUNT) {
            return null;
        }
        Savestate state = captureNow(engine, rng);
        if (state == null) {
            return null;
        }
        synchronized (this) {
            manualSlots[slotIndex] = state;
        }
        // Also seed the Greenzone at this exact tick so rewinding knows about manual checkpoints.
        greenzone.record(state);
        TasLogger.info(String.format(
                Locale.ROOT,
                "Saved Slot %d: %s bytes=%d latencyMs=%.2f",
                Integer.valueOf(slotIndex + 1),
                state.getSidecar().toSummaryString(),
                Integer.valueOf(state.getSaveByteCount()),
                Double.valueOf(state.getCaptureLatencyMs())));
        return state;
    }

    /**
     * Explicitly captures the current exact-tick savestate and stores it directly in the
     * {@link GreenzoneBuffer} (replacing any existing snapshot at the same tick).
     */
    public Savestate captureToGreenzone(Object engine, TasRng rng) {
        Savestate state = captureNow(engine, rng);
        if (state == null) {
            return null;
        }
        greenzone.record(state);
        TasLogger.info(String.format(
                Locale.ROOT,
                "Captured exact Greenzone snapshot: %s bytes=%d latencyMs=%.2f",
                state.getSidecar().toSummaryString(),
                Integer.valueOf(state.getSaveByteCount()),
                Double.valueOf(state.getCaptureLatencyMs())));
        return state;
    }

    /**
     * Restores an in-RAM savestate + sidecar on the exact tick boundary.
     *
     * @param pauseAfterLoad when {@code true}, pauses {@link TickController} cleanly with zero backlog
     */
    public boolean restoreNow(
            Object engine,
            Savestate state,
            TasRng rng,
            TickController clock,
            boolean pauseAfterLoad) {
        return restoreNow(engine, state, rng, clock, pauseAfterLoad, null);
    }

    /**
     * Restores an in-RAM savestate + sidecar on the exact tick boundary and notifies
     * {@link rwtas.movie.MovieManager} (if {@code runtime} is provided) so {@code RECORD}/{@code READ_WRITE}
     * truncates future commands and increments rerecord count while {@code PLAYBACK} preserves the movie.
     */
    public boolean restoreNow(
            Object engine,
            Savestate state,
            TasRng rng,
            TickController clock,
            boolean pauseAfterLoad,
            TasRuntime runtime) {
        return restoreNow(engine, state, rng, clock, pauseAfterLoad, runtime, false);
    }

    /**
     * Restores an in-RAM savestate + sidecar on the exact tick boundary.
     *
     * @param preserveMovie when {@code true} (e.g. during a TAStudio seek), notifies {@link rwtas.movie.MovieManager}
     *                      without truncating future commands or incrementing rerecord count
     */
    public boolean restoreNow(
            Object engine,
            Savestate state,
            TasRng rng,
            TickController clock,
            boolean pauseAfterLoad,
            TasRuntime runtime,
            boolean preserveMovie) {
        if (engine == null || state == null || !accessor.isTasEligibleMatch(engine)) {
            return false;
        }
        String currentMap = accessor.getMapPath(engine);
        if (currentMap != null && !currentMap.isEmpty()
                && !state.getMapPath().isEmpty()
                && !currentMap.equals(state.getMapPath())) {
            TasLogger.warn("Refused cross-map savestate load: current='" + currentMap
                    + "' saved='" + state.getMapPath() + "'");
            return false;
        }

        long startNanos = System.nanoTime();
        restoringSavestate = true;
        try {
            if (!accessor.loadSaveBytes(engine, state.getSaveBytes())) {
                TasLogger.error("GameSaver in-memory load returned false for tick " + state.getTick(), null);
                return false;
            }
            if (!accessor.restoreSidecar(engine, state.getSidecar(), rng)) {
                TasLogger.error("Failed to restore TAS sidecar for tick " + state.getTick(), null);
                return false;
            }
            float fixedDt = clock != null ? clock.getFixedTickDt() : state.getSidecar().stepRate;
            accessor.enforcePostLoadInvariants(engine, fixedDt);
        } finally {
            restoringSavestate = false;
        }

        if (clock != null) {
            if (pauseAfterLoad) {
                clock.pauseAtExactBoundary();
            } else {
                clock.clearAccumulatorAndPending();
            }
        }

        long elapsedNanos = Math.max(0L, System.nanoTime() - startNanos);
        synchronized (this) {
            loadCount++;
            totalLoadNanos += elapsedNanos;
            lastLoadLatencyNanos = elapsedNanos;
            if (elapsedNanos > maxLoadLatencyNanos) {
                maxLoadLatencyNanos = elapsedNanos;
            }
        }
        TasLogger.info(String.format(
                Locale.ROOT,
                "Loaded savestate: %s bytes=%d latencyMs=%.2f",
                state.getSidecar().toSummaryString(),
                Integer.valueOf(state.getSaveByteCount()),
                Double.valueOf(elapsedNanos / 1_000_000.0)));
        if (runtime != null) {
            if (runtime.getReplayExporter().isExporting()) {
                runtime.getReplayExporter().abortExport("savestate_loaded");
            }
            if (runtime.getUnitTrailBuffer().isEnabled()) {
                if (runtime.isTrialMode()) {
                    if (runtime.getUnitTrailBuffer().getTotalPoints() > 0
                            || runtime.getUnitTrailBuffer().getEventCount() > 0) {
                        runtime.getUnitTrailBuffer().pruneAfterTick(state.getTick(), null);
                    }
                } else {
                    runtime.getUnitTrailBuffer().pruneAfterTick(
                            state.getTick(), EngineBridge.captureUnitTrailSamples(engine));
                }
            }
            runtime.getMovieManager().onSavestateLoaded(engine, state.getTick(), runtime, preserveMovie);
        }
        return true;
    }

    /**
     * Called immediately after each single simulation tick completes (outside {@code inSimTick},
     * on an exact tick boundary with zero step accumulator). Prunes stale future Greenzone snapshots when
     * branching after a reload, and captures auto-Greenzone snapshots every {@code N} ticks.
     */
    public void onAfterSimTick(Object engine, TasRng rng) {
        onAfterSimTick(engine, rng, false);
    }

    /**
     * Called immediately after each single simulation tick completes (outside {@code inSimTick},
     * on an exact tick boundary with zero step accumulator). When {@code preserveFutureGreenzone}
     * is {@code false}, prunes stale future Greenzone snapshots when branching after a reload;
     * when {@code true} (non-destructive TAStudio seek), preserves valid future snapshots.
     * Auto-Greenzone capture is skipped while {@link TasRuntime#isTrialMode()} is active.
     */
    public void onAfterSimTick(Object engine, TasRng rng, boolean preserveFutureGreenzone) {
        onAfterSimTick(engine, rng, preserveFutureGreenzone, TasRuntime.isCurrentlyTrialMode());
    }

    /**
     * Called immediately after each single simulation tick completes (outside {@code inSimTick},
     * on an exact tick boundary with zero step accumulator). When {@code skipAutoCapture} is
     * {@code true} (e.g. during lightweight {@code trialMode} sweeps), skips throwaway auto-Greenzone
     * capture while still pruning stale future snapshots on non-preserving branches.
     */
    public void onAfterSimTick(
            Object engine, TasRng rng, boolean preserveFutureGreenzone, boolean skipAutoCapture) {
        if (engine == null || restoringSavestate || !accessor.isTasEligibleMatch(engine)) {
            return;
        }
        int tick = accessor.getTick(engine);
        if (!preserveFutureGreenzone) {
            int newest = greenzone.getNewestTick();
            if (newest >= tick && tick > 0) {
                greenzone.truncateAtOrAfter(tick);
            }
        }
        if (!skipAutoCapture && greenzone.shouldAutoCapture(tick) && greenzone.getExact(tick) == null) {
            Savestate snap = captureNow(engine, rng);
            if (snap != null) {
                greenzone.record(snap);
            }
        }
    }

    public synchronized long getSaveCount() {
        return saveCount;
    }

    public synchronized long getLoadCount() {
        return loadCount;
    }

    public synchronized double getLastSaveLatencyMs() {
        return lastSaveLatencyNanos / 1_000_000.0;
    }

    public synchronized double getLastLoadLatencyMs() {
        return lastLoadLatencyNanos / 1_000_000.0;
    }

    public synchronized double getAvgSaveLatencyMs() {
        return saveCount > 0 ? (totalSaveNanos / (double) saveCount) / 1_000_000.0 : 0.0;
    }

    public synchronized double getAvgLoadLatencyMs() {
        return loadCount > 0 ? (totalLoadNanos / (double) loadCount) / 1_000_000.0 : 0.0;
    }

    public synchronized double getMaxSaveLatencyMs() {
        return maxSaveLatencyNanos / 1_000_000.0;
    }

    public synchronized double getMaxLoadLatencyMs() {
        return maxLoadLatencyNanos / 1_000_000.0;
    }
}
