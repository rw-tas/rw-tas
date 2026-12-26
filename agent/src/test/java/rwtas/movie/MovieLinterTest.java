package rwtas.movie;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MovieLinterTest {

    private static TasMovie emptyMovie() {
        MovieHeader h = new MovieHeader(
                1, "1.15", 176, 96, "maps/m1.tmx", "m1", "", Collections.<MovieHeader.ModEntry>emptyList(),
                "campaign", 12345, 1.0f, 0, 0, 200, "", "", "");
        return new TasMovie(h);
    }

    @Test
    void lintCommandsDetectsActorCategoriesAndProposesSymbolicAndNearestRemaps() {
        TasMovie movie = emptyMovie();
        movie.registerUnit(new UnitMetadata(10L, "heavyTank#1", "heavyTank", 0, 0, 100f, 100f));
        movie.registerUnit(new UnitMetadata(11L, "heavyTank#2", "heavyTank", 0, 0, 200f, 100f));
        movie.registerUnit(new UnitMetadata(12L, "builder#1", "builder", 0, 80, 50f, 50f));
        movie.registerUnit(new UnitMetadata(13L, "scout#1", "scout", 0, 0, 300f, 300f));

        UnitTracker tracker = new UnitTracker();
        // Live units at T50: heavyTank#1 shifted to ID 101, heavyTank#2 shifted to ID 102,
        // old ID 10 is now an enemy turret, ID 20 is non-orderable prop, ID 30 is enemy tank.
        List<UnitTracker.LiveUnitInfo> live = Arrays.asList(
                new UnitTracker.LiveUnitInfo(101L, "heavyTank", 0, 102f, 100f, true, false, false),
                new UnitTracker.LiveUnitInfo(102L, "heavyTank", 0, 205f, 100f, true, false, false),
                new UnitTracker.LiveUnitInfo(10L, "turret", 1, 500f, 500f, true, true, false),
                new UnitTracker.LiveUnitInfo(20L, "tree", 0, 10f, 10f, false, false, true),
                new UnitTracker.LiveUnitInfo(30L, "heavyTank", 1, 600f, 600f, true, false, false)
        );
        tracker.scan(live, 0);

        Set<Long> seen = new HashSet<Long>();
        seen.add(Long.valueOf(13L)); // scout#1 existed earlier and died before T50

        // Cmd 0: shifted actor #10 (expects heavyTank#1) + missing actor #11 (expects heavyTank#2)
        TasCommand c0 = new TasCommand(
                50, 0, 0, null, new long[]{10L, 11L}, new String[]{"heavyTank#1", "heavyTank#2"},
                TasWaypoint.move(300f, 300f), null, null, null, -1L, null, null, null,
                false, false, false, false, false, (short) 0, false, 0f, 0f, 0);
        // Cmd 1: pre-spawn actor #12 (firstSeenTick=80 > 50), dead actor #13, wrong-team #30, non-orderable #20
        TasCommand c1 = new TasCommand(
                50, 1, 0, null, new long[]{12L, 13L, 30L, 20L}, null,
                TasWaypoint.move(400f, 400f), null, null, null, -1L, null, null, null,
                false, false, false, false, false, (short) 0, false, 0f, 0f, 0);

        List<MovieLinter.LintIssue> issues = new ArrayList<MovieLinter.LintIssue>();
        List<TasCommand> proposed = new ArrayList<TasCommand>();
        int changed = MovieLinter.lintCommandsAtTick(
                50, Arrays.asList(c0, c1), movie, tracker, live, seen, issues, proposed);

        assertEquals(1, changed, "Only cmd 0 should have remappable proposals");
        assertEquals(6, issues.size());

        // Check c0 proposals: #10 -> 101 (symbolic_tag heavyTank#1), #11 -> 102 (symbolic_tag heavyTank#2), distinct!
        assertEquals("SHIFTED_ACTOR", issues.get(0).category);
        assertEquals(101L, issues.get(0).proposedUnitId);
        assertEquals("symbolic_tag", issues.get(0).matchReason);

        assertEquals("MISSING_ACTOR", issues.get(1).category);
        assertEquals(102L, issues.get(1).proposedUnitId);
        assertEquals("symbolic_tag", issues.get(1).matchReason);

        assertArrayEquals(new long[]{101L, 102L}, proposed.get(0).unitIds);

        // Check c1 diagnostic categories
        assertEquals("PRE_SPAWN_ACTOR", issues.get(2).category);
        assertEquals("DEAD_ACTOR", issues.get(3).category);
        assertEquals("WRONG_TEAM_ACTOR", issues.get(4).category);
        assertEquals("NON_ORDERABLE_ACTOR", issues.get(5).category);
        assertEquals("warning", issues.get(5).severity);
    }

    @Test
    void lintCommandsDetectsAndRemapsWaypointAndActionTargetUnits() {
        TasMovie movie = emptyMovie();
        movie.registerUnit(new UnitMetadata(50L, "t1:landFactory#1", "landFactory", 1, 0, 800f, 800f));
        movie.registerUnit(new UnitMetadata(60L, "builder#1", "builder", 0, 0, 120f, 120f));
        movie.registerUnit(new UnitMetadata(70L, "transport#1", "transport", 0, 0, 140f, 140f));

        UnitTracker tracker = new UnitTracker();
        // Enemy factory shifted to ID 500; friendly builder is live at 60; transport shifted to ID 700
        List<UnitTracker.LiveUnitInfo> live = Arrays.asList(
                new UnitTracker.LiveUnitInfo(60L, "builder", 0, 120f, 120f, true, false, false),
                new UnitTracker.LiveUnitInfo(500L, "landFactory", 1, 802f, 799f, true, true, false),
                new UnitTracker.LiveUnitInfo(700L, "transport", 0, 142f, 141f, true, false, false)
        );
        tracker.scan(live, 0);

        // Attack waypoint targeting missing/shifted enemy #50 + actionTarget targeting shifted transport #70
        TasCommand c0 = new TasCommand(
                100, 0, 0, null, new long[]{60L}, new String[]{"builder#1"},
                TasWaypoint.targetUnit("attack", 50L), "act1", null, null, 70L, null, null, null,
                false, false, false, false, false, (short) 0, false, 0f, 0f, 0);

        List<MovieLinter.LintIssue> issues = new ArrayList<MovieLinter.LintIssue>();
        List<TasCommand> proposed = new ArrayList<TasCommand>();
        int changed = MovieLinter.lintCommandsAtTick(
                100, Collections.singletonList(c0), movie, tracker, live, Collections.<Long>emptySet(), issues, proposed);

        assertEquals(1, changed);
        assertEquals(2, issues.size());
        assertEquals("MISSING_TARGET", issues.get(0).category);
        assertEquals("wp.targetUnit", issues.get(0).field);
        assertEquals(500L, issues.get(0).proposedUnitId);

        assertEquals("MISSING_ACTION_TARGET", issues.get(1).category);
        assertEquals("actionTarget", issues.get(1).field);
        assertEquals(700L, issues.get(1).proposedUnitId);

        TasCommand fixed = proposed.get(0);
        assertEquals(500L, fixed.waypoint.targetUnitId);
        assertEquals(700L, fixed.actionTargetUnitId);
    }

    @Test
    void capturedNeutralUnitsAreNotFlaggedAsShiftedActors() {
        TasMovie movie = emptyMovie();
        movie.registerUnit(new UnitMetadata(106L, "t-1:c_tank#1", "c_tank", -1, 0, 1870f, 2230f));
        movie.registerUnit(new UnitMetadata(107L, "t-1:c_tank#2", "c_tank", -1, 0, 1890f, 2230f));

        UnitTracker tracker = new UnitTracker();
        // Neutral tanks captured onto Player 0's team by T1717
        List<UnitTracker.LiveUnitInfo> live = Arrays.asList(
                new UnitTracker.LiveUnitInfo(106L, "c_tank", 0, 1870f, 2230f, true, false, false),
                new UnitTracker.LiveUnitInfo(107L, "c_tank", 0, 1890f, 2230f, true, false, false)
        );
        tracker.scan(live, 1717);

        TasCommand cmd = new TasCommand(
                1717, 0, 0, null, new long[]{106L, 107L}, new String[]{"t-1:c_tank#1", "t-1:c_tank#2"},
                TasWaypoint.move(291f, 1352f), null, null, null, -1L, null, null, null,
                false, false, false, false, false, (short) 0, false, 0f, 0f, 0);

        List<MovieLinter.LintIssue> issues = new ArrayList<MovieLinter.LintIssue>();
        List<TasCommand> proposed = new ArrayList<TasCommand>();
        int changed = MovieLinter.lintCommandsAtTick(
                1717, Collections.singletonList(cmd), movie, tracker, live, Collections.<Long>emptySet(), issues, proposed);

        assertEquals(0, changed);
        assertTrue(issues.isEmpty(), "Captured neutral units on command team must not produce lint issues: " + issues);
    }

    @Test
    void mergeAppliedCheckpointsPreservesPostRemapCheckpointsWhenRemapsApplied() {
        TasMovie movie = emptyMovie();
        movie.putCheckpoint(600, "orig_600");
        movie.putCheckpoint(2400, "orig_2400");
        movie.putCheckpoint(3000, "orig_3000_valid");
        movie.putCheckpoint(3467, "orig_3467_valid");

        java.util.Map<Integer, String> dryRunHashes = new java.util.TreeMap<Integer, String>();
        dryRunHashes.put(Integer.valueOf(600), "orig_600");
        dryRunHashes.put(Integer.valueOf(2400), "orig_2400");
        dryRunHashes.put(Integer.valueOf(3000), "broken_pre_remap_3000");
        dryRunHashes.put(Integer.valueOf(3467), "broken_pre_remap_3467");

        // When T2957 was remapped, only checkpoints < 2957 should be written; >= 2957 keep their valid hashes
        int written = MovieLinter.mergeAppliedCheckpoints(movie, dryRunHashes, 1, 2957);
        assertEquals(2, written);
        assertEquals("orig_600", movie.getCheckpoints().get(Integer.valueOf(600)));
        assertEquals("orig_2400", movie.getCheckpoints().get(Integer.valueOf(2400)));
        assertEquals("orig_3000_valid", movie.getCheckpoints().get(Integer.valueOf(3000)));
        assertEquals("orig_3467_valid", movie.getCheckpoints().get(Integer.valueOf(3467)));

        // When no remaps were applied (clean verification pass), all computed checkpoints are written
        int writtenAll = MovieLinter.mergeAppliedCheckpoints(movie, dryRunHashes, 0, -1);
        assertEquals(4, writtenAll);
        assertEquals("broken_pre_remap_3000", movie.getCheckpoints().get(Integer.valueOf(3000)));
        assertEquals("broken_pre_remap_3467", movie.getCheckpoints().get(Integer.valueOf(3467)));

        // Earliest remap tick ignores issues without proposals so tag-only backfills at early ticks never shrink it
        List<MovieLinter.LintIssue> mixedIssues = Arrays.asList(
                new MovieLinter.LintIssue(10, 0, "error", "DEAD_ACTOR", "unitIds[0]", 5L, null, null, null, -1L, null, null, "dead"),
                new MovieLinter.LintIssue(150, 0, "error", "MISSING_ACTOR", "unitIds[0]", 999L, "tank#1", "tank", null, 86L, "tank#1", "symbolic_tag", "remap"),
                new MovieLinter.LintIssue(200, 0, "error", "SHIFTED_ACTOR", "unitIds[0]", 998L, "tank#2", "tank", "builder", 87L, "tank#2", "symbolic_tag", "remap"));
        assertEquals(150, MovieLinter.findEarliestRemapTick(mixedIssues));
        assertEquals(-1, MovieLinter.findEarliestRemapTick(Collections.singletonList(mixedIssues.get(0))));
    }

    @Test
    void cascadingEarlyProductionShiftRemapsMultipleDownstreamUnitsDistinctly() {
        TasMovie movie = emptyMovie();
        // Original run produced tanks 200, 201, 202 at ticks 100, 200, 300.
        movie.registerUnit(new UnitMetadata(200L, "tank#1", "tank", 0, 100, 300f, 300f));
        movie.registerUnit(new UnitMetadata(201L, "tank#2", "tank", 0, 200, 310f, 300f));
        movie.registerUnit(new UnitMetadata(202L, "tank#3", "tank", 0, 300, 320f, 300f));

        // After inserting an extra builder at tick 20 (taking ID 200), all 3 tanks shifted by +1 -> 201, 202, 203!
        UnitTracker tracker = new UnitTracker();
        List<UnitTracker.LiveUnitInfo> live = Arrays.asList(
                new UnitTracker.LiveUnitInfo(200L, "builder", 0, 100f, 100f, true, false, false),
                new UnitTracker.LiveUnitInfo(201L, "tank", 0, 302f, 300f, true, false, false),
                new UnitTracker.LiveUnitInfo(202L, "tank", 0, 312f, 300f, true, false, false),
                new UnitTracker.LiveUnitInfo(203L, "tank", 0, 322f, 300f, true, false, false)
        );
        tracker.scan(live, 350);

        // Command at T400 commands all 3 shifted tanks using their old IDs (200, 201, 202) and symbolic tags.
        TasCommand groupCmd = new TasCommand(
                400, 0, 0, null, new long[]{200L, 201L, 202L}, new String[]{"tank#1", "tank#2", "tank#3"},
                TasWaypoint.move(900f, 900f), null, null, null, -1L, null, null, null,
                false, false, false, false, false, (short) 0, false, 0f, 0f, 0);

        List<MovieLinter.LintIssue> issues = new ArrayList<MovieLinter.LintIssue>();
        List<TasCommand> proposed = new ArrayList<TasCommand>();
        int changed = MovieLinter.lintCommandsAtTick(
                400, Collections.singletonList(groupCmd), movie, tracker, live, Collections.<Long>emptySet(), issues, proposed);

        assertEquals(1, changed);
        assertEquals(3, issues.size(), "All 3 shifted tank actors must be detected");
        assertArrayEquals(new long[]{201L, 202L, 203L}, proposed.get(0).unitIds);
    }

    @Test
    void untaggedReplayImportRemapsShiftedFactoryWithStickyIdsTagBackfillAndIsolatedEnemyTargets() {
        TasMovie movie = emptyMovie();
        // Simulates a freshly imported .replay: zero UnitMetadata entries and null unitTags!
        TasCommand c76 = new TasCommand(
                76, 0, 0, null, new long[]{113L}, null, null,
                "u_hoverTank", null, null, -1L, null, null, null,
                false, false, false, false, false, (short) 0, false, 0f, 0f, 0);
        TasCommand c117 = new TasCommand(
                117, 0, 0, null, new long[]{96L, 113L}, null, null,
                null, null, null, -1L, null, Float.valueOf(900f), Float.valueOf(1400f),
                false, false, false, false, false, (short) 0, false, 0f, 0f, 0);
        TasCommand c300a = new TasCommand(
                300, 0, 0, null, new long[]{96L}, null, TasWaypoint.targetUnit("attack", 244L),
                null, null, null, -1L, null, null, null,
                false, false, false, false, false, (short) 0, false, 0f, 0f, 0);
        TasCommand c300b = new TasCommand(
                300, 1, 0, null, new long[]{243L}, null, TasWaypoint.move(500f, 500f),
                null, null, null, -1L, null, null, null,
                false, false, false, false, false, (short) 0, false, 0f, 0f, 0);
        movie.addCommand(c76);
        movie.addCommand(c117);
        movie.addCommand(c300a);
        movie.addCommand(c300b);

        List<UnitTracker.LiveUnitInfo> t0Units = Arrays.asList(
                new UnitTracker.LiveUnitInfo(96L, "landFactory", 0, 1650f, 1490f, true, true, false),
                new UnitTracker.LiveUnitInfo(97L, "commandCenter", 0, 1830f, 1490f, true, true, false),
                new UnitTracker.LiveUnitInfo(111L, "c_tank", 1, 500f, 500f, true, false, false)
        );
        UnitTracker tracker = new UnitTracker();
        tracker.scan(t0Units, 0);

        MovieLinter.LintSessionState session = MovieLinter.LintSessionState.fromMovieAndT0Units(movie, t0Units);
        session.supportedActionsByUnitType.put("landFactory", Collections.singleton("u_hoverTank"));
        session.supportedActionsByUnitType.put("commandCenter", Collections.singleton("u_scout"));

        // T76: newly constructed landFactory#2 is at live ID #112 (shifted -1 from replay's #113)
        List<UnitTracker.LiveUnitInfo> liveT76 = new ArrayList<UnitTracker.LiveUnitInfo>(t0Units);
        liveT76.add(new UnitTracker.LiveUnitInfo(112L, "landFactory", 0, 1710f, 1470f, true, true, false));
        tracker.scan(liveT76, 76);

        List<MovieLinter.LintIssue> issues76 = new ArrayList<MovieLinter.LintIssue>();
        List<TasCommand> prop76 = new ArrayList<TasCommand>();
        int ch76 = MovieLinter.lintCommandsAtTick(
                76, Collections.singletonList(c76), movie, tracker, liveT76,
                Collections.<Long>emptySet(), issues76, prop76, session);
        assertEquals(1, ch76);
        assertEquals(1, issues76.size());
        assertEquals(112L, issues76.get(0).proposedUnitId);
        assertEquals("inferred_replay_remap", issues76.get(0).matchReason);
        assertArrayEquals(new long[]{112L}, prop76.get(0).unitIds);
        assertArrayEquals(new String[]{"landFactory#2"}, prop76.get(0).unitTags);

        // T117: unrelated enemy unit now occupies ID #113; sticky remap must still follow #113 -> #112
        // AND valid untagged actor #96 must backfill its symbolic tag "landFactory#1"
        List<UnitTracker.LiveUnitInfo> liveT117 = new ArrayList<UnitTracker.LiveUnitInfo>(liveT76);
        liveT117.add(new UnitTracker.LiveUnitInfo(113L, "c_tank", 1, 600f, 600f, true, false, false));
        tracker.scan(liveT117, 117);

        List<MovieLinter.LintIssue> issues117 = new ArrayList<MovieLinter.LintIssue>();
        List<TasCommand> prop117 = new ArrayList<TasCommand>();
        int ch117 = MovieLinter.lintCommandsAtTick(
                117, Collections.singletonList(c117), movie, tracker, liveT117,
                Collections.<Long>emptySet(), issues117, prop117, session);
        assertEquals(1, ch117);
        assertEquals(1, issues117.size());
        assertEquals("sticky_remap", issues117.get(0).matchReason);
        assertArrayEquals(new long[]{96L, 112L}, prop117.get(0).unitIds);
        assertArrayEquals(new String[]{"landFactory#1", "landFactory#2"}, prop117.get(0).unitTags);

        // T300: enemy attack target #244 -> enemy #243 must NOT block or poison player actor #243 -> player #242
        List<UnitTracker.LiveUnitInfo> liveT300 = new ArrayList<UnitTracker.LiveUnitInfo>(liveT117);
        liveT300.add(new UnitTracker.LiveUnitInfo(242L, "hoverTank", 0, 1500f, 1500f, true, false, false));
        liveT300.add(new UnitTracker.LiveUnitInfo(243L, "c_tank", 1, 400f, 400f, true, false, false));
        tracker.scan(liveT300, 300);

        List<MovieLinter.LintIssue> issues300 = new ArrayList<MovieLinter.LintIssue>();
        List<TasCommand> prop300 = new ArrayList<TasCommand>();
        int ch300 = MovieLinter.lintCommandsAtTick(
                300, Arrays.asList(c300a, c300b), movie, tracker, liveT300,
                Collections.<Long>emptySet(), issues300, prop300, session);
        assertEquals(2, ch300);
        assertEquals(243L, prop300.get(0).waypoint.targetUnitId);
        assertArrayEquals(new long[]{242L}, prop300.get(1).unitIds);
        assertArrayEquals(new String[]{"hoverTank#1"}, prop300.get(1).unitTags);
    }

    @Test
    void testSameTickMultipleCommandsKeepConsistentRemapTarget() {
        TasMovie movie = emptyMovie();
        movie.registerUnit(new UnitMetadata(199L, "hoverTank#1", "hoverTank", 0, 100, 500f, 500f));
        movie.registerUnit(new UnitMetadata(200L, "hoverTank#2", "hoverTank", 0, 105, 520f, 500f));

        // Live units shifted to #201 (hoverTank#1) and #202 (hoverTank#2)
        UnitTracker tracker = new UnitTracker();
        List<UnitTracker.LiveUnitInfo> live = Arrays.asList(
                new UnitTracker.LiveUnitInfo(201L, "hoverTank", 0, 500f, 500f, true, false, false),
                new UnitTracker.LiveUnitInfo(202L, "hoverTank", 0, 520f, 500f, true, false, false)
        );
        tracker.scan(live, 100);

        // 3 queued commands on the SAME tick for the SAME missing actor #199, plus 1 for #200
        TasCommand seq0 = new TasCommand(
                2100, 0, 0, null, new long[]{199L}, new String[]{"hoverTank#1"},
                TasWaypoint.move(400f, 400f), null, null, null, -1L, null, null, null,
                false, false, false, false, false, (short) 0, false, 0f, 0f, 0);
        TasCommand seq1 = new TasCommand(
                2100, 1, 0, null, new long[]{199L}, new String[]{"hoverTank#1"},
                TasWaypoint.move(300f, 300f), null, null, null, -1L, null, null, null,
                true, false, false, false, false, (short) 0, false, 0f, 0f, 0);
        TasCommand seq2 = new TasCommand(
                2100, 2, 0, null, new long[]{199L}, new String[]{"hoverTank#1"},
                TasWaypoint.move(200f, 200f), null, null, null, -1L, null, null, null,
                true, false, false, false, false, (short) 0, false, 0f, 0f, 0);
        TasCommand seq3 = new TasCommand(
                2100, 3, 0, null, new long[]{200L}, new String[]{"hoverTank#2"},
                TasWaypoint.move(250f, 250f), null, null, null, -1L, null, null, null,
                false, false, false, false, false, (short) 0, false, 0f, 0f, 0);

        List<MovieLinter.LintIssue> issues = new ArrayList<MovieLinter.LintIssue>();
        List<TasCommand> proposed = new ArrayList<TasCommand>();
        int changed = MovieLinter.lintCommandsAtTick(
                2100, Arrays.asList(seq0, seq1, seq2, seq3), movie, tracker, live,
                Collections.<Long>emptySet(), issues, proposed);

        assertEquals(4, changed);
        assertArrayEquals(new long[]{201L}, proposed.get(0).unitIds);
        assertArrayEquals(new long[]{201L}, proposed.get(1).unitIds);
        assertArrayEquals(new long[]{201L}, proposed.get(2).unitIds);
        assertArrayEquals(new long[]{202L}, proposed.get(3).unitIds);
    }

    @Test
    void testStickyDeadActorRewritesToDeadIdAndUntaggedActorIgnoresEnemyMetadata() {
        TasMovie movie = emptyMovie();
        // Enemy unit #90 registered in movie.units (e.g. from discoveredUnits after a prior lint apply)
        movie.registerUnit(new UnitMetadata(90L, "t1:hoverTank#1", "hoverTank", 1, 50, 200f, 200f));

        TasCommand c100 = new TasCommand(
                100, 0, 0, null, new long[]{153L}, null, TasWaypoint.move(500f, 500f),
                null, null, null, -1L, null, null, null,
                false, false, false, false, false, (short) 0, false, 0f, 0f, 0);
        TasCommand c200 = new TasCommand(
                200, 0, 0, null, new long[]{153L}, null, TasWaypoint.move(600f, 600f),
                null, null, null, -1L, null, null, null,
                false, false, false, false, false, (short) 0, false, 0f, 0f, 0);
        TasCommand c250 = new TasCommand(
                250, 0, 0, null, new long[]{90L}, null, TasWaypoint.move(700f, 700f),
                null, null, null, -1L, null, null, null,
                false, false, false, false, false, (short) 0, false, 0f, 0f, 0);
        movie.addCommand(c100);
        movie.addCommand(c200);
        movie.addCommand(c250);

        List<UnitTracker.LiveUnitInfo> t0 = Collections.singletonList(
                new UnitTracker.LiveUnitInfo(40L, "commandCenter", 0, 1000f, 1000f, true, true, false));
        UnitTracker tracker = new UnitTracker();
        tracker.scan(t0, 0);
        MovieLinter.LintSessionState session = MovieLinter.LintSessionState.fromMovieAndT0Units(movie, t0);

        // T100: live scout #148 (scout#1) is sticky-remapped from #153
        List<UnitTracker.LiveUnitInfo> live100 = Arrays.asList(
                t0.get(0),
                new UnitTracker.LiveUnitInfo(148L, "scout", 0, 900f, 900f, true, false, false));
        tracker.scan(live100, 100);
        Set<Long> seen = new HashSet<Long>(Arrays.asList(40L, 148L));

        List<MovieLinter.LintIssue> iss100 = new ArrayList<MovieLinter.LintIssue>();
        List<TasCommand> prop100 = new ArrayList<TasCommand>();
        MovieLinter.lintCommandsAtTick(100, Collections.singletonList(c100), movie, tracker, live100, seen, iss100, prop100, session);
        assertArrayEquals(new long[]{148L}, prop100.get(0).unitIds);

        // T200: #148 died and a new #267 (scout#2) exists; #153 must rewrite to dead #148 (not hijack #267)
        List<UnitTracker.LiveUnitInfo> live200 = Arrays.asList(
                t0.get(0),
                new UnitTracker.LiveUnitInfo(267L, "scout", 0, 950f, 950f, true, false, false),
                new UnitTracker.LiveUnitInfo(214L, "hoverTank", 1, 300f, 300f, true, false, false));
        tracker.scan(live200, 200);
        seen.add(267L);
        seen.add(214L);

        List<MovieLinter.LintIssue> iss200 = new ArrayList<MovieLinter.LintIssue>();
        List<TasCommand> prop200 = new ArrayList<TasCommand>();
        int ch200 = MovieLinter.lintCommandsAtTick(200, Collections.singletonList(c200), movie, tracker, live200, seen, iss200, prop200, session);
        assertEquals(1, ch200);
        assertEquals("DEAD_ACTOR", iss200.get(0).category);
        assertEquals(148L, iss200.get(0).proposedUnitId);
        assertEquals("sticky_remap_dead", iss200.get(0).matchReason);
        assertArrayEquals(new long[]{148L}, prop200.get(0).unitIds);
        assertArrayEquals(new String[]{"scout#1"}, prop200.get(0).unitTags);

        // T250: untagged team-0 command for #90 (which matches enemy #90 metadata in movie.units)
        // must NEVER remap onto enemy team-1 unit #214!
        List<MovieLinter.LintIssue> iss250 = new ArrayList<MovieLinter.LintIssue>();
        List<TasCommand> prop250 = new ArrayList<TasCommand>();
        MovieLinter.lintCommandsAtTick(250, Collections.singletonList(c250), movie, tracker, live200, seen, iss250, prop250, session);
        assertEquals(1, iss250.size());
        assertNotEquals(214L, iss250.get(0).proposedUnitId);
    }

    @Test
    void lintIssueCheckpointAndIdleReportSerializationPreserveSchema() {
        MovieLinter.LintIssue issue = new MovieLinter.LintIssue(
                120, 1, "error", "SHIFTED_ACTOR", "unitIds[0]", 999L,
                "tank#1", "tank", "builder", 86L, "tank#1", "symbolic_tag", "shifted");
        java.util.Map<String, Object> issueMap = issue.toMap();
        assertEquals(Integer.valueOf(120), issueMap.get("tick"));
        assertEquals("SHIFTED_ACTOR", issueMap.get("category"));
        assertEquals(Long.valueOf(86L), issueMap.get("proposedUnitId"));
        assertEquals("symbolic_tag", issueMap.get("matchReason"));

        MovieLinter.CheckpointCheck matched = new MovieLinter.CheckpointCheck(600, "abc", "abc", true);
        assertEquals("matched", matched.toMap().get("status"));
        MovieLinter.CheckpointCheck captured = new MovieLinter.CheckpointCheck(1200, null, "def", true);
        assertEquals("captured", captured.toMap().get("status"));
        MovieLinter.CheckpointCheck mismatch = new MovieLinter.CheckpointCheck(1800, "aaa", "bbb", false);
        assertEquals("mismatch", mismatch.toMap().get("status"));

        MovieLinter linter = new MovieLinter();
        java.util.Map<String, Object> summary = linter.buildStatusSummary();
        assertEquals(Boolean.FALSE, summary.get("active"));
        assertEquals(Boolean.FALSE, summary.get("hasReport"));

        java.util.Map<String, Object> report = linter.buildReportMap(true);
        assertEquals(Boolean.FALSE, report.get("active"));
        assertEquals(Boolean.FALSE, report.get("completed"));
        assertEquals(Integer.valueOf(0), report.get("issueCount"));
    }
}
