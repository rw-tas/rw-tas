package rwtas.hud;

import org.junit.jupiter.api.Test;
import rwtas.movie.MovieHeader;
import rwtas.movie.TasCommand;
import rwtas.movie.TasMovie;
import rwtas.movie.TasWaypoint;
import rwtas.movie.UnitTracker;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class WaypointOverlayRendererTest {

    @Test
    void worldToScreenProjectionMatchesRwCameraFormula() {
        // screen = (world - camSnap) * effZoom
        assertEquals(150.0f, WaypointOverlayRenderer.worldToScreenX(200.0f, 100.0f, 1.5f), 1e-4f);
        assertEquals(75.0f, WaypointOverlayRenderer.worldToScreenY(150.0f, 100.0f, 1.5f), 1e-4f);
        assertEquals(-50.0f, WaypointOverlayRenderer.worldToScreenX(50.0f, 150.0f, 0.5f), 1e-4f);
    }

    @Test
    void collectUpcomingCommandsFiltersLookaheadWindowAndResolvesTargets() {
        MovieHeader hdr = new MovieHeader(
                1, "1.15", 176, 96, "maps/m1.tmx", "m1", "", Collections.<MovieHeader.ModEntry>emptyList(),
                "campaign", 12345, 1.0f, 0, 0, 500, "", "", "");
        TasMovie movie = new TasMovie(hdr);
        movie.addCommand(makeMove(50, 100f, 100f));
        movie.addCommand(makeMove(100, 200f, 250f));
        movie.addCommand(makeAttackUnit(180, 999L));
        movie.addCommand(makeMove(500, 900f, 900f));

        List<TasCommand> upcoming = WaypointOverlayRenderer.collectUpcomingCommands(movie, 100, 200, 32);
        assertEquals(2, upcoming.size());
        assertEquals(100, upcoming.get(0).tick);
        assertEquals(180, upcoming.get(1).tick);

        assertEquals("NOW move", WaypointOverlayRenderer.formatCountdownLabel(upcoming.get(0), 100, false));
        assertEquals("+80t attack", WaypointOverlayRenderer.formatCountdownLabel(upcoming.get(1), 100, false));
        assertEquals("STAGED move", WaypointOverlayRenderer.formatCountdownLabel(upcoming.get(0), 100, true));

        Map<Long, UnitTracker.LiveUnitInfo> live = new HashMap<Long, UnitTracker.LiveUnitInfo>();
        live.put(Long.valueOf(999L), new UnitTracker.LiveUnitInfo(999L, "tank", 1, 777f, 888f, true, false, false));

        float[] pos0 = WaypointOverlayRenderer.resolveTargetWorldPos(upcoming.get(0), live);
        assertNotNull(pos0);
        assertEquals(200f, pos0[0], 1e-4f);
        assertEquals(250f, pos0[1], 1e-4f);

        float[] pos1 = WaypointOverlayRenderer.resolveTargetWorldPos(upcoming.get(1), live);
        assertNotNull(pos1);
        assertEquals(777f, pos1[0], 1e-4f);
        assertEquals(888f, pos1[1], 1e-4f);

        TasCommand stopCmd = new TasCommand(
                120, 0, 0, null, new long[]{1L}, null, null,
                null, null, null, -1L, null, null, null,
                false, false, false, false, true, (short) 0, false, 0f, 0f, 0);
        assertNull(WaypointOverlayRenderer.resolveTargetWorldPos(stopCmd, live));
    }

    @Test
    void unitTargetedCommandNeverFallsBackToDummyTopLeftCoordsWhenTargetMissing() {
        TasWaypoint repairUnspawned = new TasWaypoint(
                "repair", null, 1, 2.0f, 2.0f, 146L, false, -1.0f, -1.0f, false, false, null);
        TasCommand repairCmd = new TasCommand(
                567, 0, 0, null, new long[]{92L}, null, repairUnspawned,
                null, null, null, -1L, null, null, null,
                false, false, false, false, false, (short) 0, false, 0f, 0f, 0);

        Map<Long, UnitTracker.LiveUnitInfo> emptyLive = new HashMap<Long, UnitTracker.LiveUnitInfo>();
        assertNull(
                WaypointOverlayRenderer.resolveTargetWorldPos(repairCmd, emptyLive),
                "Unspawned unit-targeted repair must not fall back to RW's dummy (2,2) corner");

        emptyLive.put(Long.valueOf(146L), new UnitTracker.LiveUnitInfo(146L, "landFactory", 0, 1770f, 1490f, true, true, false));
        float[] pos = WaypointOverlayRenderer.resolveTargetWorldPos(repairCmd, emptyLive);
        assertNotNull(pos);
        assertEquals(1770f, pos[0], 1e-4f);
        assertEquals(1490f, pos[1], 1e-4f);
    }

    private static TasCommand makeMove(int tick, float x, float y) {
        return new TasCommand(
                tick, 0, 0, null, new long[]{1L}, null, TasWaypoint.move(x, y),
                null, null, null, -1L, null, null, null,
                false, false, false, false, false, (short) 0, false, 0f, 0f, 0);
    }

    private static TasCommand makeAttackUnit(int tick, long targetId) {
        return new TasCommand(
                tick, 0, 0, null, new long[]{1L}, null, TasWaypoint.targetUnit("attack", targetId),
                null, null, null, -1L, null, null, null,
                false, false, false, false, false, (short) 0, false, 0f, 0f, 0);
    }
}
