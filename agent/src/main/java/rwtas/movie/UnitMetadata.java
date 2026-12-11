package rwtas.movie;

/**
 * Immutable symbolic unit creation/identity metadata stored in {@code .rwtas} movies
 * alongside numeric Unit IDs to detect and help remap Unit ID shifts when early
 * production ticks are edited.
 */
public final class UnitMetadata {

    public final long unitId;
    public final String tag;
    public final String unitType;
    public final int teamId;
    public final int firstSeenTick;
    public final float spawnX;
    public final float spawnY;

    public UnitMetadata(
            long unitId,
            String tag,
            String unitType,
            int teamId,
            int firstSeenTick,
            float spawnX,
            float spawnY) {
        this.unitId = unitId;
        this.tag = tag != null ? tag : ("unit#" + unitId);
        this.unitType = unitType != null ? unitType : "unknown";
        this.teamId = teamId;
        this.firstSeenTick = Math.max(0, firstSeenTick);
        this.spawnX = spawnX;
        this.spawnY = spawnY;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof UnitMetadata)) {
            return false;
        }
        UnitMetadata o = (UnitMetadata) obj;
        return unitId == o.unitId
                && tag.equals(o.tag)
                && unitType.equals(o.unitType)
                && teamId == o.teamId
                && firstSeenTick == o.firstSeenTick
                && Float.floatToIntBits(spawnX) == Float.floatToIntBits(o.spawnX)
                && Float.floatToIntBits(spawnY) == Float.floatToIntBits(o.spawnY);
    }

    @Override
    public int hashCode() {
        int h = (int) (unitId ^ (unitId >>> 32));
        h = 31 * h + tag.hashCode();
        h = 31 * h + unitType.hashCode();
        h = 31 * h + teamId;
        h = 31 * h + firstSeenTick;
        return h;
    }

    @Override
    public String toString() {
        return tag + "(id=" + unitId + ",type=" + unitType + ",team=" + teamId
                + ",T" + firstSeenTick + "@(" + spawnX + "," + spawnY + "))";
    }
}
