package rwtas.movie;

import java.util.Arrays;

/**
 * Immutable tick-indexed engine command captured from or injected into RW's {@code CommandController}.
 *
 * <p>Stores clean, human-editable fields (unit IDs, optional symbolic unit tags, waypoint,
 * action ID/target, attack mode, rally point, queue/cancel/stop flags, system fields) with
 * exact IEEE-754 float preservation.</p>
 */
public final class TasCommand {

    public static final String EMPTY_ACTION_SENTINEL = "-1";

    public final int tick;
    public final int seq;
    public final int teamId;
    public final Integer commandingPlayerId;
    public final long[] unitIds;
    public final String[] unitTags;
    public final TasWaypoint waypoint;
    public final String actionId;
    public final Float actionX;
    public final Float actionY;
    public final long actionTargetUnitId;
    public final String attackMode;
    public final Float rallyX;
    public final Float rallyY;
    public final boolean stop;
    public final boolean addToQueue;
    public final boolean replaceActive;
    public final boolean stopOrUndo;
    public final boolean dedupWaypoint;
    public final short sharedControlMask;
    public final boolean systemCommand;
    public final float systemStepRate;
    public final float systemFloatT;
    public final int systemAction;

    public TasCommand(
            int tick,
            int seq,
            int teamId,
            Integer commandingPlayerId,
            long[] unitIds,
            String[] unitTags,
            TasWaypoint waypoint,
            String actionId,
            Float actionX,
            Float actionY,
            long actionTargetUnitId,
            String attackMode,
            Float rallyX,
            Float rallyY,
            boolean stop,
            boolean addToQueue,
            boolean replaceActive,
            boolean stopOrUndo,
            boolean dedupWaypoint,
            short sharedControlMask,
            boolean systemCommand,
            float systemStepRate,
            float systemFloatT,
            int systemAction) {
        this.tick = Math.max(0, tick);
        this.seq = Math.max(0, seq);
        this.teamId = teamId;
        this.commandingPlayerId = commandingPlayerId;
        this.unitIds = unitIds != null ? unitIds.clone() : new long[0];
        this.unitTags = unitTags != null ? unitTags.clone() : null;
        this.waypoint = waypoint;
        this.actionId = normalizeActionId(actionId);
        this.actionX = actionX;
        this.actionY = actionY;
        this.actionTargetUnitId = actionTargetUnitId;
        this.attackMode = (attackMode != null && !attackMode.isEmpty()) ? attackMode : null;
        this.rallyX = rallyX;
        this.rallyY = rallyY;
        this.stop = stop;
        this.addToQueue = addToQueue;
        this.replaceActive = replaceActive;
        this.stopOrUndo = stopOrUndo;
        this.dedupWaypoint = dedupWaypoint;
        this.sharedControlMask = sharedControlMask;
        this.systemCommand = systemCommand;
        this.systemStepRate = systemStepRate;
        this.systemFloatT = systemFloatT;
        this.systemAction = systemAction;
    }

    public static String normalizeActionId(String raw) {
        if (raw == null || raw.isEmpty() || EMPTY_ACTION_SENTINEL.equals(raw)) {
            return null;
        }
        return raw;
    }

    /** True when the command has no gameplay payload at all (e.g. aborted UI creation). */
    public boolean isNoOp() {
        return waypoint == null
                && actionId == null
                && !stop
                && attackMode == null
                && rallyX == null
                && rallyY == null
                && !systemCommand;
    }

    public TasCommand withTickAndSeq(int newTick, int newSeq) {
        return new TasCommand(
                newTick, newSeq, teamId, commandingPlayerId, unitIds, unitTags,
                waypoint, actionId, actionX, actionY, actionTargetUnitId,
                attackMode, rallyX, rallyY, stop, addToQueue, replaceActive,
                stopOrUndo, dedupWaypoint, sharedControlMask, systemCommand,
                systemStepRate, systemFloatT, systemAction);
    }

    public TasCommand withRemappedUnitIds(long[] newUnitIds) {
        return new TasCommand(
                tick, seq, teamId, commandingPlayerId, newUnitIds, unitTags,
                waypoint, actionId, actionX, actionY, actionTargetUnitId,
                attackMode, rallyX, rallyY, stop, addToQueue, replaceActive,
                stopOrUndo, dedupWaypoint, sharedControlMask, systemCommand,
                systemStepRate, systemFloatT, systemAction);
    }

    public TasCommand withRemapped(
            long[] newUnitIds,
            String[] newUnitTags,
            TasWaypoint newWaypoint,
            long newActionTargetUnitId) {
        return new TasCommand(
                tick, seq, teamId, commandingPlayerId, newUnitIds, newUnitTags,
                newWaypoint, actionId, actionX, actionY, newActionTargetUnitId,
                attackMode, rallyX, rallyY, stop, addToQueue, replaceActive,
                stopOrUndo, dedupWaypoint, sharedControlMask, systemCommand,
                systemStepRate, systemFloatT, systemAction);
    }

    public String getSummaryKind() {
        if (systemCommand) {
            return "sys:" + systemAction;
        }
        if (waypoint != null) {
            return waypoint.buildType != null ? (waypoint.type + ":" + waypoint.buildType) : waypoint.type;
        }
        if (actionId != null) {
            return (stopOrUndo ? "cancel:" : "action:") + actionId;
        }
        if (stop) {
            return "stop";
        }
        if (attackMode != null) {
            return "mode:" + attackMode;
        }
        if (rallyX != null && rallyY != null) {
            return "rally";
        }
        return "noop";
    }

    private static boolean objEq(Object a, Object b) {
        return a == null ? b == null : a.equals(b);
    }

    private static boolean floatObjEq(Float a, Float b) {
        if (a == null && b == null) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        return Float.floatToIntBits(a.floatValue()) == Float.floatToIntBits(b.floatValue());
    }

    /**
     * Compares all gameplay-relevant command fields while ignoring display-only {@link #unitTags}.
     * Used by {@link TasMovie#findEarliestDiffTick} so cosmetic tag backfills/edits never invalidate
     * Greenzone snapshots.
     */
    public boolean equalsGameplay(TasCommand o) {
        if (this == o) {
            return true;
        }
        if (o == null) {
            return false;
        }
        return tick == o.tick
                && seq == o.seq
                && teamId == o.teamId
                && objEq(commandingPlayerId, o.commandingPlayerId)
                && Arrays.equals(unitIds, o.unitIds)
                && objEq(waypoint, o.waypoint)
                && objEq(actionId, o.actionId)
                && floatObjEq(actionX, o.actionX)
                && floatObjEq(actionY, o.actionY)
                && actionTargetUnitId == o.actionTargetUnitId
                && objEq(attackMode, o.attackMode)
                && floatObjEq(rallyX, o.rallyX)
                && floatObjEq(rallyY, o.rallyY)
                && stop == o.stop
                && addToQueue == o.addToQueue
                && replaceActive == o.replaceActive
                && stopOrUndo == o.stopOrUndo
                && dedupWaypoint == o.dedupWaypoint
                && sharedControlMask == o.sharedControlMask
                && systemCommand == o.systemCommand
                && Float.floatToIntBits(systemStepRate) == Float.floatToIntBits(o.systemStepRate)
                && Float.floatToIntBits(systemFloatT) == Float.floatToIntBits(o.systemFloatT)
                && systemAction == o.systemAction;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof TasCommand)) {
            return false;
        }
        TasCommand o = (TasCommand) obj;
        return equalsGameplay(o) && Arrays.equals(unitTags, o.unitTags);
    }

    @Override
    public int hashCode() {
        int h = tick;
        h = 31 * h + seq;
        h = 31 * h + teamId;
        h = 31 * h + Arrays.hashCode(unitIds);
        h = 31 * h + (waypoint != null ? waypoint.hashCode() : 0);
        h = 31 * h + (actionId != null ? actionId.hashCode() : 0);
        h = 31 * h + (stop ? 1 : 0);
        h = 31 * h + (addToQueue ? 1 : 0);
        h = 31 * h + (stopOrUndo ? 1 : 0);
        return h;
    }

    @Override
    public String toString() {
        return "Cmd{T" + tick + "#" + seq + " team=" + teamId + " " + getSummaryKind()
                + " units=" + Arrays.toString(unitIds) + "}";
    }
}
