package rwtas.bridge;

/**
 * Unforgeable singleplayer session verification token issued exclusively by
 * {@link EngineBridge#verifySingleplayerSession(Object)}.
 *
 * <p>Package-private constructor guarantees no caller outside {@code rwtas.bridge} can forge
 * a guard; every sensitive telemetry, command, savestate, and HUD bridge fails closed immediately
 * whenever {@code guard == null} or the guard does not match the target engine instance.</p>
 */
public final class SingleplayerSessionGuard {

    private final Object engine;

    SingleplayerSessionGuard(Object engine) {
        this.engine = engine;
    }

    /** Returns {@code true} iff this guard was issued for the exact non-null {@code targetEngine} instance. */
    public boolean isForEngine(Object targetEngine) {
        return targetEngine != null && this.engine == targetEngine;
    }
}
