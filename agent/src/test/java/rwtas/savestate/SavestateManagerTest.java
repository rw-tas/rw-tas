package rwtas.savestate;

import org.junit.jupiter.api.Test;
import rwtas.core.TasRuntime;
import rwtas.core.TickController;
import rwtas.determinism.TasRng;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SavestateManagerTest {

    private static final class FakeEngine {
        String mapPath = "maps/campaign/m1.tmx";
        int tick = 0;
        int igtMs = 0;
        int globalSeed = 12345;
        int corpseCounter = 0;
        double team0Credits = 1000.25;
        long team0Ping = 0L;
        float aiBaseAccum = 12.5f;
        float aiAtkRecruitCooldown = 45.0f;
        boolean unitAiRegistered = true;
        float turretSweepTarget = 20.0f;
        float treeScale = 1.65f;
        int pathNextId = 1;
        byte[][] pendingAiCommands = new byte[][]{new byte[]{10, 20, 30}};
        boolean failLoad = false;
        boolean throwOnLoad = false;
        boolean invariantsEnforced = false;
        boolean tasEligible = true;
    }

    private static SavestateSidecar buildSidecar(FakeEngine eng, TasRng rng) {
        SavestateSidecar.AiTeamSnapshot aiState = new SavestateSidecar.AiTeamSnapshot(
                eng.aiBaseAccum,
                12.5f,
                20.0f,
                30.0f,
                false,
                4,
                0,
                true,
                true,
                -1L,
                0,
                0.0f,
                new SavestateSidecar.AiBaseZoneSnapshot[]{
                        new SavestateSidecar.AiBaseZoneSnapshot(
                                1, false, 25.0f, false, false, 0.0f, 1, 2, 0, 0, 0, false, 3, 2, 1, 0, false)
                },
                new SavestateSidecar.AiAttackGroupSnapshot[]{
                        new SavestateSidecar.AiAttackGroupSnapshot(
                                2, false, 1, 0.0f, 0.0f, 50.0f, 0.0f, false, false, 0.0f, 0.0f,
                                false, -1L, 100.0f, eng.aiAtkRecruitCooldown, 12.0f, 0, -1L, 1)
                },
                new SavestateSidecar.AiTransportGroupSnapshot[0]);
        return new SavestateSidecar(
                eng.tick,
                eng.igtMs,
                eng.globalSeed,
                rng.getState(),
                rng.getCallCount(),
                eng.corpseCounter,
                0.0f,
                1.0f,
                1.0f,
                1.0f,
                false,
                false,
                false,
                true,
                eng.tick * 2,
                0,
                false,
                0.5f,
                new SavestateSidecar.TeamSnapshot[]{
                        new SavestateSidecar.TeamSnapshot(0, eng.team0Credits, 0.0, 0, eng.team0Ping, 15.0f, -1, false, true, true, 5, null),
                        new SavestateSidecar.TeamSnapshot(1, 500.0, 500.0, 0, 0L, 10.0f, -1, false, true, true, 3, aiState)
                },
                new SavestateSidecar.PathStateSnapshot(
                        eng.pathNextId,
                        new SavestateSidecar.CostLayerSnapshot[]{
                                new SavestateSidecar.CostLayerSnapshot(1, eng.tick, 0, false, false, 2)
                        },
                        new SavestateSidecar.PathRequestSnapshot[]{
                                new SavestateSidecar.PathRequestSnapshot(
                                        1,
                                        eng.tick,
                                        (short) 10,
                                        (short) 20,
                                        Float.valueOf(1.5f),
                                        true,
                                        (short) 30,
                                        (short) 40,
                                        (short) 2,
                                        1,
                                        false,
                                        0,
                                        false,
                                        5.0f,
                                        2.0f,
                                        false,
                                        true,
                                        false,
                                        new short[]{10, 20, 15, 25})
                        },
                        new int[]{0},
                        new SavestateSidecar.UnitPathBinding[]{
                                new SavestateSidecar.UnitPathBinding(42L, 0)
                        }),
                new SavestateSidecar.UnitAiLinkSnapshot[]{
                        new SavestateSidecar.UnitAiLinkSnapshot(99L, eng.unitAiRegistered, 1, 1, true)
                },
                new SavestateSidecar.UnitRuntimeSnapshot[]{
                        new SavestateSidecar.UnitRuntimeSnapshot(
                                83L,
                                false,
                                new SavestateSidecar.TurretExtraSnapshot[]{
                                        new SavestateSidecar.TurretExtraSnapshot(0.0f, false, 12.0f, eng.turretSweepTarget, false)
                                },
                                true,
                                4.5f,
                                0.0f,
                                false,
                                false,
                                9800,
                                new long[]{66L},
                                new float[]{120.0f})
                },
                new SavestateSidecar.TreeVisualSnapshot[]{
                        new SavestateSidecar.TreeVisualSnapshot(200L, eng.treeScale, 2)
                },
                eng.pendingAiCommands);
    }

    private static SavestateManager.EngineAccessor fakeAccessor(
            final SavestateManager[] managerRef,
            final AtomicBoolean sawRestoringFlagTrue) {
        return new SavestateManager.EngineAccessor() {
            @Override
            public boolean isTasEligibleMatch(Object engine) {
                return ((FakeEngine) engine).tasEligible;
            }

            @Override
            public String getMapPath(Object engine) {
                return ((FakeEngine) engine).mapPath;
            }

            @Override
            public int getTick(Object engine) {
                return ((FakeEngine) engine).tick;
            }

            @Override
            public byte[] captureSaveBytes(Object engine) {
                FakeEngine e = (FakeEngine) engine;
                return new byte[]{(byte) (e.tick & 0xFF), (byte) ((e.tick >>> 8) & 0xFF), 1, 2, 3, 4};
            }

            @Override
            public SavestateSidecar captureSidecar(Object engine, TasRng rng) {
                return buildSidecar((FakeEngine) engine, rng);
            }

            @Override
            public boolean loadSaveBytes(Object engine, byte[] bytes) {
                if (managerRef != null && managerRef[0] != null && sawRestoringFlagTrue != null) {
                    sawRestoringFlagTrue.set(managerRef[0].isRestoringSavestate());
                }
                FakeEngine e = (FakeEngine) engine;
                if (e.throwOnLoad) {
                    throw new RuntimeException("simulated load exception");
                }
                if (e.failLoad) {
                    return false;
                }
                // Simulate lossy GameSaver: truncates credits and overwrites ping timestamp
                e.team0Credits = (int) e.team0Credits;
                e.team0Ping = 999999L;
                return true;
            }

            @Override
            public boolean restoreSidecar(Object engine, SavestateSidecar sidecar, TasRng rng) {
                FakeEngine e = (FakeEngine) engine;
                e.tick = sidecar.tick;
                e.igtMs = sidecar.igtMs;
                e.globalSeed = sidecar.globalSeed;
                e.corpseCounter = sidecar.corpseCounter;
                if (sidecar.teams.length > 0) {
                    e.team0Credits = sidecar.teams[0].exactCredits;
                    e.team0Ping = sidecar.teams[0].lastPingTime;
                }
                e.pathNextId = sidecar.pathState.nextRequestId;
                rng.restore(sidecar.tasRngState, sidecar.tasRngCallCount);
                return true;
            }

            @Override
            public void enforcePostLoadInvariants(Object engine, float fixedDt) {
                ((FakeEngine) engine).invariantsEnforced = true;
            }
        };
    }

    @Test
    void saveAndRestoreSlotRestoresExactStateAndGuardedFlag() {
        FakeEngine eng = new FakeEngine();
        eng.tick = 120;
        eng.igtMs = 2000;
        eng.corpseCounter = 7;
        eng.team0Credits = 1234.75;
        eng.team0Ping = 0L;
        eng.pathNextId = 19;

        TasRng rng = new TasRng(12345L);
        rng.nextInt(100);
        rng.nextFloatRange(0.0f, 1.0f);
        long expectedRngState = rng.getState();
        long expectedRngCalls = rng.getCallCount();

        TickController clock = new TickController(1.0f, 32, 12_000_000L, false);
        clock.requestStep(5);

        SavestateManager[] ref = new SavestateManager[1];
        AtomicBoolean sawRestoring = new AtomicBoolean(false);
        GreenzoneBuffer gz = new GreenzoneBuffer(60, 100, 16 * 1024 * 1024);
        SavestateManager mgr = new SavestateManager(gz, fakeAccessor(ref, sawRestoring));
        ref[0] = mgr;

        Savestate saved = mgr.saveToSlot(0, eng, rng);
        assertNotNull(saved);
        assertEquals(1, mgr.getOccupiedSlotCount());
        assertEquals(120, gz.getExact(120).getTick());
        assertEquals(1L, mgr.getSaveCount());

        // Mutate state forward
        eng.tick = 300;
        eng.igtMs = 5000;
        eng.corpseCounter = 25;
        eng.team0Credits = 9999.125;
        eng.team0Ping = 888888L;
        eng.pathNextId = 99;
        rng.nextInt(500);

        assertFalse(mgr.isRestoringSavestate());
        boolean ok = mgr.restoreNow(eng, mgr.getSlot(0), rng, clock, true);
        assertTrue(ok);
        assertTrue(sawRestoring.get(), "isRestoringSavestate() must be true during GameSaver load");
        assertFalse(mgr.isRestoringSavestate(), "isRestoringSavestate() must reset to false after load");

        assertEquals(120, eng.tick);
        assertEquals(2000, eng.igtMs);
        assertEquals(7, eng.corpseCounter);
        assertEquals(1234.75, eng.team0Credits, 0.0);
        assertEquals(0L, eng.team0Ping);
        assertEquals(19, eng.pathNextId);
        assertEquals(expectedRngState, rng.getState());
        assertEquals(expectedRngCalls, rng.getCallCount());
        assertTrue(eng.invariantsEnforced);
        assertTrue(clock.isPaused(), "Interactive load should pause on exact tick boundary");
        assertEquals(0, clock.getPendingSteps());
        assertEquals(1L, mgr.getLoadCount());
    }

    @Test
    void restoringGuardResetsEvenWhenLoadThrows() {
        FakeEngine eng = new FakeEngine();
        eng.tick = 60;
        TasRng rng = new TasRng(42L);
        SavestateManager[] ref = new SavestateManager[1];
        SavestateManager mgr = new SavestateManager(
                new GreenzoneBuffer(60, 10, 1024 * 1024),
                fakeAccessor(ref, new AtomicBoolean(false)));
        ref[0] = mgr;

        Savestate saved = mgr.captureNow(eng, rng);
        assertNotNull(saved);

        eng.throwOnLoad = true;
        assertThrows(RuntimeException.class, () -> mgr.restoreNow(eng, saved, rng, null, true));
        assertFalse(mgr.isRestoringSavestate(), "Guard must reset in finally block even if load throws");
    }

    @Test
    void crossMapSavestateLoadIsRejected() {
        FakeEngine eng = new FakeEngine();
        eng.mapPath = "maps/campaign/m1.tmx";
        eng.tick = 60;
        TasRng rng = new TasRng(42L);

        SavestateManager mgr = new SavestateManager(
                new GreenzoneBuffer(60, 10, 1024 * 1024),
                fakeAccessor(null, null));

        Savestate saved = mgr.saveToSlot(2, eng, rng);
        assertNotNull(saved);

        eng.mapPath = "maps/campaign/m2.tmx";
        assertFalse(mgr.restoreNow(eng, saved, rng, null, true));
        assertEquals(0L, mgr.getLoadCount());
    }

    @Test
    void onAfterSimTickAutoCapturesAndPrunesStaleFutureBranch() {
        FakeEngine eng = new FakeEngine();
        TasRng rng = new TasRng(1L);
        GreenzoneBuffer gz = new GreenzoneBuffer(60, 50, 16 * 1024 * 1024);
        SavestateManager mgr = new SavestateManager(gz, fakeAccessor(null, null));

        for (int t = 1; t <= 180; t++) {
            eng.tick = t;
            mgr.onAfterSimTick(eng, rng);
        }
        assertEquals(3, gz.size());
        assertEquals(60, gz.getOldestTick());
        assertEquals(180, gz.getNewestTick());

        // Simulate loading tick 60 and stepping forward to tick 61 (branching)
        eng.tick = 61;
        mgr.onAfterSimTick(eng, rng);
        assertEquals(1, gz.size());
        assertEquals(60, gz.getNewestTick());
        assertNull(gz.getExact(120));
        assertNull(gz.getExact(180));
    }

    @Test
    void processPendingActionsHandlesSaveLoadAndGreenzoneRewind() {
        TasRuntime rt = TasRuntime.get();
        FakeEngine eng = new FakeEngine();
        eng.tick = 60;
        GreenzoneBuffer gz = new GreenzoneBuffer(60, 50, 16 * 1024 * 1024);
        SavestateManager mgr = new SavestateManager(gz, fakeAccessor(null, null));

        // Save slot 0 via pending request -> returns false (does not skip frame)
        mgr.requestSaveSlot(0);
        assertTrue(mgr.hasPendingRequest());
        assertFalse(mgr.processPendingActions(eng, rt));
        assertFalse(mgr.hasPendingRequest());
        assertNotNull(mgr.getSlot(0));

        // Loading an empty slot returns false
        mgr.requestLoadSlot(3);
        assertFalse(mgr.processPendingActions(eng, rt));

        // Advance and record another greenzone point at 120, then rewind via Backspace request
        eng.tick = 120;
        mgr.onAfterSimTick(eng, rt.getTasRng());
        eng.tick = 150;
        mgr.requestRewindGreenzone();
        assertTrue(mgr.processPendingActions(eng, rt), "Successful load must return true so caller skips ticking this frame");
        assertEquals(120, eng.tick);

        // Rewind again from 120 -> 60
        mgr.requestRewindGreenzone();
        assertTrue(mgr.processPendingActions(eng, rt));
        assertEquals(60, eng.tick);

        // Load slot 0 explicitly
        eng.tick = 200;
        mgr.requestLoadSlot(0);
        assertTrue(mgr.processPendingActions(eng, rt));
        assertEquals(60, eng.tick);

        // Capture Tick-0 anchor and verify Shift+Backspace (requestRewindToTickZero) restores T0
        eng.tick = 0;
        assertNotNull(mgr.captureTickZeroAnchor(eng, rt.getTasRng()));
        assertNotNull(mgr.getTickZeroAnchor());
        eng.tick = 240;
        mgr.requestRewindToTickZero();
        assertTrue(mgr.processPendingActions(eng, rt));
        assertEquals(0, eng.tick);
    }

    @Test
    void sidecarDiffAgainstIsBitExactAndDetectsEveryFieldMismatch() {
        FakeEngine eng = new FakeEngine();
        eng.tick = 100;
        TasRng rng = new TasRng(777L);

        SavestateSidecar a = buildSidecar(eng, rng);
        SavestateSidecar b = buildSidecar(eng, rng);
        assertNull(a.diffAgainst(b));
        assertTrue(a.estimateBytes() > 0);

        // Fractional credit difference
        eng.team0Credits = 1000.2500001;
        SavestateSidecar creditDiff = buildSidecar(eng, rng);
        String msgCredits = a.diffAgainst(creditDiff);
        assertNotNull(msgCredits);
        assertTrue(msgCredits.contains("team[0]"), "Expected team[0] diff, got: " + msgCredits);

        // Ping timestamp difference
        eng.team0Credits = 1000.25;
        eng.team0Ping = 123456789L;
        SavestateSidecar pingDiff = buildSidecar(eng, rng);
        String msgPing = a.diffAgainst(pingDiff);
        assertNotNull(msgPing);
        assertTrue(msgPing.contains("team[0]"), "Expected team[0] diff on ping time, got: " + msgPing);

        // Path nextRequestId difference
        eng.team0Ping = 0L;
        eng.pathNextId = 2;
        SavestateSidecar pathDiff = buildSidecar(eng, rng);
        String msgPath = a.diffAgainst(pathDiff);
        assertNotNull(msgPath);
        assertTrue(msgPath.contains("pathNextId"), "Expected pathNextId diff, got: " + msgPath);

        // AI team timer / attack group cooldown difference
        eng.pathNextId = 1;
        eng.aiAtkRecruitCooldown = 10.0f;
        SavestateSidecar aiDiff = buildSidecar(eng, rng);
        String msgAi = a.diffAgainst(aiDiff);
        assertNotNull(msgAi);
        assertTrue(msgAi.contains("team[1]"), "Expected team[1] AI diff, got: " + msgAi);

        // Unit AI link difference
        eng.aiAtkRecruitCooldown = 45.0f;
        eng.unitAiRegistered = false;
        SavestateSidecar aiLinkDiff = buildSidecar(eng, rng);
        String msgAiLink = a.diffAgainst(aiLinkDiff);
        assertNotNull(msgAiLink);
        assertTrue(msgAiLink.contains("unitAiLinks[0]"), "Expected unitAiLinks[0] diff, got: " + msgAiLink);

        // Unit turret sweep target difference
        eng.unitAiRegistered = true;
        eng.turretSweepTarget = -20.0f;
        SavestateSidecar turretDiff = buildSidecar(eng, rng);
        String msgTurret = a.diffAgainst(turretDiff);
        assertNotNull(msgTurret);
        assertTrue(msgTurret.contains("unitRuntimes[0]"), "Expected unitRuntimes[0] diff, got: " + msgTurret);

        // Tree visual scale difference
        eng.turretSweepTarget = 20.0f;
        eng.treeScale = 1.90f;
        SavestateSidecar treeDiff = buildSidecar(eng, rng);
        String msgTree = a.diffAgainst(treeDiff);
        assertNotNull(msgTree);
        assertTrue(msgTree.contains("treeVisuals[0]"), "Expected treeVisuals[0] diff, got: " + msgTree);

        // Pending AI commands difference
        eng.treeScale = 1.65f;
        eng.pendingAiCommands = new byte[][]{new byte[]{10, 20, 99}};
        SavestateSidecar aiCmdDiff = buildSidecar(eng, rng);
        String msgAiCmd = a.diffAgainst(aiCmdDiff);
        assertNotNull(msgAiCmd);
        assertTrue(msgAiCmd.contains("pendingAiCommands[0]"), "Expected pendingAiCommands[0] diff, got: " + msgAiCmd);

        // Defensive byte-array immutability check on Savestate
        byte[] raw = new byte[]{1, 2, 3};
        Savestate state = new Savestate(raw, a, "maps/test.tmx", 1L, 100L);
        assertTrue(Arrays.equals(new byte[]{1, 2, 3}, state.getSaveBytes()));
    }

    @Test
    void captureToGreenzoneStoresExactOffIntervalTick() {
        FakeEngine eng = new FakeEngine();
        eng.tick = 45;
        eng.igtMs = 720;
        TasRng rng = new TasRng(99L);
        GreenzoneBuffer gz = new GreenzoneBuffer(60, 50, 16 * 1024 * 1024);
        SavestateManager mgr = new SavestateManager(gz, fakeAccessor(null, null));

        Savestate snap = mgr.captureToGreenzone(eng, rng);
        assertNotNull(snap);
        assertEquals(45, snap.getTick());
        assertEquals(1, gz.size());
        assertNotNull(gz.getExact(45));
        assertEquals(1L, mgr.getSaveCount());

        // Re-capturing at the same tick replaces cleanly without duplicating entries
        Savestate snap2 = mgr.captureToGreenzone(eng, rng);
        assertNotNull(snap2);
        assertEquals(1, gz.size());
        assertEquals(2L, mgr.getSaveCount());
    }

    @Test
    void teamStatsCacheUnitCapAndCountTrackedInTeamSnapshot() {
        SavestateSidecar.TeamSnapshot freshT0 = new SavestateSidecar.TeamSnapshot(
                0, 1000.0, 0.0, 0, 0L, 15.0f, -1, false, true, true, 4, 5, 4, null);
        SavestateSidecar.TeamSnapshot reloadedT0 = new SavestateSidecar.TeamSnapshot(
                0, 1000.0, 0.0, 0, 0L, 15.0f, -1, false, true, true, 4, 500, 4, null);
        SavestateSidecar.TeamSnapshot countDiff = new SavestateSidecar.TeamSnapshot(
                0, 1000.0, 0.0, 0, 0L, 15.0f, -1, false, true, true, 4, 5, 5, null);

        assertEquals(5, freshT0.cachedUnitCap);
        assertEquals(4, freshT0.cachedUnitCount);
        assertNotEquals(freshT0, reloadedT0, "cachedUnitCap difference (5 vs 500) must break equality");
        assertNotEquals(freshT0, countDiff, "cachedUnitCount difference (4 vs 5) must break equality");
        assertTrue(freshT0.toString().contains("cap=5,cnt=4"));
    }

    @Test
    void sidecarToTelemetryMapExposesStructuredFieldsForDesyncBisector() {
        FakeEngine eng = new FakeEngine();
        eng.tick = 180;
        eng.igtMs = 2880;
        eng.corpseCounter = 3;
        TasRng rng = new TasRng(77L);
        rng.nextInt(100);
        SavestateSidecar sc = buildSidecar(eng, rng);

        java.util.Map<String, Object> map = sc.toTelemetryMap();
        assertEquals(Integer.valueOf(180), map.get("tick"));
        assertEquals(Integer.valueOf(2880), map.get("igtMs"));
        assertEquals(Integer.valueOf(3), map.get("corpseCounter"));
        assertEquals(Long.toHexString(rng.getState()), map.get("tasRngState"));
        assertEquals(Long.valueOf(1L), map.get("tasRngCallCount"));
        assertNotNull(map.get("teams"));
        assertEquals(sc.toSummaryString(), map.get("summary"));
    }

    @Test
    void trialModeSkipsAutoGreenzoneCaptureWhileStillPruningFutureBranch() {
        FakeEngine eng = new FakeEngine();
        TasRng rng = new TasRng(5L);
        GreenzoneBuffer gz = new GreenzoneBuffer(60, 50, 16 * 1024 * 1024);
        SavestateManager mgr = new SavestateManager(gz, fakeAccessor(null, null));

        // During trial mode, auto-capture at ticks 60 and 120 must be skipped
        for (int t = 1; t <= 120; t++) {
            eng.tick = t;
            mgr.onAfterSimTick(eng, rng, false, true);
        }
        assertEquals(0, gz.size());
        assertEquals(0L, mgr.getSaveCount());

        // Record normal snapshots at 60 and 120, then step forward from 60 in trial mode
        eng.tick = 60;
        mgr.onAfterSimTick(eng, rng, false, false);
        eng.tick = 120;
        mgr.onAfterSimTick(eng, rng, false, false);
        assertEquals(2, gz.size());

        // With preserveFutureGreenzone=true and trialMode=true, future snapshot stays intact
        eng.tick = 61;
        mgr.onAfterSimTick(eng, rng, true, true);
        assertEquals(2, gz.size());

        // With preserveFutureGreenzone=false and trialMode=true, future snapshot (>61) is pruned
        mgr.onAfterSimTick(eng, rng, false, true);
        assertEquals(1, gz.size());
        assertEquals(60, gz.getNewestTick());
    }
}
