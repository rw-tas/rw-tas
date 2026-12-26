package rwtas.savestate;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GreenzoneBufferTest {

    private static Savestate makeState(int tick, int payloadBytes) {
        byte[] bytes = new byte[payloadBytes];
        SavestateSidecar sidecar = new SavestateSidecar(
                tick,
                tick * 16,
                12345,
                100L + tick,
                tick,
                0,
                0.0f,
                1.0f,
                1.0f,
                1.0f,
                false,
                false,
                false,
                true,
                0,
                0,
                false,
                0.0f,
                new SavestateSidecar.TeamSnapshot[0],
                SavestateSidecar.PathStateSnapshot.EMPTY,
                new SavestateSidecar.UnitAiLinkSnapshot[0],
                new SavestateSidecar.UnitRuntimeSnapshot[0],
                new SavestateSidecar.TreeVisualSnapshot[0]);
        return new Savestate(bytes, sidecar, "maps/test.tmx", 1000L + tick, 500_000L);
    }

    @Test
    void autoCaptureCadenceRespectsIntervalAndZeroTick() {
        GreenzoneBuffer gz = new GreenzoneBuffer(60, 100, 10 * 1024 * 1024);
        assertTrue(gz.isAutoCaptureEnabled());
        assertFalse(gz.shouldAutoCapture(0));
        assertFalse(gz.shouldAutoCapture(59));
        assertTrue(gz.shouldAutoCapture(60));
        assertTrue(gz.shouldAutoCapture(120));
        assertFalse(gz.shouldAutoCapture(121));

        GreenzoneBuffer disabled = new GreenzoneBuffer(0, 100, 10 * 1024 * 1024);
        assertFalse(disabled.isAutoCaptureEnabled());
        assertFalse(disabled.shouldAutoCapture(60));
    }

    @Test
    void lookupsReturnExactFloorAndStrictlyEarlierSnapshots() {
        GreenzoneBuffer gz = new GreenzoneBuffer(60, 10, 10 * 1024 * 1024);
        gz.record(makeState(60, 1024));
        gz.record(makeState(120, 1024));
        gz.record(makeState(180, 1024));

        assertEquals(60, gz.getOldestTick());
        assertEquals(180, gz.getNewestTick());
        assertEquals(120, gz.getExact(120).getTick());
        assertNull(gz.getExact(125));

        assertEquals(120, gz.getAtOrBefore(120).getTick());
        assertEquals(120, gz.getAtOrBefore(179).getTick());
        assertNull(gz.getAtOrBefore(59));

        assertEquals(60, gz.getPreviousBefore(120).getTick());
        assertEquals(120, gz.getPreviousBefore(121).getTick());
        assertEquals(180, gz.getPreviousBefore(200).getTick());
        assertNull(gz.getPreviousBefore(60));
        assertEquals(180, gz.getLatest().getTick());
    }

    @Test
    void evictsOldestByMaxSnapshotsCapAndKeepsTotalBytesExact() {
        GreenzoneBuffer gz = new GreenzoneBuffer(60, 3, 10 * 1024 * 1024);
        Savestate s1 = makeState(60, 1000);
        Savestate s2 = makeState(120, 2000);
        Savestate s3 = makeState(180, 3000);
        Savestate s4 = makeState(240, 4000);

        gz.record(s1);
        gz.record(s2);
        gz.record(s3);
        assertEquals(3, gz.size());
        assertEquals(
                s1.getEstimatedTotalBytes() + s2.getEstimatedTotalBytes() + s3.getEstimatedTotalBytes(),
                gz.getTotalBytes());

        gz.record(s4);
        assertEquals(3, gz.size());
        assertNull(gz.getExact(60));
        assertEquals(120, gz.getOldestTick());
        assertEquals(240, gz.getNewestTick());
        assertEquals(
                s2.getEstimatedTotalBytes() + s3.getEstimatedTotalBytes() + s4.getEstimatedTotalBytes(),
                gz.getTotalBytes());
    }

    @Test
    void evictsOldestByByteBudgetButNeverEvictsSoleNewestSnapshot() {
        // Minimum enforced byte budget in constructor is 64 KiB
        GreenzoneBuffer gz = new GreenzoneBuffer(60, 100, 64 * 1024);
        Savestate s1 = makeState(60, 30 * 1024);
        Savestate s2 = makeState(120, 30 * 1024);
        Savestate s3 = makeState(180, 30 * 1024);

        gz.record(s1);
        gz.record(s2);
        assertEquals(2, gz.size());
        assertTrue(gz.getTotalBytes() <= 64 * 1024);

        gz.record(s3);
        assertEquals(2, gz.size());
        assertNull(gz.getExact(60));
        assertNotNull(gz.getExact(120));
        assertNotNull(gz.getExact(180));

        // Even a single snapshot larger than maxMemoryBytes must be retained as the sole entry
        Savestate giant = makeState(240, 128 * 1024);
        gz.record(giant);
        assertEquals(1, gz.size());
        assertEquals(240, gz.getLatest().getTick());
        assertEquals(giant.getEstimatedTotalBytes(), gz.getTotalBytes());
    }

    @Test
    void truncateAfterAndTruncateAtOrAfterPruneFutureBranchesAccurately() {
        GreenzoneBuffer gz = new GreenzoneBuffer(60, 10, 10 * 1024 * 1024);
        Savestate s60 = makeState(60, 1000);
        Savestate s120 = makeState(120, 2000);
        Savestate s180 = makeState(180, 3000);
        Savestate s240 = makeState(240, 4000);
        gz.record(s60);
        gz.record(s120);
        gz.record(s180);
        gz.record(s240);

        int removedAfter = gz.truncateAfter(120);
        assertEquals(2, removedAfter);
        assertEquals(2, gz.size());
        assertEquals(120, gz.getNewestTick());
        assertEquals(s60.getEstimatedTotalBytes() + s120.getEstimatedTotalBytes(), gz.getTotalBytes());

        int removedAtOrAfter = gz.truncateAtOrAfter(120);
        assertEquals(1, removedAtOrAfter);
        assertEquals(1, gz.size());
        assertEquals(60, gz.getNewestTick());
        assertEquals(s60.getEstimatedTotalBytes(), gz.getTotalBytes());
    }

    @Test
    void defaultBudgetsAreMoreConservativeOn32BitThan64Bit() {
        assertTrue(GreenzoneBuffer.defaultMaxSnapshots(true) < GreenzoneBuffer.defaultMaxSnapshots(false));
        assertTrue(GreenzoneBuffer.defaultMaxMemoryBytes(true) < GreenzoneBuffer.defaultMaxMemoryBytes(false));
        assertEquals(16L * 1024L * 1024L, GreenzoneBuffer.defaultMaxMemoryBytes(true));
        assertEquals(128L * 1024L * 1024L, GreenzoneBuffer.defaultMaxMemoryBytes(false));
    }

    @Test
    void versionIncrementsMonotonicallyOnStateChangingMutationsOnly() {
        GreenzoneBuffer gz = new GreenzoneBuffer(60, 10, 10 * 1024 * 1024);
        assertEquals(0L, gz.getVersion());

        // Clear on empty buffer does not bump version
        gz.clear();
        assertEquals(0L, gz.getVersion());

        // Record bumps version each time (including same-tick replacement)
        gz.record(makeState(60, 1024));
        assertEquals(1L, gz.getVersion());
        gz.record(makeState(120, 1024));
        assertEquals(2L, gz.getVersion());
        gz.record(makeState(180, 1024));
        assertEquals(3L, gz.getVersion());
        gz.record(makeState(120, 2048));
        assertEquals(4L, gz.getVersion());

        // No-op truncations leave version unchanged
        assertEquals(0, gz.truncateAfter(180));
        assertEquals(4L, gz.getVersion());
        assertEquals(0, gz.truncateAtOrAfter(200));
        assertEquals(4L, gz.getVersion());

        // Removing entries increments version
        assertEquals(1, gz.truncateAfter(120));
        assertEquals(5L, gz.getVersion());
        assertEquals(1, gz.truncateAtOrAfter(120));
        assertEquals(6L, gz.getVersion());

        // Clearing non-empty increments once; second clear on empty is a no-op
        gz.clear();
        assertEquals(7L, gz.getVersion());
        gz.clear();
        assertEquals(7L, gz.getVersion());
    }
}
