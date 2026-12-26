package rwtas.ipc;

import rwtas.bridge.EngineBridge;
import rwtas.core.TasRuntime;
import rwtas.core.TickController;
import rwtas.movie.MinimalJson;
import rwtas.movie.MovieLinter;
import rwtas.movie.MovieManager;
import rwtas.movie.MovieMode;
import rwtas.movie.TasMovie;
import rwtas.replay.ReplayExporter;
import rwtas.replay.ReplayImporter;
import rwtas.savestate.Savestate;
import rwtas.savestate.SavestateManager;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Package-internal handler for {@code savestate.*} and {@code replay.*} JSON-RPC methods.
 */
final class SavestateReplayIpcHandler {

    private SavestateReplayIpcHandler() {
    }

    static Object handleSavestate(
            String method,
            Map<String, Object> params,
            Object engine,
            TasRuntime runtime,
            boolean inMatch) throws TasIpcDispatcher.RpcException {
        SavestateManager sm = runtime.getSavestateManager();
        if ("savestate.saveSlot".equals(method)) {
            TasIpcDispatcher.requireInMatch(inMatch);
            int slot = MinimalJson.getInt(params, "slot", 1) - 1;
            if (slot < 0 || slot >= SavestateManager.SLOT_COUNT) {
                throw new TasIpcDispatcher.RpcException(-32602, "slot must be 1.." + SavestateManager.SLOT_COUNT);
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
            TasIpcDispatcher.requireInMatch(inMatch);
            int slot = MinimalJson.getInt(params, "slot", 1) - 1;
            if (slot < 0 || slot >= SavestateManager.SLOT_COUNT) {
                throw new TasIpcDispatcher.RpcException(-32602, "slot must be 1.." + SavestateManager.SLOT_COUNT);
            }
            if (sm.getSlot(slot) == null) {
                throw new TasIpcDispatcher.RpcException(-32004, "Slot " + (slot + 1) + " is empty");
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
            TasIpcDispatcher.requireInMatch(inMatch);
            sm.requestRewindGreenzone();
            boolean ok = sm.processPendingActions(engine, runtime);
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("ok", Boolean.valueOf(ok));
            res.put("tick", Integer.valueOf(EngineBridge.getTick(engine)));
            return res;
        }
        if ("savestate.rewindTickZero".equals(method)) {
            TasIpcDispatcher.requireInMatch(inMatch);
            sm.requestRewindToTickZero();
            boolean ok = sm.processPendingActions(engine, runtime);
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("ok", Boolean.valueOf(ok));
            res.put("tick", Integer.valueOf(EngineBridge.getTick(engine)));
            return res;
        }
        if ("savestate.loadGreenzoneTick".equals(method)) {
            TasIpcDispatcher.requireInMatch(inMatch);
            int targetTick = MinimalJson.getInt(params, "tick", -1);
            if (targetTick < 0) {
                throw new TasIpcDispatcher.RpcException(-32602, "tick must be >= 0");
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
            TasIpcDispatcher.requireInMatch(inMatch);
            Savestate saved = sm.captureToGreenzone(engine, runtime.getTasRng());
            if (saved == null) {
                throw new TasIpcDispatcher.RpcException(-32004, "Failed to capture Greenzone snapshot");
            }
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("ok", Boolean.TRUE);
            res.put("tick", Integer.valueOf(saved.getTick()));
            res.put("bytes", Integer.valueOf(saved.getSaveByteCount()));
            res.put("latencyMs", Double.valueOf(saved.getCaptureLatencyMs()));
            res.put("greenzoneSize", Integer.valueOf(sm.getGreenzone().size()));
            return res;
        }
        throw new TasIpcDispatcher.RpcException(-32601, "Method not found: " + method);
    }

    static Object handleReplay(
            String method,
            Map<String, Object> params,
            Object engine,
            TasRuntime runtime,
            boolean inMatch) throws TasIpcDispatcher.RpcException {
        if ("replay.exportMovie".equals(method)) {
            TasIpcDispatcher.requireInMatch(inMatch);
            ReplayExporter exporter = runtime.getReplayExporter();
            if (exporter.isExporting()) {
                throw new TasIpcDispatcher.RpcException(-32005, "Replay export already in progress");
            }
            MovieManager mm = runtime.getMovieManager();
            TasMovie movie = TasIpcDispatcher.requireActiveMovie(mm);
            int endTick = MinimalJson.getInt(params, "endTick", 0);
            if (endTick <= 0) {
                endTick = Math.max(movie.getHeader().getTotalTicks(), movie.getLastCommandTick() + 1);
            }
            if (endTick <= 0) {
                throw new TasIpcDispatcher.RpcException(-32005, "Active movie has 0 ticks to export");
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
                    throw new TasIpcDispatcher.RpcException(-32005, "Export failed: " + exporter.getLastError());
                }
                clock.setTurbo(true);
                clock.setPaused(false);
            } else if (sm.getTickZeroAnchor() != null) {
                exporter.armMovieExportAfterT0Rewind(outFile, aiDiff, endTick, true);
                sm.requestRewindToTickZero();
                sm.processPendingActions(engine, runtime);
            } else {
                throw new TasIpcDispatcher.RpcException(-32005, "No Tick-0 anchor available; restart map before exporting");
            }
            Map<String, Object> res = new LinkedHashMap<String, Object>();
            res.put("ok", Boolean.TRUE);
            res.put("outputPath", outFile.getAbsolutePath());
            res.put("endTick", Integer.valueOf(endTick));
            return res;
        }
        if ("replay.abortExport".equals(method)) {
            TasIpcDispatcher.requireInMatch(inMatch);
            ReplayExporter exporter = runtime.getReplayExporter();
            exporter.clearPendingMovieExport();
            exporter.abortExport("ipc_cancelled");
            return TasIpcDispatcher.okMap("aborted", Boolean.TRUE);
        }
        if ("replay.import".equals(method)) {
            return handleReplayImport(params, engine, runtime, inMatch);
        }
        throw new TasIpcDispatcher.RpcException(-32601, "Method not found: " + method);
    }

    private static Map<String, Object> handleReplayImport(
            Map<String, Object> params,
            Object engine,
            TasRuntime runtime,
            boolean inMatch) throws TasIpcDispatcher.RpcException {
        String path = MinimalJson.getString(params, "path", null);
        if (path == null || path.trim().isEmpty()) {
            throw new TasIpcDispatcher.RpcException(-32602, "Missing required 'path' to .replay file");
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
            throw new TasIpcDispatcher.RpcException(-32005, "Replay import failed: " + ioe.getMessage());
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
}
