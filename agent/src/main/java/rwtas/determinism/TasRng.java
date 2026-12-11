package rwtas.determinism;

/**
 * Deterministic, savestate-serializable SplitMix64 PRNG used inside simulation ticks
 * to replace RW's unseeded AI Random / Math.random() calls while isolating render-frame RNG.
 *
 * <p>Declared strictfp so float/double conversions are identical across 32-bit Java 8 and 64-bit Java 13.</p>
 */
public final strictfp class TasRng {

    private static final double DOUBLE_UNIT = 0x1.0p-53; // 1.0 / (1L << 53)
    private static final float FLOAT_UNIT = 0x1.0p-24f;  // 1.0f / (1 << 24)

    private static final ThreadLocal<Integer> SIM_TICK_DEPTH = new ThreadLocal<Integer>() {
        @Override
        protected Integer initialValue() {
            return Integer.valueOf(0);
        }
    };

    private long state;
    private long callCount;

    public TasRng(long initialSeed) {
        seed(initialSeed);
    }

    public static void enterSimTick() {
        SIM_TICK_DEPTH.set(Integer.valueOf(SIM_TICK_DEPTH.get().intValue() + 1));
    }

    public static void exitSimTick() {
        int current = SIM_TICK_DEPTH.get().intValue();
        SIM_TICK_DEPTH.set(Integer.valueOf(current > 1 ? current - 1 : 0));
    }

    public static boolean isInSimTick() {
        return SIM_TICK_DEPTH.get().intValue() > 0;
    }

    public synchronized void seed(long seed) {
        // Mix the 32-bit RW global seed cleanly into full 64-bit SplitMix64 state.
        this.state = mix64(seed ^ 0x9E3779B97F4A7C15L);
        this.callCount = 0L;
    }

    public synchronized long getState() {
        return state;
    }

    public synchronized long getCallCount() {
        return callCount;
    }

    public synchronized void restore(long savedState, long savedCallCount) {
        this.state = savedState;
        this.callCount = savedCallCount;
    }

    public synchronized long nextLong() {
        callCount++;
        state += 0x9E3779B97F4A7C15L;
        return mix64(state);
    }

    public int nextInt(int bound) {
        if (bound <= 0) {
            return 0;
        }
        // Rejection-sampled modulo to avoid bias, deterministic across all JVMs.
        int m = bound - 1;
        if ((bound & m) == 0) {
            return (int) ((nextLong() >>> 33) & m);
        }
        int bits;
        int val;
        do {
            bits = (int) (nextLong() >>> 33); // 31-bit non-negative int
            val = bits % bound;
        } while (bits - val + m < 0);
        return val;
    }

    public int nextIntRangeInclusive(int min, int max) {
        if (max <= min) {
            return min;
        }
        long span = (long) max - (long) min + 1L;
        if (span <= Integer.MAX_VALUE) {
            return min + nextInt((int) span);
        }
        long r = (nextLong() >>> 1) % span;
        return (int) (min + r);
    }

    public float nextFloat() {
        return (int) (nextLong() >>> 40) * FLOAT_UNIT;
    }

    public float nextFloatRange(float min, float max) {
        return nextFloat() * (max - min) + min;
    }

    public double nextDouble() {
        return (nextLong() >>> 11) * DOUBLE_UNIT;
    }

    private static long mix64(long z) {
        long x = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        x = (x ^ (x >>> 27)) * 0x94D049BB133111EBL;
        return x ^ (x >>> 31);
    }
}
