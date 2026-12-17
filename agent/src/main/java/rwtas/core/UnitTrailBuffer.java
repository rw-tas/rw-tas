package rwtas.core;

import rwtas.movie.UnitTracker;
import rwtas.savestate.GreenzoneBuffer;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Agent-side strictly read-only tick ring buffer capturing mobile unit trajectories
 * and damage/kill combat hotspot events for the 2D Tactical Minimap (v1.2.0).
 *
 * <p>Never mutates engine state; automatically prunes entries strictly after {@code loadedTick}
 * on savestate reload / Greenzone rewind / Tick-0 anchor, resets on level load, enforces
 * conservative 64-bit/32-bit RAM caps, and disables automatically in multiplayer and
 * automated verification modes.</p>
 */
public final class UnitTrailBuffer {

    public static final int DEFAULT_SAMPLE_INTERVAL_TICKS = 10;

    public static final int DEFAULT_MAX_TOTAL_POINTS_64 = 60_000;
    public static final int DEFAULT_MAX_POINTS_PER_UNIT_64 = 300;
    public static final int DEFAULT_MAX_EVENTS_64 = 2_000;

    public static final int DEFAULT_MAX_TOTAL_POINTS_32 = 15_000;
    public static final int DEFAULT_MAX_POINTS_PER_UNIT_32 = 120;
    public static final int DEFAULT_MAX_EVENTS_32 = 500;

    private static final float MIN_MOVE_DIST_SQ = 4.0f;
    private static final float MIN_DAMAGE_DELTA = 0.5f;

    /** Immutable snapshot of a single live unit sampled at a simulation tick. */
    public static final class UnitSample {
        public final long unitId;
        public final int teamId;
        public final String unitType;
        public final float x;
        public final float y;
        public final float hp;
        public final float maxHp;
        public final boolean selected;
        public final boolean isBuilding;

        public UnitSample(
                long unitId,
                int teamId,
                String unitType,
                float x,
                float y,
                float hp,
                float maxHp,
                boolean selected,
                boolean isBuilding) {
            this.unitId = unitId;
            this.teamId = teamId;
            this.unitType = unitType != null ? unitType : "unknown";
            this.x = x;
            this.y = y;
            this.hp = hp;
            this.maxHp = maxHp;
            this.selected = selected;
            this.isBuilding = isBuilding;
        }
    }

    /** Immutable sampled position point along a unit's trajectory. */
    public static final class TrailPoint {
        public final int tick;
        public final float x;
        public final float y;

        public TrailPoint(int tick, float x, float y) {
            this.tick = tick;
            this.x = x;
            this.y = y;
        }
    }

    /** Immutable damage or kill combat hotspot event. */
    public static final class CombatEvent {
        public final int tick;
        public final float x;
        public final float y;
        public final int teamId;
        public final String unitType;
        public final long unitId;
        public final String kind;
        public final float amount;

        public CombatEvent(
                int tick,
                float x,
                float y,
                int teamId,
                String unitType,
                long unitId,
                String kind,
                float amount) {
            this.tick = tick;
            this.x = x;
            this.y = y;
            this.teamId = teamId;
            this.unitType = unitType != null ? unitType : "unknown";
            this.unitId = unitId;
            this.kind = kind != null ? kind : "damage";
            this.amount = amount;
        }
    }

    private static final class UnitTrack {
        final long unitId;
        int teamId;
        String unitType;
        final Deque<TrailPoint> points = new ArrayDeque<TrailPoint>();

        UnitTrack(long unitId, int teamId, String unitType) {
            this.unitId = unitId;
            this.teamId = teamId;
            this.unitType = unitType;
        }
    }

    private final int sampleIntervalTicks;
    private final int maxTotalPoints;
    private final int maxPointsPerUnit;
    private final int maxEvents;

    private volatile boolean enabled;
    private final Map<Long, UnitTrack> tracks = new LinkedHashMap<Long, UnitTrack>();
    private final Map<Long, UnitSample> lastBaseline = new HashMap<Long, UnitSample>();
    private final Deque<CombatEvent> events = new ArrayDeque<CombatEvent>();
    private int lastSampledTick = -1;
    private int totalPoints = 0;

    public UnitTrailBuffer(TasConfig config) {
        this(
                config != null && config.isEnabled() && config.isTrailBufferEnabled(),
                config != null ? config.getTrailSampleIntervalTicks() : DEFAULT_SAMPLE_INTERVAL_TICKS,
                defaultMaxTotalPoints(GreenzoneBuffer.is32BitJvm()),
                defaultMaxPointsPerUnit(GreenzoneBuffer.is32BitJvm()),
                defaultMaxEvents(GreenzoneBuffer.is32BitJvm()));
    }

    public UnitTrailBuffer(
            boolean enabled,
            int sampleIntervalTicks,
            int maxTotalPoints,
            int maxPointsPerUnit,
            int maxEvents) {
        this.sampleIntervalTicks = Math.max(1, sampleIntervalTicks);
        this.maxTotalPoints = Math.max(16, maxTotalPoints);
        this.maxPointsPerUnit = Math.max(2, maxPointsPerUnit);
        this.maxEvents = Math.max(8, maxEvents);
        this.enabled = enabled && sampleIntervalTicks > 0;
    }

    public static int defaultMaxTotalPoints(boolean is32BitJvm) {
        return is32BitJvm ? DEFAULT_MAX_TOTAL_POINTS_32 : DEFAULT_MAX_TOTAL_POINTS_64;
    }

    public static int defaultMaxPointsPerUnit(boolean is32BitJvm) {
        return is32BitJvm ? DEFAULT_MAX_POINTS_PER_UNIT_32 : DEFAULT_MAX_POINTS_PER_UNIT_64;
    }

    public static int defaultMaxEvents(boolean is32BitJvm) {
        return is32BitJvm ? DEFAULT_MAX_EVENTS_32 : DEFAULT_MAX_EVENTS_64;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        if (!enabled) {
            clear();
        }
    }

    public int getSampleIntervalTicks() {
        return sampleIntervalTicks;
    }

    public int getMaxTotalPoints() {
        return maxTotalPoints;
    }

    public int getMaxPointsPerUnit() {
        return maxPointsPerUnit;
    }

    public int getMaxEvents() {
        return maxEvents;
    }

    public synchronized int getTotalPoints() {
        return totalPoints;
    }

    public synchronized int getEventCount() {
        return events.size();
    }

    public synchronized int getTrackedUnitCount() {
        return tracks.size();
    }

    public synchronized boolean shouldSampleAtTick(int tick) {
        if (!enabled || tick < 0) {
            return false;
        }
        if (tick == lastSampledTick) {
            return false;
        }
        return lastSampledTick < 0 || tick == 0 || (tick % sampleIntervalTicks == 0);
    }

    /** Records a read-only unit position sample and derives damage/kill hotspots from the prior snapshot. */
    public synchronized void recordSample(int tick, List<UnitSample> liveUnits) {
        if (!enabled || tick < 0 || liveUnits == null) {
            return;
        }
        if (lastSampledTick >= 0 && tick < lastSampledTick) {
            pruneEntriesStrictlyAfterLocked(tick);
            lastBaseline.clear();
            lastSampledTick = -1;
        }

        Map<Long, UnitSample> currentById = new HashMap<Long, UnitSample>(liveUnits.size() * 2 + 1);
        for (int i = 0; i < liveUnits.size(); i++) {
            UnitSample u = liveUnits.get(i);
            if (u != null) {
                currentById.put(Long.valueOf(u.unitId), u);
            }
        }

        boolean compareAgainstBaseline = (lastSampledTick >= 0 && tick > lastSampledTick);
        if (compareAgainstBaseline) {
            for (UnitSample prev : lastBaseline.values()) {
                if (!currentById.containsKey(Long.valueOf(prev.unitId))) {
                    appendEventLocked(new CombatEvent(
                            tick,
                            prev.x,
                            prev.y,
                            prev.teamId,
                            prev.unitType,
                            prev.unitId,
                            "kill",
                            Math.max(0.0f, prev.hp)));
                }
            }
        }

        for (int i = 0; i < liveUnits.size(); i++) {
            UnitSample u = liveUnits.get(i);
            if (u == null) {
                continue;
            }
            Long key = Long.valueOf(u.unitId);
            if (compareAgainstBaseline) {
                UnitSample prev = lastBaseline.get(key);
                if (prev != null) {
                    float dmg = prev.hp - u.hp;
                    if (dmg >= MIN_DAMAGE_DELTA) {
                        appendEventLocked(new CombatEvent(
                                tick,
                                u.x,
                                u.y,
                                u.teamId,
                                u.unitType,
                                u.unitId,
                                "damage",
                                dmg));
                    }
                }
            }
            if (!u.isBuilding) {
                appendTrackPointLocked(u, tick);
            }
        }

        lastBaseline.clear();
        lastBaseline.putAll(currentById);
        lastSampledTick = tick;
    }

    /**
     * Prunes all trajectory points and combat events strictly after {@code loadedTick}
     * and resets the HP/alive baseline from the freshly restored match state so savestate
     * loads and Greenzone rewinds never emit bogus teleport trails or false kill hotspots.
     */
    public synchronized void pruneAfterTick(int loadedTick, List<UnitSample> restoredUnits) {
        int safeTick = Math.max(0, loadedTick);
        pruneEntriesStrictlyAfterLocked(safeTick);
        if (safeTick == 0) {
            events.clear();
        }
        lastBaseline.clear();
        if (enabled && restoredUnits != null) {
            for (int i = 0; i < restoredUnits.size(); i++) {
                UnitSample u = restoredUnits.get(i);
                if (u != null) {
                    lastBaseline.put(Long.valueOf(u.unitId), u);
                }
            }
            lastSampledTick = safeTick;
        } else {
            lastSampledTick = -1;
        }
    }

    public synchronized void resetForNewLevel() {
        clear();
    }

    public synchronized void clear() {
        tracks.clear();
        lastBaseline.clear();
        events.clear();
        totalPoints = 0;
        lastSampledTick = -1;
    }

    /** Returns a snapshot copy of points for a specific unit (for tests/inspection). */
    public synchronized List<TrailPoint> getPointsForUnit(long unitId) {
        UnitTrack tr = tracks.get(Long.valueOf(unitId));
        return tr != null ? new ArrayList<TrailPoint>(tr.points) : new ArrayList<TrailPoint>();
    }

    /** Returns a snapshot copy of all recorded combat/kill hotspot events. */
    public synchronized List<CombatEvent> getEventsSnapshot() {
        return new ArrayList<CombatEvent>(events);
    }

    /**
     * Builds the JSON-RPC telemetry map for {@code memory.trails}.
     */
    public synchronized Map<String, Object> buildTelemetryMap(
            int currentTick,
            String scope,
            Set<Long> explicitUnitIds,
            int playerTeamId,
            Set<Long> selectedUnitIds,
            UnitTracker tracker,
            int sinceTick,
            int maxPointsPerUnitLimit,
            int maxEventsLimit,
            boolean includeEvents) {
        String normScope = normalizeScope(scope);
        int ptCap = maxPointsPerUnitLimit > 0 ? Math.min(maxPointsPerUnitLimit, 500) : 200;
        int evCap = maxEventsLimit > 0 ? Math.min(maxEventsLimit, 1000) : 300;
        int minTick = Math.max(0, sinceTick);

        List<Object> trailList = new ArrayList<Object>();
        for (UnitTrack tr : tracks.values()) {
            if (tr.points.isEmpty()) {
                continue;
            }
            Long idObj = Long.valueOf(tr.unitId);
            boolean isSelected = selectedUnitIds != null && selectedUnitIds.contains(idObj);
            if (!matchesScope(tr, idObj, isSelected, normScope, explicitUnitIds, playerTeamId)) {
                continue;
            }
            List<Object> pts = encodeTrackPoints(tr.points, minTick, ptCap);
            if (pts.isEmpty()) {
                continue;
            }
            String tag = tracker != null ? tracker.getTagForId(tr.unitId) : null;
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("unitId", idObj);
            row.put("tag", tag != null ? tag : "");
            row.put("type", tr.unitType);
            row.put("team", Integer.valueOf(tr.teamId));
            row.put("selected", Boolean.valueOf(isSelected));
            row.put("points", pts);
            trailList.add(row);
        }

        List<Object> eventList = new ArrayList<Object>();
        if (includeEvents && !events.isEmpty()) {
            List<CombatEvent> filtered = new ArrayList<CombatEvent>();
            for (CombatEvent ev : events) {
                if (ev.tick >= minTick) {
                    filtered.add(ev);
                }
            }
            int startIdx = Math.max(0, filtered.size() - evCap);
            for (int i = startIdx; i < filtered.size(); i++) {
                CombatEvent ev = filtered.get(i);
                Map<String, Object> row = new LinkedHashMap<String, Object>();
                row.put("tick", Integer.valueOf(ev.tick));
                row.put("x", Float.valueOf(ev.x));
                row.put("y", Float.valueOf(ev.y));
                row.put("team", Integer.valueOf(ev.teamId));
                row.put("type", ev.unitType);
                row.put("unitId", Long.valueOf(ev.unitId));
                row.put("kind", ev.kind);
                row.put("amount", Float.valueOf(ev.amount));
                eventList.add(row);
            }
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("tick", Integer.valueOf(currentTick));
        out.put("enabled", Boolean.valueOf(enabled));
        out.put("sampleInterval", Integer.valueOf(sampleIntervalTicks));
        out.put("scope", normScope);
        out.put("totalPoints", Integer.valueOf(totalPoints));
        out.put("maxTotalPoints", Integer.valueOf(maxTotalPoints));
        out.put("eventCount", Integer.valueOf(events.size()));
        out.put("maxEvents", Integer.valueOf(maxEvents));
        out.put("trails", trailList);
        out.put("events", eventList);
        return out;
    }

    public static String normalizeScope(String raw) {
        if (raw == null) {
            return "all";
        }
        String low = raw.trim().toLowerCase(Locale.ROOT);
        if ("selected".equals(low)) {
            return "selected";
        }
        if ("player".equals(low)) {
            return "player";
        }
        return "all";
    }

    private static boolean matchesScope(
            UnitTrack tr,
            Long idObj,
            boolean isSelected,
            String scope,
            Set<Long> explicitUnitIds,
            int playerTeamId) {
        if (explicitUnitIds != null && !explicitUnitIds.isEmpty()) {
            return explicitUnitIds.contains(idObj);
        }
        if ("selected".equals(scope)) {
            return isSelected;
        }
        if ("player".equals(scope)) {
            return tr.teamId == playerTeamId;
        }
        return true;
    }

    private static List<Object> encodeTrackPoints(Deque<TrailPoint> points, int minTick, int cap) {
        List<TrailPoint> matching = new ArrayList<TrailPoint>(points.size());
        for (TrailPoint p : points) {
            if (p.tick >= minTick) {
                matching.add(p);
            }
        }
        int start = Math.max(0, matching.size() - cap);
        List<Object> out = new ArrayList<Object>(matching.size() - start);
        for (int i = start; i < matching.size(); i++) {
            TrailPoint p = matching.get(i);
            List<Object> tuple = new ArrayList<Object>(3);
            tuple.add(Integer.valueOf(p.tick));
            tuple.add(Float.valueOf(p.x));
            tuple.add(Float.valueOf(p.y));
            out.add(tuple);
        }
        return out;
    }

    private void appendTrackPointLocked(UnitSample u, int tick) {
        Long key = Long.valueOf(u.unitId);
        UnitTrack tr = tracks.get(key);
        if (tr == null) {
            tr = new UnitTrack(u.unitId, u.teamId, u.unitType);
            tracks.put(key, tr);
        } else {
            tr.teamId = u.teamId;
            tr.unitType = u.unitType;
        }
        TrailPoint last = tr.points.peekLast();
        if (last != null) {
            if (last.tick == tick) {
                return;
            }
            float dx = u.x - last.x;
            float dy = u.y - last.y;
            if ((dx * dx + dy * dy) < MIN_MOVE_DIST_SQ) {
                return;
            }
        }
        tr.points.addLast(new TrailPoint(tick, u.x, u.y));
        totalPoints++;
        while (tr.points.size() > maxPointsPerUnit) {
            tr.points.removeFirst();
            totalPoints--;
        }
        evictOldestGlobalPointsIfOverCapLocked();
    }

    private void evictOldestGlobalPointsIfOverCapLocked() {
        while (totalPoints > maxTotalPoints && !tracks.isEmpty()) {
            UnitTrack oldestTrack = null;
            int oldestTick = Integer.MAX_VALUE;
            for (UnitTrack tr : tracks.values()) {
                TrailPoint head = tr.points.peekFirst();
                if (head != null && head.tick < oldestTick) {
                    oldestTick = head.tick;
                    oldestTrack = tr;
                }
            }
            if (oldestTrack == null) {
                break;
            }
            oldestTrack.points.removeFirst();
            totalPoints--;
            if (oldestTrack.points.isEmpty()) {
                tracks.remove(Long.valueOf(oldestTrack.unitId));
            }
        }
    }

    private void appendEventLocked(CombatEvent ev) {
        events.addLast(ev);
        while (events.size() > maxEvents) {
            events.removeFirst();
        }
    }

    private void pruneEntriesStrictlyAfterLocked(int cutoffTick) {
        Iterator<Map.Entry<Long, UnitTrack>> it = tracks.entrySet().iterator();
        while (it.hasNext()) {
            UnitTrack tr = it.next().getValue();
            while (!tr.points.isEmpty() && tr.points.peekLast().tick > cutoffTick) {
                tr.points.removeLast();
                totalPoints--;
            }
            if (tr.points.isEmpty()) {
                it.remove();
            }
        }
        while (!events.isEmpty() && events.peekLast().tick > cutoffTick) {
            events.removeLast();
        }
        if (totalPoints < 0) {
            totalPoints = 0;
        }
    }
}
