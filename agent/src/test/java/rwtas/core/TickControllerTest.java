package rwtas.core;

import org.junit.jupiter.api.Test;
import rwtas.savestate.GreenzoneBuffer;

import java.io.File;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TickControllerTest {

    @Test
    void pausedModeExecutesZeroTicksUntilStepped() {
        TickController tc = new TickController(1.0f, 32, 12_000_000L, true);
        AtomicInteger ticks = new AtomicInteger();

        assertEquals(TasMode.PAUSED, tc.getMode());
        assertEquals(0, tc.runFrame(1.0f, -1, ticks::incrementAndGet));
        assertEquals(0, ticks.get());

        tc.requestStep(1);
        assertEquals(TasMode.STEP_1, tc.getMode());
        assertEquals(1, tc.runFrame(0.0f, -1, ticks::incrementAndGet));
        assertEquals(1, ticks.get());
        assertEquals(TasMode.PAUSED, tc.getMode());

        tc.requestStep(10);
        assertEquals(TasMode.STEP_N, tc.getMode());
        assertEquals(10, tc.runFrame(0.0f, -1, ticks::incrementAndGet));
        assertEquals(11, ticks.get());
        assertEquals(TasMode.PAUSED, tc.getMode());
    }

    @Test
    void slowmoAccumulatesFractionalDeltaDeterministically() {
        TickController tc = new TickController(1.0f, 32, 12_000_000L, false);
        tc.setSpeedMultiplier(0.25f);
        assertEquals(TasMode.SLOWMO, tc.getMode());
        assertEquals("0.25x", tc.getSpeedLabel());

        AtomicInteger ticks = new AtomicInteger();
        // 4 frames at 1.0F * 0.25x = exactly 1 simulation tick
        assertEquals(0, tc.runFrame(1.0f, -1, ticks::incrementAndGet));
        assertEquals(0, tc.runFrame(1.0f, -1, ticks::incrementAndGet));
        assertEquals(0, tc.runFrame(1.0f, -1, ticks::incrementAndGet));
        assertEquals(1, tc.runFrame(1.0f, -1, ticks::incrementAndGet));
        assertEquals(1, ticks.get());
    }

    @Test
    void stepEquivalenceCountsExact300TicksAcrossModes() {
        // 1) +1 stepping
        TickController step1 = new TickController(1.0f, 32, 12_000_000L, true);
        AtomicInteger c1 = new AtomicInteger();
        for (int i = 0; i < 300; i++) {
            step1.requestStep(1);
            step1.runFrame(1.0f, 300 - c1.get(), c1::incrementAndGet);
        }
        assertEquals(300, c1.get());

        // 2) 1x continuous
        TickController play1x = new TickController(1.0f, 32, 12_000_000L, false);
        play1x.setSpeedMultiplier(1.0f);
        AtomicInteger c2 = new AtomicInteger();
        while (c2.get() < 300) {
            play1x.runFrame(1.0f, 300 - c2.get(), c2::incrementAndGet);
        }
        assertEquals(300, c2.get());

        // 3) 10x continuous
        TickController play10x = new TickController(1.0f, 32, 12_000_000L, false);
        play10x.setSpeedMultiplier(10.0f);
        AtomicInteger c3 = new AtomicInteger();
        while (c3.get() < 300) {
            play10x.runFrame(1.0f, 300 - c3.get(), c3::incrementAndGet);
        }
        assertEquals(300, c3.get());

        // 4) Turbo with synthetic clock
        TickController turbo = new TickController(1.0f, 32, 100_000_000L, false);
        turbo.setTurbo(true);
        AtomicInteger c4 = new AtomicInteger();
        final long[] fakeNow = new long[]{0L};
        TickController.NanoClock clock = () -> fakeNow[0] += 1_000_000L;
        while (c4.get() < 300) {
            turbo.runFrame(1.0f, 300 - c4.get(), c4::incrementAndGet, clock);
        }
        assertEquals(300, c4.get());
    }

    @Test
    void speedSteppingReachesBoundsAndTurboCleanly() {
        TickController tc = new TickController(1.0f, 32, 12_000_000L, false);
        assertEquals("1.0x", tc.getSpeedLabel());
        tc.decreaseSpeed();
        assertEquals("0.5x", tc.getSpeedLabel());
        tc.decreaseSpeed();
        assertEquals("0.25x", tc.getSpeedLabel());
        tc.decreaseSpeed();
        assertEquals("0.1x", tc.getSpeedLabel());
        tc.decreaseSpeed();
        assertEquals("0.1x", tc.getSpeedLabel()); // floor clamp

        for (int i = 0; i < 10; i++) {
            tc.increaseSpeed();
        }
        assertTrue(tc.isTurbo());
        assertEquals("TURBO", tc.getSpeedLabel());
        tc.decreaseSpeed();
        assertFalse(tc.isTurbo());
        assertEquals("10.0x", tc.getSpeedLabel());
    }

    @Test
    void turboAndPlayLoopsStopImmediatelyWhenPausedMidFrame() {
        // Turbo: pauseAtExactBoundary() on tick 5 MUST stop immediately (no overshoot up to maxTurboTicks)
        TickController turbo = new TickController(1.0f, 256, 100_000_000L, false);
        turbo.setTurbo(true);
        AtomicInteger turboTicks = new AtomicInteger();
        final long[] fakeNow = new long[]{0L};
        TickController.NanoClock clock = () -> fakeNow[0] += 100_000L;
        int executedTurbo = turbo.runFrame(1.0f, -1, () -> {
            if (turboTicks.incrementAndGet() == 5) {
                turbo.pauseAtExactBoundary();
            }
        }, clock);
        assertEquals(5, executedTurbo);
        assertEquals(5, turboTicks.get());
        assertTrue(turbo.isPaused());
        assertEquals(TasMode.PAUSED, turbo.getMode());

        // Turbo: setPaused(true) mid-frame also stops immediately on tick 3
        TickController turbo2 = new TickController(1.0f, 64, 100_000_000L, false);
        turbo2.setTurbo(true);
        AtomicInteger turbo2Ticks = new AtomicInteger();
        int executedTurbo2 = turbo2.runFrame(1.0f, -1, () -> {
            if (turbo2Ticks.incrementAndGet() == 3) {
                turbo2.setPaused(true);
            }
        }, clock);
        assertEquals(3, executedTurbo2);
        assertEquals(3, turbo2Ticks.get());
        assertTrue(turbo2.isPaused());

        // PLAY 10x: pauseAtExactBoundary() on tick 2 MUST stop immediately instead of running all 10 ticks
        TickController play10x = new TickController(1.0f, 32, 12_000_000L, false);
        play10x.setSpeedMultiplier(10.0f);
        AtomicInteger playTicks = new AtomicInteger();
        int executedPlay = play10x.runFrame(1.0f, -1, () -> {
            if (playTicks.incrementAndGet() == 2) {
                play10x.pauseAtExactBoundary();
            }
        });
        assertEquals(2, executedPlay);
        assertEquals(2, playTicks.get());
        assertTrue(play10x.isPaused());
    }

    @Test
    void workerPropertiesAndZeroIntervalsParseCleanly() {
        TasConfig defaultCfg = TasConfig.load("");
        assertNull(defaultCfg.getAiDifficulty());

        TasConfig workerCfg = TasConfig.load(
                "greenzoneInterval=0,trailSampleInterval=0,maxTurboTicks=256,turboBudgetMs=50,aiDifficulty=2");
        assertEquals(0, workerCfg.getGreenzoneIntervalTicks());
        assertEquals(0, workerCfg.getTrailSampleIntervalTicks());
        assertFalse(workerCfg.isTrailBufferEnabled());
        assertEquals(256, workerCfg.getMaxTurboTicksPerFrame());
        assertEquals(50L * 1_000_000L, workerCfg.getTurboFrameBudgetNanos());
        assertEquals(Integer.valueOf(2), workerCfg.getAiDifficulty());

        GreenzoneBuffer gz = new GreenzoneBuffer(0, 60, 4 * 1024 * 1024);
        assertEquals(0, gz.getSnapshotIntervalTicks());
        assertFalse(gz.isAutoCaptureEnabled());
        assertFalse(gz.shouldAutoCapture(0));
        assertFalse(gz.shouldAutoCapture(60));
        assertFalse(gz.shouldAutoCapture(120));
    }

    @Test
    void tasLoggerRefusesReadOnlySteamInstallDirectory() {
        assertTrue(TasLogger.isInsideReadOnlyGameInstallDir(
                new File("C:\\Program Files (x86)\\Steam\\steamapps\\common\\Rusted Warfare\\logs\\lint-repro.log")));
        assertTrue(TasLogger.isInsideReadOnlyGameInstallDir(
                new File("D:\\Games\\steamapps\\common\\Rusted Warfare\\rw-tas.log")));
        assertFalse(TasLogger.isInsideReadOnlyGameInstallDir(
                new File(System.getProperty("java.io.tmpdir"), "rw-tas-test-logs" + File.separator + "rw-tas.log")));
    }
}
