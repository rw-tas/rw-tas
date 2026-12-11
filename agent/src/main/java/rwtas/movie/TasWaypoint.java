package rwtas.movie;

/**
 * Immutable pure-data representation of an RW unit waypoint (move, attack, build, repair,
 * load, unload, reclaim, attackMove, patrol, guard, follow, etc.).
 */
public final class TasWaypoint {

    public final String type;
    public final String buildType;
    public final int buildQueueIndex;
    public final float x;
    public final float y;
    public final long targetUnitId;
    public final boolean forceHighPriority;
    public final float extraX;
    public final float extraY;
    public final boolean flagM;
    public final boolean addedByAction;
    public final String waypointActionId;

    public TasWaypoint(
            String type,
            String buildType,
            int buildQueueIndex,
            float x,
            float y,
            long targetUnitId,
            boolean forceHighPriority,
            float extraX,
            float extraY,
            boolean flagM,
            boolean addedByAction,
            String waypointActionId) {
        this.type = type != null ? type : "move";
        this.buildType = (buildType != null && !buildType.isEmpty()) ? buildType : null;
        this.buildQueueIndex = buildQueueIndex;
        this.x = x;
        this.y = y;
        this.targetUnitId = targetUnitId;
        this.forceHighPriority = forceHighPriority;
        this.extraX = extraX;
        this.extraY = extraY;
        this.flagM = flagM;
        this.addedByAction = addedByAction;
        this.waypointActionId = (waypointActionId != null && !waypointActionId.isEmpty()) ? waypointActionId : null;
    }

    public static TasWaypoint move(float x, float y) {
        return new TasWaypoint("move", null, 1, x, y, -1L, false, -1.0f, -1.0f, false, false, null);
    }

    public static TasWaypoint attackMove(float x, float y) {
        return new TasWaypoint("attackMove", null, 1, x, y, -1L, false, -1.0f, -1.0f, false, false, null);
    }

    public static TasWaypoint patrol(float x, float y) {
        return new TasWaypoint("patrol", null, 1, x, y, -1L, false, -1.0f, -1.0f, false, false, null);
    }

    public static TasWaypoint build(String buildType, float x, float y, int buildQueueIndex) {
        return new TasWaypoint("build", buildType, buildQueueIndex, x, y, -1L, false, -1.0f, -1.0f, false, false, null);
    }

    public static TasWaypoint targetUnit(String type, long targetUnitId) {
        return new TasWaypoint(type, null, 1, 1.0f, 1.0f, targetUnitId, false, -1.0f, -1.0f, false, false, null);
    }

    public TasWaypoint withTargetUnitId(long newTargetUnitId) {
        return new TasWaypoint(
                type,
                buildType,
                buildQueueIndex,
                x,
                y,
                newTargetUnitId,
                forceHighPriority,
                extraX,
                extraY,
                flagM,
                addedByAction,
                waypointActionId);
    }

    private static boolean strEq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof TasWaypoint)) {
            return false;
        }
        TasWaypoint o = (TasWaypoint) obj;
        return strEq(type, o.type)
                && strEq(buildType, o.buildType)
                && buildQueueIndex == o.buildQueueIndex
                && Float.floatToIntBits(x) == Float.floatToIntBits(o.x)
                && Float.floatToIntBits(y) == Float.floatToIntBits(o.y)
                && targetUnitId == o.targetUnitId
                && forceHighPriority == o.forceHighPriority
                && Float.floatToIntBits(extraX) == Float.floatToIntBits(o.extraX)
                && Float.floatToIntBits(extraY) == Float.floatToIntBits(o.extraY)
                && flagM == o.flagM
                && addedByAction == o.addedByAction
                && strEq(waypointActionId, o.waypointActionId);
    }

    @Override
    public int hashCode() {
        int h = type.hashCode();
        h = 31 * h + (buildType != null ? buildType.hashCode() : 0);
        h = 31 * h + buildQueueIndex;
        h = 31 * h + Float.floatToIntBits(x);
        h = 31 * h + Float.floatToIntBits(y);
        h = 31 * h + (int) (targetUnitId ^ (targetUnitId >>> 32));
        h = 31 * h + (forceHighPriority ? 1 : 0);
        h = 31 * h + Float.floatToIntBits(extraX);
        h = 31 * h + Float.floatToIntBits(extraY);
        h = 31 * h + (flagM ? 1 : 0);
        h = 31 * h + (addedByAction ? 1 : 0);
        h = 31 * h + (waypointActionId != null ? waypointActionId.hashCode() : 0);
        return h;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append(type);
        if (buildType != null) {
            sb.append(':').append(buildType);
        }
        if (targetUnitId >= 0L) {
            sb.append("->#").append(targetUnitId);
        } else {
            sb.append('@').append('(').append(x).append(',').append(y).append(')');
        }
        return sb.toString();
    }
}
