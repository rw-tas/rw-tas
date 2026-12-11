package rwtas.core;

/**
 * Execution state of the deterministic TAS simulation clock.
 */
public enum TasMode {
    PAUSED,
    STEP_1,
    STEP_N,
    SLOWMO,
    PLAY,
    TURBO
}
