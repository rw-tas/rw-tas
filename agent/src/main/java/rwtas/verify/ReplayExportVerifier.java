package rwtas.verify;

import rwtas.bridge.EngineBridge;
import rwtas.core.TasConfig;
import rwtas.core.TasLogger;
import rwtas.core.TasRuntime;
import rwtas.core.TickController;
import rwtas.movie.MovieManager;
import rwtas.movie.MovieMode;
import rwtas.movie.RwtasCodec;
import rwtas.movie.TasCommand;
import rwtas.movie.TasMovie;
import rwtas.movie.TasWaypoint;
import rwtas.movie.UnitTracker;
import rwtas.replay.ReplayExporter;
import rwtas.savestate.Savestate;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Automated native {@code .replay} export verifier (vanilla playback compatibility):
 *
 * <ul>
 *   <li>{@code replay_export}: Plays an existing {@code .rwtas} movie in {@code PLAYBACK} mode
 *       from tick 0 through {@code targetTicks} (or movie end) while exporting a native {@code .replay}
 *       file and writing a machine-readable verification report.</li>
 *   <li>{@code replay_export_neutral}: Runs a neutral-unit Campaign mission (e.g. Mission 2 Icy Assault),
 *       records real player orders past neutral-unit capture, rewinds to T0,
 *       and exports the {@code .rwtas} to {@code .replay}, asserting {@code neutralCapturedCount >= 1}.</li>
 *   <li>{@code replay_export_victory}: Plays Campaign Mission 1 to actual Victory using deterministic
 *       command-level player orders, saves the {@code .rwtas}, rewinds cleanly to T0 Anchor, and exports
 *       a full tick-0-to-Victory {@code .replay}, asserting identical Victory tick between record and export.</li>
 * </ul>
 */
public final class ReplayExportVerifier {

    private static final int NEUTRAL_TEAM_ID = -1;
    private static final int ENEMY_TEAM_ID = 1;

    private enum Stage {
        IDLE,
        EXPORT_DIRECT,
        RECORD_PASS,
        REWIND_TO_T0,
        EXPORT_PASS,
        COMPLETED
    }

    private final String mode;
    private final int targetTicks;
    private final String moviePath;
    private final String exportReplayPath;
    private final String outputPath;
    private final boolean exitOnComplete;

    private Stage stage = Stage.IDLE;
    private boolean completed;
    private int lastCommandTick = -1;
    private int lastProdTick = -1;
    private int lastAttackTick = -1;
    private int lastScanTick = -1;

    // Neutral-unit tracking across a pass
    private final Set<Long> initialNeutralUnitIds = new HashSet<Long>();
    private final Set<Long> capturedNeutralIds = new HashSet<Long>();
    private int recordNeutralCapturedCount;
    private int exportNeutralCapturedCount;

    // Victory tracking across 2-pass victory export
    private boolean recordVictory;
    private int recordVictoryTick = -1;
    private int recordVictoryIgtMs = -1;
    private int exportTargetTick;
    private int recordCommandsRecorded;

    // Cached unit IDs for deterministic command staging
    private long builderUnitId = -1L;
    private float builderX;
    private float builderY;
    private long[] startingCombatIds = new long[0];

    public ReplayExportVerifier(TasConfig config) {
        String vm = config.getVerifyMode() != null ? config.getVerifyMode().trim().toLowerCase(Locale.ROOT) : "";
        this.mode = vm;
        int cfgEnd = config.getExportEndTick();
        this.targetTicks = cfgEnd > 0 ? cfgEnd : config.getVerifyTargetTicks();
        this.moviePath = config.getMovieFilePath();
        this.exportReplayPath = config.getExportReplayPath();
        this.outputPath = config.getVerifyOutputPath();
        this.exitOnComplete = config.isVerifyExitOnComplete();
    }

    public boolean isActive() {
        return "replay_export".equals(mode)
                || "replay_export_neutral".equals(mode)
                || "replay_export_victory".equals(mode);
    }

    public void onLevelLoaded(Object engine, TasRuntime runtime) {
        if (!isActive()) {
            return;
        }
        completed = false;
        stage = Stage.IDLE;
        lastCommandTick = -1;
        lastProdTick = -1;
        lastAttackTick = -1;
        lastScanTick = -1;
        initialNeutralUnitIds.clear();
        capturedNeutralIds.clear();
        recordNeutralCapturedCount = 0;
        exportNeutralCapturedCount = 0;
        recordVictory = false;
        recordVictoryTick = -1;
        recordVictoryIgtMs = -1;
        recordCommandsRecorded = 0;
        exportTargetTick = targetTicks;

        EngineBridge.clearModalOpen(engine);
        scanInitialUnits(engine);

        MovieManager mm = runtime.getMovieManager();
        mm.setPauseAtMovieEnd(false);
        TickController clock = runtime.getTickController();
        clock.setSpeedMultiplier(10.0f);
        clock.setPaused(false);

        if ("replay_export".equals(mode)) {
            if (mm.getActiveMovie() == null && moviePath != null && !moviePath.isEmpty()) {
                try {
                    TasMovie loaded = RwtasCodec.readFile(new File(moviePath));
                    mm.armLoadedMovie(engine, runtime.getTasRng(), loaded, MovieMode.PLAYBACK);
                } catch (IOException e) {
                    finishWithError(runtime, "movie_load_failed:" + e.getMessage());
                    return;
                }
            }
            TasMovie movie = mm.getActiveMovie();
            if (movie == null) {
                finishWithError(runtime, "missing_movie");
                return;
            }
            int movieEnd = Math.max(movie.getHeader().getTotalTicks(), movie.getLastCommandTick() + 1);
            exportTargetTick = targetTicks > 0 ? targetTicks : movieEnd;
            File outFile = resolveExportFile(engine, runtime);
            int aiDiff = movie.getHeader().getAiDifficulty();
            if (!runtime.getReplayExporter().startExport(engine, outFile, aiDiff, exportTargetTick, false, false)) {
                finishWithError(runtime, "export_start_failed:" + runtime.getReplayExporter().getLastError());
                return;
            }
            stage = Stage.EXPORT_DIRECT;
            TasLogger.info("ReplayExportVerifier [replay_export] armed: targetTicks=" + exportTargetTick
                    + " out=" + outFile.getAbsolutePath()
                    + " seed=" + EngineBridge.getGlobalSeed(engine)
                    + " aiDiff=" + aiDiff);
            return;
        }

        // replay_export_neutral or replay_export_victory: 2-pass (Record -> T0 Anchor -> Playback + Export)
        if (moviePath != null && !moviePath.isEmpty()) {
            mm.setMovieFile(new File(moviePath));
        }
        mm.startNewRecording(engine, runtime.getConfig());
        if ("replay_export_victory".equals(mode)) {
            clock.setTurbo(true);
            clock.setPaused(false);
        }
        stage = Stage.RECORD_PASS;
        TasLogger.info("ReplayExportVerifier [" + mode + "] armed: targetTicks=" + targetTicks
                + " initialNeutralUnits=" + initialNeutralUnitIds.size()
                + " builder=" + builderUnitId
                + " combatCount=" + startingCombatIds.length
                + " seed=" + EngineBridge.getGlobalSeed(engine));
    }

    public int beforeFrame(Object engine, TasRuntime runtime) {
        if (!isActive() || completed) {
            return -1;
        }
        int tick = EngineBridge.getTick(engine);
        if (stage == Stage.EXPORT_DIRECT || stage == Stage.EXPORT_PASS) {
            return Math.max(0, exportTargetTick - tick);
        }
        if (stage == Stage.REWIND_TO_T0) {
            performRewindAndStartExport(engine, runtime);
            return 0;
        }
        if (stage == Stage.RECORD_PASS) {
            if ("replay_export_neutral".equals(mode)) {
                stageNeutralMissionCommands(engine, tick);
                int nextStop = nextStopTickForNeutral(tick);
                return Math.max(0, nextStop - tick);
            }
            if ("replay_export_victory".equals(mode)) {
                stageVictoryMissionCommands(engine, tick);
                int nextStop = nextStopTickForVictory(tick);
                return Math.max(0, nextStop - tick);
            }
        }
        return -1;
    }

    public void afterFrame(Object engine, TasRuntime runtime) {
        if (!isActive() || completed) {
            return;
        }
        int tick = EngineBridge.getTick(engine);
        if (tick != lastScanTick) {
            lastScanTick = tick;
            updateNeutralCaptures(engine);
        }

        if (stage == Stage.EXPORT_DIRECT) {
            if (tick >= exportTargetTick || EngineBridge.isVictory(engine)) {
                ReplayExporter.ExportSummary summary = runtime.getReplayExporter().finishExport(engine);
                exportNeutralCapturedCount = capturedNeutralIds.size();
                boolean passed = summary != null
                        && summary.outputFile != null
                        && summary.outputFile.isFile()
                        && summary.fileSizeBytes > 64L
                        && summary.totalCommands > 0
                        && summary.checksumBlocks > 0;
                finishSuccess(engine, runtime, summary, passed, passed ? "OK" : "export_incomplete");
            }
            return;
        }

        if (stage == Stage.RECORD_PASS) {
            if ("replay_export_neutral".equals(mode)) {
                if (tick >= targetTicks) {
                    recordNeutralCapturedCount = capturedNeutralIds.size();
                    recordCommandsRecorded = runtime.getMovieManager().getCommandsRecorded();
                    exportTargetTick = tick;
                    if (moviePath != null && !moviePath.isEmpty()) {
                        runtime.getMovieManager().saveActiveMovie(new File(moviePath));
                    }
                    stage = Stage.REWIND_TO_T0;
                    TasLogger.info("ReplayExportVerifier [replay_export_neutral] record pass finished @T" + tick
                            + " neutralCaptured=" + recordNeutralCapturedCount
                            + " cmds=" + recordCommandsRecorded);
                }
                return;
            }

            if ("replay_export_victory".equals(mode)) {
                boolean vic = EngineBridge.isVictory(engine);
                if (vic || tick >= targetTicks) {
                    recordVictory = vic;
                    recordVictoryTick = vic ? tick : -1;
                    recordVictoryIgtMs = vic ? EngineBridge.getIgtMs(engine) : -1;
                    recordNeutralCapturedCount = capturedNeutralIds.size();
                    recordCommandsRecorded = runtime.getMovieManager().getCommandsRecorded();
                    exportTargetTick = tick;
                    if (moviePath != null && !moviePath.isEmpty()) {
                        runtime.getMovieManager().saveActiveMovie(new File(moviePath));
                    }
                    if (!vic) {
                        finishWithError(runtime, "victory_not_reached_by_T" + tick);
                        return;
                    }
                    stage = Stage.REWIND_TO_T0;
                    TasLogger.info("ReplayExportVerifier [replay_export_victory] Victory achieved @T" + tick
                            + " (IGT=" + recordVictoryIgtMs + "ms, cmds=" + recordCommandsRecorded + "); rewinding to T0 for export.");
                }
                return;
            }
        }

        if (stage == Stage.EXPORT_PASS) {
            boolean hitEnd = (tick >= exportTargetTick);
            boolean hitVic = ("replay_export_victory".equals(mode) && EngineBridge.isVictory(engine));
            if (hitEnd || hitVic) {
                ReplayExporter.ExportSummary summary = runtime.getReplayExporter().finishExport(engine);
                exportNeutralCapturedCount = capturedNeutralIds.size();
                boolean passed = summary != null
                        && summary.outputFile != null
                        && summary.outputFile.isFile()
                        && summary.fileSizeBytes > 64L
                        && summary.totalCommands > 0
                        && summary.playerCommands > 0
                        && summary.checksumBlocks > 0;
                if ("replay_export_neutral".equals(mode)) {
                    passed = passed
                            && recordNeutralCapturedCount >= 1
                            && exportNeutralCapturedCount == recordNeutralCapturedCount;
                } else if ("replay_export_victory".equals(mode)) {
                    passed = passed
                            && recordVictory
                            && summary != null
                            && summary.victory
                            && summary.victoryTick == recordVictoryTick;
                }
                finishSuccess(engine, runtime, summary, passed, passed ? "OK" : "export_assertion_failed");
            }
        }
    }

    private void performRewindAndStartExport(Object engine, TasRuntime runtime) {
        MovieManager mm = runtime.getMovieManager();
        TasMovie movie = mm.getActiveMovie();
        Savestate anchor = runtime.getSavestateManager().getTickZeroAnchor();
        if (movie == null || anchor == null) {
            finishWithError(runtime, "missing_movie_or_t0_anchor");
            return;
        }
        mm.armLoadedMovie(engine, runtime.getTasRng(), movie, MovieMode.PLAYBACK);
        mm.setPauseAtMovieEnd(false);
        boolean rewound = runtime.getSavestateManager().restoreNow(
                engine, anchor, runtime.getTasRng(), runtime.getTickController(), false, runtime);
        if (!rewound || EngineBridge.getTick(engine) != 0) {
            finishWithError(runtime, "t0_rewind_failed");
            return;
        }
        EngineBridge.clearModalOpen(engine);
        capturedNeutralIds.clear();
        lastScanTick = -1;

        File outFile = resolveExportFile(engine, runtime);
        int aiDiff = movie.getHeader().getAiDifficulty();
        if (!runtime.getReplayExporter().startExport(engine, outFile, aiDiff, exportTargetTick, false, false)) {
            finishWithError(runtime, "export_start_failed:" + runtime.getReplayExporter().getLastError());
            return;
        }
        TickController clock = runtime.getTickController();
        if ("replay_export_victory".equals(mode)) {
            clock.setTurbo(true);
        } else {
            clock.setSpeedMultiplier(10.0f);
        }
        clock.setPaused(false);
        stage = Stage.EXPORT_PASS;
        TasLogger.info("ReplayExportVerifier [" + mode + "] started export pass from T0 -> T" + exportTargetTick
                + " out=" + outFile.getAbsolutePath());
    }

    private void scanInitialUnits(Object engine) {
        initialNeutralUnitIds.clear();
        capturedNeutralIds.clear();
        builderUnitId = -1L;
        int playerTeamId = EngineBridge.getPlayerTeamId(engine);
        List<UnitTracker.LiveUnitInfo> units = new ArrayList<UnitTracker.LiveUnitInfo>(EngineBridge.listLiveUnits(engine));
        Collections.sort(units, new Comparator<UnitTracker.LiveUnitInfo>() {
            @Override
            public int compare(UnitTracker.LiveUnitInfo a, UnitTracker.LiveUnitInfo b) {
                return Long.compare(a.unitId, b.unitId);
            }
        });
        List<Long> combat = new ArrayList<Long>();
        for (int i = 0; i < units.size(); i++) {
            UnitTracker.LiveUnitInfo u = units.get(i);
            if (u.teamId == NEUTRAL_TEAM_ID) {
                initialNeutralUnitIds.add(Long.valueOf(u.unitId));
            } else if (u.teamId == playerTeamId && u.orderable && !u.cannotBeOrdered) {
                if (builderUnitId < 0L && "builder".equals(u.unitType)) {
                    builderUnitId = u.unitId;
                    builderX = u.x;
                    builderY = u.y;
                } else if (!u.building && combat.size() < 6) {
                    combat.add(Long.valueOf(u.unitId));
                }
            }
        }
        startingCombatIds = new long[combat.size()];
        for (int i = 0; i < combat.size(); i++) {
            startingCombatIds[i] = combat.get(i).longValue();
        }
    }

    private void updateNeutralCaptures(Object engine) {
        if (initialNeutralUnitIds.isEmpty()) {
            return;
        }
        int playerTeamId = EngineBridge.getPlayerTeamId(engine);
        List<UnitTracker.LiveUnitInfo> units = EngineBridge.listLiveUnits(engine);
        for (int i = 0; i < units.size(); i++) {
            UnitTracker.LiveUnitInfo u = units.get(i);
            Long id = Long.valueOf(u.unitId);
            if (initialNeutralUnitIds.contains(id) && u.teamId == playerTeamId && capturedNeutralIds.add(id)) {
                TasLogger.info("ReplayExportVerifier observed neutral unit captured: id=" + u.unitId
                        + " type=" + u.unitType + " at T" + EngineBridge.getTick(engine));
            }
        }
    }

    private void stageNeutralMissionCommands(Object engine, int tick) {
        if (tick == lastCommandTick) {
            return;
        }
        int team = EngineBridge.getPlayerTeamId(engine);
        if (tick == 10 && builderUnitId >= 0L) {
            lastCommandTick = tick;
            enqueue(engine, team, new long[]{builderUnitId}, TasWaypoint.move(builderX - 80.0f, builderY - 60.0f), null);
        } else if (tick == 60 && startingCombatIds.length > 0) {
            lastCommandTick = tick;
            // Move starting combat units slightly toward base rally where neutral hoverTanks arrive (~T1250)
            enqueue(engine, team, startingCombatIds, TasWaypoint.attackMove(2480.0f, 1470.0f), null);
        } else if (tick == 1680 && !capturedNeutralIds.isEmpty()) {
            lastCommandTick = tick;
            // Actively command the newly captured neutral units (captured ~T1639 on Mission 2)
            // to prove full neutral capture + subsequent player command parity in vanilla RW!
            List<Long> ids = new ArrayList<Long>(capturedNeutralIds);
            Collections.sort(ids);
            long[] arr = new long[ids.size()];
            for (int i = 0; i < ids.size(); i++) {
                arr[i] = ids.get(i).longValue();
            }
            enqueue(engine, team, arr, TasWaypoint.attackMove(2320.0f, 1460.0f), null);
        }
    }

    private int nextStopTickForNeutral(int tick) {
        int[] stops = new int[]{10, 60, 1680, targetTicks};
        for (int i = 0; i < stops.length; i++) {
            if (stops[i] > tick) {
                return stops[i];
            }
        }
        return targetTicks;
    }

    /**
     * Deterministic Mission 1 Victory commander:
     * queues hoverTanks (which cross Mission 1's dividing river directly) from the Land Factory
     * and periodically attack-moves all player combat units onto enemy team 1's remaining units/buildings.
     */
    private void stageVictoryMissionCommands(Object engine, int tick) {
        int team = EngineBridge.getPlayerTeamId(engine);
        // Every 60 ticks starting at T10: queue hoverTank (or tank fallback) at all player land/air factories
        if (tick >= 10 && (tick - 10) % 60 == 0 && tick != lastProdTick) {
            lastProdTick = tick;
            List<UnitTracker.LiveUnitInfo> units = sortedLiveUnits(engine);
            for (int i = 0; i < units.size(); i++) {
                UnitTracker.LiveUnitInfo u = units.get(i);
                if (u.teamId != team || !u.orderable || u.cannotBeOrdered) {
                    continue;
                }
                if ("landFactory".equals(u.unitType) || "airFactory".equals(u.unitType)) {
                    List<String> actions = EngineBridge.listAvailableActionIds(engine, u.unitId);
                    String chosen = pickPreferredProductionAction(actions);
                    if (chosen != null) {
                        enqueue(engine, team, new long[]{u.unitId}, null, chosen);
                    }
                }
            }
        }

        // Every 120 ticks starting at T60: rally all player mobile combat units onto enemy team 1's main target
        if (tick >= 60 && (tick - 60) % 120 == 0 && tick != lastAttackTick) {
            lastAttackTick = tick;
            List<UnitTracker.LiveUnitInfo> units = sortedLiveUnits(engine);
            List<Long> attackers = new ArrayList<Long>();
            UnitTracker.LiveUnitInfo primaryTarget = null;
            UnitTracker.LiveUnitInfo fallbackTarget = null;
            for (int i = 0; i < units.size(); i++) {
                UnitTracker.LiveUnitInfo u = units.get(i);
                if (u.teamId == team && u.orderable && !u.cannotBeOrdered && !u.building && !"builder".equals(u.unitType)) {
                    attackers.add(Long.valueOf(u.unitId));
                } else if (u.teamId == ENEMY_TEAM_ID) {
                    if (u.building && primaryTarget == null) {
                        primaryTarget = u;
                    } else if (fallbackTarget == null) {
                        fallbackTarget = u;
                    }
                }
            }
            UnitTracker.LiveUnitInfo target = primaryTarget != null ? primaryTarget : fallbackTarget;
            if (!attackers.isEmpty() && target != null) {
                long[] ids = new long[attackers.size()];
                for (int i = 0; i < attackers.size(); i++) {
                    ids[i] = attackers.get(i).longValue();
                }
                enqueue(engine, team, ids, TasWaypoint.attackMove(target.x, target.y), null);
            }
        }
    }

    private int nextStopTickForVictory(int tick) {
        // Step up to next production (10 + 60k) or attack (60 + 120k) tick, capped at targetTicks
        int nextProd = tick < 10 ? 10 : (10 + (((tick - 10) / 60) + 1) * 60);
        int nextAtk = tick < 60 ? 60 : (60 + (((tick - 60) / 120) + 1) * 120);
        int next = Math.min(nextProd, nextAtk);
        return Math.min(next, targetTicks);
    }

    private static String pickPreferredProductionAction(List<String> actions) {
        if (actions == null || actions.isEmpty()) {
            return null;
        }
        String[] prefs = new String[]{"hoverTank", "heavyHoverTank", "gunShip", "dropship", "heavyTank", "tank"};
        for (int p = 0; p < prefs.length; p++) {
            String pref = prefs[p].toLowerCase(Locale.ROOT);
            for (int i = 0; i < actions.size(); i++) {
                String a = actions.get(i);
                if (a != null && a.toLowerCase(Locale.ROOT).contains(pref)) {
                    return a;
                }
            }
        }
        return null;
    }

    private static List<UnitTracker.LiveUnitInfo> sortedLiveUnits(Object engine) {
        List<UnitTracker.LiveUnitInfo> units = new ArrayList<UnitTracker.LiveUnitInfo>(EngineBridge.listLiveUnits(engine));
        Collections.sort(units, new Comparator<UnitTracker.LiveUnitInfo>() {
            @Override
            public int compare(UnitTracker.LiveUnitInfo a, UnitTracker.LiveUnitInfo b) {
                return Long.compare(a.unitId, b.unitId);
            }
        });
        return units;
    }

    private static void enqueue(Object engine, int team, long[] unitIds, TasWaypoint wp, String actionId) {
        TasCommand cmd = new TasCommand(
                EngineBridge.getTick(engine), 0, team, null, unitIds, null,
                wp, actionId, null, null, -1L, null, null, null,
                false, false, false, false, false, (short) 0, false, 0.0f, 0.0f, 0);
        EngineBridge.enqueuePlayerCommand(engine, cmd);
    }

    private File resolveExportFile(Object engine, TasRuntime runtime) {
        if (exportReplayPath != null && !exportReplayPath.isEmpty()) {
            return new File(exportReplayPath);
        }
        File mov = moviePath != null && !moviePath.isEmpty() ? new File(moviePath) : null;
        return runtime.getReplayExporter().deriveReplayFileForMovie(mov, EngineBridge.getMapPath(engine));
    }

    private void finishSuccess(
            Object engine,
            TasRuntime runtime,
            ReplayExporter.ExportSummary summary,
            boolean passed,
            String detail) {
        completed = true;
        stage = Stage.COMPLETED;
        runtime.getTickController().pauseAtExactBoundary();

        Map<String, String> kv = new LinkedHashMap<String, String>();
        kv.put("mode", mode);
        kv.put("passed", String.valueOf(passed));
        kv.put("detail", detail != null ? detail : "OK");
        kv.put("map", EngineBridge.getMapPath(engine));
        kv.put("seed", String.valueOf(EngineBridge.getGlobalSeed(engine)));
        kv.put("aiDifficulty", String.valueOf(
                runtime.getMovieManager().getActiveMovie() != null
                        ? runtime.getMovieManager().getActiveMovie().getHeader().getAiDifficulty()
                        : EngineBridge.getSettingsAiDifficulty(engine)));
        kv.put("recordCommandsRecorded", String.valueOf(recordCommandsRecorded));
        kv.put("recordNeutralCapturedCount", String.valueOf(recordNeutralCapturedCount));
        kv.put("exportNeutralCapturedCount", String.valueOf(exportNeutralCapturedCount));
        kv.put("recordVictory", String.valueOf(recordVictory));
        kv.put("recordVictoryTick", String.valueOf(recordVictoryTick));
        kv.put("recordVictoryIgtMs", String.valueOf(recordVictoryIgtMs));
        if (summary != null) {
            kv.put("replayPath", summary.outputFile.getAbsolutePath());
            kv.put("exportedStartTick", String.valueOf(summary.startTick));
            kv.put("exportedEndTick", String.valueOf(summary.endTick));
            kv.put("exportedIgtMs", String.valueOf(summary.endIgtMs));
            kv.put("exportedCommands", String.valueOf(summary.totalCommands));
            kv.put("exportedPlayerCommands", String.valueOf(summary.playerCommands));
            kv.put("exportedAiCommands", String.valueOf(summary.aiCommands));
            kv.put("exportedChecksums", String.valueOf(summary.checksumBlocks));
            kv.put("finalReplayChecksum", String.valueOf(summary.finalReplayChecksum));
            kv.put("victory", String.valueOf(summary.victory));
            kv.put("victoryTick", String.valueOf(summary.victoryTick));
            kv.put("victoryIgtMs", String.valueOf(summary.victoryIgtMs));
            kv.put("fileSizeBytes", String.valueOf(summary.fileSizeBytes));
            kv.put("fileSha256", summary.fileSha256);
        }
        writeReport(kv);
        TasLogger.info("ReplayExportVerifier [" + mode + "] finished: passed=" + passed + " detail=" + detail);
        if (exitOnComplete) {
            TasLogger.info("ReplayExportVerifier exiting JVM with code " + (passed ? 0 : 1));
            System.exit(passed ? 0 : 1);
        }
    }

    private void finishWithError(TasRuntime runtime, String error) {
        completed = true;
        stage = Stage.COMPLETED;
        runtime.getReplayExporter().abortExport(error);
        runtime.getTickController().pauseAtExactBoundary();
        Map<String, String> kv = new LinkedHashMap<String, String>();
        kv.put("mode", mode);
        kv.put("passed", "false");
        kv.put("error", error);
        writeReport(kv);
        TasLogger.error("ReplayExportVerifier [" + mode + "] FAILED: " + error, null);
        if (exitOnComplete) {
            System.exit(1);
        }
    }

    private void writeReport(Map<String, String> kv) {
        if (outputPath == null || outputPath.isEmpty()) {
            return;
        }
        File out = new File(outputPath);
        File parent = out.getAbsoluteFile().getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
            TasLogger.warn("Failed to create report directory: " + parent.getAbsolutePath());
        }
        try (BufferedWriter w = new BufferedWriter(
                new OutputStreamWriter(new FileOutputStream(out), StandardCharsets.UTF_8))) {
            for (Map.Entry<String, String> e : kv.entrySet()) {
                w.write(e.getKey());
                w.write('=');
                w.write(e.getValue() != null ? e.getValue() : "");
                w.newLine();
            }
            w.flush();
        } catch (IOException e) {
            TasLogger.error("Failed to write ReplayExportVerifier report to " + outputPath, e);
        }
    }
}
