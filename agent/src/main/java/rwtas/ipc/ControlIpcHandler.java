package rwtas.ipc;

import rwtas.bridge.EngineBridge;
import rwtas.core.SeekController;
import rwtas.core.TasRuntime;
import rwtas.core.TickController;
import rwtas.hud.HotkeyConfig;
import rwtas.hud.SlickHudOverlay;
import rwtas.movie.MinimalJson;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Package-internal handler for {@code telemetry.subscribe}, {@code control.*},
 * {@code seek.*}, {@code hotkeys.*}, and {@code overlay.*} IPC methods.
 */
final class ControlIpcHandler {

    private ControlIpcHandler() {
    }

    static Map<String, Object> handleTelemetrySubscribe(
            Map<String, Object> params, TasIpcServer.ClientSession session) {
        int intervalMs = MinimalJson.getInt(params, "intervalMs", 100);
        boolean includeUnits = MinimalJson.getBoolean(params, "includeUnits", false);
        session.lastSentGreenzoneVersion = -1L;
        if (intervalMs <= 0) {
            session.telemetryIntervalMs = 0;
            session.telemetryIncludeUnits = false;
        } else {
            session.telemetryIntervalMs = Math.max(50, Math.min(intervalMs, 5000));
            session.telemetryIncludeUnits = includeUnits;
        }
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("subscribed", Boolean.valueOf(session.telemetryIntervalMs > 0));
        res.put("intervalMs", Integer.valueOf(session.telemetryIntervalMs));
        res.put("includeUnits", Boolean.valueOf(session.telemetryIncludeUnits));
        return res;
    }

    static Object handleControl(
            String method,
            Map<String, Object> params,
            Object engine,
            TasRuntime runtime,
            boolean inMatch) throws TasIpcDispatcher.RpcException {
        TickController clock = runtime.getTickController();
        if ("control.pause".equals(method)) {
            runtime.getSeekController().cancel(runtime, "paused");
            runtime.getMovieLinter().cancel(runtime, "paused");
            clock.setPaused(true);
            runtime.setStatusToast("TAS PAUSED (IPC)");
            return TasIpcDispatcher.okMap("paused", Boolean.TRUE);
        }
        if ("control.resume".equals(method)) {
            clock.setPaused(false);
            runtime.setStatusToast("TAS RESUMED (" + clock.getSpeedLabel() + ")");
            return TasIpcDispatcher.okMap("paused", Boolean.FALSE);
        }
        if ("control.togglePause".equals(method)) {
            if (runtime.getSeekController().isActive() || runtime.getMovieLinter().isActive()) {
                runtime.getSeekController().cancel(runtime, "paused");
                runtime.getMovieLinter().cancel(runtime, "paused");
                return TasIpcDispatcher.okMap("paused", Boolean.TRUE);
            }
            clock.togglePause();
            runtime.setStatusToast(clock.isPaused() ? "TAS PAUSED" : ("TAS RESUMED (" + clock.getSpeedLabel() + ")"));
            return TasIpcDispatcher.okMap("paused", Boolean.valueOf(clock.isPaused()));
        }
        if ("control.step".equals(method)) {
            int ticks = MinimalJson.getInt(params, "ticks", 1);
            if (ticks <= 0 || ticks > 100000) {
                throw new TasIpcDispatcher.RpcException(-32602, "ticks must be in 1..100000");
            }
            clock.requestStep(ticks);
            return TasIpcDispatcher.okMap("pendingSteps", Integer.valueOf(clock.getPendingSteps()));
        }
        if ("control.setSpeed".equals(method)) {
            float mult = MinimalJson.getFloat(params, "multiplier", 1.0f);
            clock.setSpeedMultiplier(mult);
            runtime.setStatusToast("Speed: " + clock.getSpeedLabel());
            return TasIpcDispatcher.okMap("speedLabel", clock.getSpeedLabel());
        }
        if ("control.setTurbo".equals(method)) {
            boolean enabled = MinimalJson.getBoolean(params, "enabled", false);
            clock.setTurbo(enabled);
            runtime.setStatusToast(enabled ? "TURBO ON" : ("Speed: " + clock.getSpeedLabel()));
            return TasIpcDispatcher.okMap("turbo", Boolean.valueOf(clock.isTurbo()));
        }
        if ("control.setTrialMode".equals(method)) {
            boolean enabled = MinimalJson.getBoolean(params, "enabled", false);
            runtime.setTrialMode(enabled);
            return TasIpcDispatcher.okMap("trialMode", Boolean.valueOf(runtime.isTrialMode()));
        }
        if ("control.dismissModal".equals(method)) {
            TasIpcDispatcher.requireInMatch(inMatch);
            EngineBridge.clearModalOpen(engine);
            return TasIpcDispatcher.okMap("modalOpen", Boolean.valueOf(EngineBridge.isModalOpen(engine)));
        }
        throw new TasIpcDispatcher.RpcException(-32601, "Method not found: " + method);
    }

    static Object handleSeek(
            String method,
            Map<String, Object> params,
            Object engine,
            TasRuntime runtime,
            boolean inMatch) throws TasIpcDispatcher.RpcException {
        if ("seek.toTick".equals(method)) {
            TasIpcDispatcher.requireInMatch(inMatch);
            int targetTick = MinimalJson.getInt(params, "tick", -1);
            if (targetTick < 0) {
                throw new TasIpcDispatcher.RpcException(-32602, "tick must be >= 0");
            }
            boolean forceReload = MinimalJson.getBoolean(params, "forceReload", false);
            int reloadBefore = MinimalJson.getInt(params, "reloadBeforeTick", targetTick);
            boolean stopOnOutcome = MinimalJson.getBoolean(params, "stopOnOutcome", false);
            SeekController.SeekStartResult sr = runtime.getSeekController().startSeek(
                    targetTick, engine, runtime, forceReload, reloadBefore, stopOnOutcome);
            if (!sr.ok) {
                throw new TasIpcDispatcher.RpcException(-32006, sr.error != null ? sr.error : "Seek failed");
            }
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("ok", Boolean.TRUE);
            res.put("reachedImmediately", Boolean.valueOf(sr.reachedImmediately));
            res.put("currentTick", Integer.valueOf(sr.currentTick));
            res.put("targetTick", Integer.valueOf(sr.targetTick));
            res.put("loadedSnapshotTick", Integer.valueOf(sr.loadedSnapshotTick));
            return res;
        }
        if ("seek.cancel".equals(method)) {
            boolean cancelled = runtime.getSeekController().cancel(runtime, "ipc");
            return TasIpcDispatcher.okMap("cancelled", Boolean.valueOf(cancelled));
        }
        throw new TasIpcDispatcher.RpcException(-32601, "Method not found: " + method);
    }

    static Object handleHotkeys(
            String method,
            Map<String, Object> params,
            TasRuntime runtime) throws TasIpcDispatcher.RpcException {
        HotkeyConfig hk = runtime.getHotkeyManager().getHotkeyConfig();
        if ("hotkeys.get".equals(method)) {
            return hk.toTelemetryMap();
        }
        if ("hotkeys.set".equals(method)) {
            String preset = MinimalJson.getString(params, "preset", null);
            if (preset != null && !preset.trim().isEmpty() && !hk.applyPreset(preset)) {
                throw new TasIpcDispatcher.RpcException(-32602, "Unknown hotkey preset: " + preset);
            }
            Map<String, Object> bindingsObj = MinimalJson.getObject(params, "bindings");
            if (bindingsObj != null) {
                for (Map.Entry<String, Object> entry : bindingsObj.entrySet()) {
                    HotkeyConfig.Action action = HotkeyConfig.Action.fromKey(entry.getKey());
                    if (action == null) {
                        throw new TasIpcDispatcher.RpcException(-32602, "Unknown hotkey action: " + entry.getKey());
                    }
                    Object val = entry.getValue();
                    if (val instanceof Number) {
                        hk.setKeyCode(action, ((Number) val).intValue());
                    } else if (val instanceof String) {
                        if (!hk.setKeyBySpec(action, (String) val)) {
                            throw new TasIpcDispatcher.RpcException(
                                    -32602, "Invalid key spec '" + val + "' for " + action.propertyKey);
                        }
                    } else {
                        throw new TasIpcDispatcher.RpcException(-32602, "Invalid key value for " + action.propertyKey);
                    }
                }
            }
            boolean saved = false;
            if (MinimalJson.getBoolean(params, "save", false)) {
                String path = MinimalJson.getString(params, "file", null);
                File target = (path != null && !path.trim().isEmpty()) ? new File(path.trim()) : null;
                saved = hk.saveToFile(target);
            }
            runtime.setStatusToast("HOTKEYS UPDATED (" + hk.getPresetName() + ")");
            Map<String, Object> out = hk.toTelemetryMap();
            out.put("ok", Boolean.TRUE);
            out.put("saved", Boolean.valueOf(saved));
            return out;
        }
        throw new TasIpcDispatcher.RpcException(-32601, "Method not found: " + method);
    }

    static Object handleOverlay(
            String method,
            Map<String, Object> params,
            TasRuntime runtime) throws TasIpcDispatcher.RpcException {
        SlickHudOverlay hud = runtime.getHudOverlay();
        if ("overlay.getConfig".equals(method)) {
            return StateSnapshotBuilder.buildOverlayConfigMap(hud);
        }
        if ("overlay.setConfig".equals(method)) {
            if (params != null && params.containsKey("waypointOverlay")) {
                hud.setWaypointOverlayEnabled(MinimalJson.getBoolean(params, "waypointOverlay", false));
            }
            if (params != null && params.containsKey("lookaheadTicks")) {
                hud.setWaypointOverlayLookaheadTicks(MinimalJson.getInt(params, "lookaheadTicks", 300));
            }
            if (params != null && params.containsKey("attackRangeRings")) {
                hud.setAttackRangeRingsEnabled(MinimalJson.getBoolean(params, "attackRangeRings", false));
            }
            if (params != null && params.containsKey("sightRangeRings")) {
                hud.setSightRangeRingsEnabled(MinimalJson.getBoolean(params, "sightRangeRings", false));
            }
            if (params != null && params.containsKey("ringScope")) {
                hud.setRingScope(MinimalJson.getString(params, "ringScope", "selected"));
            }
            if (params != null && params.containsKey("astarPaths")) {
                hud.setAstarPathsEnabled(MinimalJson.getBoolean(params, "astarPaths", false));
            }
            Map<String, Object> out = StateSnapshotBuilder.buildOverlayConfigMap(hud);
            out.put("ok", Boolean.TRUE);
            return out;
        }
        throw new TasIpcDispatcher.RpcException(-32601, "Method not found: " + method);
    }
}
