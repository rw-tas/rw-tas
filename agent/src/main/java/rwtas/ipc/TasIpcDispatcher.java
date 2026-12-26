package rwtas.ipc;

import rwtas.bridge.EngineBridge;
import rwtas.core.TasRuntime;
import rwtas.movie.MovieManager;
import rwtas.movie.TasMovie;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Package-internal main-thread JSON-RPC 2.0 routing entry point for {@link TasIpcServer}.
 *
 * <p>Enforces the multiplayer lockout guard and delegates method namespaces to cohesive
 * package-private handlers ({@link ControlIpcHandler}, {@link MovieIpcHandler},
 * {@link MemoryIpcHandler}, {@link SavestateReplayIpcHandler}, {@link StateSnapshotBuilder}).</p>
 */
final class TasIpcDispatcher {

    static final int ERR_MULTIPLAYER_LOCKED = -32010;

    static final class RpcException extends Exception {
        private static final long serialVersionUID = 1L;
        final int code;

        RpcException(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    private TasIpcDispatcher() {
    }

    static Object dispatch(
            String method,
            Map<String, Object> params,
            TasIpcServer.ClientSession session,
            Object engine,
            TasRuntime runtime,
            int boundPort) throws RpcException {
        boolean mpLocked = isMultiplayerLocked(engine, runtime);
        if (mpLocked && engine != null) {
            runtime.disarmForMultiplayer();
        }
        boolean inMatch = !mpLocked && engine != null && EngineBridge.isInTasEligibleMatch(engine);

        if ("ping".equals(method)) {
            return StateSnapshotBuilder.buildPingResponse(inMatch, mpLocked, boundPort, runtime);
        }
        if ("state.get".equals(method)) {
            return StateSnapshotBuilder.buildStateSnapshot(engine, runtime, params);
        }
        if (mpLocked) {
            throw new RpcException(ERR_MULTIPLAYER_LOCKED, "RW-TAS is strictly disabled in multiplayer");
        }
        if ("telemetry.subscribe".equals(method)) {
            return ControlIpcHandler.handleTelemetrySubscribe(params, session);
        }
        if (method.startsWith("control.")) {
            return ControlIpcHandler.handleControl(method, params, engine, runtime, inMatch);
        }
        if (method.startsWith("movie.")) {
            return MovieIpcHandler.handleMovie(method, params, engine, runtime, inMatch);
        }
        if (method.startsWith("seek.")) {
            return ControlIpcHandler.handleSeek(method, params, engine, runtime, inMatch);
        }
        if (method.startsWith("savestate.")) {
            return SavestateReplayIpcHandler.handleSavestate(method, params, engine, runtime, inMatch);
        }
        if (method.startsWith("memory.") || "hash.capture".equals(method)) {
            return MemoryIpcHandler.handleMemoryAndHash(method, params, engine, runtime, inMatch);
        }
        if (method.startsWith("replay.")) {
            return SavestateReplayIpcHandler.handleReplay(method, params, engine, runtime, inMatch);
        }
        if (method.startsWith("hotkeys.")) {
            return ControlIpcHandler.handleHotkeys(method, params, runtime);
        }
        if (method.startsWith("overlay.")) {
            return ControlIpcHandler.handleOverlay(method, params, runtime);
        }
        throw new RpcException(-32601, "Method not found: " + method);
    }

    static boolean isMultiplayerLocked(Object engine, TasRuntime runtime) {
        return runtime.isMultiplayerLocked() || (engine != null && EngineBridge.isMultiplayer(engine));
    }

    static Map<String, Object> buildStateSnapshot(Object engine, TasRuntime runtime) {
        return StateSnapshotBuilder.buildStateSnapshot(engine, runtime);
    }

    static void requireInMatch(boolean inMatch) throws RpcException {
        if (!inMatch) {
            throw new RpcException(-32001, "Not currently in a TAS-eligible match");
        }
    }

    static TasMovie requireActiveMovie(MovieManager mm) throws RpcException {
        TasMovie m = mm.getActiveMovie();
        if (m == null) {
            throw new RpcException(-32002, "No active .rwtas movie (start recording or load a movie first)");
        }
        return m;
    }

    static Map<String, Object> okMap(String key, Object val) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("ok", Boolean.TRUE);
        m.put(key, val);
        return m;
    }
}
