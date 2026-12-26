package rwtas.movie;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Package-private collaborator for {@link MovieLinter} performing pure, tick-level command
 * inspection and unit-ID remap resolution across actors, waypoint targets, and action targets.
 */
final class LintRemapResolver {

    private static final String SEV_ERROR = "error";
    private static final String SEV_WARNING = "warning";
    private static final String FIELD_WP_TARGET = "wp.targetUnit";
    private static final String FIELD_ACTION_TARGET = "actionTarget";
    private static final String ACTOR_PREFIX = "Actor unit #";
    private static final String WP_PREFIX = "Waypoint '";
    private static final String TEAM_SEP = ", team=";

    private static final int STICKY_NOT_HANDLED = 0;
    private static final int STICKY_HANDLED_UNCHANGED = 1;
    private static final int STICKY_HANDLED_CHANGED = 2;

    private LintRemapResolver() {
    }

    /** Per-tick lookup context shared across command/actor/target lint helpers. */
    private static final class TickLintContext {
        final int tick;
        final TasMovie movie;
        final UnitTracker tracker;
        final List<UnitTracker.LiveUnitInfo> liveUnits;
        final Map<Long, UnitTracker.LiveUnitInfo> liveById;
        final Set<Long> seenUnitIds;
        final Set<Long> claimedTickActorIds;
        final Map<Long, UnitTracker.RemapMatch> tickRemapByOrigId;
        final List<MovieLinter.LintIssue> outIssues;
        final MovieLinter.LintSessionState session;

        TickLintContext(
                int tick,
                TasMovie movie,
                UnitTracker tracker,
                List<UnitTracker.LiveUnitInfo> liveUnits,
                Map<Long, UnitTracker.LiveUnitInfo> liveById,
                Set<Long> seenUnitIds,
                List<MovieLinter.LintIssue> outIssues,
                MovieLinter.LintSessionState session) {
            this.tick = tick;
            this.movie = movie;
            this.tracker = tracker;
            this.liveUnits = liveUnits;
            this.liveById = liveById;
            this.seenUnitIds = seenUnitIds;
            this.claimedTickActorIds = new HashSet<Long>();
            this.tickRemapByOrigId = new HashMap<Long, UnitTracker.RemapMatch>();
            this.outIssues = outIssues;
            this.session = session;
        }

        UnitTracker.RemapMatch findUntagged(
                long origUid,
                TasCommand cmd,
                int desiredTeamId,
                boolean requireOrderable,
                boolean enemyTargetMode,
                Set<Long> claimedIds) {
            return LintUntaggedMatcher.findBestUntaggedMatch(
                    tick, origUid, cmd, desiredTeamId, requireOrderable, enemyTargetMode,
                    tracker, liveUnits, liveById, seenUnitIds, claimedIds, session);
        }
    }

    /** Per-command mutable actor resolution state keeping helper signatures lean. */
    private static final class ActorCommandState {
        final TasCommand cmd;
        final Set<Long> claimedActorIds;
        final long[] newUnitIds;
        final String[] newUnitTags;

        ActorCommandState(
                TasCommand cmd,
                Set<Long> claimedActorIds,
                long[] newUnitIds,
                String[] newUnitTags) {
            this.cmd = cmd;
            this.claimedActorIds = claimedActorIds;
            this.newUnitIds = newUnitIds;
            this.newUnitTags = newUnitTags;
        }
    }

    /** Per-slot descriptor for a single actor entry inside a command's {@code unitIds}. */
    private static final class ActorSlot {
        final int index;
        final long uid;
        final Long uidObj;
        final String tagHint;
        final String fieldName;
        final UnitMetadata expected;
        final UnitTracker.LiveUnitInfo actual;

        ActorSlot(
                int index,
                long uid,
                String tagHint,
                UnitMetadata expected,
                UnitTracker.LiveUnitInfo actual) {
            this.index = index;
            this.uid = uid;
            this.uidObj = Long.valueOf(uid);
            this.tagHint = tagHint;
            this.fieldName = "unitIds[" + index + "]";
            this.expected = expected;
            this.actual = actual;
        }
    }

    static int lintCommandsAtTick(
            int tick,
            List<TasCommand> commandsAtTick,
            TasMovie movie,
            UnitTracker tracker,
            List<UnitTracker.LiveUnitInfo> liveUnits,
            Set<Long> seenUnitIds,
            List<MovieLinter.LintIssue> outIssues,
            List<TasCommand> outProposedCommands,
            MovieLinter.LintSessionState session) {
        if (commandsAtTick == null || commandsAtTick.isEmpty()) {
            return 0;
        }
        Map<Long, UnitTracker.LiveUnitInfo> liveById = indexLiveUnits(liveUnits);
        TickLintContext ctx = new TickLintContext(
                tick, movie, tracker, liveUnits, liveById, seenUnitIds, outIssues, session);

        preClaimVerbatimActors(ctx, commandsAtTick);

        int changedCommands = 0;
        for (TasCommand cmd : commandsAtTick) {
            long[] newUnitIds = cmd.unitIds.clone();
            String[] newUnitTags = cmd.unitTags != null ? cmd.unitTags.clone() : null;
            boolean actorsChanged = lintActorUnitIds(ctx, cmd, newUnitIds, newUnitTags);

            TasWaypoint newWaypoint = lintWaypointTarget(ctx, cmd);
            boolean wpChanged = !Objects.equals(newWaypoint, cmd.waypoint);

            long newActionTarget = lintActionTarget(ctx, cmd);
            boolean actionTargetChanged = newActionTarget != cmd.actionTargetUnitId;

            boolean tagsChanged = false;
            if (session != null && tracker != null && newUnitIds.length > 0) {
                String[] filled = LintIntentAnalyzer.backfillUnitTags(
                        newUnitIds, newUnitTags, cmd.teamId, tracker, liveById, seenUnitIds);
                if (filled != null && !Arrays.equals(filled, cmd.unitTags)) {
                    newUnitTags = filled;
                    tagsChanged = true;
                }
            }

            if (actorsChanged || wpChanged || actionTargetChanged) {
                changedCommands++;
                outProposedCommands.add(cmd.withRemapped(newUnitIds, newUnitTags, newWaypoint, newActionTarget));
            } else if (tagsChanged) {
                outProposedCommands.add(cmd.withRemapped(newUnitIds, newUnitTags, newWaypoint, newActionTarget));
            } else {
                outProposedCommands.add(cmd);
            }
        }
        return changedCommands;
    }

    private static Map<Long, UnitTracker.LiveUnitInfo> indexLiveUnits(List<UnitTracker.LiveUnitInfo> liveUnits) {
        Map<Long, UnitTracker.LiveUnitInfo> liveById = new HashMap<Long, UnitTracker.LiveUnitInfo>();
        if (liveUnits != null) {
            for (UnitTracker.LiveUnitInfo u : liveUnits) {
                if (u != null) {
                    liveById.put(Long.valueOf(u.unitId), u);
                }
            }
        }
        return liveById;
    }

    /**
     * Pre-marks verbatim live matches across ALL commands on this tick so a missing/pre-spawn unit
     * in {@code seq=1} never steals a unit that was already validly commanded in {@code seq=0}.
     */
    private static void preClaimVerbatimActors(TickLintContext ctx, List<TasCommand> commandsAtTick) {
        for (TasCommand cmd : commandsAtTick) {
            for (int i = 0; i < cmd.unitIds.length; i++) {
                preClaimSingleActor(ctx, cmd, i);
            }
        }
    }

    private static void preClaimSingleActor(TickLintContext ctx, TasCommand cmd, int index) {
        long uid = cmd.unitIds[index];
        Long uidObj = Long.valueOf(uid);
        if (ctx.session != null && ctx.session.stickyIdMap.containsKey(uidObj)) {
            Long mapped = ctx.session.stickyIdMap.get(uidObj);
            if (mapped != null) {
                ctx.claimedTickActorIds.add(mapped);
            }
            return;
        }
        if (ctx.session != null && ctx.session.claimedRemapTargets.contains(uidObj)) {
            return;
        }
        UnitTracker.LiveUnitInfo live = ctx.liveById.get(uidObj);
        if (live == null || live.teamId != cmd.teamId || !live.orderable || live.cannotBeOrdered) {
            return;
        }
        String tagHint = (cmd.unitTags != null && index < cmd.unitTags.length) ? cmd.unitTags[index] : null;
        UnitMetadata exp = LintIntentAnalyzer.lookupExpectedActorMetadata(ctx.movie, uid, tagHint, cmd.teamId);
        MovieLinter.UnitIntentProfile prof = ctx.session != null ? ctx.session.profiles.get(uidObj) : null;
        boolean ok = (exp != null)
                ? LintIntentAnalyzer.isMatchingActorIdentity(exp, live, cmd.teamId, ctx.tracker, ctx.liveUnits)
                : !LintIntentAnalyzer.conflictsWithIntent(live, cmd, prof, ctx.session);
        if (ok) {
            ctx.claimedTickActorIds.add(uidObj);
            if (ctx.session != null) {
                ctx.session.directlyMatchedOriginalIds.add(uidObj);
            }
        }
    }

    private static boolean lintActorUnitIds(
            TickLintContext ctx, TasCommand cmd, long[] newUnitIds, String[] newUnitTags) {
        Set<Long> claimedActorIds = new HashSet<Long>(ctx.claimedTickActorIds);
        for (int i = 0; i < cmd.unitIds.length; i++) {
            UnitTracker.LiveUnitInfo live = ctx.liveById.get(Long.valueOf(cmd.unitIds[i]));
            if (live != null && live.teamId == cmd.teamId && live.orderable && !live.cannotBeOrdered) {
                String tagHint = (cmd.unitTags != null && i < cmd.unitTags.length) ? cmd.unitTags[i] : null;
                UnitMetadata exp = LintIntentAnalyzer.lookupExpectedActorMetadata(
                        ctx.movie, cmd.unitIds[i], tagHint, cmd.teamId);
                if (exp == null || LintIntentAnalyzer.isMatchingActorIdentity(
                        exp, live, cmd.teamId, ctx.tracker, ctx.liveUnits)) {
                    claimedActorIds.add(Long.valueOf(cmd.unitIds[i]));
                }
            }
        }

        ActorCommandState state = new ActorCommandState(cmd, claimedActorIds, newUnitIds, newUnitTags);
        boolean changed = false;
        for (int i = 0; i < cmd.unitIds.length; i++) {
            long uid = cmd.unitIds[i];
            String tagHint = (cmd.unitTags != null && i < cmd.unitTags.length) ? cmd.unitTags[i] : null;
            UnitMetadata expected = LintIntentAnalyzer.lookupExpectedActorMetadata(
                    ctx.movie, uid, tagHint, cmd.teamId);
            UnitTracker.LiveUnitInfo actual = ctx.liveById.get(Long.valueOf(uid));
            ActorSlot slot = new ActorSlot(i, uid, tagHint, expected, actual);
            changed |= lintSingleActorSlot(ctx, state, slot);
        }
        return changed;
    }

    private static boolean lintSingleActorSlot(TickLintContext ctx, ActorCommandState state, ActorSlot slot) {
        if (slot.expected == null && ctx.session != null && ctx.session.stickyIdMap.containsKey(slot.uidObj)) {
            int stickyState = tryHandleStickyActor(ctx, state, slot);
            if (stickyState != STICKY_NOT_HANDLED) {
                return stickyState == STICKY_HANDLED_CHANGED;
            }
        }
        if (slot.actual == null) {
            return handleMissingActor(ctx, state, slot);
        }
        if (slot.expected != null && !LintIntentAnalyzer.isMatchingActorIdentity(
                slot.expected, slot.actual, state.cmd.teamId, ctx.tracker, ctx.liveUnits)) {
            return handleShiftedActor(ctx, state, slot);
        }
        if (slot.expected == null && ctx.session != null
                && (ctx.session.claimedRemapTargets.contains(slot.uidObj)
                        || LintIntentAnalyzer.conflictsWithIntent(
                                slot.actual, state.cmd, ctx.session.profiles.get(slot.uidObj), ctx.session))) {
            return handleUntaggedCollisionActor(ctx, state, slot);
        }
        if (slot.actual.teamId != state.cmd.teamId) {
            return handleWrongTeamActor(ctx, state, slot);
        }
        if (!slot.actual.orderable || slot.actual.cannotBeOrdered) {
            return handleNonOrderableActor(ctx, state, slot);
        }
        return false;
    }

    private static int tryHandleStickyActor(TickLintContext ctx, ActorCommandState state, ActorSlot slot) {
        Long mappedObj = ctx.session.stickyIdMap.get(slot.uidObj);
        long mappedId = mappedObj != null ? mappedObj.longValue() : -1L;
        UnitTracker.LiveUnitInfo mappedLive = mappedId >= 0L ? ctx.liveById.get(Long.valueOf(mappedId)) : null;
        if (mappedLive != null && mappedLive.teamId == state.cmd.teamId
                && mappedLive.orderable && !mappedLive.cannotBeOrdered) {
            String mappedTag = ctx.tracker != null ? ctx.tracker.getTagForId(mappedId) : null;
            UnitTracker.RemapMatch sticky = new UnitTracker.RemapMatch(
                    mappedId, mappedTag, LintUntaggedMatcher.REASON_STICKY, 0.0);
            long proposedId = applyActorProposal(state, slot, sticky, true);
            boolean changed = false;
            if (proposedId >= 0L) {
                changed = true;
                ctx.claimedTickActorIds.add(Long.valueOf(proposedId));
                ctx.tickRemapByOrigId.put(slot.uidObj, sticky);
            }
            ctx.outIssues.add(new MovieLinter.LintIssue(
                    ctx.tick, state.cmd.seq, SEV_ERROR, "SHIFTED_ACTOR", slot.fieldName, slot.uid,
                    slot.tagHint, mappedLive.unitType, slot.actual != null ? slot.actual.unitType : null,
                    mappedId, mappedTag, LintUntaggedMatcher.REASON_STICKY,
                    ACTOR_PREFIX + slot.uid + " followed sticky remap -> #" + mappedId
                            + (mappedTag != null ? (" (" + mappedTag + ")") : "") + " at T" + ctx.tick + "."));
            return changed ? STICKY_HANDLED_CHANGED : STICKY_HANDLED_UNCHANGED;
        }
        if (mappedId >= 0L && ctx.seenUnitIds != null && ctx.seenUnitIds.contains(Long.valueOf(mappedId))) {
            String mappedTag = ctx.tracker != null ? ctx.tracker.getTagForId(mappedId) : null;
            UnitTracker.RemapMatch deadSticky = new UnitTracker.RemapMatch(
                    mappedId, mappedTag, LintUntaggedMatcher.REASON_STICKY_DEAD, 0.0);
            long proposedId = applyActorProposal(state, slot, deadSticky, true);
            boolean changed = false;
            if (proposedId >= 0L) {
                changed = true;
                ctx.tickRemapByOrigId.put(slot.uidObj, deadSticky);
            }
            ctx.outIssues.add(new MovieLinter.LintIssue(
                    ctx.tick, state.cmd.seq, SEV_ERROR, "DEAD_ACTOR", slot.fieldName, slot.uid,
                    slot.tagHint, null, null,
                    proposedId >= 0L ? proposedId : -1L,
                    mappedTag,
                    proposedId >= 0L ? LintUntaggedMatcher.REASON_STICKY_DEAD : null,
                    "Remapped actor #" + slot.uid + " (-> #" + mappedId
                            + (mappedTag != null ? (" " + mappedTag) : "")
                            + ") died before T" + ctx.tick + "."));
            return changed ? STICKY_HANDLED_CHANGED : STICKY_HANDLED_UNCHANGED;
        }
        return STICKY_NOT_HANDLED;
    }

    private static boolean handleShiftedActor(TickLintContext ctx, ActorCommandState state, ActorSlot slot) {
        UnitTracker.RemapMatch match = ctx.tickRemapByOrigId.get(slot.uidObj);
        if (match == null && ctx.tracker != null) {
            match = ctx.tracker.findBestMatchDetailed(slot.expected, ctx.liveUnits, true, state.claimedActorIds);
        }
        long proposedId = applyAndRecordActorProposal(ctx, state, slot, match, true);
        ctx.outIssues.add(new MovieLinter.LintIssue(
                ctx.tick, state.cmd.seq, SEV_ERROR, "SHIFTED_ACTOR", slot.fieldName, slot.uid,
                slot.expected.tag, slot.expected.unitType, slot.actual.unitType,
                match != null ? match.unitId : -1L,
                match != null ? match.tag : null,
                match != null ? match.reason : null,
                "Unit ID #" + slot.uid + " shifted: expected " + slot.expected.tag + " (" + slot.expected.unitType
                        + TEAM_SEP + slot.expected.teamId + ") but live unit is (" + slot.actual.unitType
                        + TEAM_SEP + slot.actual.teamId + ")."));
        return proposedId >= 0L;
    }

    private static boolean handleUntaggedCollisionActor(TickLintContext ctx, ActorCommandState state, ActorSlot slot) {
        UnitTracker.RemapMatch match = ctx.tickRemapByOrigId.get(slot.uidObj);
        if (match == null) {
            match = ctx.findUntagged(slot.uid, state.cmd, state.cmd.teamId, true, false, state.claimedActorIds);
        }
        long proposedId = applyAndRecordActorProposal(ctx, state, slot, match, true);
        ctx.outIssues.add(new MovieLinter.LintIssue(
                ctx.tick, state.cmd.seq, SEV_ERROR, "SHIFTED_ACTOR", slot.fieldName, slot.uid,
                slot.tagHint, null, slot.actual.unitType,
                match != null ? match.unitId : -1L,
                match != null ? match.tag : null,
                match != null ? match.reason : null,
                "Untagged actor #" + slot.uid + " collided with (" + slot.actual.unitType
                        + ") at T" + ctx.tick + "."));
        return proposedId >= 0L;
    }

    private static boolean handleWrongTeamActor(TickLintContext ctx, ActorCommandState state, ActorSlot slot) {
        UnitTracker.RemapMatch match = ctx.tickRemapByOrigId.get(slot.uidObj);
        if (match == null) {
            if (ctx.tracker != null && slot.expected != null) {
                match = ctx.tracker.findBestMatchDetailed(slot.expected, ctx.liveUnits, true, state.claimedActorIds);
            } else if (slot.expected == null && ctx.session != null) {
                match = ctx.findUntagged(slot.uid, state.cmd, state.cmd.teamId, true, false, state.claimedActorIds);
            }
        }
        long proposedId = applyAndRecordActorProposal(ctx, state, slot, match, slot.expected == null);
        ctx.outIssues.add(new MovieLinter.LintIssue(
                ctx.tick, state.cmd.seq, SEV_ERROR, "WRONG_TEAM_ACTOR", slot.fieldName, slot.uid,
                slot.expected != null ? slot.expected.tag : slot.tagHint,
                slot.expected != null ? slot.expected.unitType : null,
                slot.actual.unitType,
                match != null ? match.unitId : -1L,
                match != null ? match.tag : null,
                match != null ? match.reason : null,
                ACTOR_PREFIX + slot.uid + " (" + slot.actual.unitType + ") belongs to team " + slot.actual.teamId
                        + ", expected command team " + state.cmd.teamId + "."));
        return proposedId >= 0L;
    }

    private static boolean handleNonOrderableActor(TickLintContext ctx, ActorCommandState state, ActorSlot slot) {
        UnitTracker.RemapMatch match = ctx.tickRemapByOrigId.get(slot.uidObj);
        if (match == null && slot.expected == null && ctx.session != null) {
            match = ctx.findUntagged(slot.uid, state.cmd, state.cmd.teamId, true, false, state.claimedActorIds);
        }
        long proposedId = applyAndRecordActorProposal(ctx, state, slot, match, true);
        ctx.outIssues.add(new MovieLinter.LintIssue(
                ctx.tick, state.cmd.seq, SEV_WARNING, "NON_ORDERABLE_ACTOR", slot.fieldName, slot.uid,
                slot.expected != null ? slot.expected.tag : slot.tagHint,
                slot.expected != null ? slot.expected.unitType : null,
                slot.actual.unitType,
                match != null ? match.unitId : -1L,
                match != null ? match.tag : null,
                match != null ? match.reason : null,
                ACTOR_PREFIX + slot.uid + " (" + slot.actual.unitType + ") is not orderable at T" + ctx.tick + "."));
        return proposedId >= 0L;
    }

    private static boolean handleMissingActor(TickLintContext ctx, ActorCommandState state, ActorSlot slot) {
        String category;
        String detail;
        boolean diedDirectly = ctx.seenUnitIds != null && ctx.seenUnitIds.contains(slot.uidObj);
        if (diedDirectly) {
            category = "DEAD_ACTOR";
            detail = ACTOR_PREFIX + slot.uid + " existed earlier in this replay and died before T" + ctx.tick + ".";
        } else if (slot.expected != null && ctx.tick < slot.expected.firstSeenTick) {
            category = "PRE_SPAWN_ACTOR";
            detail = ACTOR_PREFIX + slot.uid + " (" + slot.expected.tag + ") is not spawned until T"
                    + slot.expected.firstSeenTick + ".";
        } else {
            category = "MISSING_ACTOR";
            detail = ACTOR_PREFIX + slot.uid + (slot.expected != null ? (" (" + slot.expected.tag + ")") : "")
                    + " not found live at T" + ctx.tick + ".";
        }
        UnitTracker.RemapMatch match = ctx.tickRemapByOrigId.get(slot.uidObj);
        if (match == null) {
            match = resolveMissingActorMatch(ctx, state, slot, diedDirectly);
        }
        long applied = applyAndRecordActorProposal(ctx, state, slot, match, true);
        ctx.outIssues.add(new MovieLinter.LintIssue(
                ctx.tick, state.cmd.seq, SEV_ERROR, category, slot.fieldName, slot.uid,
                slot.expected != null ? slot.expected.tag : slot.tagHint,
                slot.expected != null ? slot.expected.unitType : null,
                null,
                match != null ? match.unitId : -1L,
                match != null ? match.tag : null,
                match != null ? match.reason : null,
                detail));
        return applied >= 0L;
    }

    private static UnitTracker.RemapMatch resolveMissingActorMatch(
            TickLintContext ctx, ActorCommandState state, ActorSlot slot, boolean diedDirectly) {
        if (ctx.tracker != null && slot.expected != null) {
            boolean exactSelfDied = diedDirectly
                    && slot.expected.tag != null
                    && slot.expected.tag.equals(ctx.tracker.getTagForId(slot.uid));
            if (!exactSelfDied) {
                return ctx.tracker.findBestMatchDetailed(slot.expected, ctx.liveUnits, true, state.claimedActorIds);
            }
            return null;
        }
        if (slot.expected == null && ctx.session != null && !diedDirectly) {
            return ctx.findUntagged(slot.uid, state.cmd, state.cmd.teamId, true, false, state.claimedActorIds);
        }
        return null;
    }

    private static long applyAndRecordActorProposal(
            TickLintContext ctx,
            ActorCommandState state,
            ActorSlot slot,
            UnitTracker.RemapMatch match,
            boolean updateTag) {
        long proposedId = applyActorProposal(state, slot, match, updateTag);
        if (proposedId >= 0L) {
            ctx.claimedTickActorIds.add(Long.valueOf(proposedId));
            ctx.tickRemapByOrigId.put(slot.uidObj, match);
        }
        return proposedId;
    }

    private static long applyActorProposal(
            ActorCommandState state, ActorSlot slot, UnitTracker.RemapMatch match, boolean updateTag) {
        long proposedId = match != null ? match.unitId : -1L;
        if (proposedId >= 0L && proposedId != slot.uid) {
            state.newUnitIds[slot.index] = proposedId;
            state.claimedActorIds.add(Long.valueOf(proposedId));
            if (updateTag && state.newUnitTags != null
                    && slot.index < state.newUnitTags.length && match.tag != null) {
                state.newUnitTags[slot.index] = match.tag;
            }
            return proposedId;
        }
        return -1L;
    }

    private static TasWaypoint lintWaypointTarget(TickLintContext ctx, TasCommand cmd) {
        if (cmd.waypoint == null || cmd.waypoint.targetUnitId < 0L) {
            return cmd.waypoint;
        }
        long tid = cmd.waypoint.targetUnitId;
        Long tidObj = Long.valueOf(tid);
        UnitMetadata expected = ctx.movie != null ? ctx.movie.getUnitMetadata(tid) : null;
        UnitTracker.LiveUnitInfo actual = ctx.liveById.get(tidObj);
        String wpType = cmd.waypoint.type;
        boolean enemyTargetMode = "attack".equals(wpType);
        boolean sameTeamTargetMode = isSameTeamWaypointType(wpType);

        Map<Long, Long> targetStickyMap = (ctx.session != null && enemyTargetMode)
                ? ctx.session.enemyStickyIdMap
                : (ctx.session != null ? ctx.session.stickyIdMap : null);
        if (expected == null && targetStickyMap != null && targetStickyMap.containsKey(tidObj)) {
            TasWaypoint stickyWp = tryResolveStickyWaypointTarget(
                    ctx, cmd, tid, targetStickyMap.get(tidObj), actual, wpType);
            if (stickyWp != null) {
                return stickyWp;
            }
        }
        if (actual == null) {
            return handleMissingWaypointTarget(
                    ctx, cmd, tid, tidObj, expected, wpType, sameTeamTargetMode, enemyTargetMode);
        }
        return handleLiveWaypointTarget(
                ctx, cmd, tid, expected, actual, wpType, sameTeamTargetMode, enemyTargetMode);
    }

    private static boolean isSameTeamWaypointType(String wpType) {
        return "repair".equals(wpType) || "loadInto".equals(wpType)
                || "loadUp".equals(wpType) || "follow".equals(wpType) || "guard".equals(wpType);
    }

    private static TasWaypoint handleLiveWaypointTarget(
            TickLintContext ctx,
            TasCommand cmd,
            long tid,
            UnitMetadata expected,
            UnitTracker.LiveUnitInfo actual,
            String wpType,
            boolean sameTeamTargetMode,
            boolean enemyTargetMode) {
        if (expected != null && (!expected.unitType.equals(actual.unitType) || expected.teamId != actual.teamId)) {
            UnitTracker.RemapMatch match = ctx.tracker != null
                    ? ctx.tracker.findBestMatchDetailed(expected, ctx.liveUnits, false, null)
                    : null;
            long proposedId = match != null ? match.unitId : -1L;
            ctx.outIssues.add(new MovieLinter.LintIssue(
                    ctx.tick, cmd.seq, SEV_ERROR, "SHIFTED_TARGET", FIELD_WP_TARGET, tid,
                    expected.tag, expected.unitType, actual.unitType,
                    proposedId,
                    match != null ? match.tag : null,
                    match != null ? match.reason : null,
                    WP_PREFIX + wpType + "' target #" + tid + " shifted: expected "
                            + expected.tag + " (" + expected.unitType + TEAM_SEP + expected.teamId
                            + ") but live unit is (" + actual.unitType + TEAM_SEP + actual.teamId + ")."));
            return (proposedId >= 0L && proposedId != tid) ? cmd.waypoint.withTargetUnitId(proposedId) : cmd.waypoint;
        }
        if (expected == null && ctx.session != null
                && ((sameTeamTargetMode && actual.teamId != cmd.teamId)
                        || (enemyTargetMode && (actual.teamId < 0 || actual.teamId == cmd.teamId)))) {
            UnitTracker.RemapMatch match = ctx.findUntagged(
                    tid, null, cmd.teamId, false, enemyTargetMode, null);
            long proposedId = match != null ? match.unitId : -1L;
            ctx.outIssues.add(new MovieLinter.LintIssue(
                    ctx.tick, cmd.seq, SEV_ERROR, "SHIFTED_TARGET", FIELD_WP_TARGET, tid,
                    null, null, actual.unitType,
                    proposedId,
                    match != null ? match.tag : null,
                    match != null ? match.reason : null,
                    WP_PREFIX + wpType + "' target #" + tid + " collided with team "
                            + actual.teamId + " (" + actual.unitType + ") at T" + ctx.tick + "."));
            return (proposedId >= 0L && proposedId != tid) ? cmd.waypoint.withTargetUnitId(proposedId) : cmd.waypoint;
        }
        return cmd.waypoint;
    }

    private static TasWaypoint tryResolveStickyWaypointTarget(
            TickLintContext ctx,
            TasCommand cmd,
            long tid,
            Long mapped,
            UnitTracker.LiveUnitInfo actual,
            String wpType) {
        if (mapped == null || mapped.longValue() == tid) {
            return null;
        }
        UnitTracker.LiveUnitInfo mappedLive = ctx.liveById.get(mapped);
        if (mappedLive != null) {
            String tag = ctx.tracker != null ? ctx.tracker.getTagForId(mapped.longValue()) : null;
            ctx.outIssues.add(new MovieLinter.LintIssue(
                    ctx.tick, cmd.seq, SEV_ERROR, "SHIFTED_TARGET", FIELD_WP_TARGET, tid,
                    null, mappedLive.unitType, actual != null ? actual.unitType : null,
                    mapped.longValue(), tag, LintUntaggedMatcher.REASON_STICKY,
                    WP_PREFIX + wpType + "' target #" + tid + " followed sticky remap -> #" + mapped + "."));
            return cmd.waypoint.withTargetUnitId(mapped.longValue());
        }
        if (ctx.seenUnitIds != null && ctx.seenUnitIds.contains(mapped)) {
            String tag = ctx.tracker != null ? ctx.tracker.getTagForId(mapped.longValue()) : null;
            ctx.outIssues.add(new MovieLinter.LintIssue(
                    ctx.tick, cmd.seq, SEV_ERROR, "DEAD_TARGET", FIELD_WP_TARGET, tid,
                    null, null, null,
                    mapped.longValue(), tag, LintUntaggedMatcher.REASON_STICKY_DEAD,
                    WP_PREFIX + wpType + "' remapped target #" + tid + " (-> #" + mapped
                            + (tag != null ? (" " + tag) : "") + ") died before T" + ctx.tick + "."));
            return cmd.waypoint.withTargetUnitId(mapped.longValue());
        }
        return null;
    }

    private static TasWaypoint handleMissingWaypointTarget(
            TickLintContext ctx,
            TasCommand cmd,
            long tid,
            Long tidObj,
            UnitMetadata expected,
            String wpType,
            boolean sameTeamTargetMode,
            boolean enemyTargetMode) {
        boolean diedDirectly = ctx.seenUnitIds != null && ctx.seenUnitIds.contains(tidObj);
        String category = diedDirectly ? "DEAD_TARGET" : "MISSING_TARGET";
        UnitTracker.RemapMatch match = null;
        if (ctx.tracker != null && expected != null) {
            match = ctx.tracker.findBestMatchDetailed(expected, ctx.liveUnits, false, null);
        } else if (expected == null && ctx.session != null && !diedDirectly
                && (sameTeamTargetMode || enemyTargetMode)) {
            match = ctx.findUntagged(tid, null, cmd.teamId, false, enemyTargetMode, null);
        }
        long proposedId = match != null ? match.unitId : -1L;
        ctx.outIssues.add(new MovieLinter.LintIssue(
                ctx.tick, cmd.seq, SEV_ERROR, category, FIELD_WP_TARGET, tid,
                expected != null ? expected.tag : null,
                expected != null ? expected.unitType : null,
                null,
                proposedId,
                match != null ? match.tag : null,
                match != null ? match.reason : null,
                WP_PREFIX + wpType + "' target unit #" + tid
                        + ("DEAD_TARGET".equals(category) ? " died before T" : " not found live at T")
                        + ctx.tick + "."));
        return (proposedId >= 0L && proposedId != tid) ? cmd.waypoint.withTargetUnitId(proposedId) : cmd.waypoint;
    }

    private static long lintActionTarget(TickLintContext ctx, TasCommand cmd) {
        if (cmd.actionTargetUnitId < 0L) {
            return cmd.actionTargetUnitId;
        }
        long atid = cmd.actionTargetUnitId;
        UnitMetadata expected = ctx.movie != null ? ctx.movie.getUnitMetadata(atid) : null;
        UnitTracker.LiveUnitInfo actual = ctx.liveById.get(Long.valueOf(atid));
        if (actual == null) {
            String category = (ctx.seenUnitIds != null && ctx.seenUnitIds.contains(Long.valueOf(atid)))
                    ? "DEAD_ACTION_TARGET"
                    : "MISSING_ACTION_TARGET";
            UnitTracker.RemapMatch match = (ctx.tracker != null && expected != null)
                    ? ctx.tracker.findBestMatchDetailed(expected, ctx.liveUnits, false, null)
                    : null;
            long proposedId = match != null ? match.unitId : -1L;
            ctx.outIssues.add(new MovieLinter.LintIssue(
                    ctx.tick, cmd.seq, SEV_ERROR, category, FIELD_ACTION_TARGET, atid,
                    expected != null ? expected.tag : null,
                    expected != null ? expected.unitType : null,
                    null,
                    proposedId,
                    match != null ? match.tag : null,
                    match != null ? match.reason : null,
                    "Action target unit #" + atid + " not found live at T" + ctx.tick + "."));
            return (proposedId >= 0L && proposedId != atid) ? proposedId : atid;
        }
        if (expected != null && (!expected.unitType.equals(actual.unitType) || expected.teamId != actual.teamId)) {
            UnitTracker.RemapMatch match = ctx.tracker != null
                    ? ctx.tracker.findBestMatchDetailed(expected, ctx.liveUnits, false, null)
                    : null;
            long proposedId = match != null ? match.unitId : -1L;
            ctx.outIssues.add(new MovieLinter.LintIssue(
                    ctx.tick, cmd.seq, SEV_ERROR, "SHIFTED_ACTION_TARGET", FIELD_ACTION_TARGET, atid,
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
}
