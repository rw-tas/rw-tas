package rwtas.movie;

import rwtas.bridge.EngineBridge;
import rwtas.core.TasLogger;
import rwtas.core.TasRuntime;
import rwtas.core.TickController;
import rwtas.determinism.StateHasher;
import rwtas.savestate.Savestate;
import rwtas.savestate.SavestateManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Phase 8 Symbolic Unit ID Shift Repair &amp; Movie Linter ({@code movie.verify} / {@code movie.remap}).
 *
 * <p>Coordinates live Turbo dry-run replay from Tick 0, delegating intent analysis to
 * {@link LintIntentAnalyzer}, per-tick command/ID remap resolution to {@link LintRemapResolver},
 * and report/checkpoint formatting to {@link LintReportBuilder}.</p>
 */
public final class MovieLinter {

    public static final int DEFAULT_CHECKPOINT_INTERVAL = 600;

    /** Single diagnostic finding produced by a lint/verify pass. */
    public static final class LintIssue {
        public final int tick;
        public final int seq;
        public final String severity;
        public final String category;
        public final String field;
        public final long unitId;
        public final String expectedTag;
        public final String expectedType;
        public final String actualType;
        public final long proposedUnitId;
        public final String proposedTag;
        public final String matchReason;
        public final String detail;

        public LintIssue(
                int tick,
                int seq,
                String severity,
                String category,
                String field,
                long unitId,
                String expectedTag,
                String expectedType,
                String actualType,
                long proposedUnitId,
                String proposedTag,
                String matchReason,
                String detail) {
            this.tick = tick;
            this.seq = seq;
            this.severity = severity;
            this.category = category;
            this.field = field;
            this.unitId = unitId;
            this.expectedTag = expectedTag;
            this.expectedType = expectedType;
            this.actualType = actualType;
            this.proposedUnitId = proposedUnitId;
            this.proposedTag = proposedTag;
            this.matchReason = matchReason;
            this.detail = detail;
        }

        public boolean hasProposal() {
            return proposedUnitId >= 0L && proposedUnitId != unitId;
        }

        public Map<String, Object> toMap() {
            return LintReportBuilder.issueToMap(this);
        }
    }

    /** Verification result for an existing or newly computed SHA-256 checkpoint. */
    public static final class CheckpointCheck {
        public final int tick;
        public final String expectedSha256;
        public final String actualSha256;
        public final boolean matched;

        public CheckpointCheck(int tick, String expectedSha256, String actualSha256, boolean matched) {
            this.tick = tick;
            this.expectedSha256 = expectedSha256;
            this.actualSha256 = actualSha256;
            this.matched = matched;
        }

        public Map<String, Object> toMap() {
            return LintReportBuilder.checkpointToMap(this);
        }
    }

    /** Synchronous result returned when starting a lint/verify/remap pass. */
    public static final class StartResult {
        public final boolean ok;
        public final boolean completedImmediately;
        public final int endTick;
        public final boolean apply;
        public final String error;

        public StartResult(boolean ok, boolean completedImmediately, int endTick, boolean apply, String error) {
            this.ok = ok;
            this.completedImmediately = completedImmediately;
            this.endTick = endTick;
            this.apply = apply;
            this.error = error;
        }
    }

    /** Result returned when applying a completed lint report to the active movie. */
    public static final class ApplyResult {
        public final boolean ok;
        public final int remappedCommands;
        public final int checkpointsWritten;
        public final int earliestEditedTick;
        public final int greenzoneInvalidated;
        public final int commandCount;
        public final String error;

        public ApplyResult(
                boolean ok,
                int remappedCommands,
                int checkpointsWritten,
                int earliestEditedTick,
                int greenzoneInvalidated,
                int commandCount,
                String error) {
            this.ok = ok;
            this.remappedCommands = remappedCommands;
            this.checkpointsWritten = checkpointsWritten;
            this.earliestEditedTick = earliestEditedTick;
            this.greenzoneInvalidated = greenzoneInvalidated;
            this.commandCount = commandCount;
            this.error = error;
        }
    }

    /** Inferred command-intent profile for a unit ID across the movie (for untagged .replay remapping). */
    public static final class UnitIntentProfile {
        public boolean mustBeBuilding;
        public boolean mustBeMobile;
        public int firstCommandTick = Integer.MAX_VALUE;
        public final Set<String> actionIds = new HashSet<String>();
        public final Set<Long> coSelectedIds = new HashSet<Long>();
    }

    /** Per-pass stateful context for untagged replay-import remapping and sticky ID resolution. */
    public static final class LintSessionState {
        public final Map<Long, UnitIntentProfile> profiles = new HashMap<Long, UnitIntentProfile>();
        public final Set<Long> t0UnitIds = new HashSet<Long>();
        public final Set<Long> allMovieUnitIds = new HashSet<Long>();
        public final Set<Long> directlyMatchedOriginalIds = new HashSet<Long>();
        public final Map<Long, Long> stickyIdMap = new HashMap<Long, Long>();
        public final Set<Long> claimedRemapTargets = new HashSet<Long>();
        public final Map<Long, Long> enemyStickyIdMap = new HashMap<Long, Long>();
        public final Set<Long> enemyClaimedRemapTargets = new HashSet<Long>();
        public final Map<String, Set<String>> supportedActionsByUnitType = new HashMap<String, Set<String>>();
        public long maxT0UnitId;
        public long runningIdOffset;
        public boolean hasRunningOffset;

        public static LintSessionState fromMovieAndT0Units(
                TasMovie movie, List<UnitTracker.LiveUnitInfo> t0Units) {
            return LintIntentAnalyzer.buildSessionState(movie, t0Units);
        }
    }

    /** Immutable snapshot of a completed (or cancelled) lint pass. */
    public static final class LintReport {
        public final boolean completed;
        public final boolean cancelled;
        public final boolean autoApplied;
        public final int endTick;
        public final int commandsChecked;
        public final int remappedCommandCount;
        public final int tagsBackfilledCount;
        public final long elapsedMs;
        public final List<LintIssue> issues;
        public final List<CheckpointCheck> checkpoints;
        public final List<TasCommand> proposedCommands;
        public final Map<Integer, String> computedCheckpoints;
        public final List<UnitMetadata> discoveredUnits;
        public volatile boolean applied;

        public LintReport(
                boolean completed,
                boolean cancelled,
                boolean autoApplied,
                int endTick,
                int commandsChecked,
                int remappedCommandCount,
                int tagsBackfilledCount,
                long elapsedMs,
                List<LintIssue> issues,
                List<CheckpointCheck> checkpoints,
                List<TasCommand> proposedCommands,
                Map<Integer, String> computedCheckpoints,
                List<UnitMetadata> discoveredUnits) {
            this.completed = completed;
            this.cancelled = cancelled;
            this.autoApplied = autoApplied;
            this.endTick = endTick;
            this.commandsChecked = commandsChecked;
            this.remappedCommandCount = remappedCommandCount;
            this.tagsBackfilledCount = tagsBackfilledCount;
            this.elapsedMs = elapsedMs;
            this.issues = Collections.unmodifiableList(new ArrayList<LintIssue>(issues));
            this.checkpoints = Collections.unmodifiableList(new ArrayList<CheckpointCheck>(checkpoints));
            this.proposedCommands = Collections.unmodifiableList(new ArrayList<TasCommand>(proposedCommands));
            this.computedCheckpoints = Collections.unmodifiableMap(new TreeMap<Integer, String>(computedCheckpoints));
            this.discoveredUnits = Collections.unmodifiableList(new ArrayList<UnitMetadata>(discoveredUnits));
            this.applied = autoApplied;
        }

        public int getRemappableIssueCount() {
            return LintReportBuilder.countProposals(issues);
        }

        public int getCheckpointMismatchCount() {
            int n = 0;
            for (int i = 0; i < checkpoints.size(); i++) {
                CheckpointCheck cp = checkpoints.get(i);
                if (cp.expectedSha256 != null && !cp.matched) {
                    n++;
                }
            }
            return n;
        }
    }

    private volatile boolean active;
    private volatile int currentTick;
    private volatile int endTick;
    private boolean applyOnComplete;
    private boolean verifyCheckpoints;
    private boolean writeCheckpoints;
    private boolean incrementRerecordOnApply;
    private int checkpointInterval;
    private long startNanos;

    private boolean prevTurbo;
    private boolean prevPauseAtMovieEnd;
    private MovieMode prevMovieMode;
    private boolean restoredMovieModePending;

    private int commandsChecked;
    private int remappedCommandCount;
    private int tagsBackfilledCount;
    private LintSessionState sessionState;
    private final Set<Long> seenUnitIds = new HashSet<Long>();
    private final List<LintIssue> activeIssues = new ArrayList<LintIssue>();
    private final List<CheckpointCheck> activeCheckpoints = new ArrayList<CheckpointCheck>();
    private final Map<Integer, String> activeComputedCheckpoints = new TreeMap<Integer, String>();
    private final Map<Integer, String> existingCheckpoints = new TreeMap<Integer, String>();
    private final Map<String, TasCommand> remappedByTickSeq = new HashMap<String, TasCommand>();

    private volatile LintReport lastReport;

    public boolean isActive() {
        return active;
    }

    public int getCurrentTick() {
        return currentTick;
    }

    public int getEndTick() {
        return endTick;
    }

    public LintReport getLastReport() {
        return lastReport;
    }

    public synchronized void resetForNewLevel() {
        active = false;
        currentTick = 0;
        endTick = 0;
        restoredMovieModePending = false;
        tagsBackfilledCount = 0;
        sessionState = null;
        seenUnitIds.clear();
        activeIssues.clear();
        activeCheckpoints.clear();
        activeComputedCheckpoints.clear();
        existingCheckpoints.clear();
        remappedByTickSeq.clear();
        lastReport = null;
    }

    /**
     * Starts a Phase 8 movie lint/verify/remap pass from Tick 0 in Turbo.
     *
     * @param apply               when {@code false} (default dry-run), produces a report without mutating the movie
     * @param verifyCheckpoints   when {@code true}, verifies any existing SHA-256 checkpoints stored in the movie
     * @param checkpointInterval  interval in ticks to capture fresh SHA-256 checkpoints ({@code 0} to disable)
     * @param writeCheckpoints    when applying, whether to write freshly captured checkpoints back to the movie
     * @param incrementRerecord   when applying, whether to increment the movie's rerecord counter
     * @param requestedEndTick    explicit end tick ({@code <= 0} auto-computes from movie totalTicks / lastCommandTick)
     */
    public synchronized StartResult start(
            Object engine,
            TasRuntime runtime,
            boolean apply,
            boolean verifyCheckpoints,
            int checkpointInterval,
            boolean writeCheckpoints,
            boolean incrementRerecord,
            int requestedEndTick) {
        if (engine == null || runtime == null) {
            return new StartResult(false, false, 0, apply, "Not in a TAS-eligible match");
        }
        MovieManager mm = runtime.getMovieManager();
        TasMovie movie = mm.getActiveMovie();
        if (movie == null) {
            return new StartResult(false, false, 0, apply, "No active .rwtas movie loaded");
        }
        if (active) {
            return new StartResult(false, false, endTick, apply, "Movie lint pass already in progress");
        }

        int computedEnd = requestedEndTick > 0
                ? requestedEndTick
                : Math.max(movie.getHeader().getTotalTicks(), movie.getLastCommandTick() + 1);
        if (computedEnd < 0) {
            computedEnd = 0;
        }

        runtime.getSeekController().cancel(runtime, "movie_lint");

        SavestateManager sm = runtime.getSavestateManager();
        TickController clock = runtime.getTickController();
        if (EngineBridge.getTick(engine) != 0) {
            Savestate anchor = sm.getTickZeroAnchor();
            if (anchor == null) {
                anchor = sm.getGreenzone().getExact(0);
            }
            if (anchor == null) {
                return new StartResult(false, false, computedEnd, apply,
                        "No Tick-0 anchor available; restart map before running movie.verify");
            }
            boolean loaded = sm.restoreNow(engine, anchor, runtime.getTasRng(), clock, true, runtime, true);
            if (!loaded) {
                return new StartResult(false, false, computedEnd, apply, "Failed to rewind to Tick-0 anchor");
            }
        }
        EngineBridge.clearModalOpen(engine);

        initializePassState(movie, apply, verifyCheckpoints, checkpointInterval,
                writeCheckpoints, incrementRerecord, computedEnd);

        List<UnitTracker.LiveUnitInfo> t0Units = EngineBridge.listLiveUnits(engine);
        mm.getUnitTracker().scan(t0Units, 0);
        recordSeenUnits(t0Units);
        this.sessionState = LintSessionState.fromMovieAndT0Units(movie, t0Units);
        EngineBridge.captureSupportedActionsByUnitType(engine, this.sessionState.supportedActionsByUnitType);

        if (this.verifyCheckpoints && this.existingCheckpoints.containsKey(Integer.valueOf(0))) {
            evaluateCheckpointAtTick(engine, runtime, 0);
        }

        if (computedEnd == 0) {
            finishPass(engine, runtime, false);
            return new StartResult(true, true, 0, apply, null);
        }

        prevTurbo = clock.isTurbo();
        prevPauseAtMovieEnd = mm.isPauseAtMovieEnd();
        prevMovieMode = mm.getMode();
        if (prevMovieMode != MovieMode.PLAYBACK) {
            mm.setModeForSeek(MovieMode.PLAYBACK);
            restoredMovieModePending = true;
        } else {
            restoredMovieModePending = false;
        }
        mm.setPauseAtMovieEnd(false);

        this.active = true;
        clock.setTurbo(true);
        clock.setPaused(false);
        runtime.setStatusToast((apply ? "REMAPPING" : "VERIFYING") + " MOVIE (0 -> T" + computedEnd + ")...");
        TasLogger.info("MovieLinter started: 0 -> T" + computedEnd
                + " apply=" + apply
                + " verifyCheckpoints=" + verifyCheckpoints
                + " cpInterval=" + this.checkpointInterval);
        return new StartResult(true, false, computedEnd, apply, null);
    }

    private void initializePassState(
            TasMovie movie,
            boolean apply,
            boolean verifyCps,
            int cpInterval,
            boolean writeCps,
            boolean incRerecord,
            int computedEnd) {
        this.applyOnComplete = apply;
        this.verifyCheckpoints = verifyCps;
        this.checkpointInterval = Math.max(0, cpInterval);
        this.writeCheckpoints = writeCps;
        this.incrementRerecordOnApply = incRerecord;
        this.endTick = computedEnd;
        this.currentTick = 0;
        this.startNanos = System.nanoTime();
        this.commandsChecked = 0;
        this.remappedCommandCount = 0;
        this.tagsBackfilledCount = 0;
        this.seenUnitIds.clear();
        this.activeIssues.clear();
        this.activeCheckpoints.clear();
        this.activeComputedCheckpoints.clear();
        this.existingCheckpoints.clear();
        this.existingCheckpoints.putAll(movie.getCheckpoints());
        this.remappedByTickSeq.clear();
    }

    /** Caps per-frame ticks while linting so Turbo never overshoots {@code endTick}. */
    public synchronized int beforeFrame(Object engine, TasRuntime runtime) {
        if (!active || engine == null || runtime == null) {
            return -1;
        }
        if (EngineBridge.isModalOpen(engine)) {
            EngineBridge.clearModalOpen(engine);
        }
        int tick = EngineBridge.getTick(engine);
        this.currentTick = tick;
        if (tick >= endTick) {
            finishPass(engine, runtime, false);
            return 0;
        }
        return endTick - tick;
    }

    /**
     * Hook 2 callback invoked right before {@link MovieManager#onBeforeCommandDispatch} on tick {@code T}.
     * Inspects all movie commands scheduled for tick {@code T} against live units.
     */
    public synchronized void onBeforeCommandDispatch(Object engine, TasRuntime runtime) {
        if (!active || engine == null || runtime == null) {
            return;
        }
        MovieManager mm = runtime.getMovieManager();
        TasMovie movie = mm.getActiveMovie();
        if (movie == null) {
            return;
        }
        int tick = EngineBridge.getTick(engine);
        this.currentTick = tick;
        List<TasCommand> scripted = movie.getCommandsAtTick(tick);
        if (scripted.isEmpty()) {
            return;
        }
        List<UnitTracker.LiveUnitInfo> liveUnits = EngineBridge.listLiveUnits(engine);
        mm.getUnitTracker().scan(liveUnits, tick);
        recordSeenUnits(liveUnits);
        if (this.sessionState != null) {
            EngineBridge.captureSupportedActionsByUnitType(engine, this.sessionState.supportedActionsByUnitType);
        }

        List<TasCommand> remappedOut = new ArrayList<TasCommand>(scripted.size());
        int changed = lintCommandsAtTick(
                tick,
                scripted,
                movie,
                mm.getUnitTracker(),
                liveUnits,
                seenUnitIds,
                activeIssues,
                remappedOut,
                this.sessionState);
        commandsChecked += scripted.size();
        remappedCommandCount += changed;
        for (int i = 0; i < scripted.size(); i++) {
            TasCommand orig = scripted.get(i);
            TasCommand prop = remappedOut.get(i);
            if (!orig.equals(prop)) {
                remappedByTickSeq.put(tick + ":" + orig.seq, prop);
                if (orig.unitTags == null && prop.unitTags != null) {
                    tagsBackfilledCount++;
                }
            }
        }
        if (changed > 0) {
            mm.setLintTickOverrides(tick, remappedOut);
        } else {
            mm.clearLintTickOverrides();
        }
    }

    /** Called immediately after each simulation tick completes during a lint pass. */
    public synchronized void onAfterSimTick(Object engine, TasRuntime runtime) {
        if (!active || engine == null || runtime == null) {
            return;
        }
        int tick = EngineBridge.getTick(engine);
        this.currentTick = tick;
        List<UnitTracker.LiveUnitInfo> liveUnits = EngineBridge.listLiveUnits(engine);
        recordSeenUnits(liveUnits);

        boolean needVerify = verifyCheckpoints && existingCheckpoints.containsKey(Integer.valueOf(tick));
        boolean needPeriodic = checkpointInterval > 0 && tick > 0
                && ((tick % checkpointInterval) == 0 || tick == endTick);
        if (needVerify || needPeriodic) {
            evaluateCheckpointAtTick(engine, runtime, tick);
        }

        if (tick >= endTick) {
            finishPass(engine, runtime, false);
        }
    }

    public synchronized void afterFrame(Object engine, TasRuntime runtime) {
        if (!active || engine == null || runtime == null) {
            return;
        }
        int tick = EngineBridge.getTick(engine);
        this.currentTick = tick;
        if (tick >= endTick) {
            finishPass(engine, runtime, false);
        }
    }

    public synchronized boolean cancel(TasRuntime runtime, String reason) {
        if (!active) {
            return false;
        }
        finishPass(null, runtime, true);
        if (runtime != null && reason != null && !reason.isEmpty()) {
            runtime.setStatusToast("LINT CANCELLED (" + reason + ")");
        }
        TasLogger.info("MovieLinter cancelled (" + reason + ").");
        return true;
    }

    /**
     * Applies the most recently completed dry-run {@link LintReport} to the active movie,
     * replacing commands via Phase 10A {@link TasMovie#replaceAllCommandsAndDiff} so valid
     * Greenzone snapshots before the earliest remapped tick are preserved.
     */
    public synchronized ApplyResult applyLastReport(
            Object engine,
            TasRuntime runtime,
            boolean applyRemaps,
            boolean writeCheckpoints,
            boolean incrementRerecord) {
        if (active) {
            return new ApplyResult(false, 0, 0, -1, 0, 0, "Cannot apply while a lint pass is still running");
        }
        LintReport report = this.lastReport;
        if (report == null || !report.completed || report.cancelled) {
            return new ApplyResult(false, 0, 0, -1, 0, 0, "No completed dry-run lint report available");
        }
        MovieManager mm = runtime.getMovieManager();
        TasMovie movie = mm.getActiveMovie();
        if (movie == null) {
            return new ApplyResult(false, 0, 0, -1, 0, 0, "No active .rwtas movie loaded");
        }

        int earliestDiff = -1;
        int invalidated = 0;
        int remapped = 0;
        if (applyRemaps && (report.remappedCommandCount > 0 || report.tagsBackfilledCount > 0)) {
            int diffTick = movie.replaceAllCommandsAndDiff(report.proposedCommands);
            if (report.remappedCommandCount > 0) {
                int remapTick = findEarliestRemapTick(report.issues);
                earliestDiff = remapTick >= 0 ? remapTick : diffTick;
                remapped = report.remappedCommandCount;
                if (earliestDiff >= 0) {
                    invalidated = runtime.getSavestateManager().getGreenzone().truncateAfter(Math.max(0, earliestDiff));
                }
                if (incrementRerecord) {
                    movie.incrementRerecordCount();
                }
            }
        }
        for (int i = 0; i < report.discoveredUnits.size(); i++) {
            movie.registerUnit(report.discoveredUnits.get(i));
        }
        int cpWritten = 0;
        if (writeCheckpoints && !report.computedCheckpoints.isEmpty()) {
            cpWritten = mergeAppliedCheckpoints(movie, report.computedCheckpoints, remapped, earliestDiff);
        }
        report.applied = true;
        runtime.setStatusToast(String.format(
                Locale.ROOT,
                "APPLIED LINT: %d remapped, %d cp(s), -%d GZ",
                Integer.valueOf(remapped),
                Integer.valueOf(cpWritten),
                Integer.valueOf(invalidated)));
        TasLogger.info("Applied lint report: remapped=" + remapped
                + " checkpointsWritten=" + cpWritten
                + " earliestEditedTick=" + earliestDiff
                + " greenzoneInvalidated=" + invalidated);
        return new ApplyResult(
                true,
                remapped,
                cpWritten,
                earliestDiff,
                invalidated,
                movie.getTotalCommandCount(),
                null);
    }

    static int findEarliestRemapTick(List<LintIssue> issues) {
        return LintReportBuilder.findEarliestRemapTick(issues);
    }

    static int mergeAppliedCheckpoints(
            TasMovie movie,
            Map<Integer, String> computedCheckpoints,
            int remappedCommands,
            int earliestEditedTick) {
        return LintReportBuilder.mergeAppliedCheckpoints(movie, computedCheckpoints, remappedCommands, earliestEditedTick);
    }

    /** Builds a compact status summary map for {@code state.get} telemetry. */
    public synchronized Map<String, Object> buildStatusSummary() {
        return LintReportBuilder.buildStatusSummary(
                active, currentTick, endTick, applyOnComplete, activeIssues, lastReport);
    }

    /** Builds the full structured diagnostic report map for {@code movie.lintReport}. */
    public synchronized Map<String, Object> buildReportMap(boolean includeProposedCommands) {
        return LintReportBuilder.buildReportMap(
                active, currentTick, endTick, commandsChecked, remappedCommandCount, startNanos,
                activeIssues, activeCheckpoints, lastReport, includeProposedCommands);
    }

    /**
     * Inspects all commands scheduled at {@code tick} against {@code liveUnits} and {@code movie}
     * unit metadata, appending structured {@link LintIssue}s to {@code outIssues} and emitting
     * proposed (possibly remapped) {@link TasCommand}s to {@code outProposedCommands}.
     *
     * @return number of commands that have at least one proposed remap
     */
    public static int lintCommandsAtTick(
            int tick,
            List<TasCommand> commandsAtTick,
            TasMovie movie,
            UnitTracker tracker,
            List<UnitTracker.LiveUnitInfo> liveUnits,
            Set<Long> seenUnitIds,
            List<LintIssue> outIssues,
            List<TasCommand> outProposedCommands) {
        return LintRemapResolver.lintCommandsAtTick(
                tick, commandsAtTick, movie, tracker, liveUnits, seenUnitIds, outIssues, outProposedCommands, null);
    }

    public static int lintCommandsAtTick(
            int tick,
            List<TasCommand> commandsAtTick,
            TasMovie movie,
            UnitTracker tracker,
            List<UnitTracker.LiveUnitInfo> liveUnits,
            Set<Long> seenUnitIds,
            List<LintIssue> outIssues,
            List<TasCommand> outProposedCommands,
            LintSessionState session) {
        return LintRemapResolver.lintCommandsAtTick(
                tick, commandsAtTick, movie, tracker, liveUnits, seenUnitIds, outIssues, outProposedCommands, session);
    }

    private void recordSeenUnits(List<UnitTracker.LiveUnitInfo> liveUnits) {
        if (liveUnits == null) {
            return;
        }
        for (int i = 0; i < liveUnits.size(); i++) {
            UnitTracker.LiveUnitInfo u = liveUnits.get(i);
            if (u != null) {
                seenUnitIds.add(Long.valueOf(u.unitId));
            }
        }
    }

    private void evaluateCheckpointAtTick(Object engine, TasRuntime runtime, int tick) {
        StateHasher.Snapshot snap = StateHasher.capture(engine, runtime.getTasRng());
        String actual = snap.combinedSha256;
        activeComputedCheckpoints.put(Integer.valueOf(tick), actual);
        String expected = existingCheckpoints.get(Integer.valueOf(tick));
        boolean matched = expected == null || expected.equals(actual);
        activeCheckpoints.add(new CheckpointCheck(tick, expected, actual, matched));
        if (expected != null && !matched) {
            activeIssues.add(new LintIssue(
                    tick,
                    0,
                    "error",
                    "CHECKPOINT_MISMATCH",
                    "checkpoint",
                    -1L,
                    null,
                    null,
                    null,
                    -1L,
                    null,
                    null,
                    "SHA-256 checkpoint diverged at T" + tick + ": expected "
                            + LintReportBuilder.shortHash(expected)
                            + " != actual " + LintReportBuilder.shortHash(actual) + "."));
        }
    }

    private void finishPass(Object engine, TasRuntime runtime, boolean cancelled) {
        active = false;
        long elapsedMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);

        TickController clock = runtime != null ? runtime.getTickController() : null;
        MovieManager mm = runtime != null ? runtime.getMovieManager() : null;
        if (clock != null) {
            clock.setTurbo(prevTurbo);
            clock.pauseAtExactBoundary();
        }
        if (mm != null) {
            mm.clearLintTickOverrides();
            mm.setPauseAtMovieEnd(prevPauseAtMovieEnd);
            if (restoredMovieModePending) {
                mm.setModeForSeek(prevMovieMode);
                restoredMovieModePending = false;
            }
        }

        List<TasCommand> proposedAll = LintReportBuilder.assembleProposedCommands(
                mm != null ? mm.getActiveMovie() : null, remappedByTickSeq);
        List<UnitMetadata> discovered = (mm != null && mm.getActiveMovie() != null)
                ? mm.getUnitTracker().getAllKnownUnits()
                : Collections.<UnitMetadata>emptyList();

        LintReport report = new LintReport(
                !cancelled,
                cancelled,
                false,
                endTick,
                commandsChecked,
                remappedCommandCount,
                tagsBackfilledCount,
                elapsedMs,
                activeIssues,
                activeCheckpoints,
                proposedAll,
                activeComputedCheckpoints,
                discovered);
        this.lastReport = report;

        if (!cancelled && applyOnComplete && runtime != null) {
            applyLastReport(engine, runtime, true, writeCheckpoints, incrementRerecordOnApply);
        } else if (!cancelled && runtime != null) {
            runtime.setStatusToast(String.format(
                    Locale.ROOT,
                    "LINT DONE: %d issue(s), %d remappable (%d ms)",
                    Integer.valueOf(report.issues.size()),
                    Integer.valueOf(report.getRemappableIssueCount()),
                    Long.valueOf(elapsedMs)));
        }
        TasLogger.info("MovieLinter finished (cancelled=" + cancelled
                + "): checked=" + commandsChecked
                + " issues=" + report.issues.size()
                + " remappable=" + report.getRemappableIssueCount()
                + " checkpoints=" + report.checkpoints.size()
                + " mismatches=" + report.getCheckpointMismatchCount()
                + " elapsedMs=" + elapsedMs);
    }
}
