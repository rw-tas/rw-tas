package rwtas.movie;

import org.junit.jupiter.api.Test;
import rwtas.core.TasConfig;
import rwtas.core.TickController;
import rwtas.determinism.TasRng;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MovieManagerTest {

    private static final class FakeCommand {
        final boolean isPlayer;
        final TasCommand payload;

        FakeCommand(boolean isPlayer, TasCommand payload) {
            this.isPlayer = isPlayer;
            this.payload = payload;
        }
    }

    private static final class FakeEngine {
        int tick = 0;
        int seed = 12345;
        int aiDifficulty = 0;
        int playerTeamId = 0;
        String mapPath = "maps/normal/m1.tmx";
        int listLiveUnitsCalls = 0;
        int getLiveUnitCountCalls = 0;
        final List<Object> pending = new ArrayList<Object>();
        final List<UnitTracker.LiveUnitInfo> liveUnits = new ArrayList<UnitTracker.LiveUnitInfo>();
    }

    private static MovieManager.EngineAccessor fakeAccessor() {
        return new MovieManager.EngineAccessor() {
            @Override
            public int getTick(Object engine) {
                return ((FakeEngine) engine).tick;
            }

            @Override
            public int getGlobalSeed(Object engine) {
                return ((FakeEngine) engine).seed;
            }

            @Override
            public void setGlobalSeed(Object engine, int seed) {
                ((FakeEngine) engine).seed = seed;
            }

            @Override
            public String getMapPath(Object engine) {
                return ((FakeEngine) engine).mapPath;
            }

            @Override
            public String computeMapHash(Object engine) {
                return "deadbeef";
            }

            @Override
            public String getGameModeName(Object engine) {
                return "campaign";
            }

            @Override
            public String getRwVersion(Object engine) {
                return "1.15";
            }

            @Override
            public int getAiDifficulty(Object engine) {
                return ((FakeEngine) engine).aiDifficulty;
            }

            @Override
            public void syncAiDifficulty(Object engine, int difficulty) {
                ((FakeEngine) engine).aiDifficulty = difficulty;
            }

            @Override
            public int getPlayerTeamId(Object engine) {
                return ((FakeEngine) engine).playerTeamId;
            }

            @Override
            public List<MovieHeader.ModEntry> getEnabledMods(Object engine) {
                return Collections.emptyList();
            }

            @Override
            public List<Object> getPendingCommandList(Object engine) {
                return ((FakeEngine) engine).pending;
            }

            @Override
            public boolean isPlayerCommand(Object engine, Object rwCommand) {
                return ((FakeCommand) rwCommand).isPlayer;
            }

            @Override
            public TasCommand captureCommand(Object engine, Object rwCommand, int tick, int seq, UnitTracker tracker) {
                TasCommand base = ((FakeCommand) rwCommand).payload;
                String[] tags = tracker != null ? tracker.resolveTagsForIds(base.unitIds) : null;
                return new TasCommand(
                        tick, seq, base.teamId, base.commandingPlayerId, base.unitIds, tags,
                        base.waypoint, base.actionId, base.actionX, base.actionY, base.actionTargetUnitId,
                        base.attackMode, base.rallyX, base.rallyY, base.stop, base.addToQueue,
                        base.replaceActive, base.stopOrUndo, base.dedupWaypoint, base.sharedControlMask,
                        base.systemCommand, base.systemStepRate, base.systemFloatT, base.systemAction);
            }

            @Override
            public Object buildEngineCommand(Object engine, TasCommand cmd) {
                return new FakeCommand(true, cmd);
            }

            @Override
            public List<UnitTracker.LiveUnitInfo> listLiveUnits(Object engine) {
                FakeEngine fe = (FakeEngine) engine;
                fe.listLiveUnitsCalls++;
                return new ArrayList<UnitTracker.LiveUnitInfo>(fe.liveUnits);
            }

            @Override
            public int getLiveUnitCount(Object engine) {
                FakeEngine fe = (FakeEngine) engine;
                fe.getLiveUnitCountCalls++;
                return fe.liveUnits.size();
            }
        };
    }

    private static TasCommand moveCmd(int tick, long unitId, float x, float y) {
        return new TasCommand(
                tick, 0, 0, null, new long[]{unitId}, null, TasWaypoint.move(x, y),
                null, null, null, -1L, null, null, null,
                false, false, false, false, false, (short) 0, false, 0.0f, 0.0f, 0);
    }

    @Test
    void recordPlaybackAndReadOnlyBlockingPreserveAiCommands() {
        FakeEngine eng = new FakeEngine();
        eng.liveUnits.add(new UnitTracker.LiveUnitInfo(10L, "builder", 0, 100.0f, 100.0f, true, false, false));
        eng.liveUnits.add(new UnitTracker.LiveUnitInfo(20L, "tank", 1, 500.0f, 500.0f, true, false, false));

        TasConfig cfg = TasConfig.load("pauseAtMovieEnd=false");
        TasRng rng = new TasRng(1L);
        TickController clock = new TickController(1.0f, 32, 12_000_000L, false);
        MovieManager mm = new MovieManager(cfg, fakeAccessor());

        mm.onLevelLoaded(eng, cfg, rng);
        TasMovie movie = mm.startNewRecording(eng, cfg);
        assertEquals(MovieMode.RECORD, mm.getMode());

        // Tick 5: one AI command + two simultaneous player commands
        eng.tick = 5;
        FakeCommand aiCmd = new FakeCommand(false, moveCmd(5, 20L, 400.0f, 400.0f));
        eng.pending.add(aiCmd);
        eng.pending.add(new FakeCommand(true, moveCmd(5, 10L, 200.0f, 300.0f)));
        eng.pending.add(new FakeCommand(true, moveCmd(5, 10L, 250.0f, 350.0f)));
        mm.onBeforeCommandDispatch(eng, clock);

        assertEquals(2, mm.getCommandsRecorded());
        assertEquals(2, movie.getCommandsAtTick(5).size());
        assertArrayEquals(new String[]{"builder#1"}, movie.getCommandsAtTick(5).get(0).unitTags);
        assertEquals(3, eng.pending.size(), "AI + player commands remain queued for RW dispatch");

        // Switch to PLAYBACK on fresh state with wrong seed -> armLoadedMovie restores movie seed
        eng.pending.clear();
        eng.seed = 99999;
        mm.armLoadedMovie(eng, rng, movie, MovieMode.PLAYBACK);
        assertEquals(12345, eng.seed);
        assertEquals(MovieMode.PLAYBACK, mm.getMode());

        // Tick 5 playback: inject an AI cmd + a stray manual player cmd -> player cmd blocked, 2 movie cmds injected
        eng.tick = 5;
        eng.pending.add(aiCmd);
        eng.pending.add(new FakeCommand(true, moveCmd(5, 10L, 999.0f, 999.0f)));
        mm.onBeforeCommandDispatch(eng, clock);

        assertEquals(1, mm.getBlockedPlayerCommands());
        assertEquals(2, mm.getCommandsPlayed());
        assertEquals(3, eng.pending.size());
        assertSame(aiCmd, eng.pending.get(0));
        assertEquals(200.0f, ((FakeCommand) eng.pending.get(1)).payload.waypoint.x);
        assertEquals(250.0f, ((FakeCommand) eng.pending.get(2)).payload.waypoint.x);

        // Savestate load in PLAYBACK must NOT truncate or increment rerecords
        mm.onSavestateLoaded(eng, 0, null);
        assertEquals(0, movie.getHeader().getRerecordCount());
        assertEquals(2, movie.getTotalCommandCount());
    }

    @Test
    void readWriteSavestateBranchTruncatesAndIncrementsRerecordCount() {
        FakeEngine eng = new FakeEngine();
        eng.liveUnits.add(new UnitTracker.LiveUnitInfo(10L, "builder", 0, 100.0f, 100.0f, true, false, false));

        TasConfig cfg = TasConfig.load("pauseAtMovieEnd=false");
        TasRng rng = new TasRng(12345L);
        TickController clock = new TickController(1.0f, 32, 12_000_000L, false);
        MovieManager mm = new MovieManager(cfg, fakeAccessor());
        mm.onLevelLoaded(eng, cfg, rng);

        TasMovie movie = mm.startNewRecording(eng, cfg);
        movie.addCommand(moveCmd(10, 10L, 150.0f, 150.0f));
        movie.addCommand(moveCmd(650, 10L, 600.0f, 600.0f));

        // Switch to PLAYBACK -> READ_WRITE
        mm.armLoadedMovie(eng, rng, movie, MovieMode.READ_WRITE);
        assertEquals(MovieMode.READ_WRITE, mm.getMode());

        // Playing tick 10 with no manual input replays recorded command
        eng.tick = 10;
        eng.pending.clear();
        mm.onBeforeCommandDispatch(eng, clock);
        assertEquals(1, eng.pending.size());
        assertEquals(150.0f, ((FakeCommand) eng.pending.get(0)).payload.waypoint.x);

        // Loading savestate at tick 600 in READ_WRITE truncates tick >= 600 and increments rerecords
        mm.onSavestateLoaded(eng, 600, null);
        assertEquals(1, movie.getHeader().getRerecordCount());
        assertEquals(1, movie.getTotalCommandCount());
        assertFalse(movie.hasCommandsAtOrAfter(600));

        // Stage new alternate command at tick 650
        eng.tick = 650;
        eng.pending.clear();
        eng.pending.add(new FakeCommand(true, moveCmd(650, 10L, 50.0f, 75.0f)));
        mm.onBeforeCommandDispatch(eng, clock);
        assertEquals(2, movie.getTotalCommandCount());
        assertEquals(50.0f, movie.getCommandsAtTick(650).get(0).waypoint.x);
    }

    @Test
    void clearStagedPlayerCommandsPreservesPendingAiCommands() {
        FakeEngine eng = new FakeEngine();
        MovieManager mm = new MovieManager(TasConfig.load(""), fakeAccessor());
        FakeCommand ai1 = new FakeCommand(false, moveCmd(1, 20L, 1.0f, 2.0f));
        FakeCommand p1 = new FakeCommand(true, moveCmd(1, 10L, 3.0f, 4.0f));
        FakeCommand p2 = new FakeCommand(true, moveCmd(1, 10L, 5.0f, 6.0f));
        eng.pending.addAll(Arrays.asList(ai1, p1, p2));

        assertEquals(2, mm.getStagedPlayerCommandCount(eng));
        int cleared = mm.clearStagedPlayerCommands(eng);
        assertEquals(2, cleared);
        assertEquals(1, eng.pending.size());
        assertSame(ai1, eng.pending.get(0));
    }

    @Test
    void unitTrackerDetectsAndRemapsShiftedUnitIds() {
        UnitTracker tracker = new UnitTracker();
        List<UnitTracker.LiveUnitInfo> t0 = Arrays.asList(
                new UnitTracker.LiveUnitInfo(100L, "builder", 0, 200.0f, 200.0f, true, false, false),
                new UnitTracker.LiveUnitInfo(101L, "tank", 0, 250.0f, 220.0f, true, false, false));
        List<UnitMetadata> init = tracker.scan(t0, 0);
        assertEquals("builder#1", init.get(0).tag);
        assertEquals("tank#1", init.get(1).tag);

        MovieHeader header = new MovieHeader(1, "1.15", 176, 96, "m1", "m1", "", null, "campaign", 1, 1.0f, 0, 0, 100, "", "", "");
        TasMovie movie = new TasMovie(header);
        movie.registerUnit(new UnitMetadata(555L, "tank#1", "tank", 0, 0, 252.0f, 222.0f));

        // Movie references old ID 555 (tank#1), which shifted to live ID 101!
        TasCommand cmd = new TasCommand(
                50, 0, 0, null, new long[]{555L}, new String[]{"tank#1"}, TasWaypoint.move(400.0f, 400.0f),
                null, null, null, -1L, null, null, null,
                false, false, false, false, false, (short) 0, false, 0.0f, 0.0f, 0);

        long[] resolved = new long[1];
        int warnings = tracker.validateAgainstMovie(cmd, movie, t0, true, resolved);
        assertEquals(1, warnings);
        assertEquals(101L, resolved[0], "Symbolic tag/type match should remap shifted ID 555 -> 101");
    }

    @Test
    void sameSessionReloadPreservesPlaybackRestoresSeedAndResetsOnMapChange(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tempDir) throws Exception {
        FakeEngine eng = new FakeEngine();
        eng.seed = 424242;
        eng.aiDifficulty = 2;
        eng.liveUnits.add(new UnitTracker.LiveUnitInfo(10L, "builder", 0, 100.0f, 100.0f, true, false, false));

        java.io.File movieFile = tempDir.resolve("same-session.rwtas").toFile();
        TasConfig cfg = TasConfig.load("movieMode=record,movieFile=" + movieFile.getAbsolutePath() + ",pauseAtMovieEnd=false");
        TasRng rng = new TasRng(424242L);
        TickController clock = new TickController(1.0f, 32, 12_000_000L, false);
        MovieManager mm = new MovieManager(cfg, fakeAccessor());

        // 1. First level load honors startup movieMode=record
        mm.onLevelLoaded(eng, cfg, rng);
        assertEquals(MovieMode.RECORD, mm.getMode());
        eng.tick = 5;
        eng.pending.add(new FakeCommand(true, moveCmd(5, 10L, 300.0f, 400.0f)));
        mm.onBeforeCommandDispatch(eng, clock);
        assertNotNull(mm.saveActiveMovie(null));

        // 2. Switch to PLAYBACK and simulate in-game Restart on same map with brand-new random seed & diff
        mm.toggleReadOnlyOrBranch(eng, cfg);
        assertEquals(MovieMode.PLAYBACK, mm.getMode());
        eng.tick = 0;
        eng.seed = 999999;
        eng.aiDifficulty = -2;
        rng.seed(999999L);
        mm.onLevelLoaded(eng, cfg, rng);
        assertEquals(MovieMode.PLAYBACK, mm.getMode(), "Same-JVM restart must preserve PLAYBACK instead of reverting to startup RECORD");
        assertEquals(424242, eng.seed, "Same-JVM restart must restore movie header initialSeed");
        assertEquals(2, eng.aiDifficulty, "Same-JVM restart must restore movie header aiDifficulty");
        assertEquals(1, mm.getMovieCommandCount());

        // 3. Corrupt seed at tick 0 and call Shift+F11 (reloadMovieFromDisk) -> restores seed & difficulty
        eng.seed = 111111;
        eng.aiDifficulty = 0;
        assertTrue(mm.reloadMovieFromDisk(eng, rng));
        assertEquals(MovieMode.PLAYBACK, mm.getMode());
        assertEquals(424242, eng.seed, "Shift+F11 at tick 0 must restore movie header initialSeed");
        assertEquals(2, eng.aiDifficulty);

        // 4. Rewind to tick 0 via savestate in PLAYBACK also restores movie header seed
        eng.seed = 777777;
        eng.aiDifficulty = -1;
        mm.onSavestateLoaded(eng, 0, null);
        assertEquals(424242, eng.seed, "Savestate load at T0 in PLAYBACK must enforce movie header seed");
        assertEquals(2, eng.aiDifficulty);

        // 5. Loading a different map cleanly resets to OFF
        eng.mapPath = "maps/normal/m2.tmx";
        mm.onLevelLoaded(eng, cfg, rng);
        assertEquals(MovieMode.OFF, mm.getMode());
        assertNull(mm.getActiveMovie());
    }

    @Test
    void onAfterSimTickGatesReflectiveUnitScansAcrossModesAndCommandTicks() {
        FakeEngine eng = new FakeEngine();
        eng.liveUnits.add(new UnitTracker.LiveUnitInfo(10L, "builder", 0, 100.0f, 100.0f, true, false, false));
        eng.liveUnits.add(new UnitTracker.LiveUnitInfo(20L, "tank", 1, 500.0f, 500.0f, true, false, false));

        TasConfig cfg = TasConfig.load("pauseAtMovieEnd=false");
        TasRng rng = new TasRng(12345L);
        TickController clock = new TickController(1.0f, 32, 12_000_000L, false);
        MovieManager mm = new MovieManager(cfg, fakeAccessor());

        // Initially OFF: getMovieRevision() == 0 and onAfterSimTick skips listLiveUnits completely.
        mm.onLevelLoaded(eng, cfg, rng);
        assertEquals(MovieMode.OFF, mm.getMode());
        assertEquals(0L, mm.getMovieRevision());
        eng.listLiveUnitsCalls = 0;
        eng.getLiveUnitCountCalls = 0;
        for (int t = 1; t <= 10; t++) {
            eng.tick = t;
            mm.onAfterSimTick(eng);
        }
        assertEquals(0, eng.listLiveUnitsCalls, "OFF mode must never call listLiveUnits()");
        assertEquals(0, eng.getLiveUnitCountCalls, "OFF mode must skip getLiveUnitCount() too");

        // Prepare a movie with a recorded command at tick 5 and reload at T0 in PLAYBACK.
        TasMovie movie = mm.startNewRecording(eng, cfg);
        movie.addCommand(moveCmd(5, 10L, 200.0f, 200.0f));
        assertTrue(mm.getMovieRevision() > 0L);

        eng.tick = 0;
        mm.armLoadedMovie(eng, rng, movie, MovieMode.PLAYBACK);
        mm.onLevelLoaded(eng, cfg, rng);
        assertEquals(MovieMode.PLAYBACK, mm.getMode());

        // PLAYBACK ticks 1..4 with unchanged unit count: 0 listLiveUnits() scans!
        eng.listLiveUnitsCalls = 0;
        eng.getLiveUnitCountCalls = 0;
        for (int t = 1; t <= 4; t++) {
            eng.tick = t;
            mm.onAfterSimTick(eng);
        }
        assertEquals(0, eng.listLiveUnitsCalls, "PLAYBACK must skip listLiveUnits when unit count is unchanged");
        assertEquals(4, eng.getLiveUnitCountCalls, "PLAYBACK should only poll fast getLiveUnitCount");

        // Tick 5 command tick: injectRecordedCommands scans once, then onAfterSimTick avoids duplicate scan.
        eng.tick = 5;
        eng.pending.clear();
        eng.listLiveUnitsCalls = 0;
        mm.onBeforeCommandDispatch(eng, clock);
        assertEquals(1, eng.listLiveUnitsCalls, "Command tick dispatch scans live units once");
        mm.onAfterSimTick(eng);
        assertEquals(1, eng.listLiveUnitsCalls, "onAfterSimTick must not duplicate scan on same command tick");

        // Tick 6: new unit spawns (count 2 -> 3) -> PLAYBACK rescans once, then tick 7 skips again.
        eng.tick = 6;
        eng.liveUnits.add(new UnitTracker.LiveUnitInfo(30L, "scout", 0, 150.0f, 150.0f, true, false, false));
        eng.listLiveUnitsCalls = 0;
        mm.onAfterSimTick(eng);
        assertEquals(1, eng.listLiveUnitsCalls, "PLAYBACK must rescan when live unit count changes");
        assertNotNull(mm.getUnitTracker().getById(30L), "Newly spawned unit should be tracked after count change");
        eng.tick = 7;
        mm.onAfterSimTick(eng);
        assertEquals(1, eng.listLiveUnitsCalls, "Subsequent unchanged tick in PLAYBACK skips listLiveUnits");

        // RECORD mode: first tick after load/savestate scans, unchanged ticks skip, newly spawned player unit registers.
        eng.liveUnits.clear();
        eng.liveUnits.add(new UnitTracker.LiveUnitInfo(10L, "builder", 0, 100.0f, 100.0f, true, false, false));
        eng.tick = 0;
        TasMovie recMovie = mm.startNewRecording(eng, cfg);
        eng.listLiveUnitsCalls = 0;
        eng.tick = 1;
        mm.onAfterSimTick(eng);
        assertEquals(1, eng.listLiveUnitsCalls, "First tick after recording start/load scans once");
        eng.tick = 2;
        mm.onAfterSimTick(eng);
        assertEquals(1, eng.listLiveUnitsCalls, "Unchanged RECORD tick skips listLiveUnits");

        // Spawn a new player unit + enemy unit at tick 3 -> count changes -> scans & registers player unit only.
        eng.tick = 3;
        eng.liveUnits.add(new UnitTracker.LiveUnitInfo(40L, "heavyTank", 0, 220.0f, 220.0f, true, false, false));
        eng.liveUnits.add(new UnitTracker.LiveUnitInfo(41L, "heavyTank", 1, 820.0f, 820.0f, true, false, false));
        mm.onAfterSimTick(eng);
        assertEquals(2, eng.listLiveUnitsCalls, "RECORD must rescan when unit count changes");
        assertNotNull(recMovie.getUnitMetadata(40L), "Newly spawned player unit must be registered in active movie");
        assertNull(recMovie.getUnitMetadata(41L), "Enemy unit must not be registered as a player unit");

        // Savestate load resets tracking so first tick after savestate in READ_WRITE scans once, then skips.
        mm.armLoadedMovie(eng, rng, recMovie, MovieMode.READ_WRITE);
        mm.onSavestateLoaded(eng, 2, null, true);
        eng.listLiveUnitsCalls = 0;
        eng.tick = 3;
        mm.onAfterSimTick(eng);
        assertEquals(1, eng.listLiveUnitsCalls, "First tick after savestate in READ_WRITE scans once");
        eng.tick = 4;
        mm.onAfterSimTick(eng);
        assertEquals(1, eng.listLiveUnitsCalls, "Subsequent unchanged tick in READ_WRITE skips listLiveUnits");
    }

    @Test
    void defaultGetLiveUnitCountFallsBackToListLiveUnitsSize() {
        FakeEngine eng = new FakeEngine();
        eng.liveUnits.add(new UnitTracker.LiveUnitInfo(1L, "builder", 0, 10.0f, 10.0f, true, false, false));
        eng.liveUnits.add(new UnitTracker.LiveUnitInfo(2L, "tank", 0, 20.0f, 20.0f, true, false, false));

        MovieManager.EngineAccessor legacyDelegate = fakeAccessor();
        MovieManager.EngineAccessor legacyOnly = new MovieManager.EngineAccessor() {
            @Override
            public int getTick(Object engine) {
                return legacyDelegate.getTick(engine);
            }

            @Override
            public int getGlobalSeed(Object engine) {
                return legacyDelegate.getGlobalSeed(engine);
            }

            @Override
            public void setGlobalSeed(Object engine, int seed) {
                legacyDelegate.setGlobalSeed(engine, seed);
            }

            @Override
            public String getMapPath(Object engine) {
                return legacyDelegate.getMapPath(engine);
            }

            @Override
            public String computeMapHash(Object engine) {
                return legacyDelegate.computeMapHash(engine);
            }

            @Override
            public String getGameModeName(Object engine) {
                return legacyDelegate.getGameModeName(engine);
            }

            @Override
            public String getRwVersion(Object engine) {
                return legacyDelegate.getRwVersion(engine);
            }

            @Override
            public int getAiDifficulty(Object engine) {
                return legacyDelegate.getAiDifficulty(engine);
            }

            @Override
            public void syncAiDifficulty(Object engine, int difficulty) {
                legacyDelegate.syncAiDifficulty(engine, difficulty);
            }

            @Override
            public int getPlayerTeamId(Object engine) {
                return legacyDelegate.getPlayerTeamId(engine);
            }

            @Override
            public List<MovieHeader.ModEntry> getEnabledMods(Object engine) {
                return legacyDelegate.getEnabledMods(engine);
            }

            @Override
            public List<Object> getPendingCommandList(Object engine) {
                return legacyDelegate.getPendingCommandList(engine);
            }

            @Override
            public boolean isPlayerCommand(Object engine, Object rwCommand) {
                return legacyDelegate.isPlayerCommand(engine, rwCommand);
            }

            @Override
            public TasCommand captureCommand(Object engine, Object rwCommand, int tick, int seq, UnitTracker tracker) {
                return legacyDelegate.captureCommand(engine, rwCommand, tick, seq, tracker);
            }

            @Override
            public Object buildEngineCommand(Object engine, TasCommand cmd) {
                return legacyDelegate.buildEngineCommand(engine, cmd);
            }

            @Override
            public List<UnitTracker.LiveUnitInfo> listLiveUnits(Object engine) {
                return legacyDelegate.listLiveUnits(engine);
            }
        };

        assertEquals(2, legacyOnly.getLiveUnitCount(eng));
        assertEquals(1, eng.listLiveUnitsCalls);
    }
}
