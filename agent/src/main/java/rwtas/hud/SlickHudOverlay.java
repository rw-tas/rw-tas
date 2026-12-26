package rwtas.hud;

import rwtas.bridge.EngineBridge;
import rwtas.bridge.SingleplayerSessionGuard;
import rwtas.bridge.SlickGraphicsBridge;
import rwtas.core.HookHealth;
import rwtas.core.TasMode;
import rwtas.core.TasRuntime;
import rwtas.core.TickController;
import rwtas.movie.MovieManager;
import rwtas.movie.MovieMode;
import rwtas.savestate.GreenzoneBuffer;
import rwtas.savestate.SavestateManager;

import java.util.List;
import java.util.Locale;

/**
 * Minimal, crisp Slick2D HUD overlay rendering Tick, IGT, Speed, Mode, Staged Commands,
 * and hotkey hints without interfering with game rendering transforms or clipping.
 */
public final class SlickHudOverlay {

    private static final int MODE_COMPACT = 0;
    private static final int MODE_EXPANDED = 1;
    private static final int MODE_HIDDEN = 2;
    private static final float FALLBACK_CHAR_WIDTH = 9.0f;
    private static final float FALLBACK_LINE_HEIGHT = 19.0f;
    private static final float LINE_GAP = 2.0f;
    private static final float HORIZONTAL_PAD = 20.0f;
    private static final float VERTICAL_PAD = 14.0f;
    private static final int MAX_FILENAME_CHARS = 36;
    private static final int MAX_TOAST_CHARS = 96;

    private final Object modeLock = new Object();
    private final WaypointOverlayRenderer waypointOverlayRenderer = new WaypointOverlayRenderer();
    private volatile int displayMode = MODE_COMPACT;
    private volatile boolean waypointOverlayEnabled = false;
    private volatile int waypointOverlayLookaheadTicks = 300;
    private volatile boolean attackRangeRingsEnabled = false;
    private volatile boolean sightRangeRingsEnabled = false;
    private volatile String ringScope = WaypointOverlayRenderer.RING_SCOPE_SELECTED;
    private volatile boolean astarPathsEnabled = false;

    private Object bgColor;
    private Object textColor;
    private Object dimTextColor;
    private Object borderPausedColor;
    private Object borderSlowmoColor;
    private Object borderPlayColor;
    private Object borderTurboColor;
    private Object toastColor;
    private Object warnBgColor;
    private Object warnBorderColor;
    private boolean colorsInit = false;

    public void cycleDisplayMode() {
        synchronized (modeLock) {
            displayMode = (displayMode + 1) % 3;
        }
    }

    public boolean isWaypointOverlayEnabled() {
        return waypointOverlayEnabled;
    }

    public void setWaypointOverlayEnabled(boolean enabled) {
        this.waypointOverlayEnabled = enabled;
    }

    public boolean toggleWaypointOverlay() {
        synchronized (modeLock) {
            waypointOverlayEnabled = !waypointOverlayEnabled;
            return waypointOverlayEnabled;
        }
    }

    public int getWaypointOverlayLookaheadTicks() {
        return waypointOverlayLookaheadTicks;
    }

    public void setWaypointOverlayLookaheadTicks(int ticks) {
        this.waypointOverlayLookaheadTicks = Math.max(10, Math.min(ticks, 6000));
    }

    public boolean isAttackRangeRingsEnabled() {
        return attackRangeRingsEnabled;
    }

    public void setAttackRangeRingsEnabled(boolean enabled) {
        this.attackRangeRingsEnabled = enabled;
    }

    public boolean isSightRangeRingsEnabled() {
        return sightRangeRingsEnabled;
    }

    public void setSightRangeRingsEnabled(boolean enabled) {
        this.sightRangeRingsEnabled = enabled;
    }

    public String getRingScope() {
        return ringScope;
    }

    public void setRingScope(String scope) {
        this.ringScope = WaypointOverlayRenderer.normalizeRingScope(scope);
    }

    public boolean isAstarPathsEnabled() {
        return astarPathsEnabled;
    }

    public void setAstarPathsEnabled(boolean enabled) {
        this.astarPathsEnabled = enabled;
    }

    public void render(Object slickGame, Object container, Object graphics, TasRuntime runtime) {
        if (runtime == null || !runtime.getConfig().isEnabled() || runtime.isMultiplayerLocked()) {
            return;
        }
        Object engine = EngineBridge.getEngineFromSlick(slickGame);
        if (EngineBridge.isMultiplayer(engine)) {
            runtime.disarmForMultiplayer();
            return;
        }
        HookHealth health = runtime.getHookHealth();
        float warningBannerBottomY = 12.0f;
        if (health.hasWarnings()) {
            health.logLoudWarningIfUnhealthy();
            if (SlickGraphicsBridge.ensureInitialized(graphics)) {
                ensureColors();
                warningBannerBottomY = renderHealthWarningBanner(graphics, health);
            }
        }
        SingleplayerSessionGuard guard = EngineBridge.verifySingleplayerSession(engine);
        if (guard == null) {
            return;
        }
        renderMatchHud(guard, graphics, engine, runtime, health, warningBannerBottomY);
    }

    /**
     * Renders in-match HUD and tactical/waypoint overlays strictly gated by a non-null
     * {@link SingleplayerSessionGuard}; fails closed immediately if {@code guard} is null or mismatched.
     */
    public void renderMatchHud(
            SingleplayerSessionGuard guard, Object graphics, Object engine, TasRuntime runtime) {
        if (guard == null
                || !guard.isForEngine(engine)
                || graphics == null
                || runtime == null
                || runtime.isMultiplayerLocked()) {
            return;
        }
        renderMatchHud(guard, graphics, engine, runtime, runtime.getHookHealth(), 12.0f);
    }

    private void renderMatchHud(
            SingleplayerSessionGuard guard,
            Object graphics,
            Object engine,
            TasRuntime runtime,
            HookHealth health,
            float warningBannerBottomY) {
        if (guard == null
                || !guard.isForEngine(engine)
                || graphics == null
                || runtime == null
                || runtime.isMultiplayerLocked()) {
            return;
        }
        if (!SlickGraphicsBridge.ensureInitialized(graphics)) {
            return;
        }
        if (waypointOverlayEnabled || attackRangeRingsEnabled || sightRangeRingsEnabled || astarPathsEnabled) {
            waypointOverlayRenderer.render(
                    guard,
                    graphics,
                    engine,
                    runtime,
                    waypointOverlayEnabled,
                    waypointOverlayLookaheadTicks,
                    attackRangeRingsEnabled,
                    sightRangeRingsEnabled,
                    ringScope,
                    astarPathsEnabled);
        }
        if (displayMode == MODE_HIDDEN) {
            return;
        }
        ensureColors();

        TickController clock = runtime.getTickController();
        SavestateManager savestates = runtime.getSavestateManager();
        MovieManager movieMgr = runtime.getMovieManager();
        GreenzoneBuffer gz = savestates.getGreenzone();
        TasMode mode = clock.getMode();
        MovieMode movieMode = movieMgr.getMode();
        int tick = EngineBridge.getTick(engine);
        int igtMs = EngineBridge.getIgtMs(engine);
        int staged = movieMgr.getStagedPlayerCommandCount(engine);
        int seed = EngineBridge.getGlobalSeed(engine);
        String toast = runtime.getActiveStatusToast();

        String movieBadge = movieMode == MovieMode.OFF
                ? "OFF"
                : (movieMode.shortLabel() + " RR:" + movieMgr.getRerecordCount());
        if (runtime.getReplayExporter().isExporting()) {
            movieBadge = movieBadge + " [EXP .replay]";
        }

        String line1 = String.format(
                Locale.ROOT,
                "RW-TAS [%s]  Speed: %s  |  Tick: %d  |  IGT: %s  |  Movie: %s",
                mode.name(),
                clock.getSpeedLabel(),
                Integer.valueOf(tick),
                formatIgt(igtMs),
                movieBadge);

        double gzMb = gz.getTotalBytes() / (1024.0 * 1024.0);
        String line2 = String.format(
                Locale.ROOT,
                "Staged: %d  |  MovieCmds: %d  |  Slots: %d/%d  |  GZ: %d (%.2f MB)  |  Seed: %d  |  RNG#: %d%s",
                Integer.valueOf(staged),
                Integer.valueOf(movieMgr.getMovieCommandCount()),
                Integer.valueOf(savestates.getOccupiedSlotCount()),
                Integer.valueOf(SavestateManager.SLOT_COUNT),
                Integer.valueOf(gz.size()),
                Double.valueOf(gzMb),
                Integer.valueOf(seed),
                Long.valueOf(runtime.getTasRng().getCallCount()),
                EngineBridge.isVictory(engine) ? "  |  VICTORY" : (EngineBridge.isDefeat(engine) ? "  |  DEFEAT" : ""));

        HotkeyConfig hk = runtime.getHotkeyManager().getHotkeyConfig();
        String line3 = "Keys(" + hk.getPresetName() + "): ["
                + hk.getShortLabel(HotkeyConfig.Action.PAUSE) + "/"
                + hk.getShortLabel(HotkeyConfig.Action.PAUSE_ALT) + "] Pause  ["
                + hk.getShortLabel(HotkeyConfig.Action.STEP_1) + "] +1  ["
                + hk.getShortLabel(HotkeyConfig.Action.STEP_10) + "] +10  ["
                + hk.getShortLabel(HotkeyConfig.Action.STEP_60) + "] +60  ["
                + hk.getShortLabel(HotkeyConfig.Action.SPEED_DOWN) + "/"
                + hk.getShortLabel(HotkeyConfig.Action.SPEED_UP) + "] Spd  ["
                + hk.getShortLabel(HotkeyConfig.Action.TURBO) + "] Turbo  ["
                + hk.getShortLabel(HotkeyConfig.Action.HASH_CAPTURE) + "] Hash  ["
                + hk.getShortLabel(HotkeyConfig.Action.HUD_CYCLE) + "] HUD";
        String line4 = String.format(
                Locale.ROOT,
                "States: [Shift+%s-%s] Save  [%s-%s] Load  [%s] GZ  [Shift+%s] T0  [%s] Ovly:%s | Avg S/L: %.1f/%.1f ms",
                hk.getShortLabel(HotkeyConfig.Action.SAVESTATE_1),
                hk.getShortLabel(HotkeyConfig.Action.SAVESTATE_6),
                hk.getShortLabel(HotkeyConfig.Action.SAVESTATE_1),
                hk.getShortLabel(HotkeyConfig.Action.SAVESTATE_6),
                hk.getShortLabel(HotkeyConfig.Action.GREENZONE_REWIND),
                hk.getShortLabel(HotkeyConfig.Action.GREENZONE_REWIND),
                hk.getShortLabel(HotkeyConfig.Action.OVERLAY_TOGGLE),
                waypointOverlayEnabled ? "ON" : "OFF",
                Double.valueOf(savestates.getAvgSaveLatencyMs()),
                Double.valueOf(savestates.getAvgLoadLatencyMs()));
        String movieFileName = movieMgr.getMovieFile() != null
                ? truncateWithEllipsis(movieMgr.getMovieFile().getName(), MAX_FILENAME_CHARS)
                : "(unsaved)";
        String line5 = "Movie: [Shift+" + hk.getShortLabel(HotkeyConfig.Action.MOVIE_MODE) + "] Rec  ["
                + hk.getShortLabel(HotkeyConfig.Action.MOVIE_MODE) + "] Play/R+W  ["
                + hk.getShortLabel(HotkeyConfig.Action.MOVIE_SAVE) + "] Save  [Shift+"
                + hk.getShortLabel(HotkeyConfig.Action.MOVIE_SAVE) + "] Load  ["
                + hk.getShortLabel(HotkeyConfig.Action.REPLAY_EXPORT) + "] .replay  ["
                + hk.getShortLabel(HotkeyConfig.Action.CLEAR_STAGED) + "] Clr  |  " + movieFileName;

        boolean expanded = (displayMode == MODE_EXPANDED);
        String displayToast = toast != null ? truncateWithEllipsis(toast, MAX_TOAST_CHARS) : null;
        boolean hasToast = (displayToast != null && !displayToast.isEmpty());

        float x = 12.0f;
        float y = health.hasWarnings() ? (warningBannerBottomY + 8.0f) : 12.0f;
        int lineCount = 2 + (expanded ? 3 : 0) + (hasToast ? 1 : 0);

        Object savedFont = SlickGraphicsBridge.pushAndReset(graphics);
        try {
            float lineHeight = SlickGraphicsBridge.getLineHeight(graphics, FALLBACK_LINE_HEIGHT);
            float lineStep = lineHeight + LINE_GAP;
            float[] lineWidths = new float[lineCount];
            int wi = 0;
            lineWidths[wi++] = SlickGraphicsBridge.getStringWidth(graphics, line1, FALLBACK_CHAR_WIDTH);
            lineWidths[wi++] = SlickGraphicsBridge.getStringWidth(graphics, line2, FALLBACK_CHAR_WIDTH);
            if (expanded) {
                lineWidths[wi++] = SlickGraphicsBridge.getStringWidth(graphics, line3, FALLBACK_CHAR_WIDTH);
                lineWidths[wi++] = SlickGraphicsBridge.getStringWidth(graphics, line4, FALLBACK_CHAR_WIDTH);
                lineWidths[wi++] = SlickGraphicsBridge.getStringWidth(graphics, line5, FALLBACK_CHAR_WIDTH);
            }
            if (hasToast) {
                lineWidths[wi] = SlickGraphicsBridge.getStringWidth(graphics, displayToast, FALLBACK_CHAR_WIDTH);
            }

            float width = computeBoxWidth(lineWidths, expanded ? 620.0f : 520.0f, HORIZONTAL_PAD);
            float height = computeBoxHeight(lineCount, lineHeight, LINE_GAP, VERTICAL_PAD);

            SlickGraphicsBridge.setColor(graphics, bgColor);
            SlickGraphicsBridge.fillRect(graphics, x, y, width, height);

            SlickGraphicsBridge.setColor(graphics, colorForMode(mode));
            SlickGraphicsBridge.drawRect(graphics, x, y, width, height);

            float textY = y + (VERTICAL_PAD * 0.5f);
            SlickGraphicsBridge.setColor(graphics, textColor);
            SlickGraphicsBridge.drawString(graphics, line1, x + 10.0f, textY);
            textY += lineStep;

            SlickGraphicsBridge.setColor(graphics, dimTextColor);
            SlickGraphicsBridge.drawString(graphics, line2, x + 10.0f, textY);
            textY += lineStep;

            if (expanded) {
                SlickGraphicsBridge.drawString(graphics, line3, x + 10.0f, textY);
                textY += lineStep;
                SlickGraphicsBridge.drawString(graphics, line4, x + 10.0f, textY);
                textY += lineStep;
                SlickGraphicsBridge.drawString(graphics, line5, x + 10.0f, textY);
                textY += lineStep;
            }
            if (hasToast) {
                SlickGraphicsBridge.setColor(graphics, toastColor);
                SlickGraphicsBridge.drawString(graphics, displayToast, x + 10.0f, textY);
            }
        } finally {
            SlickGraphicsBridge.pop(graphics, savedFont);
        }
    }

    private void ensureColors() {
        if (colorsInit) {
            return;
        }
        bgColor = SlickGraphicsBridge.newColor(0.05f, 0.07f, 0.10f, 0.80f);
        textColor = SlickGraphicsBridge.newColor(0.95f, 0.97f, 1.0f, 1.0f);
        dimTextColor = SlickGraphicsBridge.newColor(0.75f, 0.82f, 0.90f, 1.0f);
        borderPausedColor = SlickGraphicsBridge.newColor(1.0f, 0.68f, 0.15f, 0.95f);
        borderSlowmoColor = SlickGraphicsBridge.newColor(0.20f, 0.85f, 1.0f, 0.95f);
        borderPlayColor = SlickGraphicsBridge.newColor(0.25f, 0.92f, 0.45f, 0.95f);
        borderTurboColor = SlickGraphicsBridge.newColor(1.0f, 0.25f, 0.65f, 0.95f);
        toastColor = SlickGraphicsBridge.newColor(1.0f, 0.92f, 0.35f, 1.0f);
        warnBgColor = SlickGraphicsBridge.newColor(0.32f, 0.04f, 0.04f, 0.92f);
        warnBorderColor = SlickGraphicsBridge.newColor(1.0f, 0.28f, 0.28f, 1.0f);
        colorsInit = true;
    }

    private float renderHealthWarningBanner(Object graphics, HookHealth health) {
        List<String> warnings = health.evaluateWarnings();
        String firstWarning = warnings.isEmpty() ? health.getSummary() : warnings.get(0);
        firstWarning = truncateWithEllipsis(firstWarning, 92);
        String headline = "RW-TAS WARNING: Incompatible Rusted Warfare version or broken hooks ("
                + warnings.size() + " issue" + (warnings.size() == 1 ? "" : "s") + ")!";
        String detail = firstWarning + "  [See rw-tas.log]";

        float x = 12.0f;
        float y = 12.0f;

        Object savedFont = SlickGraphicsBridge.pushAndReset(graphics);
        try {
            float lineHeight = SlickGraphicsBridge.getLineHeight(graphics, FALLBACK_LINE_HEIGHT);
            float lineStep = lineHeight + LINE_GAP;
            float[] lineWidths = new float[]{
                SlickGraphicsBridge.getStringWidth(graphics, headline, FALLBACK_CHAR_WIDTH),
                SlickGraphicsBridge.getStringWidth(graphics, detail, FALLBACK_CHAR_WIDTH)
            };
            float width = computeBoxWidth(lineWidths, 620.0f, HORIZONTAL_PAD);
            float height = computeBoxHeight(2, lineHeight, LINE_GAP, VERTICAL_PAD);

            SlickGraphicsBridge.setColor(graphics, warnBgColor);
            SlickGraphicsBridge.fillRect(graphics, x, y, width, height);
            SlickGraphicsBridge.setColor(graphics, warnBorderColor);
            SlickGraphicsBridge.drawRect(graphics, x, y, width, height);
            float textY = y + (VERTICAL_PAD * 0.5f);
            SlickGraphicsBridge.setColor(graphics, toastColor);
            SlickGraphicsBridge.drawString(graphics, headline, x + 10.0f, textY);
            SlickGraphicsBridge.setColor(graphics, textColor);
            SlickGraphicsBridge.drawString(graphics, detail, x + 10.0f, textY + lineStep);
            return y + height;
        } finally {
            SlickGraphicsBridge.pop(graphics, savedFont);
        }
    }

    /** Computes an auto-fit HUD box width from measured line pixel widths plus horizontal padding. */
    public static float computeBoxWidth(float[] lineWidths, float minWidth, float horizontalPad) {
        float maxLine = 0.0f;
        if (lineWidths != null) {
            for (int i = 0; i < lineWidths.length; i++) {
                if (lineWidths[i] > maxLine) {
                    maxLine = lineWidths[i];
                }
            }
        }
        return Math.max(minWidth, maxLine + Math.max(0.0f, horizontalPad));
    }

    /** Computes an auto-fit HUD box height from rendered line count, font line height, inter-line gap, and padding. */
    public static float computeBoxHeight(int lineCount, float lineHeight, float lineGap, float verticalPad) {
        int clampedLines = Math.max(1, lineCount);
        float lh = Math.max(12.0f, lineHeight);
        float gap = Math.max(0.0f, lineGap);
        return Math.max(0.0f, verticalPad) + clampedLines * lh + (clampedLines - 1) * gap;
    }

    /** Truncates overly long labels with an ASCII ellipsis so dynamic boxes stay within screen bounds. */
    public static String truncateWithEllipsis(String text, int maxChars) {
        if (text == null) {
            return "";
        }
        if (maxChars <= 3 || text.length() <= maxChars) {
            return text;
        }
        return text.substring(0, maxChars - 3) + "...";
    }

    private Object colorForMode(TasMode mode) {
        switch (mode) {
            case PAUSED:
            case STEP_1:
            case STEP_N:
                return borderPausedColor;
            case SLOWMO:
                return borderSlowmoColor;
            case TURBO:
                return borderTurboColor;
            default:
                return borderPlayColor;
        }
    }

    public static String formatIgt(int igtMs) {
        int clampedMs = Math.max(0, igtMs);
        int totalSeconds = clampedMs / 1000;
        int ms = clampedMs % 1000;
        int minutes = totalSeconds / 60;
        int seconds = totalSeconds % 60;
        return String.format(Locale.ROOT, "%02d:%02d.%03d", minutes, seconds, ms);
    }
}
