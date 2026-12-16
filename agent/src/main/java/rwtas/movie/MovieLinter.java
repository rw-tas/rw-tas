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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Phase 8 Symbolic Unit ID Shift Repair &amp; Movie Linter ({@code movie.verify} / {@code movie.remap}).
 *
 * <p>Replays the active {@code .rwtas} movie from Tick 0 in Turbo (dry-run {@code apply=false} by default)
 * to inspect every command's actor {@code unitIds}, waypoint {@code targetUnitId}, action
 * {@code actionTargetUnitId}, and periodic SHA-256 verification checkpoints, producing a structured
 * diagnostic report with symbolic-tag and nearest-same-team/type remap proposals.</p>
 */
public final class MovieLinter {

    public static final int DEFAULT_CHECKPOINT_INTERVAL = 600;

    /** Single diagnostic finding produced by a lint/verify pass. */
    public static final class LintIssue {
        public final int tick;
        public final int seq;
        public final String severity; // "error" | "warning"
        public final String category; // SHIFTED_ACTOR, PRE_SPAWN_ACTOR, DEAD_ACTOR, MISSING_ACTOR, WRONG_TEAM_ACTOR, NON_ORDERABLE_ACTOR, SHIFTED_TARGET, DEAD_TARGET, MISSING_TARGET, SHIFTED_ACTION_TARGET, DEAD_ACTION_TARGET, MISSING_ACTION_TARGET, CHECKPOINT_MISMATCH
        public final String field;    // "unitIds[0]", "wp.targetUnit", "actionTarget", "checkpoint"
        public final long unitId;
        public final String expectedTag;
        public final String expectedType;
        public final String actualType;
        public final long proposedUnitId;
        public final String proposedTag;
        public final String matchReason; // "symbolic_tag" | "nearest_type_team" | null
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
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("tick", Integer.valueOf(tick));
            m.put("seq", Integer.valueOf(seq));
            m.put("severity", severity);
            m.put("category", category);
            m.put("field", field);
            if (unitId >= 0L) {
                m.put("unitId", Long.valueOf(unitId));
            }
            if (expectedTag != null) {
                m.put("expectedTag", expectedTag);
            }
            if (expectedType != null) {
                m.put("expectedType", expectedType);
            }
            if (actualType != null) {
                m.put("actualType", actualType);
            }
            if (hasProposal()) {
                m.put("proposedUnitId", Long.valueOf(proposedUnitId));
                if (proposedTag != null) {
                    m.put("proposedTag", proposedTag);
                }
                if (matchReason != null) {
                    m.put("matchReason", matchReason);
                }
            }
            m.put("detail", detail != null ? detail : "");
            return m;
        }
    }

    /** Verification result for an existing or newly computed SHA-256 checkpoint. */
    public static final class CheckpointCheck {
        public final int tick;
        public final String expectedSha256; // null if freshly captured without a prior checkpoint
        public final String actualSha256;
        public final boolean matched;

        public CheckpointCheck(int tick, String expectedSha256, String actualSha256, boolean matched) {
            this.tick = tick;
            this.expectedSha256 = expectedSha256;
            this.actualSha256 = actualSha256;
            this.matched = matched;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("tick", Integer.valueOf(tick));
            if (expectedSha256 != null) {
                m.put("expectedSha256", expectedSha256);
            }
            m.put("actualSha256", actualSha256);
            m.put("status", expectedSha256 == null ? "captured" : (matched ? "matched" : "mismatch"));
            m.put("matched", Boolean.valueOf(matched));
            return m;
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

    /** Immutable snapshot of a completed (or cancelled) lint pass. */
    public static final class LintReport {
        public final boolean completed;
        public final boolean cancelled;
        public final boolean autoApplied;
        public final int endTick;
        public final int commandsChecked;
        public final int remappedCommandCount;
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
            this.elapsedMs = elapsedMs;
            this.issues = Collections.unmodifiableList(new ArrayList<LintIssue>(issues));
            this.checkpoints = Collections.unmodifiableList(new ArrayList<CheckpointCheck>(checkpoints));
            this.proposedCommands = Collections.unmodifiableList(new ArrayList<TasCommand>(proposedCommands));
            this.computedCheckpoints = Collections.unmodifiableMap(new TreeMap<Integer, String>(computedCheckpoints));
            this.discoveredUnits = Collections.unmodifiableList(new ArrayList<UnitMetadata>(discoveredUnits));
            this.applied = autoApplied;
        }

        public int getRemappableIssueCount() {
            int n = 0;
            for (int i = 0; i < issues.size(); i++) {
                if (issues.get(i).hasProposal()) {
                    n++;
                }
            }
            return n;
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

        // Cancel any active seek before rewinding to Tick 0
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

        this.applyOnComplete = apply;
        this.verifyCheckpoints = verifyCheckpoints;
        this.checkpointInterval = Math.max(0, checkpointInterval);
        this.writeCheckpoints = writeCheckpoints;
        this.incrementRerecordOnApply = incrementRerecord;
        this.endTick = computedEnd;
        this.currentTick = 0;
        this.startNanos = System.nanoTime();
        this.commandsChecked = 0;
        this.remappedCommandCount = 0;
        this.seenUnitIds.clear();
        this.activeIssues.clear();
        this.activeCheckpoints.clear();
        this.activeComputedCheckpoints.clear();
        this.existingCheckpoints.clear();
        this.existingCheckpoints.putAll(movie.getCheckpoints());
        this.remappedByTickSeq.clear();

        // Seed seenUnitIds with Tick-0 live units
        List<UnitTracker.LiveUnitInfo> t0Units = EngineBridge.listLiveUnits(engine);
        mm.getUnitTracker().scan(t0Units, 0);
        recordSeenUnits(t0Units);

        // Verify Tick-0 checkpoint if present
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

        List<TasCommand> remappedOut = new ArrayList<TasCommand>(scripted.size());
        int changed = lintCommandsAtTick(
                tick,
                scripted,
                movie,
                mm.getUnitTracker(),
                liveUnits,
                seenUnitIds,
                activeIssues,
                remappedOut);
        commandsChecked += scripted.size();
        remappedCommandCount += changed;
        for (int i = 0; i < scripted.size(); i++) {
            TasCommand orig = scripted.get(i);
            TasCommand prop = remappedOut.get(i);
            if (!orig.equals(prop)) {
                remappedByTickSeq.put(tick + ":" + orig.seq, prop);
            }
        }
    }

    /** Called immediately after each simulation tick completes during a lint pass. */
    public synchronized void onAfterSimTick(Object engine, TasRuntime runtime) {
        if (!active || engine == null || runtime == null) {
            return;
        }
        int tick = EngineBridge.getTick(engine);
        this.currentTick = tick;
        // Track all units that exist after this tick so dead-vs-missing classification stays exact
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
        if (applyRemaps && report.remappedCommandCount > 0) {
            earliestDiff = movie.replaceAllCommandsAndDiff(report.proposedCommands);
            remapped = report.remappedCommandCount;
            if (earliestDiff >= 0) {
                invalidated = runtime.getSavestateManager().getGreenzone().truncateAfter(Math.max(0, earliestDiff));
            }
            if (incrementRerecord) {
                movie.incrementRerecordCount();
            }
        }
        // Register any newly discovered units into the movie registry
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

    /**
     * Merges computed dry-run checkpoints into {@code movie}.
     * When commands were remapped starting at {@code earliestEditedTick >= 0}, only checkpoints
     * strictly before {@code earliestEditedTick} are written so existing valid checkpoints at or
     * after the repaired tick are not overwritten with stale pre-remap hashes.
     */
    static int mergeAppliedCheckpoints(
            TasMovie movie,
            Map<Integer, String> computedCheckpoints,
            int remappedCommands,
            int earliestEditedTick) {
        if (movie == null || computedCheckpoints == null || computedCheckpoints.isEmpty()) {
            return 0;
        }
        if (remappedCommands <= 0 || earliestEditedTick < 0) {
            movie.replaceCheckpoints(computedCheckpoints);
            return computedCheckpoints.size();
        }
        int written = 0;
        for (Map.Entry<Integer, String> e : computedCheckpoints.entrySet()) {
            if (e.getKey() != null && e.getKey().intValue() < earliestEditedTick
                    && e.getValue() != null && !e.getValue().isEmpty()) {
                movie.putCheckpoint(e.getKey().intValue(), e.getValue());
                written++;
            }
        }
        return written;
    }

    /** Builds a compact status summary map for {@code state.get} telemetry. */
    public synchronized Map<String, Object> buildStatusSummary() {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("active", Boolean.valueOf(active));
        m.put("currentTick", Integer.valueOf(currentTick));
        m.put("endTick", Integer.valueOf(endTick));
        m.put("apply", Boolean.valueOf(applyOnComplete));
        LintReport r = this.lastReport;
        m.put("hasReport", Boolean.valueOf(r != null));
        m.put("completed", Boolean.valueOf(r != null && r.completed && !r.cancelled));
        m.put("applied", Boolean.valueOf(r != null && r.applied));
        m.put("issueCount", Integer.valueOf(active ? activeIssues.size() : (r != null ? r.issues.size() : 0)));
        m.put("remappableCount", Integer.valueOf(active ? countProposals(activeIssues) : (r != null ? r.getRemappableIssueCount() : 0)));
        m.put("checkpointMismatchCount", Integer.valueOf(r != null ? r.getCheckpointMismatchCount() : 0));
        return m;
    }

    /** Builds the full structured diagnostic report map for {@code movie.lintReport}. */
    public synchronized Map<String, Object> buildReportMap(boolean includeProposedCommands) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("active", Boolean.valueOf(active));
        m.put("currentTick", Integer.valueOf(currentTick));
        m.put("endTick", Integer.valueOf(endTick));
        LintReport r = this.lastReport;
        if (active || r == null) {
            m.put("completed", Boolean.FALSE);
            m.put("cancelled", Boolean.FALSE);
            m.put("applied", Boolean.FALSE);
            m.put("commandsChecked", Integer.valueOf(commandsChecked));
            m.put("remappedCommandCount", Integer.valueOf(remappedCommandCount));
            m.put("issueCount", Integer.valueOf(activeIssues.size()));
            m.put("remappableCount", Integer.valueOf(countProposals(activeIssues)));
            m.put("checkpointCheckedCount", Integer.valueOf(activeCheckpoints.size()));
            m.put("checkpointMismatchCount", Integer.valueOf(0));
            m.put("elapsedMs", Long.valueOf(active ? Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L) : 0L));
            m.put("issues", encodeIssues(activeIssues));
            m.put("checkpoints", encodeCheckpoints(activeCheckpoints));
            return m;
        }
        m.put("completed", Boolean.valueOf(r.completed));
        m.put("cancelled", Boolean.valueOf(r.cancelled));
        m.put("applied", Boolean.valueOf(r.applied));
        m.put("commandsChecked", Integer.valueOf(r.commandsChecked));
        m.put("remappedCommandCount", Integer.valueOf(r.remappedCommandCount));
        m.put("issueCount", Integer.valueOf(r.issues.size()));
        m.put("remappableCount", Integer.valueOf(r.getRemappableIssueCount()));
        m.put("checkpointCheckedCount", Integer.valueOf(r.checkpoints.size()));
        m.put("checkpointMismatchCount", Integer.valueOf(r.getCheckpointMismatchCount()));
        m.put("elapsedMs", Long.valueOf(r.elapsedMs));
        m.put("issues", encodeIssues(r.issues));
        m.put("checkpoints", encodeCheckpoints(r.checkpoints));
        m.put("proposedCommandCount", Integer.valueOf(r.proposedCommands.size()));
        if (includeProposedCommands) {
            List<Object> arr = new ArrayList<Object>(r.proposedCommands.size());
            for (int i = 0; i < r.proposedCommands.size(); i++) {
                arr.add(RwtasCodec.encodeCommand(r.proposedCommands.get(i)));
            }
            m.put("proposedCommands", arr);
        }
        return m;
    }

    // -------------------------------------------------------------------------
    // Core Pure Lint & Remap Logic (Directly Unit-Testable)
    // -------------------------------------------------------------------------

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
        if (commandsAtTick == null || commandsAtTick.isEmpty()) {
            return 0;
        }
        Map<Long, UnitTracker.LiveUnitInfo> liveById = new HashMap<Long, UnitTracker.LiveUnitInfo>();
        if (liveUnits != null) {
            for (int i = 0; i < liveUnits.size(); i++) {
                UnitTracker.LiveUnitInfo u = liveUnits.get(i);
                if (u != null) {
                    liveById.put(Long.valueOf(u.unitId), u);
                }
            }
        }

        int changedCommands = 0;
        for (TasCommand cmd : commandsAtTick) {
            long[] newUnitIds = cmd.unitIds.clone();
            String[] newUnitTags = cmd.unitTags != null ? cmd.unitTags.clone() : null;
            boolean actorsChanged = lintActorUnitIds(
                    tick, cmd, movie, tracker, liveUnits, liveById, seenUnitIds,
                    newUnitIds, newUnitTags, outIssues);

            TasWaypoint newWaypoint = lintWaypointTarget(
                    tick, cmd, movie, tracker, liveUnits, liveById, seenUnitIds, outIssues);
            boolean wpChanged = !java.util.Objects.equals(newWaypoint, cmd.waypoint);

            long newActionTarget = lintActionTarget(
                    tick, cmd, movie, tracker, liveUnits, liveById, seenUnitIds, outIssues);
            boolean actionTargetChanged = newActionTarget != cmd.actionTargetUnitId;

            if (actorsChanged || wpChanged || actionTargetChanged) {
                changedCommands++;
                outProposedCommands.add(cmd.withRemapped(newUnitIds, newUnitTags, newWaypoint, newActionTarget));
            } else {
                outProposedCommands.add(cmd);
            }
        }
        return changedCommands;
    }

    private static boolean lintActorUnitIds(
            int tick,
            TasCommand cmd,
            TasMovie movie,
            UnitTracker tracker,
            List<UnitTracker.LiveUnitInfo> liveUnits,
            Map<Long, UnitTracker.LiveUnitInfo> liveById,
            Set<Long> seenUnitIds,
            long[] newUnitIds,
            String[] newUnitTags,
            List<LintIssue> outIssues) {
        Set<Long> claimedActorIds = new HashSet<Long>();
        for (int i = 0; i < cmd.unitIds.length; i++) {
            UnitTracker.LiveUnitInfo live = liveById.get(Long.valueOf(cmd.unitIds[i]));
            if (live != null && live.teamId == cmd.teamId && live.orderable && !live.cannotBeOrdered) {
                String tagHint = (cmd.unitTags != null && i < cmd.unitTags.length) ? cmd.unitTags[i] : null;
                UnitMetadata exp = lookupExpectedMetadata(movie, cmd.unitIds[i], tagHint);
                if (exp == null || isMatchingActorIdentity(exp, live, cmd.teamId, tracker, liveUnits)) {
                    claimedActorIds.add(Long.valueOf(cmd.unitIds[i]));
                }
            }
        }

        boolean changed = false;
        for (int i = 0; i < cmd.unitIds.length; i++) {
            long uid = cmd.unitIds[i];
            String tagHint = (cmd.unitTags != null && i < cmd.unitTags.length) ? cmd.unitTags[i] : null;
            UnitMetadata expected = lookupExpectedMetadata(movie, uid, tagHint);
            UnitTracker.LiveUnitInfo actual = liveById.get(Long.valueOf(uid));
            String fieldName = "unitIds[" + i + "]";

            if (actual == null) {
                changed |= handleMissingActor(
                        tick, cmd, i, uid, tagHint, fieldName, expected, tracker, liveUnits,
                        seenUnitIds, claimedActorIds, newUnitIds, newUnitTags, outIssues);
            } else if (expected != null && !isMatchingActorIdentity(expected, actual, cmd.teamId, tracker, liveUnits)) {
                UnitTracker.RemapMatch match = tracker != null
                        ? tracker.findBestMatchDetailed(expected, liveUnits, true, claimedActorIds)
                        : null;
                long proposedId = applyActorProposal(i, uid, match, claimedActorIds, newUnitIds, newUnitTags, true);
                if (proposedId >= 0L) {
                    changed = true;
                }
                outIssues.add(new LintIssue(
                        tick, cmd.seq, "error", "SHIFTED_ACTOR", fieldName, uid,
                        expected.tag, expected.unitType, actual.unitType,
                        match != null ? match.unitId : -1L,
                        match != null ? match.tag : null,
                        match != null ? match.reason : null,
                        "Unit ID #" + uid + " shifted: expected " + expected.tag + " (" + expected.unitType
                                + ", team=" + expected.teamId + ") but live unit is (" + actual.unitType
                                + ", team=" + actual.teamId + ")."));
            } else if (actual.teamId != cmd.teamId) {
                UnitTracker.RemapMatch match = (tracker != null && expected != null)
                        ? tracker.findBestMatchDetailed(expected, liveUnits, true, claimedActorIds)
                        : null;
                long proposedId = applyActorProposal(i, uid, match, claimedActorIds, newUnitIds, newUnitTags, false);
                if (proposedId >= 0L) {
                    changed = true;
                }
                outIssues.add(new LintIssue(
                        tick, cmd.seq, "error", "WRONG_TEAM_ACTOR", fieldName, uid,
                        expected != null ? expected.tag : tagHint,
                        expected != null ? expected.unitType : null,
                        actual.unitType,
                        match != null ? match.unitId : -1L,
                        match != null ? match.tag : null,
                        match != null ? match.reason : null,
                        "Actor unit #" + uid + " (" + actual.unitType + ") belongs to team " + actual.teamId
                                + ", expected command team " + cmd.teamId + "."));
            } else if (!actual.orderable || actual.cannotBeOrdered) {
                outIssues.add(new LintIssue(
                        tick, cmd.seq, "warning", "NON_ORDERABLE_ACTOR", fieldName, uid,
                        expected != null ? expected.tag : tagHint,
                        expected != null ? expected.unitType : null,
                        actual.unitType,
                        -1L, null, null,
                        "Actor unit #" + uid + " (" + actual.unitType + ") is not orderable at T" + tick + "."));
            }
        }
        return changed;
    }

    private static boolean handleMissingActor(
            int tick,
            TasCommand cmd,
            int index,
            long uid,
            String tagHint,
            String fieldName,
            UnitMetadata expected,
            UnitTracker tracker,
            List<UnitTracker.LiveUnitInfo> liveUnits,
            Set<Long> seenUnitIds,
            Set<Long> claimedActorIds,
            long[] newUnitIds,
            String[] newUnitTags,
            List<LintIssue> outIssues) {
        String category;
        String detail;
        if (seenUnitIds != null && seenUnitIds.contains(Long.valueOf(uid))) {
            category = "DEAD_ACTOR";
            detail = "Actor unit #" + uid + " existed earlier in this replay and died before T" + tick + ".";
        } else if (expected != null && tick < expected.firstSeenTick) {
            category = "PRE_SPAWN_ACTOR";
            detail = "Actor unit #" + uid + " (" + expected.tag + ") is not spawned until T"
                    + expected.firstSeenTick + ".";
        } else {
            category = "MISSING_ACTOR";
            detail = "Actor unit #" + uid + (expected != null ? (" (" + expected.tag + ")") : "")
                    + " not found live at T" + tick + ".";
        }
        UnitTracker.RemapMatch match = (tracker != null && expected != null)
                ? tracker.findBestMatchDetailed(expected, liveUnits, true, claimedActorIds)
                : null;
        long applied = applyActorProposal(index, uid, match, claimedActorIds, newUnitIds, newUnitTags, true);
        outIssues.add(new LintIssue(
                tick, cmd.seq, "error", category, fieldName, uid,
                expected != null ? expected.tag : tagHint,
                expected != null ? expected.unitType : null,
                null,
                match != null ? match.unitId : -1L,
                match != null ? match.tag : null,
                match != null ? match.reason : null,
                detail));
        return applied >= 0L;
    }

    private static long applyActorProposal(
            int index,
            long originalId,
            UnitTracker.RemapMatch match,
            Set<Long> claimedActorIds,
            long[] newUnitIds,
            String[] newUnitTags,
            boolean updateTag) {
        long proposedId = match != null ? match.unitId : -1L;
        if (proposedId >= 0L && proposedId != originalId) {
            newUnitIds[index] = proposedId;
            claimedActorIds.add(Long.valueOf(proposedId));
            if (updateTag && newUnitTags != null && index < newUnitTags.length && match.tag != null) {
                newUnitTags[index] = match.tag;
            }
            return proposedId;
        }
        return -1L;
    }

    private static TasWaypoint lintWaypointTarget(
            int tick,
            TasCommand cmd,
            TasMovie movie,
            UnitTracker tracker,
            List<UnitTracker.LiveUnitInfo> liveUnits,
            Map<Long, UnitTracker.LiveUnitInfo> liveById,
            Set<Long> seenUnitIds,
            List<LintIssue> outIssues) {
        if (cmd.waypoint == null || cmd.waypoint.targetUnitId < 0L) {
            return cmd.waypoint;
        }
        long tid = cmd.waypoint.targetUnitId;
        UnitMetadata expected = movie != null ? movie.getUnitMetadata(tid) : null;
        UnitTracker.LiveUnitInfo actual = liveById.get(Long.valueOf(tid));
        if (actual == null) {
            String category = (seenUnitIds != null && seenUnitIds.contains(Long.valueOf(tid)))
                    ? "DEAD_TARGET"
                    : "MISSING_TARGET";
            UnitTracker.RemapMatch match = (tracker != null && expected != null)
                    ? tracker.findBestMatchDetailed(expected, liveUnits, false, null)
                    : null;
            long proposedId = match != null ? match.unitId : -1L;
            outIssues.add(new LintIssue(
                    tick, cmd.seq, "error", category, "wp.targetUnit", tid,
                    expected != null ? expected.tag : null,
                    expected != null ? expected.unitType : null,
                    null,
                    proposedId,
                    match != null ? match.tag : null,
                    match != null ? match.reason : null,
                    "Waypoint '" + cmd.waypoint.type + "' target unit #" + tid
                            + ("DEAD_TARGET".equals(category) ? " died before T" : " not found live at T")
                            + tick + "."));
            return (proposedId >= 0L && proposedId != tid) ? cmd.waypoint.withTargetUnitId(proposedId) : cmd.waypoint;
        }
        if (expected != null && (!expected.unitType.equals(actual.unitType) || expected.teamId != actual.teamId)) {
            UnitTracker.RemapMatch match = tracker != null
                    ? tracker.findBestMatchDetailed(expected, liveUnits, false, null)
                    : null;
            long proposedId = match != null ? match.unitId : -1L;
            outIssues.add(new LintIssue(
                    tick, cmd.seq, "error", "SHIFTED_TARGET", "wp.targetUnit", tid,
                    expected.tag, expected.unitType, actual.unitType,
                    proposedId,
                    match != null ? match.tag : null,
                    match != null ? match.reason : null,
                    "Waypoint '" + cmd.waypoint.type + "' target #" + tid + " shifted: expected "
                            + expected.tag + " (" + expected.unitType + ", team=" + expected.teamId
                            + ") but live unit is (" + actual.unitType + ", team=" + actual.teamId + ")."));
            return (proposedId >= 0L && proposedId != tid) ? cmd.waypoint.withTargetUnitId(proposedId) : cmd.waypoint;
        }
        return cmd.waypoint;
    }

    private static long lintActionTarget(
            int tick,
            TasCommand cmd,
            TasMovie movie,
            UnitTracker tracker,
            List<UnitTracker.LiveUnitInfo> liveUnits,
            Map<Long, UnitTracker.LiveUnitInfo> liveById,
            Set<Long> seenUnitIds,
            List<LintIssue> outIssues) {
        if (cmd.actionTargetUnitId < 0L) {
            return cmd.actionTargetUnitId;
        }
        long atid = cmd.actionTargetUnitId;
        UnitMetadata expected = movie != null ? movie.getUnitMetadata(atid) : null;
        UnitTracker.LiveUnitInfo actual = liveById.get(Long.valueOf(atid));
        if (actual == null) {
            String category = (seenUnitIds != null && seenUnitIds.contains(Long.valueOf(atid)))
                    ? "DEAD_ACTION_TARGET"
                    : "MISSING_ACTION_TARGET";
            UnitTracker.RemapMatch match = (tracker != null && expected != null)
                    ? tracker.findBestMatchDetailed(expected, liveUnits, false, null)
                    : null;
            long proposedId = match != null ? match.unitId : -1L;
            outIssues.add(new LintIssue(
                    tick, cmd.seq, "error", category, "actionTarget", atid,
                    expected != null ? expected.tag : null,
                    expected != null ? expected.unitType : null,
                    null,
                    proposedId,
                    match != null ? match.tag : null,
                    match != null ? match.reason : null,
                    "Action target unit #" + atid + " not found live at T" + tick + "."));
            return (proposedId >= 0L && proposedId != atid) ? proposedId : atid;
        }
        if (expected != null && (!expected.unitType.equals(actual.unitType) || expected.teamId != actual.teamId)) {
            UnitTracker.RemapMatch match = tracker != null
                    ? tracker.findBestMatchDetailed(expected, liveUnits, false, null)
                    : null;
            long proposedId = match != null ? match.unitId : -1L;
            outIssues.add(new LintIssue(
                    tick, cmd.seq, "error", "SHIFTED_ACTION_TARGET", "actionTarget", atid,
                    expected.tag, expected.unitType, actual.unitType,
                    proposedId,
                    match != null ? match.tag : null,
                    match != null ? match.reason : null,
                    "Action target #" + atid + " shifted: expected " + expected.tag + " ("
                            + expected.unitType + ") but found (" + actual.unitType + ")."));
            return (proposedId >= 0L && proposedId != atid) ? proposedId : atid;
        }
        return atid;
    }

    private static UnitMetadata lookupExpectedMetadata(TasMovie movie, long unitId, String tagHint) {
        if (movie == null) {
            return null;
        }
        UnitMetadata meta = movie.getUnitMetadata(unitId);
        if (meta == null && tagHint != null && !tagHint.isEmpty()) {
            meta = movie.findUnitMetadataByTag(tagHint);
        }
        return meta;
    }

    /**
     * Returns {@code true} when {@code actual} matches {@code expected}'s identity, allowing
     * legitimate neutral-unit captures ({@code expected.teamId < 0} captured onto {@code commandTeamId}).
     */
    private static boolean isMatchingActorIdentity(
            UnitMetadata expected,
            UnitTracker.LiveUnitInfo actual,
            int commandTeamId,
            UnitTracker tracker,
            List<UnitTracker.LiveUnitInfo> liveUnits) {
        if (!expected.unitType.equals(actual.unitType)) {
            return false;
        }
        boolean teamMatches = expected.teamId == actual.teamId
                || (expected.teamId < 0 && actual.teamId == commandTeamId);
        if (!teamMatches) {
            return false;
        }
        if (expected.teamId == actual.teamId
                && tracker != null
                && expected.tag != null
                && !expected.tag.isEmpty()) {
            String liveTag = tracker.getTagForId(actual.unitId);
            if (liveTag != null && !liveTag.isEmpty() && !expected.tag.equals(liveTag)) {
                UnitTracker.RemapMatch sym = tracker.findBestMatchDetailed(expected, liveUnits, true, null);
                if (sym != null && "symbolic_tag".equals(sym.reason) && sym.unitId != actual.unitId) {
                    return false;
                }
            }
        }
        return true;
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
                            + shortHash(expected) + " != actual " + shortHash(actual) + "."));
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
            mm.setPauseAtMovieEnd(prevPauseAtMovieEnd);
            if (restoredMovieModePending) {
                mm.setModeForSeek(prevMovieMode);
                restoredMovieModePending = false;
            }
        }

        List<TasCommand> proposedAll = new ArrayList<TasCommand>();
        List<UnitMetadata> discovered = new ArrayList<UnitMetadata>();
        if (mm != null && mm.getActiveMovie() != null) {
            List<TasCommand> origAll = mm.getActiveMovie().getAllCommandsSorted();
            for (int i = 0; i < origAll.size(); i++) {
                TasCommand c = origAll.get(i);
                TasCommand replacement = remappedByTickSeq.get(c.tick + ":" + c.seq);
                proposedAll.add(replacement != null ? replacement : c);
            }
            discovered = mm.getUnitTracker().getAllKnownUnits();
        }

        LintReport report = new LintReport(
                !cancelled,
                cancelled,
                false,
                endTick,
                commandsChecked,
                remappedCommandCount,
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

    private static int countProposals(List<LintIssue> issues) {
        int n = 0;
        for (int i = 0; i < issues.size(); i++) {
            if (issues.get(i).hasProposal()) {
                n++;
            }
        }
        return n;
    }

    private static List<Object> encodeIssues(List<LintIssue> issues) {
        List<Object> arr = new ArrayList<Object>(issues.size());
        for (int i = 0; i < issues.size(); i++) {
            arr.add(issues.get(i).toMap());
        }
        return arr;
    }

    private static List<Object> encodeCheckpoints(List<CheckpointCheck> cps) {
        List<Object> arr = new ArrayList<Object>(cps.size());
        for (int i = 0; i < cps.size(); i++) {
            arr.add(cps.get(i).toMap());
        }
        return arr;
    }

    private static String shortHash(String h) {
        return h != null && h.length() > 12 ? h.substring(0, 12) : String.valueOf(h);
    }
}
