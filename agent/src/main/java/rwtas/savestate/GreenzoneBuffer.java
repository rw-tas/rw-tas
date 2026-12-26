package rwtas.savestate;

import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * Rolling TAStudio-style in-RAM Greenzone cache indexed by exact simulation tick.
 *
 * <p>Automatically enforces both a snapshot count cap and a byte-budget cap (with a conservative
 * budget on 32-bit JVMs whose 2 GB address space is shared with OpenGL textures).</p>
 */
public final class GreenzoneBuffer {

    public static final int DEFAULT_INTERVAL_TICKS = 60;
    public static final int DEFAULT_MAX_SNAPSHOTS_64BIT = 2000;
    public static final int DEFAULT_MAX_SNAPSHOTS_32BIT = 256;
    public static final long DEFAULT_MAX_BYTES_64BIT = 128L * 1024L * 1024L;
    public static final long DEFAULT_MAX_BYTES_32BIT = 16L * 1024L * 1024L;

    private final int snapshotIntervalTicks;
    private final int maxSnapshots;
    private final long maxMemoryBytes;
    private final NavigableMap<Integer, Savestate> snapshots = new TreeMap<Integer, Savestate>();
    private long totalBytes;
    private long version;

    public GreenzoneBuffer(int snapshotIntervalTicks, int maxSnapshots, long maxMemoryBytes) {
        this.snapshotIntervalTicks = Math.max(0, snapshotIntervalTicks);
        this.maxSnapshots = Math.max(1, maxSnapshots);
        this.maxMemoryBytes = Math.max(64L * 1024L, maxMemoryBytes);
        this.totalBytes = 0L;
    }

    public static boolean is32BitJvm() {
        String dataModel = System.getProperty("sun.arch.data.model");
        if ("32".equals(dataModel)) {
            return true;
        }
        if ("64".equals(dataModel)) {
            return false;
        }
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        return "x86".equals(arch) || "i386".equals(arch) || "i586".equals(arch) || "i686".equals(arch);
    }

    public static int defaultMaxSnapshots(boolean is32Bit) {
        return is32Bit ? DEFAULT_MAX_SNAPSHOTS_32BIT : DEFAULT_MAX_SNAPSHOTS_64BIT;
    }

    public static long defaultMaxMemoryBytes(boolean is32Bit) {
        return is32Bit ? DEFAULT_MAX_BYTES_32BIT : DEFAULT_MAX_BYTES_64BIT;
    }

    public boolean isAutoCaptureEnabled() {
        return snapshotIntervalTicks > 0;
    }

    public boolean shouldAutoCapture(int tick) {
        return snapshotIntervalTicks > 0 && tick > 0 && (tick % snapshotIntervalTicks) == 0;
    }

    public synchronized void record(Savestate state) {
        if (state == null) {
            return;
        }
        Integer key = Integer.valueOf(state.getTick());
        Savestate prev = snapshots.put(key, state);
        if (prev != null) {
            totalBytes -= prev.getEstimatedTotalBytes();
        }
        totalBytes += state.getEstimatedTotalBytes();

        // Evict oldest snapshots until within both slot and memory budgets, never evicting the sole newest state.
        while (snapshots.size() > 1 && (snapshots.size() > maxSnapshots || totalBytes > maxMemoryBytes)) {
            Map.Entry<Integer, Savestate> oldest = snapshots.pollFirstEntry();
            if (oldest == null) {
                break;
            }
            totalBytes -= oldest.getValue().getEstimatedTotalBytes();
        }
        if (totalBytes < 0L) {
            recomputeTotalBytes();
        }
        version++;
    }

    public synchronized Savestate getExact(int tick) {
        return snapshots.get(Integer.valueOf(tick));
    }

    /** Returns the snapshot at {@code tick} or the closest earlier snapshot, or {@code null} if none. */
    public synchronized Savestate getAtOrBefore(int tick) {
        Map.Entry<Integer, Savestate> entry = snapshots.floorEntry(Integer.valueOf(tick));
        return entry != null ? entry.getValue() : null;
    }

    /** Returns the closest snapshot strictly earlier than {@code tick}, or {@code null} if none. */
    public synchronized Savestate getPreviousBefore(int tick) {
        Map.Entry<Integer, Savestate> entry = snapshots.lowerEntry(Integer.valueOf(tick));
        return entry != null ? entry.getValue() : null;
    }

    public synchronized Savestate getLatest() {
        Map.Entry<Integer, Savestate> entry = snapshots.lastEntry();
        return entry != null ? entry.getValue() : null;
    }

    /** Removes all snapshots strictly newer than {@code tick}. Returns the number removed. */
    public synchronized int truncateAfter(int tick) {
        NavigableMap<Integer, Savestate> tail = snapshots.tailMap(Integer.valueOf(tick), false);
        return removeAllFromSubmap(tail);
    }

    /** Removes all snapshots at or newer than {@code tick}. Returns the number removed. */
    public synchronized int truncateAtOrAfter(int tick) {
        NavigableMap<Integer, Savestate> tail = snapshots.tailMap(Integer.valueOf(tick), true);
        return removeAllFromSubmap(tail);
    }

    private int removeAllFromSubmap(NavigableMap<Integer, Savestate> submap) {
        int removed = 0;
        Iterator<Map.Entry<Integer, Savestate>> it = submap.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, Savestate> e = it.next();
            totalBytes -= e.getValue().getEstimatedTotalBytes();
            it.remove();
            removed++;
        }
        if (totalBytes < 0L) {
            recomputeTotalBytes();
        }
        if (removed > 0) {
            version++;
        }
        return removed;
    }

    public synchronized void clear() {
        boolean hadEntries = !snapshots.isEmpty();
        snapshots.clear();
        totalBytes = 0L;
        if (hadEntries) {
            version++;
        }
    }

    public synchronized int size() {
        return snapshots.size();
    }

    public synchronized long getTotalBytes() {
        return totalBytes;
    }

    /** Monotonic revision counter incremented whenever the Greenzone snapshot set changes. */
    public synchronized long getVersion() {
        return version;
    }

    public synchronized int getOldestTick() {
        return snapshots.isEmpty() ? -1 : snapshots.firstKey().intValue();
    }

    public synchronized int getNewestTick() {
        return snapshots.isEmpty() ? -1 : snapshots.lastKey().intValue();
    }

    /** Returns a sorted snapshot of all tick numbers currently cached in the Greenzone. */
    public synchronized java.util.List<Integer> getAvailableTicks() {
        return new java.util.ArrayList<Integer>(snapshots.keySet());
    }

    public int getSnapshotIntervalTicks() {
        return snapshotIntervalTicks;
    }

    public int getMaxSnapshots() {
        return maxSnapshots;
    }

    public long getMaxMemoryBytes() {
        return maxMemoryBytes;
    }

    private void recomputeTotalBytes() {
        long sum = 0L;
        for (Savestate s : snapshots.values()) {
            sum += s.getEstimatedTotalBytes();
        }
        totalBytes = sum;
    }
}
