package rwtas.core;

import org.junit.jupiter.api.Test;
import rwtas.movie.MinimalJson;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UnitTrailBufferTest {

    @Test
    void samplesTrailsDetectsDamageAndKillsAndPrunesCleanlyOnSavestateReload() {
        UnitTrailBuffer buf = new UnitTrailBuffer(true, 10, 500, 50, 100);
        assertTrue(buf.isEnabled());
        assertTrue(buf.shouldSampleAtTick(0));

        // T0: mobile tank (101) + stationary building (201) + enemy tank (301)
        List<UnitTrailBuffer.UnitSample> t0 = Arrays.asList(
                new UnitTrailBuffer.UnitSample(101L, 0, "heavyTank", 100f, 100f, 500f, 500f, true, false),
                new UnitTrailBuffer.UnitSample(201L, 0, "landFactory", 50f, 50f, 1000f, 1000f, false, true),
                new UnitTrailBuffer.UnitSample(301L, 1, "tank", 300f, 300f, 200f, 200f, false, false));
        buf.recordSample(0, t0);
        assertFalse(buf.shouldSampleAtTick(0));
        assertFalse(buf.shouldSampleAtTick(5));
        assertTrue(buf.shouldSampleAtTick(10));
        assertEquals(2, buf.getTrackedUnitCount(), "Buildings should not consume trajectory polyline tracks");
        assertEquals(2, buf.getTotalPoints());
        assertEquals(0, buf.getEventCount());

        // T10: tank 101 moves (+20px) & takes 80 damage; building 201 takes 150 damage; enemy 301 stays still (deduped)
        List<UnitTrailBuffer.UnitSample> t10 = Arrays.asList(
                new UnitTrailBuffer.UnitSample(101L, 0, "heavyTank", 120f, 100f, 420f, 500f, true, false),
                new UnitTrailBuffer.UnitSample(201L, 0, "landFactory", 50f, 50f, 850f, 1000f, false, true),
                new UnitTrailBuffer.UnitSample(301L, 1, "tank", 300.5f, 300.5f, 200f, 200f, false, false));
        buf.recordSample(10, t10);
        assertEquals(2, buf.getPointsForUnit(101L).size());
        assertEquals(1, buf.getPointsForUnit(301L).size(), "Movement < 2px should be deduplicated");
        assertEquals(2, buf.getEventCount(), "Both mobile unit and building damage should emit hotspots");

        // T20: tank 101 moves again; enemy 301 is destroyed (absent from live units)
        List<UnitTrailBuffer.UnitSample> t20 = Arrays.asList(
                new UnitTrailBuffer.UnitSample(101L, 0, "heavyTank", 150f, 130f, 420f, 500f, true, false),
                new UnitTrailBuffer.UnitSample(201L, 0, "landFactory", 50f, 50f, 850f, 1000f, false, true));
        buf.recordSample(20, t20);
        assertEquals(3, buf.getPointsForUnit(101L).size());
        assertEquals(3, buf.getEventCount());
        List<UnitTrailBuffer.CombatEvent> evs = buf.getEventsSnapshot();
        UnitTrailBuffer.CombatEvent killEv = evs.get(evs.size() - 1);
        assertEquals("kill", killEv.kind);
        assertEquals(301L, killEv.unitId);
        assertEquals(20, killEv.tick);
        assertEquals(300.5f, killEv.x, 1e-4f);

        // Verify telemetry scopes (selected / player / all)
        Set<Long> selected = new HashSet<Long>(Collections.singletonList(Long.valueOf(101L)));
        Map<String, Object> selMap = buf.buildTelemetryMap(20, "selected", null, 0, selected, null, 0, 100, 100, true);
        List<Object> selTrails = MinimalJson.getArray(selMap, "trails");
        assertNotNull(selTrails);
        assertEquals(1, selTrails.size());

        Map<String, Object> allMap = buf.buildTelemetryMap(20, "all", null, 0, selected, null, 0, 100, 100, true);
        List<Object> allTrails = MinimalJson.getArray(allMap, "trails");
        List<Object> allEvents = MinimalJson.getArray(allMap, "events");
        assertNotNull(allTrails);
        assertNotNull(allEvents);
        assertEquals(2, allTrails.size());
        assertEquals(3, allEvents.size());

        // Simulate savestate / Greenzone rewind back to T10: must prune T20 point & T20 kill event!
        buf.pruneAfterTick(10, t10);
        assertEquals(2, buf.getPointsForUnit(101L).size());
        assertEquals(2, buf.getEventCount());
        // Stepping again to T20 with enemy 301 still alive must NOT produce a spurious kill or damage!
        List<UnitTrailBuffer.UnitSample> t20Alt = Arrays.asList(
                new UnitTrailBuffer.UnitSample(101L, 0, "heavyTank", 140f, 110f, 420f, 500f, true, false),
                new UnitTrailBuffer.UnitSample(201L, 0, "landFactory", 50f, 50f, 850f, 1000f, false, true),
                new UnitTrailBuffer.UnitSample(301L, 1, "tank", 320f, 300f, 200f, 200f, false, false));
        buf.recordSample(20, t20Alt);
        assertEquals(2, buf.getEventCount(), "Restored baseline must prevent false combat events after rewind");

        // Tick-0 rewind clears all events and keeps only T0 samples
        buf.pruneAfterTick(0, t0);
        assertEquals(0, buf.getEventCount());
        assertEquals(1, buf.getPointsForUnit(101L).size());
        assertEquals(0, buf.getPointsForUnit(101L).get(0).tick);
    }

    @Test
    void enforcesConservativeMemoryCapsAndDisablesInVerifyModes() {
        assertTrue(UnitTrailBuffer.defaultMaxTotalPoints(true) < UnitTrailBuffer.defaultMaxTotalPoints(false));
        assertTrue(UnitTrailBuffer.defaultMaxEvents(true) < UnitTrailBuffer.defaultMaxEvents(false));

        // Tiny caps: maxTotalPoints=16, maxPointsPerUnit=4, maxEvents=8
        UnitTrailBuffer buf = new UnitTrailBuffer(true, 1, 16, 4, 8);
        for (int t = 0; t < 20; t++) {
            float hp = Math.max(10f, 500f - t * 10f);
            List<UnitTrailBuffer.UnitSample> samples = Arrays.asList(
                    new UnitTrailBuffer.UnitSample(1L, 0, "tank", t * 10f, 0f, hp, 500f, false, false),
                    new UnitTrailBuffer.UnitSample(2L, 0, "tank", t * 10f, 50f, hp, 500f, false, false),
                    new UnitTrailBuffer.UnitSample(3L, 0, "tank", t * 10f, 100f, hp, 500f, false, false),
                    new UnitTrailBuffer.UnitSample(4L, 0, "tank", t * 10f, 150f, hp, 500f, false, false),
                    new UnitTrailBuffer.UnitSample(5L, 0, "tank", t * 10f, 200f, hp, 500f, false, false));
            buf.recordSample(t, samples);
        }
        assertTrue(buf.getTotalPoints() <= 16, "Global point cap exceeded: " + buf.getTotalPoints());
        assertTrue(buf.getPointsForUnit(1L).size() <= 4);
        assertTrue(buf.getEventCount() <= 8, "Event cap exceeded: " + buf.getEventCount());

        // Automated verify modes MUST disable the trail buffer automatically
        TasConfig verifyCfg = TasConfig.load("verifyMode=savestate");
        assertFalse(verifyCfg.isTrailBufferEnabled());
        UnitTrailBuffer verifyBuf = new UnitTrailBuffer(verifyCfg);
        assertFalse(verifyBuf.isEnabled());
        assertFalse(verifyBuf.shouldSampleAtTick(0));

        // Normal interactive mode enables it with default interval 10
        TasConfig normalCfg = TasConfig.load("ipcPort=0");
        assertTrue(normalCfg.isTrailBufferEnabled());
        assertEquals(UnitTrailBuffer.DEFAULT_SAMPLE_INTERVAL_TICKS, normalCfg.getTrailSampleIntervalTicks());
    }
}
