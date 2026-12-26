package rwtas.ipc;

import rwtas.bridge.EngineBridge;
import rwtas.core.SeekController;
import rwtas.core.TasRuntime;
import rwtas.core.TickController;
import rwtas.core.UnitTrailBuffer;
import rwtas.determinism.StateHasher;
import rwtas.hud.HotkeyConfig;
import rwtas.hud.SlickHudOverlay;
import rwtas.movie.MinimalJson;
import rwtas.movie.MovieHeader;
import rwtas.movie.MovieLinter;
import rwtas.movie.MovieManager;
import rwtas.movie.MovieMode;
import rwtas.movie.RwtasCodec;
import rwtas.movie.TasCommand;
import rwtas.movie.TasMovie;
import rwtas.movie.UnitMetadata;
import rwtas.replay.ReplayExporter;
import rwtas.replay.ReplayImporter;
import rwtas.savestate.GreenzoneBuffer;
import rwtas.savestate.Savestate;
import rwtas.savestate.SavestateManager;
import rwtas.savestate.SavestateSidecar;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Package-internal main-thread JSON-RPC 2.0 dispatcher and state/movie snapshot builder
 * for {@link TasIpcServer}.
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
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("pong", Boolean.TRUE);
            res.put("arch", GreenzoneBuffer.is32BitJvm() ? "32-bit" : "64-bit");
            res.put("inMatch", Boolean.valueOf(inMatch));
            res.put("multiplayerLocked", Boolean.valueOf(mpLocked));
            res.put("ipcPort", Integer.valueOf(boundPort));
            res.put("health", runtime.getHookHealth().toTelemetryMap());
            return res;
        }
        if ("state.get".equals(method)) {
            return buildStateSnapshot(engine, runtime);
        }
        if (mpLocked) {
            throw new RpcException(ERR_MULTIPLAYER_LOCKED, "RW-TAS is strictly disabled in multiplayer");
        }
        if ("telemetry.subscribe".equals(method)) {
            return handleTelemetrySubscribe(params, session);
        }
        if (method.startsWith("control.")) {
            return handleControl(method, params, engine, runtime, inMatch);
        }
        if (method.startsWith("movie.")) {
            return handleMovie(method, params, engine, runtime, inMatch);
        }
        if (method.startsWith("seek.")) {
            return handleSeek(method, params, engine, runtime, inMatch);
        }
        if (method.startsWith("savestate.")) {
            return handleSavestate(method, params, engine, runtime, inMatch);
        }
        if (method.startsWith("memory.") || "hash.capture".equals(method)) {
            return handleMemoryAndHash(method, params, engine, runtime, inMatch);
        }
        if (method.startsWith("replay.")) {
            return handleReplay(method, params, engine, runtime, inMatch);
        }
        if (method.startsWith("hotkeys.")) {
            return handleHotkeys(method, params, runtime);
        }
        if (method.startsWith("overlay.")) {
            return handleOverlay(method, params, runtime);
        }
        throw new RpcException(-32601, "Method not found: " + method);
    }

    private static Map<String, Object> handleTelemetrySubscribe(
            Map<String, Object> params, TasIpcServer.ClientSession session) {
        int intervalMs = MinimalJson.getInt(params, "intervalMs", 100);
        boolean includeUnits = MinimalJson.getBoolean(params, "includeUnits", false);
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

    private static Object handleControl(
            String method,
            Map<String, Object> params,
            Object engine,
            TasRuntime runtime,
            boolean inMatch) throws RpcException {
        TickController clock = runtime.getTickController();
        if ("control.pause".equals(method)) {
            runtime.getSeekController().cancel(runtime, "paused");
            runtime.getMovieLinter().cancel(runtime, "paused");
            clock.setPaused(true);
            runtime.setStatusToast("TAS PAUSED (IPC)");
            return okMap("paused", Boolean.TRUE);
        }
        if ("control.resume".equals(method)) {
            clock.setPaused(false);
            runtime.setStatusToast("TAS RESUMED (" + clock.getSpeedLabel() + ")");
            return okMap("paused", Boolean.FALSE);
        }
        if ("control.togglePause".equals(method)) {
            if (runtime.getSeekController().isActive() || runtime.getMovieLinter().isActive()) {
                runtime.getSeekController().cancel(runtime, "paused");
                runtime.getMovieLinter().cancel(runtime, "paused");
                return okMap("paused", Boolean.TRUE);
            }
            clock.togglePause();
            runtime.setStatusToast(clock.isPaused() ? "TAS PAUSED" : ("TAS RESUMED (" + clock.getSpeedLabel() + ")"));
            return okMap("paused", Boolean.valueOf(clock.isPaused()));
        }
        if ("control.step".equals(method)) {
            int ticks = MinimalJson.getInt(params, "ticks", 1);
            if (ticks <= 0 || ticks > 100000) {
                throw new RpcException(-32602, "ticks must be in 1..100000");
            }
            clock.requestStep(ticks);
            return okMap("pendingSteps", Integer.valueOf(clock.getPendingSteps()));
        }
        if ("control.setSpeed".equals(method)) {
            float mult = MinimalJson.getFloat(params, "multiplier", 1.0f);
            clock.setSpeedMultiplier(mult);
            runtime.setStatusToast("Speed: " + clock.getSpeedLabel());
            return okMap("speedLabel", clock.getSpeedLabel());
        }
        if ("control.setTurbo".equals(method)) {
            boolean enabled = MinimalJson.getBoolean(params, "enabled", false);
            clock.setTurbo(enabled);
            runtime.setStatusToast(enabled ? "TURBO ON" : ("Speed: " + clock.getSpeedLabel()));
            return okMap("turbo", Boolean.valueOf(clock.isTurbo()));
        }
        if ("control.dismissModal".equals(method)) {
            requireInMatch(inMatch);
            EngineBridge.clearModalOpen(engine);
            return okMap("modalOpen", Boolean.valueOf(EngineBridge.isModalOpen(engine)));
        }
        throw new RpcException(-32601, "Method not found: " + method);
    }

    private static Object handleMovie(
            String method,
            Map<String, Object> params,
            Object engine,
            TasRuntime runtime,
            boolean inMatch) throws RpcException {
        MovieManager mm = runtime.getMovieManager();
        if ("movie.get".equals(method)) {
            return buildMovieSnapshot(mm);
        }
        if ("movie.setMode".equals(method)) {
            return handleMovieSetMode(params, engine, runtime, mm, inMatch);
        }
        if ("movie.startRecording".equals(method)) {
            requireInMatch(inMatch);
            TasMovie movie = mm.startNewRecording(engine, runtime.getConfig());
            runtime.setStatusToast("RECORDING .rwtas (IPC)");
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("ok", Boolean.TRUE);
            res.put("mode", mm.getMode().name());
            res.put("seed", Integer.valueOf(movie.getHeader().getInitialSeed()));
            return res;
        }
        if ("movie.save".equals(method)) {
            String path = MinimalJson.getString(params, "path", null);
            File target = (path != null && !path.trim().isEmpty()) ? new File(path.trim()) : null;
            File saved = mm.saveActiveMovie(target);
            if (saved == null) {
                throw new RpcException(-32002, "No active movie to save (or save failed)");
            }
            runtime.setStatusToast("SAVED " + saved.getName());
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("ok", Boolean.TRUE);
            res.put("path", saved.getAbsolutePath());
            res.put("commandCount", Integer.valueOf(mm.getMovieCommandCount()));
            return res;
        }
        if ("movie.load".equals(method)) {
            String path = MinimalJson.getString(params, "path", null);
            if (path != null && !path.trim().isEmpty()) {
                mm.setMovieFile(new File(path.trim()));
            }
            boolean ok = mm.reloadMovieFromDisk(inMatch ? engine : null, runtime.getTasRng());
            if (!ok) {
                throw new RpcException(-32002, "Failed to load .rwtas movie file");
            }
            if (inMatch) {
                runtime.getSavestateManager().getGreenzone().truncateAfter(0);
                if (EngineBridge.getTick(engine) == 0) {
                    runtime.getSavestateManager().captureTickZeroAnchor(engine, runtime.getTasRng());
                }
            }
            runtime.setStatusToast("LOADED .rwtas -> PLAYBACK");
            return buildMovieSnapshot(mm);
        }
        if ("movie.clearStaged".equals(method)) {
            requireInMatch(inMatch);
            int cleared = mm.clearStagedPlayerCommands(engine);
            return okMap("cleared", Integer.valueOf(cleared));
        }
        if ("movie.verify".equals(method)
                || "movie.remap".equals(method)
                || "movie.lintReport".equals(method)
                || "movie.applyLint".equals(method)
                || "movie.lintCancel".equals(method)) {
            return handleMovieLint(method, params, engine, runtime, mm, inMatch);
        }
        return handleMovieEdits(method, params, engine, runtime, mm, inMatch);
    }

    private static Object handleMovieSetMode(
            Map<String, Object> params,
            Object engine,
            TasRuntime runtime,
            MovieManager mm,
            boolean inMatch) throws RpcException {
        String modeStr = MinimalJson.getString(params, "mode", "");
        MovieMode target = MovieMode.parseOrDefault(modeStr, null);
        if (target == null) {
            throw new RpcException(-32602, "Invalid movie mode: " + modeStr);
        }
        if (target == MovieMode.RECORD && mm.getActiveMovie() == null) {
            requireInMatch(inMatch);
            mm.startNewRecording(engine, runtime.getConfig());
        } else if (target == MovieMode.OFF) {
            if (mm.getMode() != MovieMode.OFF) {
                mm.toggleStartStopRecording(engine, runtime.getConfig());
            }
        } else if (mm.getActiveMovie() != null) {
            if (target == MovieMode.PLAYBACK && mm.getMode() != MovieMode.PLAYBACK) {
                mm.toggleReadOnlyOrBranch(engine, runtime.getConfig());
            } else if (target == MovieMode.READ_WRITE && mm.getMode() != MovieMode.READ_WRITE) {
                if (mm.getMode() == MovieMode.RECORD) {
                    mm.toggleReadOnlyOrBranch(engine, runtime.getConfig());
                }
                if (mm.getMode() == MovieMode.PLAYBACK) {
                    mm.toggleReadOnlyOrBranch(engine, runtime.getConfig());
                }
            }
        } else {
            throw new RpcException(-32002, "No active movie loaded");
        }
        runtime.setStatusToast("MOVIE MODE: " + mm.getMode());
        return okMap("mode", mm.getMode().name());
    }

    private static Object handleMovieEdits(
            String method,
            Map<String, Object> params,
            Object engine,
            TasRuntime runtime,
            MovieManager mm,
            boolean inMatch) throws RpcException {
        if ("movie.addCommand".equals(method)) {
            TasMovie movie = requireActiveMovie(mm);
            Map<String, Object> cmdObj = MinimalJson.getObject(params, "command");
            if (cmdObj == null) {
                throw new RpcException(-32602, "Missing 'command' object");
            }
            TasCommand cmd = RwtasCodec.decodeCommand(cmdObj);
            if (cmd.isNoOp()) {
                throw new RpcException(-32602, "Command is a no-op");
            }
            movie.addCommand(cmd);
            boolean autoResync = MinimalJson.getBoolean(params, "autoResync", false);
            int invalidated = handlePostEditInvalidation(inMatch ? engine : null, runtime, cmd.tick, autoResync);
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("ok", Boolean.TRUE);
            res.put("commandCount", Integer.valueOf(movie.getTotalCommandCount()));
            res.put("greenzoneInvalidated", Integer.valueOf(invalidated));
            return res;
        }
        if ("movie.addCommands".equals(method)) {
            TasMovie movie = requireActiveMovie(mm);
            List<Object> arr = MinimalJson.getArray(params, "commands");
            if (arr == null) {
                throw new RpcException(-32602, "Missing 'commands' array");
            }
            int added = 0;
            int earliestTick = Integer.MAX_VALUE;
            for (Object item : arr) {
                if (item instanceof Map) {
                    @SuppressWarnings("unchecked")
                    TasCommand cmd = RwtasCodec.decodeCommand((Map<String, Object>) item);
                    if (!cmd.isNoOp()) {
                        movie.addCommand(cmd);
                        if (cmd.tick < earliestTick) {
                            earliestTick = cmd.tick;
                        }
                        added++;
                    }
                }
            }
            boolean autoResync = MinimalJson.getBoolean(params, "autoResync", false);
            int invalidated = (added > 0 && earliestTick < Integer.MAX_VALUE)
                    ? handlePostEditInvalidation(inMatch ? engine : null, runtime, earliestTick, autoResync)
                    : 0;
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("ok", Boolean.TRUE);
            res.put("added", Integer.valueOf(added));
            res.put("commandCount", Integer.valueOf(movie.getTotalCommandCount()));
            res.put("greenzoneInvalidated", Integer.valueOf(invalidated));
            return res;
        }
        if ("movie.updateCommand".equals(method)) {
            TasMovie movie = requireActiveMovie(mm);
            int oldTick = MinimalJson.getInt(params, "tick", -1);
            int oldSeq = MinimalJson.getInt(params, "seq", -1);
            Map<String, Object> cmdObj = MinimalJson.getObject(params, "command");
            if (oldTick < 0 || oldSeq < 0 || cmdObj == null) {
                throw new RpcException(-32602, "Requires tick, seq, and command");
            }
            TasCommand updated = RwtasCodec.decodeCommand(cmdObj);
            if (!movie.replaceCommand(oldTick, oldSeq, updated)) {
                throw new RpcException(-32003, "Command not found at tick=" + oldTick + " seq=" + oldSeq);
            }
            int earliest = Math.min(oldTick, updated.tick);
            boolean autoResync = MinimalJson.getBoolean(params, "autoResync", false);
            int invalidated = handlePostEditInvalidation(inMatch ? engine : null, runtime, earliest, autoResync);
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("ok", Boolean.TRUE);
            res.put("commandCount", Integer.valueOf(movie.getTotalCommandCount()));
            res.put("greenzoneInvalidated", Integer.valueOf(invalidated));
            return res;
        }
        if ("movie.deleteCommand".equals(method)) {
            TasMovie movie = requireActiveMovie(mm);
            int tick = MinimalJson.getInt(params, "tick", -1);
            int seq = MinimalJson.getInt(params, "seq", -1);
            if (!movie.removeCommand(tick, seq)) {
                throw new RpcException(-32003, "Command not found at tick=" + tick + " seq=" + seq);
            }
            boolean autoResync = MinimalJson.getBoolean(params, "autoResync", false);
            int invalidated = handlePostEditInvalidation(inMatch ? engine : null, runtime, tick, autoResync);
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("ok", Boolean.TRUE);
            res.put("commandCount", Integer.valueOf(movie.getTotalCommandCount()));
            res.put("greenzoneInvalidated", Integer.valueOf(invalidated));
            return res;
        }
        if ("movie.shiftCommands".equals(method)) {
            TasMovie movie = requireActiveMovie(mm);
            int fromTick = MinimalJson.getInt(params, "fromTick", 0);
            int toTick = MinimalJson.getInt(params, "toTick", -1);
            int deltaTicks = MinimalJson.getInt(params, "deltaTicks", 0);
            int moved = movie.shiftCommands(fromTick, toTick, deltaTicks);
            int earliest = Math.max(0, Math.min(fromTick, fromTick + deltaTicks));
            boolean autoResync = MinimalJson.getBoolean(params, "autoResync", false);
            int invalidated = moved > 0
                    ? handlePostEditInvalidation(inMatch ? engine : null, runtime, earliest, autoResync)
                    : 0;
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("ok", Boolean.TRUE);
            res.put("moved", Integer.valueOf(moved));
            res.put("commandCount", Integer.valueOf(movie.getTotalCommandCount()));
            res.put("greenzoneInvalidated", Integer.valueOf(invalidated));
            return res;
        }
        if ("movie.replaceAll".equals(method)) {
            return handleMovieReplaceAll(params, engine, runtime, mm, inMatch);
        }
        throw new RpcException(-32601, "Method not found: " + method);
    }

    private static Map<String, Object> handleMovieReplaceAll(
            Map<String, Object> params,
            Object engine,
            TasRuntime runtime,
            MovieManager mm,
            boolean inMatch) throws RpcException {
        TasMovie movie = requireActiveMovie(mm);
        List<Object> arr = MinimalJson.getArray(params, "commands");
        if (arr == null) {
            throw new RpcException(-32602, "Missing 'commands' array");
        }
        List<TasCommand> parsed = new ArrayList<TasCommand>(arr.size());
        for (Object item : arr) {
            if (item instanceof Map) {
                @SuppressWarnings("unchecked")
                TasCommand cmd = RwtasCodec.decodeCommand((Map<String, Object>) item);
                if (!cmd.isNoOp()) {
                    parsed.add(cmd);
                }
            }
        }
        int diffTick = movie.replaceAllCommandsAndDiff(parsed);
        if (MinimalJson.getBoolean(params, "incrementRerecord", false)) {
            movie.incrementRerecordCount();
        }
        boolean headerChanged = applyOptionalHeaderMetadata(params, movie);
        Integer hintObj = MinimalJson.getNullableInt(params, "earliestEditedTick");
        int effectiveEditTick = headerChanged ? 0 : diffTick;
        if (effectiveEditTick >= 0 && hintObj != null && hintObj.intValue() >= 0) {
            effectiveEditTick = Math.min(effectiveEditTick, hintObj.intValue());
        }
        boolean autoResync = MinimalJson.getBoolean(params, "autoResync", false);
        boolean rewoundToTickZero = false;
        int invalidated;
        if (headerChanged && inMatch && engine != null) {
            HeaderResyncResult rr = applyHeaderChangeToLiveEngine(movie, engine, runtime, autoResync);
            invalidated = rr.greenzoneInvalidated;
            rewoundToTickZero = rr.rewoundToTickZero;
        } else {
            invalidated = effectiveEditTick >= 0
                    ? handlePostEditInvalidation(inMatch ? engine : null, runtime, effectiveEditTick, autoResync)
                    : 0;
        }
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("ok", Boolean.TRUE);
        res.put("commandCount", Integer.valueOf(movie.getTotalCommandCount()));
        res.put("unitCount", Integer.valueOf(movie.getAllUnitMetadata().size()));
        res.put("earliestEditedTick", Integer.valueOf(effectiveEditTick));
        res.put("greenzoneInvalidated", Integer.valueOf(invalidated));
        res.put("headerChanged", Boolean.valueOf(headerChanged));
        res.put("rewoundToTickZero", Boolean.valueOf(rewoundToTickZero));
        res.put("initialSeed", Integer.valueOf(movie.getHeader().getInitialSeed()));
        res.put("aiDifficulty", Integer.valueOf(movie.getHeader().getAiDifficulty()));
        return res;
    }

    private static final class HeaderResyncResult {
        final int greenzoneInvalidated;
        final boolean rewoundToTickZero;

        HeaderResyncResult(int greenzoneInvalidated, boolean rewoundToTickZero) {
            this.greenzoneInvalidated = greenzoneInvalidated;
            this.rewoundToTickZero = rewoundToTickZero;
        }
    }

    private static boolean applyOptionalHeaderMetadata(Map<String, Object> params, TasMovie movie) {
        MovieHeader header = movie.getHeader();
        boolean changed = false;
        Integer newSeed = MinimalJson.getNullableInt(params, "initialSeed");
        if (newSeed != null && newSeed.intValue() != header.getInitialSeed()) {
            header.setInitialSeed(newSeed.intValue());
            changed = true;
        }
        Integer newDiff = MinimalJson.getNullableInt(params, "aiDifficulty");
        if (newDiff != null && newDiff.intValue() != header.getAiDifficulty()) {
            header.setAiDifficulty(newDiff.intValue());
            changed = true;
        }

        List<Object> unitsArr = MinimalJson.getArray(params, "units");
        boolean clearUnits = MinimalJson.getBoolean(params, "clearUnits", false);
        if (unitsArr != null) {
            movie.replaceUnitRegistry(parseUnitMetadataList(unitsArr));
        } else if (clearUnits) {
            movie.clearUnitRegistry();
        } else if (changed) {
            // Seed or AI difficulty changed: drop post-T0 symbolic unit metadata while preserving Tick-0 map units.
            movie.pruneUnitsAfterTick(0);
        }

        Map<String, Object> cpObj = MinimalJson.getObject(params, "checkpoints");
        boolean clearCheckpoints = MinimalJson.getBoolean(params, "clearCheckpoints", false);
        if (cpObj != null) {
            movie.replaceCheckpoints(parseCheckpointsMap(cpObj));
        } else if (clearCheckpoints || changed) {
            movie.clearCheckpoints();
        }
        return changed;
    }

    private static List<UnitMetadata> parseUnitMetadataList(List<Object> unitsArr) {
        List<UnitMetadata> parsed = new ArrayList<UnitMetadata>(unitsArr.size());
        for (int i = 0; i < unitsArr.size(); i++) {
            Object item = unitsArr.get(i);
            if (item instanceof Map) {
                @SuppressWarnings("unchecked")
                UnitMetadata meta = RwtasCodec.decodeUnit((Map<String, Object>) item);
                if (meta.unitId >= 0L) {
                    parsed.add(meta);
                }
            }
        }
        return parsed;
    }

    private static Map<Integer, String> parseCheckpointsMap(Map<String, Object> cpObj) {
        Map<Integer, String> parsedCps = new LinkedHashMap<Integer, String>();
        for (Map.Entry<String, Object> e : cpObj.entrySet()) {
            if (e.getKey() == null || e.getValue() == null) {
                continue;
            }
            try {
                int cpTick = Integer.parseInt(e.getKey().trim());
                String sha = String.valueOf(e.getValue()).trim();
                if (cpTick >= 0 && !sha.isEmpty()) {
                    parsedCps.put(Integer.valueOf(cpTick), sha);
                }
            } catch (NumberFormatException ignored) {
                // Ignore non-numeric checkpoint keys.
            }
        }
        return parsedCps;
    }

    private static HeaderResyncResult applyHeaderChangeToLiveEngine(
            TasMovie movie, Object engine, TasRuntime runtime, boolean autoResync) {
        MovieHeader header = movie.getHeader();
        int seed = header.getInitialSeed();
        int aiDiff = header.getAiDifficulty();
        SavestateManager sm = runtime.getSavestateManager();
        int prevTick = EngineBridge.getTick(engine);

        if (prevTick == 0) {
            int invalidated = sm.getGreenzone().truncateAfter(0);
            EngineBridge.setGlobalSeed(engine, seed);
            EngineBridge.syncUnlockedAiDifficulty(engine, aiDiff);
            runtime.getTasRng().seed(seed);
            sm.captureTickZeroAnchor(engine, runtime.getTasRng());
            return new HeaderResyncResult(invalidated, false);
        }

        Savestate anchor = sm.getTickZeroAnchor();
        if (anchor == null) {
            anchor = sm.getGreenzone().getExact(0);
        }
        if (anchor != null) {
            boolean restored = sm.restoreNow(
                    engine, anchor, runtime.getTasRng(), runtime.getTickController(), true, runtime, true);
            if (restored) {
                int invalidated = sm.getGreenzone().truncateAfter(0);
                EngineBridge.setGlobalSeed(engine, seed);
                EngineBridge.syncUnlockedAiDifficulty(engine, aiDiff);
                runtime.getTasRng().seed(seed);
                sm.captureTickZeroAnchor(engine, runtime.getTasRng());
                if (autoResync) {
                    runtime.getSeekController().startSeek(prevTick, engine, runtime, false, 0);
                }
                return new HeaderResyncResult(invalidated, true);
            }
        }

        int fallbackInvalidated = handlePostEditInvalidation(engine, runtime, 0, autoResync);
        return new HeaderResyncResult(fallbackInvalidated, false);
    }

    private static Object handleMovieLint(
            String method,
            Map<String, Object> params,
            Object engine,
            TasRuntime runtime,
            MovieManager mm,
            boolean inMatch) throws RpcException {
        if ("movie.verify".equals(method) || "movie.remap".equals(method)) {
            requireInMatch(inMatch);
            requireActiveMovie(mm);
            boolean apply = MinimalJson.getBoolean(params, "apply", false);
            boolean verifyCheckpoints = MinimalJson.getBoolean(params, "verifyCheckpoints", true);
            int cpInterval = MinimalJson.getInt(params, "checkpointInterval", MovieLinter.DEFAULT_CHECKPOINT_INTERVAL);
            boolean writeCheckpoints = MinimalJson.getBoolean(params, "writeCheckpoints", true);
            boolean incRerecord = MinimalJson.getBoolean(params, "incrementRerecord", false);
            int endTick = MinimalJson.getInt(params, "endTick", 0);
            MovieLinter.StartResult sr = runtime.getMovieLinter().start(
                    engine, runtime, apply, verifyCheckpoints, cpInterval, writeCheckpoints, incRerecord, endTick);
            if (!sr.ok) {
                throw new RpcException(-32007, sr.error != null ? sr.error : "Movie lint failed to start");
            }
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("ok", Boolean.TRUE);
            res.put("active", Boolean.valueOf(!sr.completedImmediately));
            res.put("completedImmediately", Boolean.valueOf(sr.completedImmediately));
            res.put("endTick", Integer.valueOf(sr.endTick));
            res.put("apply", Boolean.valueOf(sr.apply));
            return res;
        }
        if ("movie.lintReport".equals(method)) {
            boolean includeCmds = MinimalJson.getBoolean(params, "includeProposedCommands", false);
            return runtime.getMovieLinter().buildReportMap(includeCmds);
        }
        if ("movie.applyLint".equals(method)) {
            boolean applyRemaps = MinimalJson.getBoolean(params, "applyRemaps", true);
            boolean writeCheckpoints = MinimalJson.getBoolean(params, "writeCheckpoints", true);
            boolean incRerecord = MinimalJson.getBoolean(params, "incrementRerecord", false);
            MovieLinter.ApplyResult ar = runtime.getMovieLinter().applyLastReport(
                    inMatch ? engine : null, runtime, applyRemaps, writeCheckpoints, incRerecord);
            if (!ar.ok) {
                throw new RpcException(-32007, ar.error != null ? ar.error : "Failed to apply lint report");
            }
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("ok", Boolean.TRUE);
            res.put("remappedCommands", Integer.valueOf(ar.remappedCommands));
            res.put("checkpointsWritten", Integer.valueOf(ar.checkpointsWritten));
            res.put("earliestEditedTick", Integer.valueOf(ar.earliestEditedTick));
            res.put("greenzoneInvalidated", Integer.valueOf(ar.greenzoneInvalidated));
            res.put("commandCount", Integer.valueOf(ar.commandCount));
            return res;
        }
        boolean cancelled = runtime.getMovieLinter().cancel(runtime, "ipc");
        return okMap("cancelled", Boolean.valueOf(cancelled));
    }

    private static Object handleSeek(
            String method,
            Map<String, Object> params,
            Object engine,
            TasRuntime runtime,
            boolean inMatch) throws RpcException {
        if ("seek.toTick".equals(method)) {
            requireInMatch(inMatch);
            int targetTick = MinimalJson.getInt(params, "tick", -1);
            if (targetTick < 0) {
                throw new RpcException(-32602, "tick must be >= 0");
            }
            boolean forceReload = MinimalJson.getBoolean(params, "forceReload", false);
            int reloadBefore = MinimalJson.getInt(params, "reloadBeforeTick", targetTick);
            boolean stopOnOutcome = MinimalJson.getBoolean(params, "stopOnOutcome", false);
            SeekController.SeekStartResult sr = runtime.getSeekController().startSeek(
                    targetTick, engine, runtime, forceReload, reloadBefore, stopOnOutcome);
            if (!sr.ok) {
                throw new RpcException(-32006, sr.error != null ? sr.error : "Seek failed");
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
            return okMap("cancelled", Boolean.valueOf(cancelled));
        }
        throw new RpcException(-32601, "Method not found: " + method);
    }

    private static Object handleSavestate(
            String method,
            Map<String, Object> params,
            Object engine,
            TasRuntime runtime,
            boolean inMatch) throws RpcException {
        SavestateManager sm = runtime.getSavestateManager();
        if ("savestate.saveSlot".equals(method)) {
            requireInMatch(inMatch);
            int slot = MinimalJson.getInt(params, "slot", 1) - 1;
            if (slot < 0 || slot >= SavestateManager.SLOT_COUNT) {
                throw new RpcException(-32602, "slot must be 1.." + SavestateManager.SLOT_COUNT);
            }
            sm.requestSaveSlot(slot);
            sm.processPendingActions(engine, runtime);
            Savestate saved = sm.getSlot(slot);
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("ok", Boolean.valueOf(saved != null));
            res.put("slot", Integer.valueOf(slot + 1));
            if (saved != null) {
                res.put("tick", Integer.valueOf(saved.getTick()));
                res.put("bytes", Integer.valueOf(saved.getSaveByteCount()));
                res.put("latencyMs", Double.valueOf(saved.getCaptureLatencyMs()));
            }
            return res;
        }
        if ("savestate.loadSlot".equals(method)) {
            requireInMatch(inMatch);
            int slot = MinimalJson.getInt(params, "slot", 1) - 1;
            if (slot < 0 || slot >= SavestateManager.SLOT_COUNT) {
                throw new RpcException(-32602, "slot must be 1.." + SavestateManager.SLOT_COUNT);
            }
            if (sm.getSlot(slot) == null) {
                throw new RpcException(-32004, "Slot " + (slot + 1) + " is empty");
            }
            sm.requestLoadSlot(slot);
            boolean ok = sm.processPendingActions(engine, runtime);
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("ok", Boolean.valueOf(ok));
            res.put("tick", Integer.valueOf(EngineBridge.getTick(engine)));
            res.put("latencyMs", Double.valueOf(sm.getLastLoadLatencyMs()));
            return res;
        }
        if ("savestate.rewindGreenzone".equals(method)) {
            requireInMatch(inMatch);
            sm.requestRewindGreenzone();
            boolean ok = sm.processPendingActions(engine, runtime);
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("ok", Boolean.valueOf(ok));
            res.put("tick", Integer.valueOf(EngineBridge.getTick(engine)));
            return res;
        }
        if ("savestate.rewindTickZero".equals(method)) {
            requireInMatch(inMatch);
            sm.requestRewindToTickZero();
            boolean ok = sm.processPendingActions(engine, runtime);
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("ok", Boolean.valueOf(ok));
            res.put("tick", Integer.valueOf(EngineBridge.getTick(engine)));
            return res;
        }
        if ("savestate.loadGreenzoneTick".equals(method)) {
            requireInMatch(inMatch);
            int targetTick = MinimalJson.getInt(params, "tick", -1);
            if (targetTick < 0) {
                throw new RpcException(-32602, "tick must be >= 0");
            }
            sm.requestLoadGreenzoneTick(targetTick);
            boolean ok = sm.processPendingActions(engine, runtime);
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("ok", Boolean.valueOf(ok));
            res.put("tick", Integer.valueOf(EngineBridge.getTick(engine)));
            res.put("latencyMs", Double.valueOf(sm.getLastLoadLatencyMs()));
            return res;
        }
        if ("savestate.captureGreenzone".equals(method)) {
            requireInMatch(inMatch);
            Savestate saved = sm.captureToGreenzone(engine, runtime.getTasRng());
            if (saved == null) {
                throw new RpcException(-32004, "Failed to capture Greenzone snapshot");
            }
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("ok", Boolean.TRUE);
            res.put("tick", Integer.valueOf(saved.getTick()));
            res.put("bytes", Integer.valueOf(saved.getSaveByteCount()));
            res.put("latencyMs", Double.valueOf(saved.getCaptureLatencyMs()));
            res.put("greenzoneSize", Integer.valueOf(sm.getGreenzone().size()));
            return res;
        }
        throw new RpcException(-32601, "Method not found: " + method);
    }

    private static Object handleMemoryAndHash(
            String method,
            Map<String, Object> params,
            Object engine,
            TasRuntime runtime,
            boolean inMatch) throws RpcException {
        if ("memory.units".equals(method)) {
            requireInMatch(inMatch);
            Integer team = MinimalJson.getNullableInt(params, "team");
            boolean selectedOnly = MinimalJson.getBoolean(params, "selectedOnly", false);
            boolean excludeTrees = MinimalJson.getBoolean(params, "excludeTrees", false);
            boolean includeDetails = MinimalJson.getBoolean(params, "includeDetails", false);
            int limit = MinimalJson.getInt(params, "limit", 500);
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("tick", Integer.valueOf(EngineBridge.getTick(engine)));
            res.put("units", EngineBridge.captureUnitTelemetry(
                    engine,
                    runtime.getMovieManager().getUnitTracker(),
                    team,
                    selectedOnly,
                    excludeTrees,
                    includeDetails,
                    limit));
            return res;
        }
        if ("memory.teams".equals(method)) {
            requireInMatch(inMatch);
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("tick", Integer.valueOf(EngineBridge.getTick(engine)));
            res.put("teams", EngineBridge.captureTeamTelemetry(engine));
            return res;
        }
        if ("memory.map".equals(method)) {
            requireInMatch(inMatch);
            int maxDim = MinimalJson.getInt(params, "maxGridDim", 96);
            boolean includeIntel = MinimalJson.getBoolean(params, "includeIntel", false);
            Map<String, Object> res = EngineBridge.captureMapTelemetry(engine, maxDim, includeIntel);
            res.put("tick", Integer.valueOf(EngineBridge.getTick(engine)));
            return res;
        }
        if ("memory.ai".equals(method)) {
            requireInMatch(inMatch);
            Integer team = MinimalJson.getNullableInt(params, "team");
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("tick", Integer.valueOf(EngineBridge.getTick(engine)));
            res.put("aiTeams", EngineBridge.captureAiTelemetry(engine, team));
            return res;
        }
        if ("memory.projectiles".equals(method)) {
            requireInMatch(inMatch);
            Integer team = MinimalJson.getNullableInt(params, "team");
            int limit = MinimalJson.getInt(params, "limit", 500);
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("tick", Integer.valueOf(EngineBridge.getTick(engine)));
            res.put("projectiles", EngineBridge.captureProjectileTelemetry(engine, team, limit));
            return res;
        }
        if ("memory.triggers".equals(method)) {
            requireInMatch(inMatch);
            Map<String, Object> trigData = EngineBridge.captureTriggerTelemetry(engine);
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("tick", Integer.valueOf(EngineBridge.getTick(engine)));
            res.putAll(trigData);
            return res;
        }
        if ("memory.actions".equals(method)) {
            requireInMatch(inMatch);
            Long unitId = MinimalJson.getNullableLong(params, "unitId");
            String unitType = MinimalJson.getString(params, "unitType", null);
            Integer team = MinimalJson.getNullableInt(params, "team");
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("tick", Integer.valueOf(EngineBridge.getTick(engine)));
            res.put("unitTypes", EngineBridge.captureActionCatalog(engine, unitId, unitType, team));
            return res;
        }
        if ("memory.trails".equals(method)) {
            requireInMatch(inMatch);
            UnitTrailBuffer trails = runtime.getUnitTrailBuffer();
            if (MinimalJson.getBoolean(params, "clear", false)) {
                trails.clear();
            }
            String scope = MinimalJson.getString(params, "scope", "all");
            int sinceTick = MinimalJson.getInt(params, "sinceTick", 0);
            int maxPts = MinimalJson.getInt(params, "maxPointsPerUnit", 200);
            int maxEvs = MinimalJson.getInt(params, "maxEvents", 300);
            boolean includeEvents = MinimalJson.getBoolean(params, "includeEvents", true);
            Set<Long> explicitIds = null;
            List<Object> rawIds = MinimalJson.getArray(params, "unitIds");
            if (rawIds != null && !rawIds.isEmpty()) {
                explicitIds = new HashSet<Long>();
                for (int i = 0; i < rawIds.size(); i++) {
                    Object item = rawIds.get(i);
                    if (item instanceof Number) {
                        explicitIds.add(Long.valueOf(((Number) item).longValue()));
                    }
                }
            }
            int curTick = EngineBridge.getTick(engine);
            int playerTeam = EngineBridge.getPlayerTeamId(engine);
            Set<Long> selectedIds = EngineBridge.getSelectedUnitIds(engine);
            return trails.buildTelemetryMap(
                    curTick,
                    scope,
                    explicitIds,
                    playerTeam,
                    selectedIds,
                    runtime.getMovieManager().getUnitTracker(),
                    sinceTick,
                    maxPts,
                    maxEvs,
                    includeEvents);
        }
        if ("hash.capture".equals(method)) {
            requireInMatch(inMatch);
            StateHasher.Snapshot snap = StateHasher.capture(engine, runtime.getTasRng());
            runtime.setLastSnapshot(snap);
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("tick", Integer.valueOf(snap.tick));
            res.put("igtMs", Integer.valueOf(snap.igtMs));
            res.put("globalSeed", Integer.valueOf(snap.globalSeed));
            res.put("corpseCounter", Integer.valueOf(snap.corpseCounter));
            res.put("saveBytes", Integer.valueOf(snap.saveByteCount));
            res.put("saveSha256", snap.saveSha256);
            res.put("combinedSha256", snap.combinedSha256);
            res.put("replayChecksum", Long.valueOf(snap.replayChecksum));
            res.put("rngState", Long.toHexString(snap.rngState));
            res.put("rngCalls", Long.valueOf(snap.rngCalls));
            if (MinimalJson.getBoolean(params, "includeDump", false)) {
                res.put("plainTextDump", EngineBridge.capturePlainTextSave(engine));
            }
            if (MinimalJson.getBoolean(params, "includeSidecar", false)) {
                SavestateSidecar sidecar = EngineBridge.captureSidecar(engine, runtime.getTasRng());
                if (sidecar != null) {
                    res.put("sidecarSummary", sidecar.toSummaryString());
                    res.put("sidecar", sidecar.toTelemetryMap());
                }
            }
            return res;
        }
        throw new RpcException(-32601, "Method not found: " + method);
    }

    private static Object handleReplay(
            String method,
            Map<String, Object> params,
            Object engine,
            TasRuntime runtime,
            boolean inMatch) throws RpcException {
        if ("replay.exportMovie".equals(method)) {
            requireInMatch(inMatch);
            ReplayExporter exporter = runtime.getReplayExporter();
            if (exporter.isExporting()) {
                throw new RpcException(-32005, "Replay export already in progress");
            }
            MovieManager mm = runtime.getMovieManager();
            TasMovie movie = requireActiveMovie(mm);
            int endTick = MinimalJson.getInt(params, "endTick", 0);
            if (endTick <= 0) {
                endTick = Math.max(movie.getHeader().getTotalTicks(), movie.getLastCommandTick() + 1);
            }
            if (endTick <= 0) {
                throw new RpcException(-32005, "Active movie has 0 ticks to export");
            }
            String outPath = MinimalJson.getString(params, "path", null);
            File outFile = (outPath != null && !outPath.trim().isEmpty())
                    ? new File(outPath.trim())
                    : exporter.deriveReplayFileForMovie(mm.getMovieFile(), movie.getHeader().getMapName());
            int aiDiff = movie.getHeader().getAiDifficulty();
            mm.armLoadedMovie(engine, runtime.getTasRng(), movie, MovieMode.PLAYBACK);
            mm.setPauseAtMovieEnd(false);
            TickController clock = runtime.getTickController();
            SavestateManager sm = runtime.getSavestateManager();
            if (EngineBridge.getTick(engine) == 0) {
                boolean ok = exporter.startExport(engine, outFile, aiDiff, endTick, true, true);
                if (!ok) {
                    throw new RpcException(-32005, "Export failed: " + exporter.getLastError());
                }
                clock.setTurbo(true);
                clock.setPaused(false);
            } else if (sm.getTickZeroAnchor() != null) {
                exporter.armMovieExportAfterT0Rewind(outFile, aiDiff, endTick, true);
                sm.requestRewindToTickZero();
                sm.processPendingActions(engine, runtime);
            } else {
                throw new RpcException(-32005, "No Tick-0 anchor available; restart map before exporting");
            }
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("ok", Boolean.TRUE);
            res.put("outputPath", outFile.getAbsolutePath());
            res.put("endTick", Integer.valueOf(endTick));
            return res;
        }
        if ("replay.abortExport".equals(method)) {
            requireInMatch(inMatch);
            ReplayExporter exporter = runtime.getReplayExporter();
            exporter.clearPendingMovieExport();
            exporter.abortExport("ipc_cancelled");
            return okMap("aborted", Boolean.TRUE);
        }
        if ("replay.import".equals(method)) {
            return handleReplayImport(params, engine, runtime, inMatch);
        }
        throw new RpcException(-32601, "Method not found: " + method);
    }

    private static Map<String, Object> handleReplayImport(
            Map<String, Object> params,
            Object engine,
            TasRuntime runtime,
            boolean inMatch) throws RpcException {
        String path = MinimalJson.getString(params, "path", null);
        if (path == null || path.trim().isEmpty()) {
            throw new RpcException(-32602, "Missing required 'path' to .replay file");
        }
        String outPath = MinimalJson.getString(params, "outputPath", null);
        File outFile = (outPath != null && !outPath.trim().isEmpty()) ? new File(outPath.trim()) : null;
        Integer playerTeam = MinimalJson.getNullableInt(params, "playerTeam");
        boolean includeAllTeams = MinimalJson.getBoolean(params, "includeAllTeams", false);
        boolean includeSystemCommands = MinimalJson.getBoolean(params, "includeSystemCommands", false);
        boolean loadIntoAgent = MinimalJson.getBoolean(params, "loadIntoAgent", true);
        boolean runLint = MinimalJson.getBoolean(params, "runLint", false);
        boolean includeMovie = MinimalJson.getBoolean(params, "includeMovie", true);

        ReplayImporter.ImportResult res;
        try {
            res = runtime.getReplayImporter().importReplay(
                    new File(path.trim()), outFile, playerTeam, includeAllTeams, includeSystemCommands);
        } catch (IOException ioe) {
            throw new RpcException(-32005, "Replay import failed: " + ioe.getMessage());
        }

        boolean loaded = false;
        boolean lintStarted = false;
        boolean rewoundToTickZero = false;
        boolean mapMismatch = false;
        String mapMismatchWarning = null;
        if (loadIntoAgent) {
            MovieManager mm = runtime.getMovieManager();
            if (res.outputFile != null) {
                mm.setMovieFile(res.outputFile);
            }
            if (inMatch && engine != null) {
                String currentMap = EngineBridge.getMapPath(engine);
                String replayMap = res.parsed.mapPath;
                if (currentMap != null && !currentMap.isEmpty()
                        && replayMap != null && !replayMap.isEmpty()
                        && !MovieManager.sameMapPath(currentMap, replayMap)) {
                    mapMismatch = true;
                    mapMismatchWarning = "Loaded map '" + currentMap + "' does not match replay map '"
                            + replayMap + "'. Load '" + res.parsed.mapName
                            + "' before playing or running Lint & Remap.";
                }
            }
            mm.armLoadedMovie(inMatch ? engine : null, runtime.getTasRng(), res.getMovie(), MovieMode.PLAYBACK);
            if (inMatch && engine != null && !mapMismatch) {
                SavestateManager sm = runtime.getSavestateManager();
                sm.getGreenzone().truncateAfter(0);
                if (EngineBridge.getTick(engine) > 0) {
                    Savestate anchor = sm.getTickZeroAnchor();
                    if (anchor == null) {
                        anchor = sm.getGreenzone().getExact(0);
                    }
                    if (anchor != null) {
                        rewoundToTickZero = sm.restoreNow(
                                engine,
                                anchor,
                                runtime.getTasRng(),
                                runtime.getTickController(),
                                true,
                                runtime,
                                true);
                    }
                }
                if (EngineBridge.getTick(engine) == 0) {
                    sm.captureTickZeroAnchor(engine, runtime.getTasRng());
                }
            }
            loaded = true;
            int importedCnt = res.getMovie().getTotalCommandCount();
            int skippedOther = res.parsed.skippedOtherTeamCommands;
            String toast;
            if (mapMismatch) {
                toast = "IMPORTED .replay (MAP MISMATCH: load " + res.parsed.mapName + ")";
            } else if (res.parsed.includeAllTeams) {
                toast = "IMPORTED .replay (" + importedCnt + " cmds, ALL teams)";
            } else {
                toast = "IMPORTED .replay: " + importedCnt + " player cmds"
                        + (skippedOther > 0 ? (" (" + skippedOther + " AI filtered)") : "");
            }
            runtime.setStatusToast(toast);
            if (runLint && inMatch && engine != null && !mapMismatch) {
                MovieLinter.StartResult sr = runtime.getMovieLinter().start(
                        engine,
                        runtime,
                        false,
                        false,
                        MovieLinter.DEFAULT_CHECKPOINT_INTERVAL,
                        true,
                        false,
                        0);
                lintStarted = sr.ok;
            }
        }

        Map<String, Object> out = res.toTelemetryMap(includeMovie);
        if (mapMismatchWarning != null) {
            Object rawWarnings = out.get("warnings");
            List<Object> warnList = new ArrayList<Object>();
            if (rawWarnings instanceof List<?>) {
                warnList.addAll((List<?>) rawWarnings);
            }
            warnList.add(0, mapMismatchWarning);
            out.put("warnings", warnList);
        }
        out.put("loadedIntoAgent", Boolean.valueOf(loaded));
        out.put("lintStarted", Boolean.valueOf(lintStarted));
        out.put("rewoundToTickZero", Boolean.valueOf(rewoundToTickZero));
        out.put("mapMismatch", Boolean.valueOf(mapMismatch));
        return out;
    }

    private static Object handleHotkeys(
            String method,
            Map<String, Object> params,
            TasRuntime runtime) throws RpcException {
        HotkeyConfig hk = runtime.getHotkeyManager().getHotkeyConfig();
        if ("hotkeys.get".equals(method)) {
            return hk.toTelemetryMap();
        }
        if ("hotkeys.set".equals(method)) {
            String preset = MinimalJson.getString(params, "preset", null);
            if (preset != null && !preset.trim().isEmpty()) {
                if (!hk.applyPreset(preset)) {
                    throw new RpcException(-32602, "Unknown hotkey preset: " + preset);
                }
            }
            Map<String, Object> bindingsObj = MinimalJson.getObject(params, "bindings");
            if (bindingsObj != null) {
                for (Map.Entry<String, Object> entry : bindingsObj.entrySet()) {
                    HotkeyConfig.Action action = HotkeyConfig.Action.fromKey(entry.getKey());
                    if (action == null) {
                        throw new RpcException(-32602, "Unknown hotkey action: " + entry.getKey());
                    }
                    Object val = entry.getValue();
                    if (val instanceof Number) {
                        hk.setKeyCode(action, ((Number) val).intValue());
                    } else if (val instanceof String) {
                        if (!hk.setKeyBySpec(action, (String) val)) {
                            throw new RpcException(-32602, "Invalid key spec '" + val + "' for " + action.propertyKey);
                        }
                    } else {
                        throw new RpcException(-32602, "Invalid key value for " + action.propertyKey);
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
        throw new RpcException(-32601, "Method not found: " + method);
    }

    private static Object handleOverlay(
            String method,
            Map<String, Object> params,
            TasRuntime runtime) throws RpcException {
        SlickHudOverlay hud = runtime.getHudOverlay();
        if ("overlay.getConfig".equals(method)) {
            return buildOverlayConfigMap(hud);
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
            Map<String, Object> out = buildOverlayConfigMap(hud);
            out.put("ok", Boolean.TRUE);
            return out;
        }
        throw new RpcException(-32601, "Method not found: " + method);
    }

    private static Map<String, Object> buildOverlayConfigMap(SlickHudOverlay hud) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("waypointOverlay", Boolean.valueOf(hud.isWaypointOverlayEnabled()));
        out.put("lookaheadTicks", Integer.valueOf(hud.getWaypointOverlayLookaheadTicks()));
        out.put("attackRangeRings", Boolean.valueOf(hud.isAttackRangeRingsEnabled()));
        out.put("sightRangeRings", Boolean.valueOf(hud.isSightRangeRingsEnabled()));
        out.put("ringScope", hud.getRingScope());
        out.put("astarPaths", Boolean.valueOf(hud.isAstarPathsEnabled()));
        return out;
    }

    static boolean isMultiplayerLocked(Object engine, TasRuntime runtime) {
        return runtime.isMultiplayerLocked() || (engine != null && EngineBridge.isMultiplayer(engine));
    }

    static Map<String, Object> buildStateSnapshot(Object engine, TasRuntime runtime) {
        boolean mpLocked = isMultiplayerLocked(engine, runtime);
        boolean inMatch = !mpLocked && engine != null && EngineBridge.isInTasEligibleMatch(engine);
        TickController clock = runtime.getTickController();
        SavestateManager sm = runtime.getSavestateManager();
        MovieManager mm = runtime.getMovieManager();

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("inMatch", Boolean.valueOf(inMatch));
        out.put("multiplayerLocked", Boolean.valueOf(mpLocked));
        out.put("arch", GreenzoneBuffer.is32BitJvm() ? "32-bit" : "64-bit");
        out.put("mode", clock.getMode().name());
        out.put("paused", Boolean.valueOf(clock.isPaused()));
        out.put("turbo", Boolean.valueOf(clock.isTurbo()));
        out.put("speedMultiplier", Float.valueOf(clock.getSpeedMultiplier()));
        out.put("speedLabel", clock.getSpeedLabel());
        out.put("pendingSteps", Integer.valueOf(clock.getPendingSteps()));
        out.put("toast", mpLocked ? "MULTIPLAYER LOCKED (SINGLEPLAYER ONLY)" : runtime.getActiveStatusToast());

        populateMatchFields(out, engine, mm, inMatch);
        out.put("movie", buildMovieSummaryMap(mm));
        out.put("greenzone", buildGreenzoneSummaryMap(sm));
        out.put("savestateSlots", buildSavestateSlotsList(sm));
        out.put("replayExport", buildReplayExportMap(runtime.getReplayExporter()));

        SeekController sc = runtime.getSeekController();
        Map<String, Object> seekMap = new LinkedHashMap<String, Object>();
        seekMap.put("active", Boolean.valueOf(sc.isActive()));
        seekMap.put("targetTick", Integer.valueOf(sc.getTargetTick()));
        out.put("seeking", seekMap);
        out.put("lint", runtime.getMovieLinter().buildStatusSummary());
        out.put("health", runtime.getHookHealth().toTelemetryMap());
        out.put("overlay", buildOverlayConfigMap(runtime.getHudOverlay()));
        return out;
    }

    private static void populateMatchFields(
            Map<String, Object> out, Object engine, MovieManager mm, boolean inMatch) {
        if (inMatch) {
            String mapPath = EngineBridge.getMapPath(engine);
            out.put("tick", Integer.valueOf(EngineBridge.getTick(engine)));
            out.put("igtMs", Integer.valueOf(EngineBridge.getIgtMs(engine)));
            out.put("seed", Integer.valueOf(EngineBridge.getGlobalSeed(engine)));
            out.put("mapPath", mapPath);
            out.put("mapName", MovieHeader.deriveMapName(mapPath));
            out.put("victory", Boolean.valueOf(EngineBridge.isVictory(engine)));
            out.put("defeat", Boolean.valueOf(EngineBridge.isDefeat(engine)));
            out.put("modalOpen", Boolean.valueOf(EngineBridge.isModalOpen(engine)));
            out.put("stagedPlayerCmds", Integer.valueOf(mm.getStagedPlayerCommandCount(engine)));
            out.put("playerTeamId", Integer.valueOf(EngineBridge.getPlayerTeamId(engine)));
        } else {
            out.put("tick", Integer.valueOf(0));
            out.put("igtMs", Integer.valueOf(0));
            out.put("seed", Integer.valueOf(0));
            out.put("mapPath", "");
            out.put("mapName", "");
            out.put("victory", Boolean.FALSE);
            out.put("defeat", Boolean.FALSE);
            out.put("modalOpen", Boolean.FALSE);
            out.put("stagedPlayerCmds", Integer.valueOf(0));
            out.put("playerTeamId", Integer.valueOf(0));
        }
    }

    private static Map<String, Object> buildMovieSummaryMap(MovieManager mm) {
        Map<String, Object> movieMap = new LinkedHashMap<String, Object>();
        movieMap.put("mode", mm.getMode().name());
        movieMap.put("hasMovie", Boolean.valueOf(mm.getActiveMovie() != null));
        movieMap.put("file", mm.getMovieFile() != null ? mm.getMovieFile().getAbsolutePath() : "");
        movieMap.put("commandCount", Integer.valueOf(mm.getMovieCommandCount()));
        movieMap.put("rerecordCount", Integer.valueOf(mm.getRerecordCount()));
        movieMap.put("totalTicks", Integer.valueOf(
                mm.getActiveMovie() != null ? mm.getActiveMovie().getHeader().getTotalTicks() : 0));
        movieMap.put("commandsRecorded", Integer.valueOf(mm.getCommandsRecorded()));
        movieMap.put("commandsPlayed", Integer.valueOf(mm.getCommandsPlayed()));
        movieMap.put("blockedPlayerCommands", Integer.valueOf(mm.getBlockedPlayerCommands()));
        movieMap.put("unitShiftWarnings", Integer.valueOf(mm.getUnitShiftWarnings()));
        return movieMap;
    }

    private static Map<String, Object> buildGreenzoneSummaryMap(SavestateManager sm) {
        GreenzoneBuffer gz = sm.getGreenzone();
        Map<String, Object> gzMap = new LinkedHashMap<String, Object>();
        gzMap.put("size", Integer.valueOf(gz.size()));
        gzMap.put("intervalTicks", Integer.valueOf(gz.getSnapshotIntervalTicks()));
        gzMap.put("maxSnapshots", Integer.valueOf(gz.getMaxSnapshots()));
        gzMap.put("totalBytes", Long.valueOf(gz.getTotalBytes()));
        gzMap.put("maxBytes", Long.valueOf(gz.getMaxMemoryBytes()));
        gzMap.put("oldestTick", Integer.valueOf(gz.getOldestTick()));
        gzMap.put("newestTick", Integer.valueOf(gz.getNewestTick()));
        gzMap.put("hasTickZeroAnchor", Boolean.valueOf(sm.getTickZeroAnchor() != null));
        gzMap.put("avgSaveMs", Double.valueOf(sm.getAvgSaveLatencyMs()));
        gzMap.put("avgLoadMs", Double.valueOf(sm.getAvgLoadLatencyMs()));
        gzMap.put("ticks", gz.getAvailableTicks());
        return gzMap;
    }

    private static List<Object> buildSavestateSlotsList(SavestateManager sm) {
        List<Object> slots = new ArrayList<Object>(SavestateManager.SLOT_COUNT);
        for (int i = 0; i < SavestateManager.SLOT_COUNT; i++) {
            Savestate st = sm.getSlot(i);
            Map<String, Object> s = new LinkedHashMap<String, Object>();
            s.put("slot", Integer.valueOf(i + 1));
            s.put("occupied", Boolean.valueOf(st != null));
            if (st != null) {
                s.put("tick", Integer.valueOf(st.getTick()));
                s.put("bytes", Integer.valueOf(st.getSaveByteCount()));
                s.put("latencyMs", Double.valueOf(st.getCaptureLatencyMs()));
            }
            slots.add(s);
        }
        return slots;
    }

    private static Map<String, Object> buildReplayExportMap(ReplayExporter exporter) {
        Map<String, Object> expMap = new LinkedHashMap<String, Object>();
        expMap.put("active", Boolean.valueOf(exporter.isExporting()));
        expMap.put("pendingFromT0", Boolean.valueOf(exporter.isPendingMovieExportFromT0()));
        expMap.put("targetFile", exporter.getTargetFile() != null ? exporter.getTargetFile().getAbsolutePath() : "");
        expMap.put("targetEndTick", Integer.valueOf(exporter.getTargetEndTick()));
        expMap.put("lastError", exporter.getLastError() != null ? exporter.getLastError() : "");
        return expMap;
    }

    private static int handlePostEditInvalidation(
            Object engine, TasRuntime runtime, int earliestEditedTick, boolean autoResync) {
        int safeTick = Math.max(0, earliestEditedTick);
        int invalidated = runtime.getSavestateManager().getGreenzone().truncateAfter(safeTick);
        if (engine != null && autoResync) {
            int curTick = EngineBridge.getTick(engine);
            if (safeTick < curTick) {
                runtime.getSeekController().startSeek(curTick, engine, runtime, true, safeTick);
            }
        }
        return invalidated;
    }

    private static Map<String, Object> buildMovieSnapshot(MovieManager mm) {
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("mode", mm.getMode().name());
        res.put("file", mm.getMovieFile() != null ? mm.getMovieFile().getAbsolutePath() : "");
        TasMovie movie = mm.getActiveMovie();
        if (movie == null) {
            res.put("hasMovie", Boolean.FALSE);
            res.put("header", null);
            res.put("units", new ArrayList<Object>());
            res.put("commands", new ArrayList<Object>());
            return res;
        }
        res.put("hasMovie", Boolean.TRUE);
        res.put("header", RwtasCodec.encodeHeader(movie.getHeader()));

        List<UnitMetadata> units = movie.getAllUnitMetadata();
        List<Object> uArr = new ArrayList<Object>(units.size());
        for (UnitMetadata u : units) {
            uArr.add(RwtasCodec.encodeUnit(u));
        }
        res.put("units", uArr);

        List<TasCommand> cmds = movie.getAllCommandsSorted();
        List<Object> cArr = new ArrayList<Object>(cmds.size());
        for (TasCommand c : cmds) {
            cArr.add(RwtasCodec.encodeCommand(c));
        }
        res.put("commands", cArr);

        Map<Integer, String> cps = movie.getCheckpoints();
        List<Object> cpArr = new ArrayList<Object>(cps.size());
        for (Map.Entry<Integer, String> e : cps.entrySet()) {
            Map<String, Object> cpObj = new LinkedHashMap<String, Object>();
            cpObj.put("tick", e.getKey());
            cpObj.put("combinedSha256", e.getValue());
            cpArr.add(cpObj);
        }
        res.put("checkpoints", cpArr);
        return res;
    }

    private static void requireInMatch(boolean inMatch) throws RpcException {
        if (!inMatch) {
            throw new RpcException(-32001, "Not currently in a TAS-eligible match");
        }
    }

    private static TasMovie requireActiveMovie(MovieManager mm) throws RpcException {
        TasMovie m = mm.getActiveMovie();
        if (m == null) {
            throw new RpcException(-32002, "No active .rwtas movie (start recording or load a movie first)");
        }
        return m;
    }

    private static Map<String, Object> okMap(String key, Object val) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("ok", Boolean.TRUE);
        m.put(key, val);
        return m;
    }
}
