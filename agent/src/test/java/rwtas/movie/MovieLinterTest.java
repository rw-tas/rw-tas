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
}
