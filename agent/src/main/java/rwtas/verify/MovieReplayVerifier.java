package rwtas.verify;

import rwtas.bridge.EngineBridge;
import rwtas.core.TasConfig;
import rwtas.core.TasLogger;
import rwtas.core.TasRuntime;
import rwtas.core.TickController;
import rwtas.determinism.StateHasher;
import rwtas.determinism.TasRng;
import rwtas.movie.MovieManager;
import rwtas.movie.MovieMode;
import rwtas.movie.RwtasCodec;
import rwtas.movie.TasCommand;
import rwtas.movie.TasMovie;
import rwtas.movie.TasWaypoint;
import rwtas.movie.UnitTracker;
import rwtas.savestate.Savestate;
import rwtas.savestate.SavestateManager;
import rwtas.savestate.SavestateSidecar;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Automated movie determinism verifier (hash-match replay and savestate branching):
 *
 * <ul>
 *   <li>{@code movie_record}: Records a real multi-command {@code .rwtas} movie (move, attackMove,
 *       simultaneous multi-order burst, factory/action or rally, shift-queued patrol, attackMode,
 *       stop, and a post-checkpoint tick-650 order) while logging SHA-256 checkpoints every N ticks.</li>
 *   <li>{@code movie_playback}: Loads the recorded {@code .rwtas} in a fresh JVM in read-only
 *       {@code PLAYBACK} mode (restoring seed strictly from the movie header), injects a stray manual
 *       command at tick 100 to assert read-only blocking, and compares every checkpoint SHA-256 against
 *       the movie's embedded checkpoints.</li>
 *   <li>{@code movie_branch}: Plays the {@code .rwtas} through {@code saveTick -> targetTicks}
 *       ({@code H1}), reloads the tick-{@code saveTick} savestate in {@code PLAYBACK} (asserting zero
 *       truncation/rerecord increment and {@code H1 == H2}), then switches to {@code READ_WRITE},
 *       reloads the tick-{@code saveTick} savestate (asserting truncation + {@code rerecordCount+1}),
 *       stages an alternate tick-650 command ({@code H3 != H1}), and verifies branched {@code .rwtas}
 *       disk round-trip.</li>
 * </ul>
 */
public final class MovieReplayVerifier {

    private static final int TICK_BUILDER_MOVE = 5;
    private static final int TICK_MULTI_BURST = 30;
    private static final int TICK_QUEUE_AND_MODE = 90;
    private static final int TICK_STRAY_BLOCK_TEST = 100;
    private static final int TICK_STOP_AND_REDIRECT = 180;
    private static final int TICK_POST_SAVE_ORDER = 650;

    private enum BranchStage {
        IDLE,
        RUN_TO_SAVE,
        RUN_TO_H1,
        RELOAD_PLAYBACK,
        RUN_TO_H2,
        RELOAD_READ_WRITE,
        RUN_TO_H3,
        COMPLETED
    }

    private enum SameSessionStage {
        IDLE,
        RECORD_TO_END,
        REWIND_T0_ANCHOR,
        RUN_ANCHOR_REPLAY,
        WAITING_RESTART,
        RUN_RESTART_REPLAY,
        REWIND_FOR_DISK_RELOAD,
        RUN_DISK_RELOAD_REPLAY,
        COMPLETED
    }

    private final String mode;
    private final int saveTick;
    private final int targetTicks;
    private final int checkpointInterval;
    private final String outputPath;
    private final String moviePath;
    private final boolean exitOnComplete;

    private boolean completed;
    private int lastStagedTick = -1;
    private int lastCheckpointTick = -1;
    private int syntheticCommandsStaged;
    private final Map<Integer, StateHasher.Snapshot> checkpoints = new LinkedHashMap<Integer, StateHasher.Snapshot>();
    private boolean allEmbeddedCheckpointsMatched = true;
    private String checkpointMismatchDetail = "NONE";

    // Discovered Mission 1 player units (deterministic by persistent ID sort)
    private long builderUnitId = -1L;
    private float builderSpawnX;
    private float builderSpawnY;
    private long[] combatUnitIds = new long[0];
    private float combatAnchorX;
    private float combatAnchorY;
    private long factoryUnitId = -1L;
    private float factoryX;
    private float factoryY;
    private String factoryActionId;

    // Branch test state
    private BranchStage branchStage = BranchStage.IDLE;
    private Savestate branchSavedState;
    private StateHasher.Snapshot h0Before;
    private String h0BeforePlain;
    private StateHasher.Snapshot h0After;
    private String h0SidecarDiff;
    private int initialMovieRerecords;
    private int initialMovieCmdCount;
    private boolean playbackReloadPreservedMovie;
    private boolean rwReloadTruncatedAndIncremented;
    private boolean branchOrderStaged;
    private StateHasher.Snapshot h1;
    private SavestateSidecar h1Sidecar;
    private StateHasher.Snapshot h2;
    private SavestateSidecar h2Sidecar;
    private StateHasher.Snapshot h3;

    // Same-session record -> replay verification state (persists across in-JVM level restart)
    private SameSessionStage sameSessionStage = SameSessionStage.IDLE;
    private int ssRecordedSeed;
    private String ssMapPath;
    private StateHasher.Snapshot ssRec600;
    private StateHasher.Snapshot ssRec1200;
    private SavestateSidecar ssRec1200Sidecar;
    private StateHasher.Snapshot ssAnchor1200;
    private SavestateSidecar ssAnchor1200Sidecar;
    private boolean ssRestartPreservedModeAndSeed;
    private StateHasher.Snapshot ssRestart1200;
    private SavestateSidecar ssRestart1200Sidecar;
    private boolean ssDiskReloadRestoredSeed;
    private StateHasher.Snapshot ssDiskReload600;

    public MovieReplayVerifier(TasConfig config) {
        String vm = config.getVerifyMode() != null ? config.getVerifyMode().trim().toLowerCase(Locale.ROOT) : "";
        this.mode = vm;
        this.saveTick = config.getVerifySaveTick();
        this.targetTicks = Math.max(this.saveTick + 100, config.getVerifyTargetTicks());
        this.checkpointInterval = Math.max(1, config.getVerifyCheckpointInterval());
        this.outputPath = config.getVerifyOutputPath();
        this.moviePath = config.getMovieFilePath();
        this.exitOnComplete = config.isVerifyExitOnComplete();
    }

    public boolean isActive() {
        return "movie_record".equals(mode)
                || "movie_playback".equals(mode)
                || "movie_branch".equals(mode)
                || "movie_same_session".equals(mode);
    }

    public void onLevelLoaded(Object engine, TasRuntime runtime) {
        if (!isActive()) {
            return;
        }
        if ("movie_same_session".equals(mode) && sameSessionStage == SameSessionStage.WAITING_RESTART) {
            EngineBridge.clearModalOpen(engine);
            discoverPlayerUnits(engine);
            MovieManager mm = runtime.getMovieManager();
            mm.setPauseAtMovieEnd(false);
            ssRestartPreservedModeAndSeed = (mm.getMode() == MovieMode.PLAYBACK)
                    && (EngineBridge.getGlobalSeed(engine) == ssRecordedSeed)
                    && (mm.getActiveMovie() != null);
            TickController clock = runtime.getTickController();
            clock.setSpeedMultiplier(10.0f);
            clock.setPaused(false);
            sameSessionStage = SameSessionStage.RUN_RESTART_REPLAY;
            TasLogger.info("MovieReplayVerifier [movie_same_session] in-JVM restart completed: preservedModeAndSeed="
                    + ssRestartPreservedModeAndSeed + " mode=" + mm.getMode()
                    + " seed=" + EngineBridge.getGlobalSeed(engine));
            return;
        }

        completed = false;
        lastStagedTick = -1;
        lastCheckpointTick = -1;
        syntheticCommandsStaged = 0;
        checkpoints.clear();
        allEmbeddedCheckpointsMatched = true;
        checkpointMismatchDetail = "NONE";
        branchStage = BranchStage.IDLE;
        branchSavedState = null;
        h0Before = null;
        h0BeforePlain = null;
        h0After = null;
        h0SidecarDiff = null;
        branchOrderStaged = false;
        h1 = null;
        h1Sidecar = null;
        h2 = null;
        h2Sidecar = null;
        h3 = null;
        sameSessionStage = SameSessionStage.IDLE;
        ssRecordedSeed = 0;
        ssMapPath = null;
        ssRec600 = null;
        ssRec1200 = null;
        ssRec1200Sidecar = null;
        ssAnchor1200 = null;
        ssAnchor1200Sidecar = null;
        ssRestartPreservedModeAndSeed = false;
        ssRestart1200 = null;
        ssRestart1200Sidecar = null;
        ssDiskReloadRestoredSeed = false;
        ssDiskReload600 = null;

        EngineBridge.clearModalOpen(engine);
        discoverPlayerUnits(engine);

        MovieManager mm = runtime.getMovieManager();
        mm.setPauseAtMovieEnd(false);

        TickController clock = runtime.getTickController();
        clock.setSpeedMultiplier(10.0f);
        clock.setPaused(false);

        if ("movie_record".equals(mode) || "movie_same_session".equals(mode)) {
            if (moviePath != null && !moviePath.isEmpty()) {
                mm.setMovieFile(new File(moviePath));
            }
            if (mm.getMode() != MovieMode.RECORD || mm.getActiveMovie() == null) {
                mm.startNewRecording(engine, runtime.getConfig());
            }
            if ("movie_same_session".equals(mode)) {
                ssRecordedSeed = EngineBridge.getGlobalSeed(engine);
                ssMapPath = EngineBridge.getMapPath(engine);
                sameSessionStage = SameSessionStage.RECORD_TO_END;
            }
        } else if ("movie_playback".equals(mode) || "movie_branch".equals(mode)) {
            if (mm.getActiveMovie() == null && moviePath != null && !moviePath.isEmpty()) {
                try {
                    TasMovie loaded = RwtasCodec.readFile(new File(moviePath));
                    mm.armLoadedMovie(engine, runtime.getTasRng(), loaded, MovieMode.PLAYBACK);
                } catch (IOException e) {
                    TasLogger.error("MovieReplayVerifier failed to load movie " + moviePath, e);
                    finishWithError(engine, runtime, "movie_load_failed:" + e.getMessage());
                    return;
                }
            }
            if (mm.getActiveMovie() == null) {
                finishWithError(engine, runtime, "missing_movie");
                return;
            }
            if ("movie_branch".equals(mode)) {
                initialMovieRerecords = mm.getRerecordCount();
                initialMovieCmdCount = mm.getMovieCommandCount();
                branchStage = BranchStage.RUN_TO_SAVE;
            }
        }

        TasLogger.info("MovieReplayVerifier armed: mode=" + mode
                + " targetTicks=" + targetTicks
                + " checkpointInterval=" + checkpointInterval
                + " builder=" + builderUnitId
                + " combat=" + Arrays.toString(combatUnitIds)
                + " factory=" + factoryUnitId
                + " factoryAction=" + factoryActionId
                + " seed=" + EngineBridge.getGlobalSeed(engine));
    }

    public int beforeFrame(Object engine, TasRuntime runtime) {
        if (!isActive() || completed) {
            return -1;
        }
        int tick = EngineBridge.getTick(engine);
        TickController clock = runtime.getTickController();
        MovieManager mm = runtime.getMovieManager();

        if ("movie_record".equals(mode)) {
            stageRecordCommandsAtTick(engine, tick);
            int nextStop = nextStopTickForRecord(tick);
            return Math.max(0, nextStop - tick);
        }

        if ("movie_playback".equals(mode)) {
            if (tick == TICK_STRAY_BLOCK_TEST && lastStagedTick != tick) {
                lastStagedTick = tick;
                long targetId = builderUnitId >= 0L ? builderUnitId : (combatUnitIds.length > 0 ? combatUnitIds[0] : -1L);
                if (targetId >= 0L) {
                    TasCommand stray = new TasCommand(
                            tick, 0, 0, null, new long[]{targetId}, null,
                            null, null, null, null, -1L, null, null, null,
                            true, false, false, false, false, (short) 0, false, 0.0f, 0.0f, 0);
                    EngineBridge.enqueuePlayerCommand(engine, stray);
                }
            }
            int nextStop = nextStopTickForPlayback(tick);
            return Math.max(0, nextStop - tick);
        }

        if ("movie_branch".equals(mode)) {
            return beforeFrameBranch(engine, runtime, clock, mm, tick);
        }
        if ("movie_same_session".equals(mode)) {
            return beforeFrameSameSession(engine, runtime, clock, mm, tick);
        }
        return -1;
    }

    public void afterFrame(Object engine, TasRuntime runtime) {
        if (!isActive() || completed) {
            return;
        }
        int tick = EngineBridge.getTick(engine);
        TasRng rng = runtime.getTasRng();
        MovieManager mm = runtime.getMovieManager();
        TickController clock = runtime.getTickController();

        if ("movie_record".equals(mode) || "movie_playback".equals(mode)) {
            if (tick > 0 && (tick % checkpointInterval == 0 || tick == targetTicks) && tick != lastCheckpointTick) {
                lastCheckpointTick = tick;
                StateHasher.Snapshot snap = StateHasher.capture(engine, rng);
                checkpoints.put(Integer.valueOf(tick), snap);
                TasLogger.info("MovieReplayVerifier [" + mode + "] checkpoint T" + tick + ": " + snap.toSummaryLine());
                if ("movie_record".equals(mode) && mm.getActiveMovie() != null) {
                    mm.getActiveMovie().putCheckpoint(tick, snap.combinedSha256);
                } else if ("movie_playback".equals(mode) && mm.getActiveMovie() != null) {
                    String expected = mm.getActiveMovie().getCheckpoints().get(Integer.valueOf(tick));
                    if (expected != null && !expected.equals(snap.combinedSha256)) {
                        allEmbeddedCheckpointsMatched = false;
                        checkpointMismatchDetail = "T" + tick + ":expected=" + expected + ",actual=" + snap.combinedSha256;
                    }
                }
            }

            if (tick >= targetTicks) {
                completed = true;
                clock.pauseAtExactBoundary();
                boolean passed;
                if ("movie_record".equals(mode)) {
                    File targetFile = (moviePath != null && !moviePath.isEmpty()) ? new File(moviePath) : null;
                    File saved = mm.saveActiveMovie(targetFile);
                    passed = (saved != null && saved.isFile() && mm.getCommandsRecorded() >= 4);
                } else {
                    passed = allEmbeddedCheckpointsMatched
                            && mm.getCommandsPlayed() >= 4
                            && mm.getBlockedPlayerCommands() >= 1
                            && mm.getUnitShiftWarnings() == 0;
                }
                writeRecordOrPlaybackReport(engine, mm, passed, null);
                if (exitOnComplete) {
                    TasLogger.info("MovieReplayVerifier [" + mode + "] exiting JVM (passed=" + passed + ").");
                    System.exit(passed ? 0 : 1);
                }
            }
            return;
        }

        if ("movie_branch".equals(mode)) {
            afterFrameBranch(engine, runtime, clock, mm, tick);
            return;
        }
        if ("movie_same_session".equals(mode)) {
            afterFrameSameSession(engine, runtime, clock, mm, tick);
        }
    }

    private int beforeFrameBranch(
            Object engine,
            TasRuntime runtime,
            TickController clock,
            MovieManager mm,
            int tick) {
        SavestateManager sm = runtime.getSavestateManager();
        TasRng rng = runtime.getTasRng();

        if (branchStage == BranchStage.RELOAD_PLAYBACK) {
            boolean ok = sm.restoreNow(engine, branchSavedState, rng, clock, false, runtime);
            if (!ok) {
                finishWithError(engine, runtime, "playback_reload_failed");
                return 0;
            }
            h0After = StateHasher.capture(engine, rng);
            SavestateSidecar afterSidecar = EngineBridge.captureSidecar(engine, rng);
            h0SidecarDiff = branchSavedState.getSidecar().diffAgainst(afterSidecar);
            boolean h0SaveMatch = h0Before != null && h0Before.saveSha256.equals(h0After.saveSha256);
            if (!h0SaveMatch) {
                writePlainTextString(h0BeforePlain, ".h0before.dump.txt");
                writePlainTextDump(engine, ".h0after.dump.txt");
            }
            h0BeforePlain = null;
            TasLogger.info("MovieReplayVerifier [movie_branch] H0 reload check: saveMatch=" + h0SaveMatch
                    + " combinedMatch=" + (h0Before != null && h0Before.combinedSha256.equals(h0After.combinedSha256))
                    + " sidecarDiff=" + (h0SidecarDiff == null ? "NONE" : h0SidecarDiff));
            playbackReloadPreservedMovie = (mm.getMode() == MovieMode.PLAYBACK)
                    && (mm.getRerecordCount() == initialMovieRerecords)
                    && (mm.getMovieCommandCount() == initialMovieCmdCount)
                    && mm.getActiveMovie().hasCommandsAtOrAfter(saveTick);
            clock.setSpeedMultiplier(10.0f);
            clock.setPaused(false);
            branchStage = BranchStage.RUN_TO_H2;
            return 0;
        }

        if (branchStage == BranchStage.RELOAD_READ_WRITE) {
            // Switch PLAYBACK -> READ_WRITE, then reload savestate at saveTick to trigger truncation + rerecord++.
            mm.toggleReadOnlyOrBranch(engine, runtime.getConfig());
            boolean ok = sm.restoreNow(engine, branchSavedState, rng, clock, false, runtime);
            if (!ok) {
                finishWithError(engine, runtime, "rw_reload_failed");
                return 0;
            }
            rwReloadTruncatedAndIncremented = (mm.getMode() == MovieMode.READ_WRITE)
                    && (mm.getRerecordCount() == initialMovieRerecords + 1)
                    && !mm.getActiveMovie().hasCommandsAtOrAfter(saveTick);
            branchOrderStaged = false;
            clock.setSpeedMultiplier(10.0f);
            clock.setPaused(false);
            branchStage = BranchStage.RUN_TO_H3;
            return 0;
        }

        if (branchStage == BranchStage.RUN_TO_SAVE) {
            return Math.max(0, saveTick - tick);
        }
        if (branchStage == BranchStage.RUN_TO_H1 || branchStage == BranchStage.RUN_TO_H2) {
            return Math.max(0, targetTicks - tick);
        }
        if (branchStage == BranchStage.RUN_TO_H3) {
            if (tick == TICK_POST_SAVE_ORDER && !branchOrderStaged) {
                branchOrderStaged = true;
                long[] targets = combatUnitIds.length > 0
                        ? combatUnitIds
                        : (builderUnitId >= 0L ? new long[]{builderUnitId} : new long[0]);
                if (targets.length > 0) {
                    TasWaypoint altWp = TasWaypoint.move(
                            Math.max(64.0f, combatAnchorX - 180.0f),
                            Math.max(64.0f, combatAnchorY + 180.0f));
                    TasCommand altCmd = new TasCommand(
                            tick, 0, 0, null, targets, null, altWp,
                            null, null, null, -1L, null, null, null,
                            false, false, false, false, false, (short) 0, false, 0.0f, 0.0f, 0);
                    EngineBridge.enqueuePlayerCommand(engine, altCmd);
                }
            }
            int stopAt = (!branchOrderStaged && tick < TICK_POST_SAVE_ORDER) ? TICK_POST_SAVE_ORDER : targetTicks;
            return Math.max(0, stopAt - tick);
        }
        return -1;
    }

    private void afterFrameBranch(
            Object engine,
            TasRuntime runtime,
            TickController clock,
            MovieManager mm,
            int tick) {
        SavestateManager sm = runtime.getSavestateManager();
        TasRng rng = runtime.getTasRng();

        if (branchStage == BranchStage.RUN_TO_SAVE && tick >= saveTick) {
            branchSavedState = sm.captureNow(engine, rng);
            if (branchSavedState == null) {
                finishWithError(engine, runtime, "capture_failed");
                return;
            }
            h0Before = StateHasher.capture(engine, rng);
            h0BeforePlain = EngineBridge.capturePlainTextSave(engine);
            branchStage = BranchStage.RUN_TO_H1;
            return;
        }

        if (branchStage == BranchStage.RUN_TO_H1 && tick >= targetTicks) {
            h1 = StateHasher.capture(engine, rng);
            h1Sidecar = EngineBridge.captureSidecar(engine, rng);
            TasLogger.info("MovieReplayVerifier [movie_branch] H1@" + h1.tick + ": " + h1.toSummaryLine());
            branchStage = BranchStage.RELOAD_PLAYBACK;
            return;
        }

        if (branchStage == BranchStage.RUN_TO_H2 && tick >= targetTicks) {
            h2 = StateHasher.capture(engine, rng);
            h2Sidecar = EngineBridge.captureSidecar(engine, rng);
            TasLogger.info("MovieReplayVerifier [movie_branch] H2@" + h2.tick + ": " + h2.toSummaryLine());
            branchStage = BranchStage.RELOAD_READ_WRITE;
            return;
        }

        if (branchStage == BranchStage.RUN_TO_H3 && tick >= targetTicks) {
            h3 = StateHasher.capture(engine, rng);
            TasLogger.info("MovieReplayVerifier [movie_branch] H3@" + h3.tick + ": " + h3.toSummaryLine());
            branchStage = BranchStage.COMPLETED;
            completed = true;
            clock.pauseAtExactBoundary();

            String sidecarDiff = (h1Sidecar != null && h2Sidecar != null)
                    ? h1Sidecar.diffAgainst(h2Sidecar)
                    : "missing_sidecar";
            boolean h1h2SaveMatch = h1 != null && h2 != null && h1.saveSha256.equals(h2.saveSha256);
            boolean h1h2CombinedMatch = h1 != null && h2 != null && h1.combinedSha256.equals(h2.combinedSha256);
            boolean h1h2SidecarMatch = (sidecarDiff == null);
            boolean h3DivergedFromH1 = h1 != null && h3 != null && !h1.combinedSha256.equals(h3.combinedSha256);

            boolean branchedRoundTripOk = false;
            int branchedRerecords = -1;
            int branchedTick650Cmds = 0;
            if (moviePath != null && !moviePath.isEmpty()) {
                File branchedFile = new File(moviePath + ".branched.rwtas");
                File saved = mm.saveActiveMovie(branchedFile);
                if (saved != null && saved.isFile()) {
                    try {
                        TasMovie reloaded = RwtasCodec.readFile(saved);
                        branchedRerecords = reloaded.getHeader().getRerecordCount();
                        branchedTick650Cmds = reloaded.getCommandsAtTick(TICK_POST_SAVE_ORDER).size();
                        branchedRoundTripOk = (branchedRerecords == initialMovieRerecords + 1) && (branchedTick650Cmds >= 1);
                    } catch (IOException e) {
                        TasLogger.error("Failed to reload branched .rwtas", e);
                    }
                }
            }

            boolean passed = h1h2SaveMatch
                    && h1h2CombinedMatch
                    && h1h2SidecarMatch
                    && playbackReloadPreservedMovie
                    && rwReloadTruncatedAndIncremented
                    && h3DivergedFromH1
                    && branchedRoundTripOk;

            writeBranchReport(
                    passed,
                    h1h2SaveMatch,
                    h1h2CombinedMatch,
                    h1h2SidecarMatch,
                    sidecarDiff,
                    h3DivergedFromH1,
                    branchedRoundTripOk,
                    branchedRerecords,
                    branchedTick650Cmds,
                    null);

            if (exitOnComplete) {
                TasLogger.info("MovieReplayVerifier [movie_branch] exiting JVM (passed=" + passed + ").");
                System.exit(passed ? 0 : 1);
            }
        }
    }

    private int beforeFrameSameSession(
            Object engine,
            TasRuntime runtime,
            TickController clock,
            MovieManager mm,
            int tick) {
        SavestateManager sm = runtime.getSavestateManager();
        TasRng rng = runtime.getTasRng();

        if (sameSessionStage == SameSessionStage.RECORD_TO_END) {
            stageRecordCommandsAtTick(engine, tick);
            int nextStop = nextStopTickForRecord(tick);
            return Math.max(0, nextStop - tick);
        }

        if (sameSessionStage == SameSessionStage.REWIND_T0_ANCHOR) {
            Savestate t0 = sm.getTickZeroAnchor();
            if (t0 == null) {
                finishWithError(engine, runtime, "missing_tick_zero_anchor");
                return 0;
            }
            // Simulate user pressing F10 (RECORD -> PLAYBACK) + Shift+Backspace (Rewind -> T0)
            mm.toggleReadOnlyOrBranch(engine, runtime.getConfig());
            boolean ok = sm.restoreNow(engine, t0, rng, clock, false, runtime);
            if (!ok) {
                finishWithError(engine, runtime, "tick_zero_restore_failed");
                return 0;
            }
            clock.setSpeedMultiplier(10.0f);
            clock.setPaused(false);
            sameSessionStage = SameSessionStage.RUN_ANCHOR_REPLAY;
            return 0;
        }

        if (sameSessionStage == SameSessionStage.RUN_ANCHOR_REPLAY
                || sameSessionStage == SameSessionStage.RUN_RESTART_REPLAY) {
            return Math.max(0, targetTicks - tick);
        }

        if (sameSessionStage == SameSessionStage.WAITING_RESTART) {
            return 0;
        }

        if (sameSessionStage == SameSessionStage.REWIND_FOR_DISK_RELOAD) {
            Savestate t0 = sm.getTickZeroAnchor();
            if (t0 == null) {
                finishWithError(engine, runtime, "missing_t0_for_disk_reload");
                return 0;
            }
            boolean ok = sm.restoreNow(engine, t0, rng, clock, false, runtime);
            if (!ok) {
                finishWithError(engine, runtime, "t0_restore_for_disk_reload_failed");
                return 0;
            }
            // Intentionally corrupt seed & TasRng at T0 to simulate restarting onto a new random seed,
            // then invoke Shift+F11 (reloadMovieFromDisk) and verify header seed restoration!
            int wrongSeed = ssRecordedSeed ^ 0x5A5A5A;
            EngineBridge.setGlobalSeed(engine, wrongSeed);
            rng.seed(wrongSeed);
            boolean reloaded = mm.reloadMovieFromDisk(engine, rng);
            ssDiskReloadRestoredSeed = reloaded
                    && (mm.getMode() == MovieMode.PLAYBACK)
                    && (EngineBridge.getGlobalSeed(engine) == ssRecordedSeed);
            clock.setSpeedMultiplier(10.0f);
            clock.setPaused(false);
            sameSessionStage = SameSessionStage.RUN_DISK_RELOAD_REPLAY;
            return 0;
        }

        if (sameSessionStage == SameSessionStage.RUN_DISK_RELOAD_REPLAY) {
            return Math.max(0, saveTick - tick);
        }
        return -1;
    }

    private void afterFrameSameSession(
            Object engine,
            TasRuntime runtime,
            TickController clock,
            MovieManager mm,
            int tick) {
        TasRng rng = runtime.getTasRng();

        if (sameSessionStage == SameSessionStage.RECORD_TO_END) {
            if (tick == saveTick && ssRec600 == null) {
                ssRec600 = StateHasher.capture(engine, rng);
                TasLogger.info("MovieReplayVerifier [movie_same_session] Rec@T" + tick + ": " + ssRec600.toSummaryLine());
            }
            if (tick >= targetTicks) {
                ssRec1200 = StateHasher.capture(engine, rng);
                ssRec1200Sidecar = EngineBridge.captureSidecar(engine, rng);
                TasLogger.info("MovieReplayVerifier [movie_same_session] Rec@T" + tick + ": " + ssRec1200.toSummaryLine());
                File targetFile = (moviePath != null && !moviePath.isEmpty()) ? new File(moviePath) : null;
                File saved = mm.saveActiveMovie(targetFile);
                if (saved == null || !saved.isFile()) {
                    finishWithError(engine, runtime, "same_session_save_failed");
                    return;
                }
                sameSessionStage = SameSessionStage.REWIND_T0_ANCHOR;
            }
            return;
        }

        if (sameSessionStage == SameSessionStage.RUN_ANCHOR_REPLAY && tick >= targetTicks) {
            ssAnchor1200 = StateHasher.capture(engine, rng);
            ssAnchor1200Sidecar = EngineBridge.captureSidecar(engine, rng);
            TasLogger.info("MovieReplayVerifier [movie_same_session] T0Anchor@T" + tick + ": " + ssAnchor1200.toSummaryLine());
            sameSessionStage = SameSessionStage.WAITING_RESTART;
            clock.pauseAtExactBoundary();
            if (!EngineBridge.tryAutoLoadMap(ssMapPath)) {
                finishWithError(engine, runtime, "same_session_restart_queue_failed");
            }
            return;
        }

        if (sameSessionStage == SameSessionStage.RUN_RESTART_REPLAY && tick >= targetTicks) {
            ssRestart1200 = StateHasher.capture(engine, rng);
            ssRestart1200Sidecar = EngineBridge.captureSidecar(engine, rng);
            TasLogger.info("MovieReplayVerifier [movie_same_session] Restart@T" + tick + ": " + ssRestart1200.toSummaryLine());
            sameSessionStage = SameSessionStage.REWIND_FOR_DISK_RELOAD;
            return;
        }

        if (sameSessionStage == SameSessionStage.RUN_DISK_RELOAD_REPLAY && tick >= saveTick) {
            ssDiskReload600 = StateHasher.capture(engine, rng);
            TasLogger.info("MovieReplayVerifier [movie_same_session] DiskReload@T" + tick + ": " + ssDiskReload600.toSummaryLine());
            sameSessionStage = SameSessionStage.COMPLETED;
            completed = true;
            clock.pauseAtExactBoundary();

            String anchorSidecarDiff = (ssRec1200Sidecar != null && ssAnchor1200Sidecar != null)
                    ? ssRec1200Sidecar.diffAgainst(ssAnchor1200Sidecar)
                    : "missing_sidecar";
            String restartSidecarDiff = (ssRec1200Sidecar != null && ssRestart1200Sidecar != null)
                    ? ssRec1200Sidecar.diffAgainst(ssRestart1200Sidecar)
                    : "missing_sidecar";

            boolean anchorMatch = ssRec1200 != null && ssAnchor1200 != null
                    && ssRec1200.saveSha256.equals(ssAnchor1200.saveSha256)
                    && ssRec1200.combinedSha256.equals(ssAnchor1200.combinedSha256)
                    && anchorSidecarDiff == null;
            boolean restartMatch = ssRestartPreservedModeAndSeed
                    && ssRec1200 != null && ssRestart1200 != null
                    && ssRec1200.saveSha256.equals(ssRestart1200.saveSha256)
                    && ssRec1200.combinedSha256.equals(ssRestart1200.combinedSha256)
                    && restartSidecarDiff == null;
            boolean diskReloadMatch = ssDiskReloadRestoredSeed
                    && ssRec600 != null && ssDiskReload600 != null
                    && ssRec600.saveSha256.equals(ssDiskReload600.saveSha256)
                    && ssRec600.combinedSha256.equals(ssDiskReload600.combinedSha256);

            boolean passed = anchorMatch && restartMatch && diskReloadMatch;
            writeSameSessionReport(passed, anchorMatch, anchorSidecarDiff, restartMatch, restartSidecarDiff, diskReloadMatch, null);
            if (exitOnComplete) {
                TasLogger.info("MovieReplayVerifier [movie_same_session] exiting JVM (passed=" + passed + ").");
                System.exit(passed ? 0 : 1);
            }
        }
    }

    private void discoverPlayerUnits(Object engine) {
        builderUnitId = -1L;
        factoryUnitId = -1L;
        factoryActionId = null;
        List<UnitTracker.LiveUnitInfo> units = EngineBridge.listLiveUnits(engine);
        List<Long> combat = new ArrayList<Long>();
        combatAnchorX = 0.0f;
        combatAnchorY = 0.0f;

        for (int i = 0; i < units.size(); i++) {
            UnitTracker.LiveUnitInfo u = units.get(i);
            if (u.teamId != 0 || !u.orderable || u.cannotBeOrdered) {
                continue;
            }
            String lower = u.unitType.toLowerCase(Locale.ROOT);
            if (u.building) {
                if (factoryUnitId < 0L) {
                    List<String> actions = EngineBridge.listAvailableActionIds(engine, u.unitId);
                    if (!actions.isEmpty()) {
                        factoryUnitId = u.unitId;
                        factoryX = u.x;
                        factoryY = u.y;
                        factoryActionId = actions.get(0);
                    }
                }
            } else if (lower.contains("builder") || lower.contains("engineer")) {
                if (builderUnitId < 0L) {
                    builderUnitId = u.unitId;
                    builderSpawnX = u.x;
                    builderSpawnY = u.y;
                }
            } else {
                combat.add(Long.valueOf(u.unitId));
                if (combat.size() == 1) {
                    combatAnchorX = u.x;
                    combatAnchorY = u.y;
                }
            }
        }
        // Fallback if map has no unit named "builder"
        if (builderUnitId < 0L && !combat.isEmpty()) {
            builderUnitId = combat.get(0).longValue();
            builderSpawnX = combatAnchorX;
            builderSpawnY = combatAnchorY;
        }
        combatUnitIds = new long[combat.size()];
        for (int i = 0; i < combat.size(); i++) {
            combatUnitIds[i] = combat.get(i).longValue();
        }
        if (combatUnitIds.length == 0 && builderUnitId >= 0L) {
            combatAnchorX = builderSpawnX;
            combatAnchorY = builderSpawnY;
        }
    }

    private void stageRecordCommandsAtTick(Object engine, int tick) {
        if (tick == lastStagedTick) {
            return;
        }
        if (tick == TICK_BUILDER_MOVE && builderUnitId >= 0L) {
            lastStagedTick = tick;
            TasCommand cmd = new TasCommand(
                    tick, 0, 0, null, new long[]{builderUnitId}, null,
                    TasWaypoint.move(builderSpawnX + 120.0f, builderSpawnY + 60.0f),
                    null, null, null, -1L, null, null, null,
                    false, false, false, false, false, (short) 0, false, 0.0f, 0.0f, 0);
            if (EngineBridge.enqueuePlayerCommand(engine, cmd)) {
                syntheticCommandsStaged++;
            }
        } else if (tick == TICK_MULTI_BURST) {
            lastStagedTick = tick;
            // Simultaneous burst: command 1 = combat attackMove; command 2 = factory action or rally!
            long[] atkUnits = combatUnitIds.length > 0
                    ? combatUnitIds
                    : (builderUnitId >= 0L ? new long[]{builderUnitId} : new long[0]);
            if (atkUnits.length > 0) {
                TasCommand atk = new TasCommand(
                        tick, 0, 0, null, atkUnits, null,
                        TasWaypoint.attackMove(combatAnchorX + 180.0f, Math.max(64.0f, combatAnchorY - 80.0f)),
                        null, null, null, -1L, null, null, null,
                        false, false, false, false, false, (short) 0, false, 0.0f, 0.0f, 0);
                if (EngineBridge.enqueuePlayerCommand(engine, atk)) {
                    syntheticCommandsStaged++;
                }
            }
            if (factoryUnitId >= 0L) {
                TasCommand rally = new TasCommand(
                        tick, 1, 0, null, new long[]{factoryUnitId}, null,
                        null, null, null, null, -1L, null,
                        Float.valueOf(factoryX + 100.0f), Float.valueOf(factoryY + 100.0f),
                        false, false, false, false, false, (short) 0, false, 0.0f, 0.0f, 0);
                if (EngineBridge.enqueuePlayerCommand(engine, rally)) {
                    syntheticCommandsStaged++;
                }
                if (factoryActionId != null) {
                    TasCommand prod = new TasCommand(
                            tick, 2, 0, null, new long[]{factoryUnitId}, null,
                            null, factoryActionId, null, null, -1L, null, null, null,
                            false, false, false, false, false, (short) 0, false, 0.0f, 0.0f, 0);
                    if (EngineBridge.enqueuePlayerCommand(engine, prod)) {
                        syntheticCommandsStaged++;
                    }
                }
            }
        } else if (tick == TICK_QUEUE_AND_MODE) {
            lastStagedTick = tick;
            if (builderUnitId >= 0L) {
                TasCommand patrol = new TasCommand(
                        tick, 0, 0, null, new long[]{builderUnitId}, null,
                        TasWaypoint.patrol(builderSpawnX + 200.0f, builderSpawnY + 120.0f),
                        null, null, null, -1L, null, null, null,
                        false, true, false, false, false, (short) 0, false, 0.0f, 0.0f, 0);
                if (EngineBridge.enqueuePlayerCommand(engine, patrol)) {
                    syntheticCommandsStaged++;
                }
            }
            if (combatUnitIds.length > 0) {
                TasCommand stance = new TasCommand(
                        tick, 1, 0, null, combatUnitIds, null,
                        null, null, null, null, -1L, "aggressive", null, null,
                        false, false, false, false, false, (short) 0, false, 0.0f, 0.0f, 0);
                if (EngineBridge.enqueuePlayerCommand(engine, stance)) {
                    syntheticCommandsStaged++;
                }
            }
        } else if (tick == TICK_STOP_AND_REDIRECT && builderUnitId >= 0L) {
            lastStagedTick = tick;
            TasCommand stopAndMove = new TasCommand(
                    tick, 0, 0, null, new long[]{builderUnitId}, null,
                    TasWaypoint.move(builderSpawnX + 60.0f, Math.max(64.0f, builderSpawnY - 100.0f)),
                    null, null, null, -1L, null, null, null,
                    true, false, false, false, false, (short) 0, false, 0.0f, 0.0f, 0);
            if (EngineBridge.enqueuePlayerCommand(engine, stopAndMove)) {
                syntheticCommandsStaged++;
            }
        } else if (tick == TICK_POST_SAVE_ORDER) {
            lastStagedTick = tick;
            long[] targets = combatUnitIds.length > 0
                    ? combatUnitIds
                    : (builderUnitId >= 0L ? new long[]{builderUnitId} : new long[0]);
            if (targets.length > 0) {
                TasCommand postSave = new TasCommand(
                        tick, 0, 0, null, targets, null,
                        TasWaypoint.attackMove(combatAnchorX + 260.0f, combatAnchorY + 40.0f),
                        null, null, null, -1L, null, null, null,
                        false, false, false, false, false, (short) 0, false, 0.0f, 0.0f, 0);
                if (EngineBridge.enqueuePlayerCommand(engine, postSave)) {
                    syntheticCommandsStaged++;
                }
            }
        }
    }

    private int nextStopTickForRecord(int tick) {
        int next = targetTicks;
        int[] stops = new int[]{
                TICK_BUILDER_MOVE, TICK_MULTI_BURST, TICK_QUEUE_AND_MODE,
                TICK_STOP_AND_REDIRECT, TICK_POST_SAVE_ORDER
        };
        for (int i = 0; i < stops.length; i++) {
            if (stops[i] > tick && stops[i] < next) {
                next = stops[i];
            }
        }
        int nextCp = ((tick / checkpointInterval) + 1) * checkpointInterval;
        if (nextCp > tick && nextCp < next) {
            next = nextCp;
        }
        return next;
    }

    private int nextStopTickForPlayback(int tick) {
        int next = targetTicks;
        if (TICK_STRAY_BLOCK_TEST > tick && TICK_STRAY_BLOCK_TEST < next) {
            next = TICK_STRAY_BLOCK_TEST;
        }
        int nextCp = ((tick / checkpointInterval) + 1) * checkpointInterval;
        if (nextCp > tick && nextCp < next) {
            next = nextCp;
        }
        return next;
    }

    private void finishWithError(Object engine, TasRuntime runtime, String reason) {
        completed = true;
        runtime.getTickController().pauseAtExactBoundary();
        if ("movie_branch".equals(mode)) {
            writeBranchReport(false, false, false, false, reason, false, false, -1, 0, reason);
        } else if ("movie_same_session".equals(mode)) {
            writeSameSessionReport(false, false, reason, false, reason, false, reason);
        } else {
            writeRecordOrPlaybackReport(engine, runtime.getMovieManager(), false, reason);
        }
        if (exitOnComplete) {
            System.exit(1);
        }
    }

    private void writeRecordOrPlaybackReport(Object engine, MovieManager mm, boolean passed, String error) {
        if (outputPath == null || outputPath.trim().isEmpty()) {
            return;
        }
        File out = new File(outputPath);
        File parent = out.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
            TasLogger.warn("Failed to create report directory: " + parent.getAbsolutePath());
        }
        try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(out, false), StandardCharsets.UTF_8))) {
            w.write("mode=" + mode);
            w.newLine();
            w.write("passed=" + passed);
            w.newLine();
            w.write("map=" + EngineBridge.getMapPath(engine));
            w.newLine();
            w.write("seed=" + EngineBridge.getGlobalSeed(engine));
            w.newLine();
            w.write("targetTicks=" + targetTicks);
            w.newLine();
            w.write("syntheticCommandsStaged=" + syntheticCommandsStaged);
            w.newLine();
            w.write("commandsRecorded=" + mm.getCommandsRecorded());
            w.newLine();
            w.write("commandsPlayed=" + mm.getCommandsPlayed());
            w.newLine();
            w.write("movieCommandCount=" + mm.getMovieCommandCount());
            w.newLine();
            w.write("blockedPlayerCommands=" + mm.getBlockedPlayerCommands());
            w.newLine();
            w.write("unitShiftWarnings=" + mm.getUnitShiftWarnings());
            w.newLine();
            w.write("embeddedCheckpointsMatched=" + allEmbeddedCheckpointsMatched);
            w.newLine();
            w.write("checkpointMismatch=" + checkpointMismatchDetail);
            w.newLine();
            if (mm.getActiveMovie() != null) {
                w.write("rerecordCount=" + mm.getRerecordCount());
                w.newLine();
                w.write("registeredUnits=" + mm.getActiveMovie().getAllUnitMetadata().size());
                w.newLine();
                w.write("mapHash=" + mm.getActiveMovie().getHeader().getMapHash());
                w.newLine();
            }
            for (Map.Entry<Integer, StateHasher.Snapshot> cp : checkpoints.entrySet()) {
                int t = cp.getKey().intValue();
                StateHasher.Snapshot s = cp.getValue();
                w.write("cp" + t + "SaveSha256=" + s.saveSha256);
                w.newLine();
                w.write("cp" + t + "CombinedSha256=" + s.combinedSha256);
                w.newLine();
                w.write("cp" + t + "ReplayChecksum=" + s.replayChecksum);
                w.newLine();
                w.write("cp" + t + "RngCalls=" + s.rngCalls);
                w.newLine();
            }
            if (error != null) {
                w.write("error=" + error);
                w.newLine();
            }
        } catch (IOException e) {
            TasLogger.error("Failed to write MovieReplayVerifier report to " + outputPath, e);
        }
    }

    private void writeBranchReport(
            boolean passed,
            boolean h1h2SaveMatch,
            boolean h1h2CombinedMatch,
            boolean h1h2SidecarMatch,
            String sidecarDiff,
            boolean h3DivergedFromH1,
            boolean branchedRoundTripOk,
            int branchedRerecords,
            int branchedTick650Cmds,
            String error) {
        if (outputPath == null || outputPath.trim().isEmpty()) {
            return;
        }
        File out = new File(outputPath);
        File parent = out.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
            TasLogger.warn("Failed to create report directory: " + parent.getAbsolutePath());
        }
        try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(out, false), StandardCharsets.UTF_8))) {
            w.write("mode=movie_branch");
            w.newLine();
            w.write("passed=" + passed);
            w.newLine();
            w.write("saveTick=" + saveTick);
            w.newLine();
            w.write("targetTicks=" + targetTicks);
            w.newLine();
            w.write("playbackReloadPreservedMovie=" + playbackReloadPreservedMovie);
            w.newLine();
            w.write("rwReloadTruncatedAndIncremented=" + rwReloadTruncatedAndIncremented);
            w.newLine();
            w.write("h1h2SaveMatch=" + h1h2SaveMatch);
            w.newLine();
            w.write("h1h2CombinedMatch=" + h1h2CombinedMatch);
            w.newLine();
            w.write("h1h2SidecarMatch=" + h1h2SidecarMatch);
            w.newLine();
            w.write("h0SaveMatch=" + (h0Before != null && h0After != null && h0Before.saveSha256.equals(h0After.saveSha256)));
            w.newLine();
            w.write("h0SidecarDiff=" + (h0SidecarDiff == null ? "NONE" : h0SidecarDiff));
            w.newLine();
            w.write("sidecarDiff=" + (sidecarDiff == null ? "NONE" : sidecarDiff));
            w.newLine();
            w.write("h3DivergedFromH1=" + h3DivergedFromH1);
            w.newLine();
            w.write("branchedRoundTripOk=" + branchedRoundTripOk);
            w.newLine();
            w.write("branchedRerecords=" + branchedRerecords);
            w.newLine();
            w.write("branchedTick650Cmds=" + branchedTick650Cmds);
            w.newLine();
            if (h1 != null) {
                w.write("h1CombinedSha256=" + h1.combinedSha256);
                w.newLine();
                w.write("h1SaveSha256=" + h1.saveSha256);
                w.newLine();
            }
            if (h2 != null) {
                w.write("h2CombinedSha256=" + h2.combinedSha256);
                w.newLine();
                w.write("h2SaveSha256=" + h2.saveSha256);
                w.newLine();
            }
            if (h3 != null) {
                w.write("h3CombinedSha256=" + h3.combinedSha256);
                w.newLine();
            }
            if (error != null) {
                w.write("error=" + error);
                w.newLine();
            }
        } catch (IOException e) {
            TasLogger.error("Failed to write MovieReplayVerifier branch report to " + outputPath, e);
        }
    }

    private void writeSameSessionReport(
            boolean passed,
            boolean anchorMatch,
            String anchorSidecarDiff,
            boolean restartMatch,
            String restartSidecarDiff,
            boolean diskReloadMatch,
            String error) {
        if (outputPath == null || outputPath.trim().isEmpty()) {
            return;
        }
        File out = new File(outputPath);
        File parent = out.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
            TasLogger.warn("Failed to create report directory: " + parent.getAbsolutePath());
        }
        try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(out, false), StandardCharsets.UTF_8))) {
            w.write("mode=movie_same_session");
            w.newLine();
            w.write("passed=" + passed);
            w.newLine();
            w.write("recordedSeed=" + ssRecordedSeed);
            w.newLine();
            w.write("anchorMatch=" + anchorMatch);
            w.newLine();
            w.write("anchorSidecarDiff=" + (anchorSidecarDiff == null ? "NONE" : anchorSidecarDiff));
            w.newLine();
            w.write("restartPreservedModeAndSeed=" + ssRestartPreservedModeAndSeed);
            w.newLine();
            w.write("restartMatch=" + restartMatch);
            w.newLine();
            w.write("restartSidecarDiff=" + (restartSidecarDiff == null ? "NONE" : restartSidecarDiff));
            w.newLine();
            w.write("diskReloadRestoredSeed=" + ssDiskReloadRestoredSeed);
            w.newLine();
            w.write("diskReloadMatch=" + diskReloadMatch);
            w.newLine();
            if (ssRec1200 != null) {
                w.write("rec1200CombinedSha256=" + ssRec1200.combinedSha256);
                w.newLine();
            }
            if (ssAnchor1200 != null) {
                w.write("anchor1200CombinedSha256=" + ssAnchor1200.combinedSha256);
                w.newLine();
            }
            if (ssRestart1200 != null) {
                w.write("restart1200CombinedSha256=" + ssRestart1200.combinedSha256);
                w.newLine();
            }
            if (error != null) {
                w.write("error=" + error);
                w.newLine();
            }
        } catch (IOException e) {
            TasLogger.error("Failed to write MovieReplayVerifier same-session report to " + outputPath, e);
        }
    }

    private void writePlainTextDump(Object engine, String suffix) {
        writePlainTextString(EngineBridge.capturePlainTextSave(engine), suffix);
    }

    private void writePlainTextString(String dump, String suffix) {
        if (outputPath == null || outputPath.trim().isEmpty() || dump == null || dump.isEmpty()) {
            return;
        }
        File out = new File(outputPath + suffix);
        File parent = out.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
            TasLogger.warn("Failed to create report directory: " + parent.getAbsolutePath());
        }
        try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(out, false), StandardCharsets.UTF_8))) {
            w.write(dump);
        } catch (IOException e) {
            TasLogger.error("Failed to write plain-text dump to " + out.getAbsolutePath(), e);
        }
    }
}
