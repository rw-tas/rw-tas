package rwtas.core;

/**
 * Deterministic fixed-step simulation clock and TAS execution state machine.
 *
 * <p>Decouples LWJGL/Slick2D render frame rate from simulation ticks: camera, selection,
 * and order staging run smoothly every render frame while simulation advances strictly in
 * discrete {@code fixedTickDt} steps.</p>
 */
public final class TickController {

    private static final float[] SPEED_PRESETS = new float[]{
            0.1f, 0.25f, 0.5f, 1.0f, 2.0f, 4.0f, 10.0f
    };
    private static final int DEFAULT_SPEED_INDEX = 3; // 1.0x
    private static final int MAX_NORMAL_TICKS_PER_FRAME = 64;
    private static final int MAX_STEP_TICKS_PER_FRAME = 60;

    private final float fixedTickDt;
    private final int maxTurboTicksPerFrame;
    private final long turboFrameBudgetNanos;

    private boolean paused;
    private boolean turboEnabled;
    private int speedIndex;
    private int pendingSteps;
    private float accumulator;
    private long totalTicksStepped;

    public TickController(float fixedTickDt, int maxTurboTicksPerFrame, long turboFrameBudgetNanos, boolean startPaused) {
        this.fixedTickDt = fixedTickDt > 0.0f ? fixedTickDt : 1.0f;
        this.maxTurboTicksPerFrame = Math.max(1, maxTurboTicksPerFrame);
        this.turboFrameBudgetNanos = Math.max(1L, turboFrameBudgetNanos);
        this.speedIndex = DEFAULT_SPEED_INDEX;
        this.paused = startPaused;
        this.turboEnabled = false;
        this.pendingSteps = 0;
        this.accumulator = 0.0f;
        this.totalTicksStepped = 0L;
    }

    public synchronized void resetForNewLevel(boolean startPaused) {
        this.paused = startPaused;
        this.pendingSteps = 0;
        this.accumulator = 0.0f;
        this.totalTicksStepped = 0L;
    }

    public synchronized void togglePause() {
        this.paused = !this.paused;
        this.pendingSteps = 0;
        this.accumulator = 0.0f;
    }

    public synchronized void setPaused(boolean paused) {
        this.paused = paused;
        if (paused) {
            this.accumulator = 0.0f;
        }
    }

    /** Pauses cleanly on an exact tick boundary with zero pending steps or fractional backlog. */
    public synchronized void pauseAtExactBoundary() {
        this.paused = true;
        this.pendingSteps = 0;
        this.accumulator = 0.0f;
    }

    /** Clears pending step requests and fractional delta without changing pause/speed mode. */
    public synchronized void clearAccumulatorAndPending() {
        this.pendingSteps = 0;
        this.accumulator = 0.0f;
    }

    public synchronized void requestStep(int ticks) {
        if (ticks <= 0) {
            return;
        }
        this.paused = true;
        this.accumulator = 0.0f;
        this.pendingSteps += ticks;
    }

    public synchronized void increaseSpeed() {
        if (turboEnabled) {
            return;
        }
        if (speedIndex < SPEED_PRESETS.length - 1) {
            speedIndex++;
        } else {
            turboEnabled = true;
        }
    }

    public synchronized void decreaseSpeed() {
        if (turboEnabled) {
            turboEnabled = false;
            speedIndex = SPEED_PRESETS.length - 1;
        } else if (speedIndex > 0) {
            speedIndex--;
        }
    }

    public synchronized void toggleTurbo() {
        this.turboEnabled = !this.turboEnabled;
        this.accumulator = 0.0f;
    }

    public synchronized void setSpeedMultiplier(float multiplier) {
        this.turboEnabled = false;
        int best = DEFAULT_SPEED_INDEX;
        float bestDiff = Float.MAX_VALUE;
        for (int i = 0; i < SPEED_PRESETS.length; i++) {
            float diff = Math.abs(SPEED_PRESETS[i] - multiplier);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = i;
            }
        }
        this.speedIndex = best;
    }

    public synchronized void setTurbo(boolean enabled) {
        this.turboEnabled = enabled;
        this.accumulator = 0.0f;
    }

    public synchronized boolean isPaused() {
        return paused;
    }

    public synchronized boolean isTurbo() {
        return turboEnabled;
    }

    public synchronized float getFixedTickDt() {
        return fixedTickDt;
    }

    public synchronized float getSpeedMultiplier() {
        return SPEED_PRESETS[speedIndex];
    }

    public synchronized int getPendingSteps() {
        return pendingSteps;
    }

    public synchronized long getTotalTicksStepped() {
        return totalTicksStepped;
    }

    public synchronized TasMode getMode() {
        return computeCurrentMode();
    }

    public synchronized String getSpeedLabel() {
        if (turboEnabled) {
            return "TURBO";
        }
        float s = SPEED_PRESETS[speedIndex];
        if (s == (int) s) {
            return ((int) s) + ".0x";
        }
        return s + "x";
    }

    /**
     * Executes zero or more fixed-{@code dt} ticks for the current render frame.
     *
     * @param frameDelta       raw Slick2D frame delta (at 60Hz units, typically ~1.0F at 60 FPS)
     * @param maxAllowedTicks  optional hard upper bound for this frame (e.g. verification stop tick); {@code <= 0} for no cap
     * @param singleTickAction invoked once per simulation tick with exact {@code fixedTickDt}
     * @return number of simulation ticks executed during this render frame
     */
    public int runFrame(float frameDelta, int maxAllowedTicks, Runnable singleTickAction) {
        return runFrame(frameDelta, maxAllowedTicks, singleTickAction, NanoClock.SYSTEM);
    }

    public int runFrame(float frameDelta, int maxAllowedTicks, Runnable singleTickAction, NanoClock clock) {
        float clampedDelta = Math.max(0.0f, Math.min(3.0f, frameDelta));

        int executed = 0;
        boolean runTurboLoop = false;
        boolean enteredPaused = false;
        int ticksToRun = 0;

        synchronized (this) {
            enteredPaused = paused;
            if (paused) {
                if (pendingSteps <= 0) {
                    return 0;
                }
                ticksToRun = Math.min(pendingSteps, MAX_STEP_TICKS_PER_FRAME);
                if (maxAllowedTicks > 0) {
                    ticksToRun = Math.min(ticksToRun, maxAllowedTicks);
                }
                pendingSteps -= ticksToRun;
            } else if (turboEnabled) {
                runTurboLoop = true;
            } else {
                float scale = SPEED_PRESETS[speedIndex];
                this.accumulator += clampedDelta * scale;
                // Cap accumulator backlog to avoid spiral-of-death after pauses/hitches.
                float maxBacklog = fixedTickDt * MAX_NORMAL_TICKS_PER_FRAME;
                if (this.accumulator > maxBacklog) {
                    this.accumulator = maxBacklog;
                }
                while (this.accumulator >= fixedTickDt && ticksToRun < MAX_NORMAL_TICKS_PER_FRAME) {
                    if (maxAllowedTicks > 0 && ticksToRun >= maxAllowedTicks) {
                        break;
                    }
                    this.accumulator -= fixedTickDt;
                    ticksToRun++;
                }
            }
        }

        if (runTurboLoop) {
            long start = clock.nanoTime();
            int cap = maxTurboTicksPerFrame;
            if (maxAllowedTicks > 0) {
                cap = Math.min(cap, maxAllowedTicks);
            }
            for (int i = 0; i < cap; i++) {
                singleTickAction.run();
                executed++;
                if (isPaused() || clock.nanoTime() - start >= turboFrameBudgetNanos) {
                    break;
                }
            }
        } else {
            for (int i = 0; i < ticksToRun; i++) {
                singleTickAction.run();
                executed++;
                if (!enteredPaused && isPaused()) {
                    break;
                }
            }
        }

        synchronized (this) {
            this.totalTicksStepped += executed;
        }
        return executed;
    }

    private TasMode computeCurrentMode() {
        if (paused) {
            if (pendingSteps == 1) {
                return TasMode.STEP_1;
            }
            if (pendingSteps > 1) {
                return TasMode.STEP_N;
            }
            return TasMode.PAUSED;
        }
        if (turboEnabled) {
            return TasMode.TURBO;
        }
        return SPEED_PRESETS[speedIndex] < 1.0f ? TasMode.SLOWMO : TasMode.PLAY;
    }

    @FunctionalInterface
    public interface NanoClock {
        long nanoTime();

        NanoClock SYSTEM = new NanoClock() {
            @Override
            public long nanoTime() {
                return System.nanoTime();
            }
        };
    }
}
