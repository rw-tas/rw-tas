package rwtas.ipc;

import rwtas.bridge.EngineBridge;
import rwtas.core.TasRuntime;
import rwtas.movie.MinimalJson;
import rwtas.movie.MovieHeader;
import rwtas.movie.MovieLinter;
import rwtas.movie.MovieManager;
import rwtas.movie.MovieMode;
import rwtas.movie.RwtasCodec;
import rwtas.movie.TasCommand;
import rwtas.movie.TasMovie;
import rwtas.movie.UnitMetadata;
import rwtas.savestate.Savestate;
import rwtas.savestate.SavestateManager;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Package-internal handler for {@code movie.*} JSON-RPC methods (lifecycle, timeline edits,
 * header/seed resync, and Phase 8 lint/remap controls).
 */
final class MovieIpcHandler {

    private MovieIpcHandler() {
    }

    static Object handleMovie(
            String method,
            Map<String, Object> params,
            Object engine,
            TasRuntime runtime,
            boolean inMatch) throws TasIpcDispatcher.RpcException {
        MovieManager mm = runtime.getMovieManager();
        if ("movie.get".equals(method)) {
            return StateSnapshotBuilder.buildMovieSnapshot(mm);
        }
        if ("movie.setMode".equals(method)) {
            return handleMovieSetMode(params, engine, runtime, mm, inMatch);
        }
        if ("movie.startRecording".equals(method)) {
            TasIpcDispatcher.requireInMatch(inMatch);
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
                throw new TasIpcDispatcher.RpcException(-32002, "No active movie to save (or save failed)");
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
                throw new TasIpcDispatcher.RpcException(-32002, "Failed to load .rwtas movie file");
            }
            if (inMatch) {
                runtime.getSavestateManager().getGreenzone().truncateAfter(0);
                if (EngineBridge.getTick(engine) == 0) {
                    runtime.getSavestateManager().captureTickZeroAnchor(engine, runtime.getTasRng());
                }
            }
            runtime.setStatusToast("LOADED .rwtas -> PLAYBACK");
            return StateSnapshotBuilder.buildMovieSnapshot(mm);
        }
        if ("movie.clearStaged".equals(method)) {
            TasIpcDispatcher.requireInMatch(inMatch);
            int cleared = mm.clearStagedPlayerCommands(engine);
            return TasIpcDispatcher.okMap("cleared", Integer.valueOf(cleared));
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
            boolean inMatch) throws TasIpcDispatcher.RpcException {
        String modeStr = MinimalJson.getString(params, "mode", "");
        MovieMode target = MovieMode.parseOrDefault(modeStr, null);
        if (target == null) {
            throw new TasIpcDispatcher.RpcException(-32602, "Invalid movie mode: " + modeStr);
        }
        if (target == MovieMode.RECORD && mm.getActiveMovie() == null) {
            TasIpcDispatcher.requireInMatch(inMatch);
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
            throw new TasIpcDispatcher.RpcException(-32002, "No active movie loaded");
        }
        runtime.setStatusToast("MOVIE MODE: " + mm.getMode());
        return TasIpcDispatcher.okMap("mode", mm.getMode().name());
    }

    private static Object handleMovieEdits(
            String method,
            Map<String, Object> params,
            Object engine,
            TasRuntime runtime,
            MovieManager mm,
            boolean inMatch) throws TasIpcDispatcher.RpcException {
        if ("movie.addCommand".equals(method)) {
            TasMovie movie = TasIpcDispatcher.requireActiveMovie(mm);
            Map<String, Object> cmdObj = MinimalJson.getObject(params, "command");
            if (cmdObj == null) {
                throw new TasIpcDispatcher.RpcException(-32602, "Missing 'command' object");
            }
            TasCommand cmd = RwtasCodec.decodeCommand(cmdObj);
            if (cmd.isNoOp()) {
                throw new TasIpcDispatcher.RpcException(-32602, "Command is a no-op");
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
            TasMovie movie = TasIpcDispatcher.requireActiveMovie(mm);
            List<Object> arr = MinimalJson.getArray(params, "commands");
            if (arr == null) {
                throw new TasIpcDispatcher.RpcException(-32602, "Missing 'commands' array");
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
            TasMovie movie = TasIpcDispatcher.requireActiveMovie(mm);
            int oldTick = MinimalJson.getInt(params, "tick", -1);
            int oldSeq = MinimalJson.getInt(params, "seq", -1);
            Map<String, Object> cmdObj = MinimalJson.getObject(params, "command");
            if (oldTick < 0 || oldSeq < 0 || cmdObj == null) {
                throw new TasIpcDispatcher.RpcException(-32602, "Requires tick, seq, and command");
            }
            TasCommand updated = RwtasCodec.decodeCommand(cmdObj);
            if (!movie.replaceCommand(oldTick, oldSeq, updated)) {
                throw new TasIpcDispatcher.RpcException(-32003, "Command not found at tick=" + oldTick + " seq=" + oldSeq);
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
            TasMovie movie = TasIpcDispatcher.requireActiveMovie(mm);
            int tick = MinimalJson.getInt(params, "tick", -1);
            int seq = MinimalJson.getInt(params, "seq", -1);
            if (!movie.removeCommand(tick, seq)) {
                throw new TasIpcDispatcher.RpcException(-32003, "Command not found at tick=" + tick + " seq=" + seq);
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
            TasMovie movie = TasIpcDispatcher.requireActiveMovie(mm);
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
        throw new TasIpcDispatcher.RpcException(-32601, "Method not found: " + method);
    }

    private static Map<String, Object> handleMovieReplaceAll(
            Map<String, Object> params,
            Object engine,
            TasRuntime runtime,
            MovieManager mm,
            boolean inMatch) throws TasIpcDispatcher.RpcException {
        TasMovie movie = TasIpcDispatcher.requireActiveMovie(mm);
        List<Object> arr = MinimalJson.getArray(params, "commands");
        if (arr == null) {
            throw new TasIpcDispatcher.RpcException(-32602, "Missing 'commands' array");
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
        res.put("revision", Long.valueOf(movie.getRevision()));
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
        if (changed) {
            movie.bumpRevision();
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
            boolean inMatch) throws TasIpcDispatcher.RpcException {
        if ("movie.verify".equals(method) || "movie.remap".equals(method)) {
            TasIpcDispatcher.requireInMatch(inMatch);
            TasIpcDispatcher.requireActiveMovie(mm);
            boolean apply = MinimalJson.getBoolean(params, "apply", false);
            boolean verifyCheckpoints = MinimalJson.getBoolean(params, "verifyCheckpoints", true);
            int cpInterval = MinimalJson.getInt(params, "checkpointInterval", MovieLinter.DEFAULT_CHECKPOINT_INTERVAL);
            boolean writeCheckpoints = MinimalJson.getBoolean(params, "writeCheckpoints", true);
            boolean incRerecord = MinimalJson.getBoolean(params, "incrementRerecord", false);
            int endTick = MinimalJson.getInt(params, "endTick", 0);
            MovieLinter.StartResult sr = runtime.getMovieLinter().start(
                    engine, runtime, apply, verifyCheckpoints, cpInterval, writeCheckpoints, incRerecord, endTick);
            if (!sr.ok) {
                throw new TasIpcDispatcher.RpcException(-32007, sr.error != null ? sr.error : "Movie lint failed to start");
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
                throw new TasIpcDispatcher.RpcException(-32007, ar.error != null ? ar.error : "Failed to apply lint report");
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
        return TasIpcDispatcher.okMap("cancelled", Boolean.valueOf(cancelled));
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
}
