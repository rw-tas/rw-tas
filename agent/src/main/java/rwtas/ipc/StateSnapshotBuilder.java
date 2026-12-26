package rwtas.ipc;

import rwtas.bridge.EngineBridge;
import rwtas.core.SeekController;
import rwtas.core.TasRuntime;
import rwtas.core.TickController;
import rwtas.hud.SlickHudOverlay;
import rwtas.movie.MinimalJson;
import rwtas.movie.MovieHeader;
import rwtas.movie.MovieManager;
import rwtas.movie.RwtasCodec;
import rwtas.movie.TasCommand;
import rwtas.movie.TasMovie;
import rwtas.movie.UnitMetadata;
import rwtas.replay.ReplayExporter;
import rwtas.savestate.GreenzoneBuffer;
import rwtas.savestate.Savestate;
import rwtas.savestate.SavestateManager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Package-internal builder for defensive, JSON-serializable IPC state, movie,
 * ping, and overlay snapshots.
 *
 * <p>All returned maps and lists are newly allocated snapshots safe to stringify
 * off the Slick2D main thread on per-client IPC writer threads.</p>
 */
final class StateSnapshotBuilder {

    private StateSnapshotBuilder() {
    }

    static Map<String, Object> buildPingResponse(
            boolean inMatch, boolean mpLocked, int boundPort, TasRuntime runtime) {
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("pong", Boolean.TRUE);
        res.put("arch", GreenzoneBuffer.is32BitJvm() ? "32-bit" : "64-bit");
        res.put("inMatch", Boolean.valueOf(inMatch));
        res.put("multiplayerLocked", Boolean.valueOf(mpLocked));
        res.put("ipcPort", Integer.valueOf(boundPort));
        res.put("health", runtime.getHookHealth().toTelemetryMap());
        return res;
    }

    static Map<String, Object> buildStateSnapshot(Object engine, TasRuntime runtime) {
        return buildStateSnapshot(engine, runtime, true, -1L);
    }

    static Map<String, Object> buildStateSnapshot(
            Object engine, TasRuntime runtime, Map<String, Object> params) {
        boolean includeGreenzoneTicks = params == null
                || MinimalJson.getBoolean(params, "includeGreenzoneTicks", true);
        long knownGreenzoneVersion = params != null
                ? MinimalJson.getLong(params, "knownGreenzoneVersion", -1L)
                : -1L;
        return buildStateSnapshot(engine, runtime, includeGreenzoneTicks, knownGreenzoneVersion);
    }

    static Map<String, Object> buildStateSnapshot(
            Object engine,
            TasRuntime runtime,
            boolean includeGreenzoneTicks,
            long knownGreenzoneVersion) {
        boolean mpLocked = TasIpcDispatcher.isMultiplayerLocked(engine, runtime);
        boolean inMatch = !mpLocked && engine != null && EngineBridge.isInTasEligibleMatch(engine);
        TickController clock = runtime.getTickController();
        SavestateManager sm = runtime.getSavestateManager();
        MovieManager mm = runtime.getMovieManager();

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("inMatch", Boolean.valueOf(inMatch));
        out.put("multiplayerLocked", Boolean.valueOf(mpLocked));
        out.put("trialMode", Boolean.valueOf(runtime.isTrialMode()));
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
        out.put("greenzone", buildGreenzoneSummaryMap(sm, includeGreenzoneTicks, knownGreenzoneVersion));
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

    /**
     * Returns a shallow-copied state map whose {@code greenzone} sub-map is also copied
     * and populated with {@code ticks}, leaving {@code baseState} untouched for safe
     * off-thread serialization across clients with different {@code lastSentGreenzoneVersion}s.
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> withGreenzoneTicks(Map<String, Object> baseState, List<Integer> ticks) {
        Map<String, Object> copy = new LinkedHashMap<String, Object>(baseState);
        Object rawGz = baseState.get("greenzone");
        if (rawGz instanceof Map) {
            Map<String, Object> gzCopy = new LinkedHashMap<String, Object>((Map<String, Object>) rawGz);
            gzCopy.put("ticks", ticks != null ? new ArrayList<Integer>(ticks) : new ArrayList<Integer>());
            copy.put("greenzone", gzCopy);
        }
        return copy;
    }

    /** Returns a shallow-copied state map augmented with {@code units} and {@code teams}. */
    static Map<String, Object> withUnitTelemetry(
            Map<String, Object> baseState, Object units, Object teams) {
        Map<String, Object> copy = new LinkedHashMap<String, Object>(baseState);
        copy.put("units", units);
        copy.put("teams", teams);
        return copy;
    }

    static Map<String, Object> buildOverlayConfigMap(SlickHudOverlay hud) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("waypointOverlay", Boolean.valueOf(hud.isWaypointOverlayEnabled()));
        out.put("lookaheadTicks", Integer.valueOf(hud.getWaypointOverlayLookaheadTicks()));
        out.put("attackRangeRings", Boolean.valueOf(hud.isAttackRangeRingsEnabled()));
        out.put("sightRangeRings", Boolean.valueOf(hud.isSightRangeRingsEnabled()));
        out.put("ringScope", hud.getRingScope());
        out.put("astarPaths", Boolean.valueOf(hud.isAstarPathsEnabled()));
        return out;
    }

    static Map<String, Object> buildMovieSnapshot(MovieManager mm) {
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("mode", mm.getMode().name());
        res.put("file", mm.getMovieFile() != null ? mm.getMovieFile().getAbsolutePath() : "");
        res.put("revision", Long.valueOf(mm.getMovieRevision()));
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
        movieMap.put("revision", Long.valueOf(mm.getMovieRevision()));
        movieMap.put("totalTicks", Integer.valueOf(
                mm.getActiveMovie() != null ? mm.getActiveMovie().getHeader().getTotalTicks() : 0));
        movieMap.put("commandsRecorded", Integer.valueOf(mm.getCommandsRecorded()));
        movieMap.put("commandsPlayed", Integer.valueOf(mm.getCommandsPlayed()));
        movieMap.put("blockedPlayerCommands", Integer.valueOf(mm.getBlockedPlayerCommands()));
        movieMap.put("unitShiftWarnings", Integer.valueOf(mm.getUnitShiftWarnings()));
        return movieMap;
    }

    private static Map<String, Object> buildGreenzoneSummaryMap(
            SavestateManager sm, boolean includeGreenzoneTicks, long knownGreenzoneVersion) {
        GreenzoneBuffer gz = sm.getGreenzone();
        long version = gz.getVersion();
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
        gzMap.put("version", Long.valueOf(version));
        boolean emitTicks = includeGreenzoneTicks
                && !(knownGreenzoneVersion >= 0L && knownGreenzoneVersion == version);
        if (emitTicks) {
            gzMap.put("ticks", gz.getAvailableTicks());
        }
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
}
