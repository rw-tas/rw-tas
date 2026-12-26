package rwtas.movie;

import org.junit.jupiter.api.Test;
import rwtas.core.TasConfig;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TasMovieTest {

    private static TasMovie newMovie() {
        MovieHeader header = new MovieHeader(
                1, "1.15", 176, 96, "maps/m1.tmx", "m1", "",
                Collections.<MovieHeader.ModEntry>emptyList(),
                "campaign", 12345, 1.0f, 0, 0, 100, "", "", "");
        return new TasMovie(header);
    }

    private static TasCommand moveCmd(int tick, int seq, long[] unitIds, String[] unitTags, float x, float y) {
        return new TasCommand(
                tick, seq, 0, null, unitIds, unitTags, TasWaypoint.move(x, y),
                null, null, null, -1L, null, null, null,
                false, false, false, false, false, (short) 0, false, 0.0f, 0.0f, 0);
    }

    @Test
    void findEarliestDiffTickIgnoresCosmeticUnitTagsButDetectsGameplayChanges() {
        TasCommand untagged = moveCmd(20, 0, new long[]{10L}, null, 100.0f, 200.0f);
        TasCommand tagged = moveCmd(20, 0, new long[]{10L}, new String[]{"builder#1"}, 100.0f, 200.0f);
        TasCommand renamedTag = moveCmd(20, 0, new long[]{10L}, new String[]{"scout#9"}, 100.0f, 200.0f);

        // Exact equals() remains tag-sensitive, while equalsGameplay() ignores cosmetic unitTags.
        assertNotEquals(untagged, tagged);
        assertNotEquals(tagged, renamedTag);
        assertTrue(untagged.equalsGameplay(tagged));
        assertTrue(tagged.equalsGameplay(renamedTag));
        assertTrue(untagged.equalsGameplay(renamedTag));

        assertEquals(-1, TasMovie.findEarliestDiffTick(
                Collections.singletonList(untagged), Collections.singletonList(tagged)));
        assertEquals(-1, TasMovie.findEarliestDiffTick(
                Collections.singletonList(tagged), Collections.singletonList(renamedTag)));
        assertEquals(-1, TasMovie.findEarliestDiffTick(
                Collections.singletonList(tagged), Collections.singletonList(untagged)));

        // replaceAllCommandsAndDiff returns -1 (no Greenzone invalidation), updates stored unitTags, and bumps revision.
        TasMovie movie = newMovie();
        movie.addCommand(untagged);
        long revBefore = movie.getRevision();
        int diffTick = movie.replaceAllCommandsAndDiff(Collections.singletonList(tagged));
        assertEquals(-1, diffTick, "Tag-only edit must return -1 so Greenzone is never invalidated");
        assertTrue(movie.getRevision() > revBefore, "Tag-only edit must still bump movie revision");
        assertArrayEquals(new String[]{"builder#1"}, movie.getCommandsAtTick(20).get(0).unitTags);

        // Real gameplay diffs MUST be detected at the exact earliest tick.
        TasCommand diffUnits = moveCmd(20, 0, new long[]{11L}, new String[]{"builder#1"}, 100.0f, 200.0f);
        assertFalse(tagged.equalsGameplay(diffUnits));
        assertEquals(20, TasMovie.findEarliestDiffTick(
                Collections.singletonList(tagged), Collections.singletonList(diffUnits)));

        TasCommand diffWp = moveCmd(20, 0, new long[]{10L}, new String[]{"builder#1"}, 105.0f, 200.0f);
        assertEquals(20, TasMovie.findEarliestDiffTick(
                Collections.singletonList(tagged), Collections.singletonList(diffWp)));

        TasCommand diffTickCmd = moveCmd(25, 0, new long[]{10L}, new String[]{"builder#1"}, 100.0f, 200.0f);
        assertEquals(20, TasMovie.findEarliestDiffTick(
                Collections.singletonList(tagged), Collections.singletonList(diffTickCmd)));

        TasCommand diffAction = new TasCommand(
                20, 0, 0, null, new long[]{10L}, new String[]{"builder#1"}, TasWaypoint.move(100.0f, 200.0f),
                "u_tank", null, null, -1L, null, null, null,
                false, false, false, false, false, (short) 0, false, 0.0f, 0.0f, 0);
        assertEquals(20, TasMovie.findEarliestDiffTick(
                Collections.singletonList(tagged), Collections.singletonList(diffAction)));

        TasCommand diffAttackMode = new TasCommand(
                20, 0, 0, null, new long[]{10L}, new String[]{"builder#1"}, TasWaypoint.move(100.0f, 200.0f),
                null, null, null, -1L, "aggressive", null, null,
                false, false, false, false, false, (short) 0, false, 0.0f, 0.0f, 0);
        assertEquals(20, TasMovie.findEarliestDiffTick(
                Collections.singletonList(tagged), Collections.singletonList(diffAttackMode)));

        TasCommand earlierSame = moveCmd(10, 0, new long[]{10L}, null, 50.0f, 50.0f);
        TasCommand earlierTagged = moveCmd(10, 0, new long[]{10L}, new String[]{"builder#1"}, 50.0f, 50.0f);
        assertEquals(20, TasMovie.findEarliestDiffTick(
                Arrays.asList(earlierSame, untagged),
                Arrays.asList(earlierTagged, diffWp)),
                "Tag backfill at T10 must not mask the true gameplay diff at T20");
    }

    @Test
    void revisionIncrementsMonotonicallyOnEveryMutationAndMatchesMovieManager() {
        TasMovie movie = newMovie();
        MovieManager mm = new MovieManager(TasConfig.load(""));
        assertEquals(0L, mm.getMovieRevision());
        assertEquals(0L, movie.getRevision());

        mm.armLoadedMovie(null, null, movie, MovieMode.READ_WRITE);
        assertEquals(movie.getRevision(), mm.getMovieRevision());

        long prev = movie.getRevision();

        // 1. addCommand
        movie.addCommand(moveCmd(10, 0, new long[]{1L}, null, 10.0f, 10.0f));
        prev = assertIncremented(movie, mm, prev, "addCommand");

        movie.addCommand(moveCmd(30, 0, new long[]{1L}, null, 30.0f, 30.0f));
        prev = assertIncremented(movie, mm, prev, "addCommand second");

        // 2. replaceCommand (in-place same tick)
        assertTrue(movie.replaceCommand(10, 0, moveCmd(10, 0, new long[]{1L}, null, 12.0f, 12.0f)));
        prev = assertIncremented(movie, mm, prev, "replaceCommand same-tick");

        // 3. replaceCommand (cross-tick)
        assertTrue(movie.replaceCommand(10, 0, moveCmd(15, 0, new long[]{1L}, null, 15.0f, 15.0f)));
        prev = assertIncremented(movie, mm, prev, "replaceCommand cross-tick");

        // 4. shiftCommands
        assertEquals(2, movie.shiftCommands(0, -1, 5));
        prev = assertIncremented(movie, mm, prev, "shiftCommands");

        // 5. removeCommand
        assertTrue(movie.removeCommand(20, 0));
        prev = assertIncremented(movie, mm, prev, "removeCommand");

        // 6. replaceAllCommands
        movie.replaceAllCommands(Arrays.asList(
                moveCmd(10, 0, new long[]{1L}, null, 10.0f, 10.0f),
                moveCmd(40, 0, new long[]{1L}, null, 40.0f, 40.0f)));
        prev = assertIncremented(movie, mm, prev, "replaceAllCommands");

        // 7. truncateAtOrAfter
        assertEquals(1, movie.truncateAtOrAfter(40));
        prev = assertIncremented(movie, mm, prev, "truncateAtOrAfter");

        // 8. registerUnit
        UnitMetadata u0 = new UnitMetadata(1L, "builder#1", "builder", 0, 0, 10.0f, 10.0f);
        UnitMetadata u1 = new UnitMetadata(2L, "tank#1", "tank", 0, 50, 20.0f, 20.0f);
        movie.registerUnit(u0);
        prev = assertIncremented(movie, mm, prev, "registerUnit u0");
        movie.registerUnit(u1);
        prev = assertIncremented(movie, mm, prev, "registerUnit u1");

        // 9. pruneUnitsAfterTick
        movie.pruneUnitsAfterTick(0);
        prev = assertIncremented(movie, mm, prev, "pruneUnitsAfterTick");

        // 10. clearUnitRegistry
        movie.clearUnitRegistry();
        prev = assertIncremented(movie, mm, prev, "clearUnitRegistry");

        // 11. replaceUnitRegistry
        movie.replaceUnitRegistry(Arrays.asList(u0, u1));
        prev = assertIncremented(movie, mm, prev, "replaceUnitRegistry");

        // 12. putCheckpoint
        movie.putCheckpoint(600, "sha600");
        prev = assertIncremented(movie, mm, prev, "putCheckpoint");

        // 13. clearCheckpoints
        movie.clearCheckpoints();
        prev = assertIncremented(movie, mm, prev, "clearCheckpoints");

        // 14. replaceCheckpoints
        Map<Integer, String> cps = new LinkedHashMap<Integer, String>();
        cps.put(Integer.valueOf(600), "sha600b");
        movie.replaceCheckpoints(cps);
        prev = assertIncremented(movie, mm, prev, "replaceCheckpoints");

        // 15. incrementRerecordCount
        assertEquals(1, movie.incrementRerecordCount());
        prev = assertIncremented(movie, mm, prev, "incrementRerecordCount");

        // 16. bumpRevision
        long bumped = movie.bumpRevision();
        assertEquals(movie.getRevision(), bumped);
        assertIncremented(movie, mm, prev, "bumpRevision");
    }

    private static long assertIncremented(TasMovie movie, MovieManager mm, long previous, String label) {
        long current = movie.getRevision();
        assertTrue(current > previous, label + " must monotonically increment revision (" + previous + " -> " + current + ")");
        assertEquals(current, mm.getMovieRevision(), "MovieManager.getMovieRevision must mirror activeMovie.getRevision");
        return current;
    }
}
