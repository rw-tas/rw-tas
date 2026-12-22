package rwtas.hud;

import org.junit.jupiter.api.Test;
import rwtas.bridge.EngineBridge;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    @Test
    void tacticalHudRingsStrictlyRespectFogOfWarAndScopeFilters() {
        assertEquals("selected", WaypointOverlayRenderer.normalizeRingScope(null));
        assertEquals("selected", WaypointOverlayRenderer.normalizeRingScope("unknown"));
        assertEquals("enemies", WaypointOverlayRenderer.normalizeRingScope("ENEMIES"));
        assertEquals("enemies", WaypointOverlayRenderer.normalizeRingScope("enemy_threats"));
        assertEquals("all_combat", WaypointOverlayRenderer.normalizeRingScope("all_combat"));

        EngineBridge.TacticalUnitRing selectedTank = new EngineBridge.TacticalUnitRing(
                1L, 0, true, false, false, true, true, 190f, 300f, 100f, 100f, true);
        EngineBridge.TacticalUnitRing selectedBuilder = new EngineBridge.TacticalUnitRing(
                2L, 0, true, false, false, true, false, 0f, 280f, 120f, 100f, true);
        EngineBridge.TacticalUnitRing visibleEnemy = new EngineBridge.TacticalUnitRing(
                3L, 1, false, true, false, false, true, 220f, 300f, 400f, 400f, true);
        EngineBridge.TacticalUnitRing fogHiddenEnemy = new EngineBridge.TacticalUnitRing(
                4L, 1, false, true, false, false, true, 220f, 300f, 900f, 900f, false);
        EngineBridge.TacticalUnitRing neutralTurret = new EngineBridge.TacticalUnitRing(
                5L, -2, false, false, true, false, true, 200f, 300f, 500f, 500f, true);

        // Selected scope: player selected combat unit gets attack+sight; selected builder gets sight ONLY
        assertTrue(WaypointOverlayRenderer.shouldDrawHudRingForUnit(selectedTank, "selected", true));
        assertTrue(WaypointOverlayRenderer.shouldDrawHudRingForUnit(selectedTank, "selected", false));
        assertFalse(WaypointOverlayRenderer.shouldDrawHudRingForUnit(selectedBuilder, "selected", true));
        assertTrue(WaypointOverlayRenderer.shouldDrawHudRingForUnit(selectedBuilder, "selected", false));
        assertFalse(WaypointOverlayRenderer.shouldDrawHudRingForUnit(visibleEnemy, "selected", true));

        // Enemy Threats scope: ONLY fog-visible enemies get rings; fog-hidden enemies MUST be blocked
        assertFalse(WaypointOverlayRenderer.shouldDrawHudRingForUnit(selectedTank, "enemies", true));
        assertTrue(WaypointOverlayRenderer.shouldDrawHudRingForUnit(visibleEnemy, "enemies", true));
        assertTrue(WaypointOverlayRenderer.shouldDrawHudRingForUnit(visibleEnemy, "enemies", false));
        assertFalse(WaypointOverlayRenderer.shouldDrawHudRingForUnit(fogHiddenEnemy, "enemies", true));
        assertFalse(WaypointOverlayRenderer.shouldDrawHudRingForUnit(fogHiddenEnemy, "enemies", false));

        // All Combat scope: player combat + fog-visible enemy combat only (never hidden enemies, never builders/neutral)
        assertTrue(WaypointOverlayRenderer.shouldDrawHudRingForUnit(selectedTank, "all_combat", true));
        assertFalse(WaypointOverlayRenderer.shouldDrawHudRingForUnit(selectedBuilder, "all_combat", false));
        assertTrue(WaypointOverlayRenderer.shouldDrawHudRingForUnit(visibleEnemy, "all_combat", true));
        assertFalse(WaypointOverlayRenderer.shouldDrawHudRingForUnit(fogHiddenEnemy, "all_combat", true));
        assertFalse(WaypointOverlayRenderer.shouldDrawHudRingForUnit(fogHiddenEnemy, "all_combat", false));
        assertFalse(WaypointOverlayRenderer.shouldDrawHudRingForUnit(neutralTurret, "all_combat", true));
    }

    @Test
    void astarPathHudOverlayStrictlyRespectsFogOfWar() {
        float[] nodes = new float[]{110f, 120f, 150f, 180f};
        EngineBridge.UnitAstarPath friendlyPath = new EngineBridge.UnitAstarPath(
                10L, 0, true, false, true, true, true, 100f, 100f, nodes);
        EngineBridge.UnitAstarPath visibleEnemyPath = new EngineBridge.UnitAstarPath(
                20L, 1, false, true, false, true, true, 400f, 400f, nodes);
        EngineBridge.UnitAstarPath fogHiddenEnemyPath = new EngineBridge.UnitAstarPath(
                21L, 1, false, true, false, false, true, 900f, 900f, nodes);
        EngineBridge.UnitAstarPath emptyFriendlyPath = new EngineBridge.UnitAstarPath(
                11L, 0, true, false, false, true, true, 100f, 100f, new float[0]);

        // Defensive clone check
        nodes[0] = 9999f;
        assertEquals(2, friendlyPath.getNodeCount());
        assertEquals(110f, friendlyPath.getNodeX(0), 1e-4f);
        assertEquals(120f, friendlyPath.getNodeY(0), 1e-4f);

        assertFalse(WaypointOverlayRenderer.shouldDrawHudAstarPath(null));
        assertFalse(WaypointOverlayRenderer.shouldDrawHudAstarPath(emptyFriendlyPath));
        assertTrue(WaypointOverlayRenderer.shouldDrawHudAstarPath(friendlyPath));
        assertTrue(WaypointOverlayRenderer.shouldDrawHudAstarPath(visibleEnemyPath));
        assertFalse(
                WaypointOverlayRenderer.shouldDrawHudAstarPath(fogHiddenEnemyPath),
                "Enemy A* path overlay MUST NOT render when enemy unit is hidden by Fog of War");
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
