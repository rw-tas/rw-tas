package rwtas.movie;

import rwtas.core.TasLogger;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Tracks live units across ticks to maintain deterministic symbolic tags
 * (e.g. {@code builder#1}, {@code tank#2}) and detect or help remap Unit ID shifts
 * when earlier production ticks in a {@code .rwtas} movie are edited.
 */
public final class UnitTracker {

    /** Lightweight snapshot of a currently live unit read from RW's engine. */
    public static final class LiveUnitInfo {
        public final long unitId;
        public final String unitType;
        public final int teamId;
        public final float x;
        public final float y;
        public final boolean orderable;
        public final boolean building;
        public final boolean cannotBeOrdered;

        public LiveUnitInfo(
                long unitId,
                String unitType,
                int teamId,
                float x,
                float y,
                boolean orderable,
                boolean building,
                boolean cannotBeOrdered) {
            this.unitId = unitId;
            this.unitType = unitType != null ? unitType : "unknown";
            this.teamId = teamId;
            this.x = x;
            this.y = y;
            this.orderable = orderable;
            this.building = building;
            this.cannotBeOrdered = cannotBeOrdered;
        }
    }

    private final Map<Long, UnitMetadata> knownById = new LinkedHashMap<Long, UnitMetadata>();
    private final Map<String, Integer> nextOrdinalByTeamType = new HashMap<String, Integer>();

    public synchronized void reset() {
        knownById.clear();
        nextOrdinalByTeamType.clear();
    }

    /**
     * Scans live units at {@code currentTick} and assigns deterministic symbolic tags
     * to any newly observed units.
     *
     * @return list of newly discovered units on this scan
     */
    public synchronized List<UnitMetadata> scan(List<LiveUnitInfo> liveUnits, int currentTick) {
        List<UnitMetadata> newlyDiscovered = new ArrayList<UnitMetadata>();
        if (liveUnits == null || liveUnits.isEmpty()) {
            return newlyDiscovered;
        }
        for (int i = 0; i < liveUnits.size(); i++) {
            LiveUnitInfo info = liveUnits.get(i);
            if (info == null) {
                continue;
            }
            Long key = Long.valueOf(info.unitId);
            if (knownById.containsKey(key)) {
                continue;
            }
            String counterKey = info.teamId + ":" + info.unitType;
            Integer prev = nextOrdinalByTeamType.get(counterKey);
            int ord = (prev != null ? prev.intValue() : 0) + 1;
            nextOrdinalByTeamType.put(counterKey, Integer.valueOf(ord));
            String tag = (info.teamId == 0 ? "" : ("t" + info.teamId + ":")) + info.unitType + "#" + ord;
            UnitMetadata meta = new UnitMetadata(
                    info.unitId,
                    tag,
                    info.unitType,
                    info.teamId,
                    currentTick,
                    info.x,
                    info.y);
            knownById.put(key, meta);
            newlyDiscovered.add(meta);
        }
        return newlyDiscovered;
    }

    /**
     * Resynchronizes tracker after loading a savestate at {@code restoredTick}:
     * drops units discovered strictly after {@code restoredTick}, recomputes per-type ordinals,
     * and scans the restored live unit list so all surviving units remain indexed.
     */
    public synchronized void resyncAfterSavestateLoad(List<LiveUnitInfo> liveUnits, int restoredTick) {
        Iterator<Map.Entry<Long, UnitMetadata>> it = knownById.entrySet().iterator();
        while (it.hasNext()) {
            UnitMetadata m = it.next().getValue();
            if (m.firstSeenTick > restoredTick) {
                it.remove();
            }
        }
        recomputeOrdinals();
        scan(liveUnits, restoredTick);
    }

    public synchronized UnitMetadata getById(long unitId) {
        return knownById.get(Long.valueOf(unitId));
    }

    public synchronized String getTagForId(long unitId) {
        UnitMetadata meta = knownById.get(Long.valueOf(unitId));
        return meta != null ? meta.tag : null;
    }

    public synchronized String[] resolveTagsForIds(long[] unitIds) {
        if (unitIds == null || unitIds.length == 0) {
            return null;
        }
        String[] tags = new String[unitIds.length];
        boolean any = false;
        for (int i = 0; i < unitIds.length; i++) {
            String tag = getTagForId(unitIds[i]);
            tags[i] = tag;
            if (tag != null) {
                any = true;
            }
        }
        return any ? tags : null;
    }

    /**
     * Validates a command's target unit IDs against the movie's symbolic {@link UnitMetadata}
     * and currently live units. Logs clear warnings if a Unit ID shift is detected (e.g. after
     * manual {@code .rwtas} edits), and optionally remaps shifted IDs by symbolic tag or
     * nearest matching live unit of the same type/team.
     *
     * @return number of shift/missing-unit warnings detected
     */
    public synchronized int validateAgainstMovie(
            TasCommand cmd,
            TasMovie movie,
            List<LiveUnitInfo> liveUnits,
            boolean autoRemap,
            long[] outResolvedIds) {
        if (cmd == null || cmd.unitIds.length == 0) {
            return 0;
        }
        Map<Long, LiveUnitInfo> liveById = new HashMap<Long, LiveUnitInfo>();
        if (liveUnits != null) {
            for (int i = 0; i < liveUnits.size(); i++) {
                LiveUnitInfo u = liveUnits.get(i);
                if (u != null) {
                    liveById.put(Long.valueOf(u.unitId), u);
                }
            }
        }

        int warnings = 0;
        for (int i = 0; i < cmd.unitIds.length; i++) {
            long id = cmd.unitIds[i];
            if (outResolvedIds != null && i < outResolvedIds.length) {
                outResolvedIds[i] = id;
            }
            UnitMetadata expected = movie != null ? movie.getUnitMetadata(id) : null;
            if (expected == null && movie != null && cmd.unitTags != null && i < cmd.unitTags.length && cmd.unitTags[i] != null) {
                expected = movie.findUnitMetadataByTag(cmd.unitTags[i]);
            }
            LiveUnitInfo actual = liveById.get(Long.valueOf(id));
            boolean mismatch = false;
            if (actual == null) {
                if (expected != null) {
                    mismatch = true;
                    warnings++;
                    TasLogger.warn("Unit ID shift/missing at T" + cmd.tick + ": unitId=" + id
                            + " (expected " + expected.tag + " type=" + expected.unitType + ") not found live.");
                }
            } else if (expected != null && (!expected.unitType.equals(actual.unitType)
                    || (expected.teamId != actual.teamId && !(expected.teamId < 0 && actual.teamId == cmd.teamId)))) {
                mismatch = true;
                warnings++;
                TasLogger.warn("Unit ID shift at T" + cmd.tick + ": unitId=" + id
                        + " expected " + expected.tag + " (" + expected.unitType + ",team=" + expected.teamId
                        + ") but found (" + actual.unitType + ",team=" + actual.teamId + ").");
            }

            if (mismatch && autoRemap && expected != null && outResolvedIds != null && i < outResolvedIds.length) {
                long remapped = findBestMatch(expected, liveUnits);
                if (remapped >= 0L) {
                    TasLogger.info("Remapped shifted unit " + expected.tag + ": " + id + " -> " + remapped);
                    outResolvedIds[i] = remapped;
                }
            }
        }
        return warnings;
    }

    /** Result of a symbolic or proximity unit remap lookup. */
    public static final class RemapMatch {
        public final long unitId;
        public final String tag;
        public final String reason;
        public final double distance;

        public RemapMatch(long unitId, String tag, String reason, double distance) {
            this.unitId = unitId;
            this.tag = tag;
            this.reason = reason;
            this.distance = distance;
        }
    }

    /** Finds the best matching live unit for a shifted {@link UnitMetadata} (by exact tag first, then nearest same team/type). */
    public synchronized long findBestMatch(UnitMetadata expected, List<LiveUnitInfo> liveUnits) {
        RemapMatch m = findBestMatchDetailed(expected, liveUnits, false, null);
        return m != null ? m.unitId : -1L;
    }

    /**
     * Finds the best matching live unit for a shifted {@link UnitMetadata} with match-reason metadata.
     *
     * @param expected         expected unit metadata (symbolic tag, type, team, spawn position)
     * @param liveUnits        currently live units on this tick
     * @param requireOrderable when {@code true}, restricts matches to orderable units ({@code orderable && !cannotBeOrdered})
     * @param excludeIds       optional set of unit IDs already claimed by other slots in the same command
     */
    public synchronized RemapMatch findBestMatchDetailed(
            UnitMetadata expected,
            List<LiveUnitInfo> liveUnits,
            boolean requireOrderable,
            Set<Long> excludeIds) {
        if (expected == null || liveUnits == null || liveUnits.isEmpty()) {
            return null;
        }
        Map<Long, LiveUnitInfo> liveById = new HashMap<Long, LiveUnitInfo>();
        for (int i = 0; i < liveUnits.size(); i++) {
            LiveUnitInfo u = liveUnits.get(i);
            if (u != null) {
                liveById.put(Long.valueOf(u.unitId), u);
            }
        }
        // 1) Exact symbolic tag match among currently tracked units that are still live.
        for (UnitMetadata m : knownById.values()) {
            Long key = Long.valueOf(m.unitId);
            if (expected.tag.equals(m.tag) && (excludeIds == null || !excludeIds.contains(key))) {
                LiveUnitInfo u = liveById.get(key);
                if (u != null && (!requireOrderable || (u.orderable && !u.cannotBeOrdered))) {
                    double dist = Math.hypot(u.x - expected.spawnX, u.y - expected.spawnY);
                    return new RemapMatch(u.unitId, m.tag, "symbolic_tag", dist);
                }
            }
        }
        // 2) Fallback: nearest live unit of same team and unitType to expected spawn coords.
        LiveUnitInfo best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (int i = 0; i < liveUnits.size(); i++) {
            LiveUnitInfo u = liveUnits.get(i);
            if (u == null) {
                continue;
            }
            if (excludeIds != null && excludeIds.contains(Long.valueOf(u.unitId))) {
                continue;
            }
            if (u.teamId != expected.teamId || !expected.unitType.equals(u.unitType)) {
                continue;
            }
            if (requireOrderable && (!u.orderable || u.cannotBeOrdered)) {
                continue;
            }
            double dx = u.x - expected.spawnX;
            double dy = u.y - expected.spawnY;
            double d2 = dx * dx + dy * dy;
            if (d2 < bestDistSq) {
                bestDistSq = d2;
                best = u;
            }
        }
        if (best != null) {
            return new RemapMatch(best.unitId, getTagForId(best.unitId), "nearest_type_team", Math.sqrt(bestDistSq));
        }
        return null;
    }

    public synchronized List<UnitMetadata> getAllKnownUnits() {
        return new ArrayList<UnitMetadata>(knownById.values());
    }

    private void recomputeOrdinals() {
        nextOrdinalByTeamType.clear();
        for (UnitMetadata m : knownById.values()) {
            String counterKey = m.teamId + ":" + m.unitType;
            Integer prev = nextOrdinalByTeamType.get(counterKey);
            nextOrdinalByTeamType.put(counterKey, Integer.valueOf((prev != null ? prev.intValue() : 0) + 1));
        }
    }
}
