package rwtas.hud;

import rwtas.bridge.EngineBridge;
import rwtas.bridge.SingleplayerSessionGuard;
import rwtas.bridge.SlickGraphicsBridge;
import rwtas.core.TasRuntime;
import rwtas.movie.MovieManager;
import rwtas.movie.TasCommand;
import rwtas.movie.TasMovie;
import rwtas.movie.TasWaypoint;
import rwtas.movie.UnitTracker;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Strictly read-only Slick2D world-space overlay rendering upcoming {@code .rwtas} move/attack/build
 * waypoints, staged paused orders, and countdown ticks directly over the RW battlefield (v1.2 #5).
 *
 * <p>Never mutates engine or movie state; disabled automatically in multiplayer.</p>
 */
public final class WaypointOverlayRenderer {

    private static final int MAX_OVERLAY_COMMANDS = 64;
    private static final int MAX_OVERLAY_RINGS = 120;
    private static final int MAX_OVERLAY_ASTAR_PATHS = 80;

    public static final String RING_SCOPE_SELECTED = "selected";
    public static final String RING_SCOPE_ENEMIES = "enemies";
    public static final String RING_SCOPE_ALL_COMBAT = "all_combat";

    private Object moveColor;
    private Object attackColor;
    private Object buildColor;
    private Object actionColor;
    private Object stagedColor;
    private Object labelBgColor;
    private Object labelTextColor;
    private Object friendlyAttackRingColor;
    private Object enemyAttackRingColor;
    private Object friendlySightRingColor;
    private Object enemySightRingColor;
    private Object friendlyAstarPathColor;
    private Object enemyAstarPathColor;
    private boolean colorsInit;

    /** Normalizes a tactical ring scope string into {@code selected}, {@code enemies}, or {@code all_combat}. */
    public static String normalizeRingScope(String raw) {
        if (raw == null) {
            return RING_SCOPE_SELECTED;
        }
        String low = raw.trim().toLowerCase(Locale.ROOT);
        if (RING_SCOPE_ENEMIES.equals(low) || "enemy".equals(low) || "enemy_threats".equals(low)) {
            return RING_SCOPE_ENEMIES;
        }
        if (RING_SCOPE_ALL_COMBAT.equals(low) || "all".equals(low) || "combat".equals(low)) {
            return RING_SCOPE_ALL_COMBAT;
        }
        return RING_SCOPE_SELECTED;
    }

    /**
     * Pure scope & Fog-of-War visibility predicate for in-game Slick2D tactical rings.
     * Enemy threat/sight rings STRICTLY respect Fog of War ({@code unit.fogVisible == true}).
     */
    public static boolean shouldDrawHudRingForUnit(
            EngineBridge.TacticalUnitRing unit,
            String scope,
            boolean isAttackRing) {
        if (unit == null) {
            return false;
        }
        if (isAttackRing) {
            if (!unit.canAttack || unit.attackRange <= 0.0f) {
                return false;
            }
        } else if (unit.sightRange <= 0.0f) {
            return false;
        }
        // Strict Fog of War enforcement for in-game HUD: never reveal hidden enemy units.
        if (unit.isEnemy && !unit.fogVisible) {
            return false;
        }
        String norm = normalizeRingScope(scope);
        if (RING_SCOPE_SELECTED.equals(norm)) {
            return unit.selected;
        }
        if (RING_SCOPE_ENEMIES.equals(norm)) {
            return unit.isEnemy;
        }
        // RING_SCOPE_ALL_COMBAT
        return !unit.isNeutral && unit.canAttack && unit.attackRange > 0.0f;
    }

    /**
     * Pure Fog-of-War visibility predicate for in-game Slick2D A* path overlays.
     * Enemy A* paths STRICTLY respect Fog of War ({@code path.fogVisible == true}).
     */
    public static boolean shouldDrawHudAstarPath(EngineBridge.UnitAstarPath path) {
        if (path == null || path.getNodeCount() <= 0) {
            return false;
        }
        // Strict Fog of War enforcement for in-game HUD: never reveal hidden enemy paths.
        if (path.isEnemy && !path.fogVisible) {
            return false;
        }
        return true;
    }

    /** Projects world X coordinate to Slick2D screen pixel X using RW's exact camera transform. */
    public static float worldToScreenX(float worldX, float camSnapX, float effectiveZoom) {
        return (worldX - camSnapX) * effectiveZoom;
    }

    /** Projects world Y coordinate to Slick2D screen pixel Y using RW's exact camera transform. */
    public static float worldToScreenY(float worldY, float camSnapY, float effectiveZoom) {
        return (worldY - camSnapY) * effectiveZoom;
    }

    /** Collects upcoming movie commands within {@code [currentTick, currentTick + lookaheadTicks]}. */
    public static List<TasCommand> collectUpcomingCommands(
            TasMovie movie,
            int currentTick,
            int lookaheadTicks,
            int maxCommands) {
        List<TasCommand> out = new ArrayList<TasCommand>();
        if (movie == null || lookaheadTicks < 0 || maxCommands <= 0) {
            return out;
        }
        int endTick = currentTick + lookaheadTicks;
        List<TasCommand> all = movie.getAllCommandsSorted();
        for (int i = 0; i < all.size(); i++) {
            TasCommand c = all.get(i);
            if (c.tick < currentTick) {
                continue;
            }
            if (c.tick > endTick) {
                break;
            }
            out.add(c);
            if (out.size() >= maxCommands) {
                break;
            }
        }
        return out;
    }

    /** Resolves a command's target world position {@code [x, y]}, or {@code null} if non-spatial. */
    public static float[] resolveTargetWorldPos(
            TasCommand cmd,
            Map<Long, UnitTracker.LiveUnitInfo> liveById) {
        if (cmd == null) {
            return null;
        }
        TasWaypoint wp = cmd.waypoint;
        if (wp != null) {
            if (wp.targetUnitId >= 0L) {
                if (liveById != null) {
                    UnitTracker.LiveUnitInfo target = liveById.get(Long.valueOf(wp.targetUnitId));
                    if (target != null) {
                        return new float[]{target.x, target.y};
                    }
                }
                // Unit-targeted orders (repair/attack/load/follow/guard) carry dummy (1,1)/(2,2) coords in RW;
                // never draw a bogus line to the top-left corner when the target unit is not currently alive.
                return null;
            }
            if (wp.x != 0.0f || wp.y != 0.0f) {
                return new float[]{wp.x, wp.y};
            }
        }
        if (cmd.rallyX != null && cmd.rallyY != null) {
            return new float[]{cmd.rallyX.floatValue(), cmd.rallyY.floatValue()};
        }
        if (cmd.actionTargetUnitId >= 0L) {
            if (liveById != null) {
                UnitTracker.LiveUnitInfo target = liveById.get(Long.valueOf(cmd.actionTargetUnitId));
                if (target != null) {
                    return new float[]{target.x, target.y};
                }
            }
            return null;
        }
        if (cmd.actionX != null && cmd.actionY != null) {
            return new float[]{cmd.actionX.floatValue(), cmd.actionY.floatValue()};
        }
        return null;
    }

    public void render(Object graphics, Object engine, TasRuntime runtime, int lookaheadTicks) {
        render(graphics, engine, runtime, true, lookaheadTicks, false, false, RING_SCOPE_SELECTED, false);
    }

    public void render(
            Object graphics,
            Object engine,
            TasRuntime runtime,
            boolean drawWaypoints,
            int lookaheadTicks,
            boolean drawAttackRings,
            boolean drawSightRings,
            String ringScope) {
        render(
                graphics,
                engine,
                runtime,
                drawWaypoints,
                lookaheadTicks,
                drawAttackRings,
                drawSightRings,
                ringScope,
                false);
    }

    public void render(
            Object graphics,
            Object engine,
            TasRuntime runtime,
            boolean drawWaypoints,
            int lookaheadTicks,
            boolean drawAttackRings,
            boolean drawSightRings,
            String ringScope,
            boolean drawAstarPaths) {
        SingleplayerSessionGuard guard = EngineBridge.verifySingleplayerSession(engine);
        render(
                guard,
                graphics,
                engine,
                runtime,
                drawWaypoints,
                lookaheadTicks,
                drawAttackRings,
                drawSightRings,
                ringScope,
                drawAstarPaths);
    }

    /**
     * Renders world-space waypoints, tactical range/sight rings, and A* paths strictly gated by a
     * non-null {@link SingleplayerSessionGuard}; fails closed immediately if {@code guard} is null
     * or does not match {@code engine}.
     */
    public void render(
            SingleplayerSessionGuard guard,
            Object graphics,
            Object engine,
            TasRuntime runtime,
            boolean drawWaypoints,
            int lookaheadTicks,
            boolean drawAttackRings,
            boolean drawSightRings,
            String ringScope,
            boolean drawAstarPaths) {
        if (guard == null
                || !guard.isForEngine(engine)
                || graphics == null
                || engine == null
                || runtime == null
                || runtime.isMultiplayerLocked()) {
            return;
        }
        if (!drawWaypoints && !drawAttackRings && !drawSightRings && !drawAstarPaths) {
            return;
        }

        MovieManager mm = runtime.getMovieManager();
        TasMovie movie = mm.getActiveMovie();
        int curTick = EngineBridge.getTick(engine);
        List<TasCommand> upcoming = drawWaypoints
                ? collectUpcomingCommands(movie, curTick, lookaheadTicks, MAX_OVERLAY_COMMANDS)
                : new ArrayList<TasCommand>();
        List<TasCommand> staged = drawWaypoints
                ? captureStagedPlayerCommandsReadOnly(engine, curTick, mm.getUnitTracker())
                : new ArrayList<TasCommand>();
        List<EngineBridge.TacticalUnitRing> ringUnits = (drawAttackRings || drawSightRings)
                ? EngineBridge.captureTacticalRingUnits(engine)
                : new ArrayList<EngineBridge.TacticalUnitRing>();
        List<EngineBridge.UnitAstarPath> astarPaths = drawAstarPaths
                ? EngineBridge.captureUnitAstarPaths(engine)
                : new ArrayList<EngineBridge.UnitAstarPath>();

        if (upcoming.isEmpty() && staged.isEmpty() && ringUnits.isEmpty() && astarPaths.isEmpty()) {
            return;
        }

        ensureColors();
        float camSnapX = EngineBridge.getCameraSnapX(engine);
        float camSnapY = EngineBridge.getCameraSnapY(engine);
        float effZoom = EngineBridge.getCameraEffectiveZoom(engine);
        float viewW = EngineBridge.getCameraPlayViewWidth(engine);
        float viewH = EngineBridge.getCameraPlayViewHeight(engine);

        Map<Long, UnitTracker.LiveUnitInfo> liveById = null;
        if (!upcoming.isEmpty() || !staged.isEmpty()) {
            List<UnitTracker.LiveUnitInfo> liveUnits = EngineBridge.listLiveUnits(engine);
            liveById = new HashMap<Long, UnitTracker.LiveUnitInfo>(liveUnits.size() * 2 + 1);
            for (int i = 0; i < liveUnits.size(); i++) {
                UnitTracker.LiveUnitInfo u = liveUnits.get(i);
                if (u != null) {
                    liveById.put(Long.valueOf(u.unitId), u);
                }
            }
        }

        Object savedFont = SlickGraphicsBridge.pushAndReset(graphics);
        try {
            if ((drawAttackRings || drawSightRings) && !ringUnits.isEmpty()) {
                renderTacticalRings(
                        graphics,
                        ringUnits,
                        drawAttackRings,
                        drawSightRings,
                        normalizeRingScope(ringScope),
                        camSnapX,
                        camSnapY,
                        effZoom,
                        viewW,
                        viewH);
            }
            if (drawAstarPaths && !astarPaths.isEmpty()) {
                renderAstarPaths(graphics, astarPaths, camSnapX, camSnapY, effZoom, viewW, viewH);
            }
            if (!upcoming.isEmpty() || !staged.isEmpty()) {
                SlickGraphicsBridge.setLineWidth(graphics, 2.0f);
                for (int i = 0; i < upcoming.size(); i++) {
                    drawCommandOverlay(
                            graphics, upcoming.get(i), curTick, false, liveById, camSnapX, camSnapY, effZoom, viewW, viewH);
                }
                for (int i = 0; i < staged.size(); i++) {
                    drawCommandOverlay(
                            graphics, staged.get(i), curTick, true, liveById, camSnapX, camSnapY, effZoom, viewW, viewH);
                }
            }
        } finally {
            SlickGraphicsBridge.resetLineWidth(graphics);
            SlickGraphicsBridge.pop(graphics, savedFont);
        }
    }

    private void renderAstarPaths(
            Object graphics,
            List<EngineBridge.UnitAstarPath> paths,
            float camSnapX,
            float camSnapY,
            float effZoom,
            float viewW,
            float viewH) {
        SlickGraphicsBridge.setLineWidth(graphics, 1.5f);
        int drawn = 0;
        for (int i = 0; i < paths.size() && drawn < MAX_OVERLAY_ASTAR_PATHS; i++) {
            EngineBridge.UnitAstarPath path = paths.get(i);
            if (!shouldDrawHudAstarPath(path)) {
                continue;
            }
            int count = path.getNodeCount();
            float ux = worldToScreenX(path.unitX, camSnapX, effZoom);
            float uy = worldToScreenY(path.unitY, camSnapY, effZoom);
            if (!isAstarPathVisibleOnViewport(path, ux, uy, camSnapX, camSnapY, effZoom, viewW, viewH)) {
                continue;
            }
            SlickGraphicsBridge.setColor(graphics, path.isEnemy ? enemyAstarPathColor : friendlyAstarPathColor);
            float prevX = ux;
            float prevY = uy;
            for (int n = 0; n < count; n++) {
                float nx = worldToScreenX(path.getNodeX(n), camSnapX, effZoom);
                float ny = worldToScreenY(path.getNodeY(n), camSnapY, effZoom);
                SlickGraphicsBridge.drawLine(graphics, prevX, prevY, nx, ny);
                prevX = nx;
                prevY = ny;
            }
            SlickGraphicsBridge.fillOval(graphics, prevX - 2.0f, prevY - 2.0f, 4.0f, 4.0f);
            drawn++;
        }
    }

    private static boolean isAstarPathVisibleOnViewport(
            EngineBridge.UnitAstarPath path,
            float ux,
            float uy,
            float camSnapX,
            float camSnapY,
            float effZoom,
            float viewW,
            float viewH) {
        if (viewW <= 1.0f || viewH <= 1.0f) {
            return true;
        }
        float pad = 40.0f;
        if (ux >= -pad && ux <= viewW + pad && uy >= -pad && uy <= viewH + pad) {
            return true;
        }
        int count = path.getNodeCount();
        for (int n = 0; n < count; n++) {
            float nx = worldToScreenX(path.getNodeX(n), camSnapX, effZoom);
            float ny = worldToScreenY(path.getNodeY(n), camSnapY, effZoom);
            if (nx >= -pad && nx <= viewW + pad && ny >= -pad && ny <= viewH + pad) {
                return true;
            }
        }
        return false;
    }

    private void renderTacticalRings(
            Object graphics,
            List<EngineBridge.TacticalUnitRing> units,
            boolean drawAttackRings,
            boolean drawSightRings,
            String normScope,
            float camSnapX,
            float camSnapY,
            float effZoom,
            float viewW,
            float viewH) {
        SlickGraphicsBridge.setLineWidth(graphics, 1.5f);
        int drawn = 0;
        for (int i = 0; i < units.size() && drawn < MAX_OVERLAY_RINGS; i++) {
            EngineBridge.TacticalUnitRing u = units.get(i);
            float sx = worldToScreenX(u.x, camSnapX, effZoom);
            float sy = worldToScreenY(u.y, camSnapY, effZoom);

            if (drawSightRings && shouldDrawHudRingForUnit(u, normScope, false)) {
                float sr = u.sightRange * effZoom;
                if (sr >= 4.0f && !isRingOffPlayViewport(sx, sy, sr, viewW, viewH)) {
                    SlickGraphicsBridge.setColor(graphics, u.isEnemy ? enemySightRingColor : friendlySightRingColor);
                    SlickGraphicsBridge.drawOval(graphics, sx - sr, sy - sr, sr * 2.0f, sr * 2.0f);
                    drawn++;
                }
            }
            if (drawn >= MAX_OVERLAY_RINGS) {
                break;
            }
            if (drawAttackRings && shouldDrawHudRingForUnit(u, normScope, true)) {
                float ar = u.attackRange * effZoom;
                if (ar >= 4.0f && !isRingOffPlayViewport(sx, sy, ar, viewW, viewH)) {
                    SlickGraphicsBridge.setColor(graphics, u.isEnemy ? enemyAttackRingColor : friendlyAttackRingColor);
                    SlickGraphicsBridge.drawOval(graphics, sx - ar, sy - ar, ar * 2.0f, ar * 2.0f);
                    drawn++;
                }
            }
        }
    }

    private static boolean isRingOffPlayViewport(float sx, float sy, float sr, float viewW, float viewH) {
        if (viewW <= 1.0f || viewH <= 1.0f) {
            return false;
        }
        return (sx + sr) < 0.0f || (sx - sr) > viewW || (sy + sr) < 0.0f || (sy - sr) > viewH;
    }

    private void drawCommandOverlay(
            Object graphics,
            TasCommand cmd,
            int curTick,
            boolean isStaged,
            Map<Long, UnitTracker.LiveUnitInfo> liveById,
            float camSnapX,
            float camSnapY,
            float effZoom,
            float viewW,
            float viewH) {
        float[] targetWorld = resolveTargetWorldPos(cmd, liveById);
        if (targetWorld == null) {
            return;
        }
        float tx = worldToScreenX(targetWorld[0], camSnapX, effZoom);
        float ty = worldToScreenY(targetWorld[1], camSnapY, effZoom);

        float[] actorWorld = computeActorCentroid(cmd, liveById);
        boolean hasActor = actorWorld != null;
        float ax = hasActor ? worldToScreenX(actorWorld[0], camSnapX, effZoom) : tx;
        float ay = hasActor ? worldToScreenY(actorWorld[1], camSnapY, effZoom) : ty;

        if (isOffPlayViewport(tx, ty, ax, ay, hasActor, viewW, viewH)) {
            return;
        }

        Object col = colorForCommand(cmd, isStaged);
        SlickGraphicsBridge.setColor(graphics, col);
        if (hasActor) {
            SlickGraphicsBridge.drawLine(graphics, ax, ay, tx, ty);
            SlickGraphicsBridge.fillOval(graphics, ax - 3.0f, ay - 3.0f, 6.0f, 6.0f);
        }

        float ringR = isStaged ? 9.0f : 7.0f;
        SlickGraphicsBridge.drawOval(graphics, tx - ringR, ty - ringR, ringR * 2.0f, ringR * 2.0f);
        SlickGraphicsBridge.fillOval(graphics, tx - 2.5f, ty - 2.5f, 5.0f, 5.0f);

        if (viewW <= 0.0f || (tx >= -10.0f && tx <= viewW - 20.0f && ty >= 0.0f && ty <= viewH)) {
            String label = formatCountdownLabel(cmd, curTick, isStaged);
            float lx = tx + ringR + 4.0f;
            float ly = ty - 8.0f;
            float lw = Math.max(42.0f, SlickGraphicsBridge.getStringWidth(graphics, label, 9.0f) + 8.0f);
            float lh = Math.max(16.0f, SlickGraphicsBridge.getLineHeight(graphics, 19.0f) + 2.0f);
            SlickGraphicsBridge.setColor(graphics, labelBgColor);
            SlickGraphicsBridge.fillRect(graphics, lx - 3.0f, ly - 1.0f, lw, lh);
            SlickGraphicsBridge.setColor(graphics, labelTextColor);
            SlickGraphicsBridge.drawString(graphics, label, lx, ly);
        }
    }

    private static boolean isOffPlayViewport(
            float tx, float ty, float ax, float ay, boolean hasActor, float viewW, float viewH) {
        if (viewW <= 1.0f || viewH <= 1.0f) {
            return false;
        }
        float pad = 40.0f;
        boolean targetVis = tx >= -pad && tx <= viewW + pad && ty >= -pad && ty <= viewH + pad;
        if (targetVis) {
            return false;
        }
        if (!hasActor) {
            return true;
        }
        boolean actorVis = ax >= -pad && ax <= viewW + pad && ay >= -pad && ay <= viewH + pad;
        return !actorVis;
    }

    private static float[] computeActorCentroid(TasCommand cmd, Map<Long, UnitTracker.LiveUnitInfo> liveById) {
        if (cmd.unitIds == null || cmd.unitIds.length == 0 || liveById == null) {
            return null;
        }
        float sumX = 0.0f;
        float sumY = 0.0f;
        int count = 0;
        for (int i = 0; i < cmd.unitIds.length; i++) {
            UnitTracker.LiveUnitInfo u = liveById.get(Long.valueOf(cmd.unitIds[i]));
            if (u != null) {
                sumX += u.x;
                sumY += u.y;
                count++;
            }
        }
        return count > 0 ? new float[]{sumX / count, sumY / count} : null;
    }

    static String formatCountdownLabel(TasCommand cmd, int curTick, boolean isStaged) {
        String kind = classifyShortKind(cmd);
        if (isStaged) {
            return "STAGED " + kind;
        }
        int delta = cmd.tick - curTick;
        if (delta <= 0) {
            return "NOW " + kind;
        }
        return "+" + delta + "t " + kind;
    }

    private static String classifyShortKind(TasCommand cmd) {
        if (cmd.waypoint != null && cmd.waypoint.type != null) {
            if (cmd.waypoint.buildType != null && !cmd.waypoint.buildType.isEmpty()) {
                return "build:" + cmd.waypoint.buildType;
            }
            return cmd.waypoint.type;
        }
        if (cmd.actionId != null && !cmd.actionId.isEmpty()) {
            return "act:" + cmd.actionId;
        }
        if (cmd.rallyX != null && cmd.rallyY != null) {
            return "rally";
        }
        return "cmd";
    }

    private Object colorForCommand(TasCommand cmd, boolean isStaged) {
        if (isStaged) {
            return stagedColor;
        }
        String kind = classifyShortKind(cmd).toLowerCase(Locale.ROOT);
        if (kind.startsWith("attack")) {
            return attackColor;
        }
        if (kind.startsWith("build") || kind.startsWith("repair") || kind.startsWith("reclaim")) {
            return buildColor;
        }
        if (kind.startsWith("act:")) {
            return actionColor;
        }
        if (kind.startsWith("rally")) {
            return stagedColor;
        }
        return moveColor;
    }

    private static List<TasCommand> captureStagedPlayerCommandsReadOnly(
            Object engine, int curTick, UnitTracker tracker) {
        List<TasCommand> out = new ArrayList<TasCommand>();
        List<Object> pending = EngineBridge.getPendingCommandList(engine);
        if (pending == null || pending.isEmpty()) {
            return out;
        }
        for (int i = 0; i < pending.size() && out.size() < 16; i++) {
            Object rwCmd = pending.get(i);
            if (rwCmd != null && EngineBridge.isPlayerCommand(engine, rwCmd)) {
                TasCommand captured = EngineBridge.captureEngineCommand(rwCmd, curTick, i, tracker);
                if (captured != null && !captured.isNoOp()) {
                    out.add(captured);
                }
            }
        }
        return out;
    }

    private void ensureColors() {
        if (colorsInit) {
            return;
        }
        moveColor = SlickGraphicsBridge.newColor(0.35f, 0.85f, 1.0f, 0.90f);
        attackColor = SlickGraphicsBridge.newColor(1.0f, 0.30f, 0.35f, 0.92f);
        buildColor = SlickGraphicsBridge.newColor(0.45f, 0.95f, 0.50f, 0.90f);
        actionColor = SlickGraphicsBridge.newColor(0.80f, 0.55f, 1.0f, 0.90f);
        stagedColor = SlickGraphicsBridge.newColor(1.0f, 0.86f, 0.28f, 0.95f);
        labelBgColor = SlickGraphicsBridge.newColor(0.05f, 0.07f, 0.10f, 0.78f);
        labelTextColor = SlickGraphicsBridge.newColor(0.95f, 0.97f, 1.0f, 1.0f);
        friendlyAttackRingColor = SlickGraphicsBridge.newColor(0.30f, 0.85f, 1.0f, 0.55f);
        enemyAttackRingColor = SlickGraphicsBridge.newColor(1.0f, 0.25f, 0.25f, 0.65f);
        friendlySightRingColor = SlickGraphicsBridge.newColor(0.45f, 0.92f, 0.60f, 0.38f);
        enemySightRingColor = SlickGraphicsBridge.newColor(1.0f, 0.68f, 0.25f, 0.42f);
        friendlyAstarPathColor = SlickGraphicsBridge.newColor(0.25f, 0.95f, 0.85f, 0.78f);
        enemyAstarPathColor = SlickGraphicsBridge.newColor(1.0f, 0.45f, 0.25f, 0.78f);
        colorsInit = true;
    }
}
