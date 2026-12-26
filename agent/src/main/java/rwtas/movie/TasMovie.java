package rwtas.movie;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * Editable in-memory {@code .rwtas} movie timeline holding the {@link MovieHeader},
 * tick-sorted discrete {@link TasCommand}s, symbolic {@link UnitMetadata} entries,
 * and optional SHA-256 verification checkpoints.
 */
public final class TasMovie {

    private final MovieHeader header;
    private final NavigableMap<Integer, List<TasCommand>> commandsByTick = new TreeMap<Integer, List<TasCommand>>();
    private final Map<Long, UnitMetadata> unitRegistry = new LinkedHashMap<Long, UnitMetadata>();
    private final NavigableMap<Integer, String> checkpoints = new TreeMap<Integer, String>();
    private int totalCommandCount;
    private long revision;

    public TasMovie(MovieHeader header) {
        if (header == null) {
            throw new IllegalArgumentException("header must not be null");
        }
        this.header = header;
        this.totalCommandCount = 0;
    }

    public MovieHeader getHeader() {
        return header;
    }

    public synchronized void addCommand(TasCommand command) {
        if (addCommandInternal(command)) {
            revision++;
        }
    }

    private boolean addCommandInternal(TasCommand command) {
        if (command == null || command.isNoOp()) {
            return false;
        }
        Integer key = Integer.valueOf(command.tick);
        List<TasCommand> list = commandsByTick.get(key);
        if (list == null) {
            list = new ArrayList<TasCommand>();
            commandsByTick.put(key, list);
        }
        TasCommand normalized = command.seq == list.size()
                ? command
                : command.withTickAndSeq(command.tick, list.size());
        list.add(normalized);
        totalCommandCount++;
        header.advanceTotalTicks(command.tick + 1);
        return true;
    }

    public synchronized List<TasCommand> getCommandsAtTick(int tick) {
        List<TasCommand> list = commandsByTick.get(Integer.valueOf(tick));
        if (list == null || list.isEmpty()) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(new ArrayList<TasCommand>(list));
    }

    public synchronized boolean hasCommandsAtOrAfter(int tick) {
        return commandsByTick.ceilingKey(Integer.valueOf(tick)) != null;
    }

    /**
     * Truncates all recorded commands with {@code cmd.tick >= tick}, unit metadata discovered
     * at {@code firstSeenTick > tick}, and checkpoints with {@code cpTick > tick}.
     *
     * @return number of commands removed
     */
    public synchronized int truncateAtOrAfter(int tick) {
        int removed = 0;
        NavigableMap<Integer, List<TasCommand>> tail = commandsByTick.tailMap(Integer.valueOf(tick), true);
        Iterator<Map.Entry<Integer, List<TasCommand>>> it = tail.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, List<TasCommand>> e = it.next();
            removed += e.getValue().size();
            it.remove();
        }
        totalCommandCount -= removed;
        if (totalCommandCount < 0) {
            recountCommands();
        }

        Iterator<Map.Entry<Long, UnitMetadata>> unitIt = unitRegistry.entrySet().iterator();
        while (unitIt.hasNext()) {
            if (unitIt.next().getValue().firstSeenTick > tick) {
                unitIt.remove();
            }
        }

        NavigableMap<Integer, String> cpTail = checkpoints.tailMap(Integer.valueOf(tick), false);
        cpTail.clear();

        header.setTotalTicks(tick);
        revision++;
        return removed;
    }

    public synchronized int getTotalCommandCount() {
        return totalCommandCount;
    }

    /** Monotonic revision counter incremented on every movie command, metadata, checkpoint, or header mutation. */
    public synchronized long getRevision() {
        return revision;
    }

    /** Increments the movie revision counter (called on header/metadata edits). */
    public synchronized long bumpRevision() {
        revision++;
        return revision;
    }

    /** Removes a single command by exact {@code (tick, seq)} and re-normalizes remaining seq indices at that tick. */
    public synchronized boolean removeCommand(int tick, int seq) {
        Integer key = Integer.valueOf(tick);
        List<TasCommand> list = commandsByTick.get(key);
        if (list == null || seq < 0 || seq >= list.size()) {
            return false;
        }
        list.remove(seq);
        totalCommandCount--;
        if (list.isEmpty()) {
            commandsByTick.remove(key);
        } else {
            renumberSeq(list, tick);
        }
        if (totalCommandCount < 0) {
            recountCommands();
        }
        revision++;
        return true;
    }

    /** Replaces the command at {@code (oldTick, oldSeq)} with {@code updated} (which may target a new tick). */
    public synchronized boolean replaceCommand(int oldTick, int oldSeq, TasCommand updated) {
        if (updated == null || updated.isNoOp() || updated.tick < 0) {
            return false;
        }
        Integer oldKey = Integer.valueOf(oldTick);
        List<TasCommand> oldList = commandsByTick.get(oldKey);
        if (oldList == null || oldSeq < 0 || oldSeq >= oldList.size()) {
            return false;
        }
        if (updated.tick == oldTick) {
            oldList.set(oldSeq, updated.withTickAndSeq(oldTick, oldSeq));
            header.advanceTotalTicks(oldTick + 1);
            revision++;
            return true;
        }
        oldList.remove(oldSeq);
        totalCommandCount--;
        if (oldList.isEmpty()) {
            commandsByTick.remove(oldKey);
        } else {
            renumberSeq(oldList, oldTick);
        }
        addCommandInternal(updated);
        revision++;
        return true;
    }

    /**
     * Shifts all commands whose tick lies in {@code [fromTick, toTick]} (inclusive; {@code toTick < 0} means unbounded)
     * by {@code deltaTicks}, clamping shifted ticks to {@code >= 0}.
     *
     * @return number of commands moved
     */
    public synchronized int shiftCommands(int fromTick, int toTick, int deltaTicks) {
        if (deltaTicks == 0) {
            return 0;
        }
        List<TasCommand> kept = new ArrayList<TasCommand>(totalCommandCount);
        int moved = 0;
        for (List<TasCommand> list : commandsByTick.values()) {
            for (int i = 0; i < list.size(); i++) {
                TasCommand c = list.get(i);
                boolean inRange = c.tick >= fromTick && (toTick < 0 || c.tick <= toTick);
                if (inRange) {
                    int newTick = Math.max(0, c.tick + deltaTicks);
                    kept.add(c.withTickAndSeq(newTick, 0));
                    moved++;
                } else {
                    kept.add(c);
                }
            }
        }
        if (moved == 0) {
            return 0;
        }
        replaceAllCommands(kept);
        return moved;
    }

    /** Replaces all movie commands with {@code newCommands}, re-sorting by tick and normalizing seq indices. */
    public synchronized void replaceAllCommands(List<TasCommand> newCommands) {
        commandsByTick.clear();
        totalCommandCount = 0;
        if (newCommands != null) {
            for (int i = 0; i < newCommands.size(); i++) {
                addCommandInternal(newCommands.get(i));
            }
        }
        revision++;
    }

    /**
     * Replaces all movie commands with {@code newCommands} (re-sorting by tick and normalizing seq
     * indices) and returns the earliest simulation tick at which the canonical gameplay command list
     * changed (ignoring display-only {@code unitTags}), or {@code -1} if gameplay commands are identical.
     */
    public synchronized int replaceAllCommandsAndDiff(List<TasCommand> newCommands) {
        List<TasCommand> prevSorted = getAllCommandsSorted();
        replaceAllCommands(newCommands);
        List<TasCommand> nextSorted = getAllCommandsSorted();
        return findEarliestDiffTick(prevSorted, nextSorted);
    }

    /**
     * Finds the earliest simulation tick at which two canonically tick/seq-sorted command lists
     * differ in gameplay payload (ignoring display-only {@code unitTags}), or {@code -1} when
     * the two lists are gameplay-identical.
     */
    public static int findEarliestDiffTick(List<TasCommand> prevSorted, List<TasCommand> nextSorted) {
        int prevSize = prevSorted != null ? prevSorted.size() : 0;
        int nextSize = nextSorted != null ? nextSorted.size() : 0;
        int minSize = Math.min(prevSize, nextSize);
        for (int i = 0; i < minSize; i++) {
            TasCommand a = prevSorted.get(i);
            TasCommand b = nextSorted.get(i);
            boolean same = (a == null) ? (b == null) : a.equalsGameplay(b);
            if (!same) {
                int tickA = a != null ? a.tick : Integer.MAX_VALUE;
                int tickB = b != null ? b.tick : Integer.MAX_VALUE;
                return Math.min(tickA, tickB);
            }
        }
        if (prevSize == nextSize) {
            return -1;
        }
        return prevSize > minSize
                ? prevSorted.get(minSize).tick
                : nextSorted.get(minSize).tick;
    }

    private static void renumberSeq(List<TasCommand> list, int tick) {
        for (int i = 0; i < list.size(); i++) {
            TasCommand c = list.get(i);
            if (c.seq != i) {
                list.set(i, c.withTickAndSeq(tick, i));
            }
        }
    }

    public synchronized int getLastCommandTick() {
        return commandsByTick.isEmpty() ? -1 : commandsByTick.lastKey().intValue();
    }

    public synchronized List<TasCommand> getAllCommandsSorted() {
        List<TasCommand> all = new ArrayList<TasCommand>(totalCommandCount);
        for (List<TasCommand> list : commandsByTick.values()) {
            all.addAll(list);
        }
        return all;
    }

    public synchronized void registerUnit(UnitMetadata meta) {
        if (registerUnitInternal(meta)) {
            revision++;
        }
    }

    private boolean registerUnitInternal(UnitMetadata meta) {
        if (meta == null) {
            return false;
        }
        Long key = Long.valueOf(meta.unitId);
        if (!unitRegistry.containsKey(key)) {
            unitRegistry.put(key, meta);
            return true;
        }
        return false;
    }

    public synchronized UnitMetadata getUnitMetadata(long unitId) {
        return unitRegistry.get(Long.valueOf(unitId));
    }

    public synchronized UnitMetadata findUnitMetadataByTag(String tag) {
        if (tag == null || tag.isEmpty()) {
            return null;
        }
        for (UnitMetadata m : unitRegistry.values()) {
            if (tag.equals(m.tag)) {
                return m;
            }
        }
        return null;
    }

    public synchronized List<UnitMetadata> getAllUnitMetadata() {
        return new ArrayList<UnitMetadata>(unitRegistry.values());
    }

    /** Clears all symbolic unit metadata entries from this movie's unit registry. */
    public synchronized void clearUnitRegistry() {
        unitRegistry.clear();
        revision++;
    }

    /** Removes unit metadata entries first seen strictly after {@code tick} (preserving Tick-0 units when {@code tick == 0}). */
    public synchronized void pruneUnitsAfterTick(int tick) {
        Iterator<Map.Entry<Long, UnitMetadata>> it = unitRegistry.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().firstSeenTick > tick) {
                it.remove();
            }
        }
        revision++;
    }

    /** Replaces the movie's symbolic unit metadata registry with {@code newUnits}. */
    public synchronized void replaceUnitRegistry(List<UnitMetadata> newUnits) {
        unitRegistry.clear();
        if (newUnits != null) {
            for (int i = 0; i < newUnits.size(); i++) {
                registerUnitInternal(newUnits.get(i));
            }
        }
        revision++;
    }

    public synchronized void putCheckpoint(int tick, String combinedSha256) {
        if (tick >= 0 && combinedSha256 != null && !combinedSha256.isEmpty()) {
            checkpoints.put(Integer.valueOf(tick), combinedSha256);
            revision++;
        }
    }

    public synchronized Map<Integer, String> getCheckpoints() {
        return Collections.unmodifiableMap(new TreeMap<Integer, String>(checkpoints));
    }

    /** Clears all SHA-256 verification checkpoints from this movie. */
    public synchronized void clearCheckpoints() {
        checkpoints.clear();
        revision++;
    }

    public synchronized void replaceCheckpoints(Map<Integer, String> newCheckpoints) {
        checkpoints.clear();
        if (newCheckpoints != null) {
            for (Map.Entry<Integer, String> e : newCheckpoints.entrySet()) {
                if (e.getKey() != null && e.getKey().intValue() >= 0
                        && e.getValue() != null && !e.getValue().isEmpty()) {
                    checkpoints.put(e.getKey(), e.getValue());
                }
            }
        }
        revision++;
    }

    public synchronized int incrementRerecordCount() {
        int rr = header.incrementRerecordCount();
        revision++;
        return rr;
    }

    private void recountCommands() {
        int sum = 0;
        for (List<TasCommand> list : commandsByTick.values()) {
            sum += list.size();
        }
        totalCommandCount = sum;
    }
}
