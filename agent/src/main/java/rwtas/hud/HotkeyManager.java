package rwtas.hud;

import rwtas.bridge.EngineBridge;
import rwtas.core.TasConfig;
import rwtas.core.TasLogger;
import rwtas.core.TasRuntime;
import rwtas.core.TickController;
import rwtas.determinism.StateHasher;
import rwtas.movie.MovieManager;
import rwtas.movie.MovieMode;
import rwtas.movie.TasMovie;
import rwtas.replay.ReplayExporter;

import java.io.File;
import java.util.HashSet;
import java.util.Set;

/**
 * Handles configurable TAS hotkeys intercepted from Slick2D {@code keyPressed}/{@code keyReleased}
 * using LWJGL / {@code org.newdawn.slick.Input} key scan codes backed by {@link HotkeyConfig}.
 */
public final class HotkeyManager {

    // LWJGL 2 / org.newdawn.slick.Input default scan codes (verified against libs/slick.jar)
    public static final int KEY_BACK = 14;       // Backspace  Rewind to previous Greenzone snapshot
    public static final int KEY_LBRACKET = 26;   // [  Decrease speed
    public static final int KEY_RBRACKET = 27;   // ]  Increase speed
    public static final int KEY_LSHIFT = 42;     // Left Shift modifier (never consumed)
    public static final int KEY_BACKSLASH = 43;  // \  Toggle uncapped Turbo
    public static final int KEY_COMMA = 51;      // ,  Step +10 ticks
    public static final int KEY_PERIOD = 52;     // .  Step +1 tick
    public static final int KEY_SLASH = 53;      // /  Step +60 ticks
    public static final int KEY_RSHIFT = 54;     // Right Shift modifier (never consumed)
    public static final int KEY_F1 = 59;         // F1 Load Slot 1 (Shift+F1 Save Slot 1)
    public static final int KEY_F2 = 60;         // F2 Load Slot 2 (Shift+F2 Save Slot 2)
    public static final int KEY_F3 = 61;         // F3 Load Slot 3 (Shift+F3 Save Slot 3)
    public static final int KEY_F4 = 62;         // F4 Load Slot 4 (Shift+F4 Save Slot 4)
    public static final int KEY_F5 = 63;         // F5 Load Slot 5 (Shift+F5 Save Slot 5)
    public static final int KEY_F6 = 64;         // F6 Load Slot 6 (Shift+F6 Save Slot 6)
    public static final int KEY_F7 = 65;         // F7 Toggle HUD detail/visibility (Shift+F7 Waypoint Overlay)
    public static final int KEY_F8 = 66;         // F8 Toggle TAS Pause / Resume
    public static final int KEY_F9 = 67;         // F9 Capture & log SHA-256 state hash
    public static final int KEY_F10 = 68;        // F10 Toggle PLAYBACK / READ+WRITE (Shift+F10 Start/Stop Rec)
    public static final int KEY_F11 = 87;        // F11 Save active .rwtas movie (Shift+F11 Reload .rwtas)
    public static final int KEY_F12 = 88;        // F12 Export active .rwtas -> .replay (Shift+F12 Cancel/Live Rec)
    public static final int KEY_PAUSE = 197;     // Pause/Break Toggle TAS Pause / Resume
    public static final int KEY_INSERT = 210;    // Insert Toggle In-Game Waypoint Overlay
    public static final int KEY_DELETE = 211;    // Delete Clear staged player orders while paused

    private final TasRuntime runtime;
    private final HotkeyConfig hotkeyConfig;
    private final Set<Integer> consumedKeys = new HashSet<Integer>();

    public HotkeyManager(TasRuntime runtime) {
        this.runtime = runtime;
        this.hotkeyConfig = new HotkeyConfig();
        loadConfiguredHotkeys(runtime.getConfig());
    }

    private void loadConfiguredHotkeys(TasConfig cfg) {
        if (cfg == null) {
            return;
        }
        String preset = cfg.getHotkeyPreset();
        if (preset != null && !preset.trim().isEmpty()) {
            hotkeyConfig.applyPreset(preset);
        }
        File target = resolveHotkeysFile(cfg);
        if (target != null) {
            hotkeyConfig.setBackingFile(target);
            if (target.isFile()) {
                hotkeyConfig.loadFromFile(target);
            }
        }
    }

    static File resolveHotkeysFile(TasConfig cfg) {
        if (cfg == null) {
            return null;
        }
        String explicit = cfg.getHotkeysFilePath();
        if (explicit != null && !explicit.trim().isEmpty()) {
            File f = new File(explicit.trim()).getAbsoluteFile();
            if (!TasLogger.isInsideReadOnlyGameInstallDir(f)) {
                return f;
            }
            return null;
        }
        String runsDir = cfg.getRunsDirPath();
        if (runsDir != null && !runsDir.trim().isEmpty()) {
            File parent = new File(runsDir.trim()).getAbsoluteFile().getParentFile();
            if (parent != null) {
                File candidate = new File(parent, "rwtas-hotkeys.properties");
                if (!TasLogger.isInsideReadOnlyGameInstallDir(candidate)) {
                    return candidate;
                }
            }
        }
        return null;
    }

    public HotkeyConfig getHotkeyConfig() {
        return hotkeyConfig;
    }

    public boolean handleKeyPressed(Object slickGame, int keyCode, char ch) {
        if (!runtime.getConfig().isEnabled() || runtime.isMultiplayerLocked()) {
            return false;
        }
        if (slickGame == null || EngineBridge.isSlickMenuOverlayActive(slickGame)) {
            return false;
        }
        Object engine = EngineBridge.getEngineFromSlick(slickGame);
        if (EngineBridge.isMultiplayer(engine)) {
            runtime.disarmForMultiplayer();
            return false;
        }
        if (!EngineBridge.isInTasEligibleMatch(engine)) {
            return false;
        }

        HotkeyConfig.Action action = hotkeyConfig.findActionForKeyCode(keyCode);
        if (action == null) {
            return false;
        }

        boolean shiftDown = EngineBridge.isSlickKeyDown(slickGame, KEY_LSHIFT)
                || EngineBridge.isSlickKeyDown(slickGame, KEY_RSHIFT);
        boolean handled = dispatchAction(action, shiftDown, engine);
        if (handled) {
            synchronized (consumedKeys) {
                consumedKeys.add(Integer.valueOf(keyCode));
            }
        }
        return handled;
    }

    private boolean dispatchAction(HotkeyConfig.Action action, boolean shiftDown, Object engine) {
        TickController clock = runtime.getTickController();
        switch (action) {
            case SAVESTATE_1:
            case SAVESTATE_2:
            case SAVESTATE_3:
            case SAVESTATE_4:
            case SAVESTATE_5:
            case SAVESTATE_6: {
                int slot = action.ordinal() - HotkeyConfig.Action.SAVESTATE_1.ordinal();
                if (shiftDown) {
                    runtime.getSavestateManager().requestSaveSlot(slot);
                } else {
                    runtime.getSavestateManager().requestLoadSlot(slot);
                }
                return true;
            }
            case GREENZONE_REWIND:
                if (shiftDown) {
                    runtime.getSavestateManager().requestRewindToTickZero();
                } else {
                    runtime.getSavestateManager().requestRewindGreenzone();
                }
                return true;
            case PAUSE:
            case PAUSE_ALT:
                if (runtime.getSeekController().isActive()) {
                    runtime.getSeekController().cancel(runtime, "hotkey_pause");
                    return true;
                }
                clock.togglePause();
                runtime.setStatusToast(clock.isPaused() ? "TAS PAUSED" : ("TAS RESUMED (" + clock.getSpeedLabel() + ")"));
                return true;
            case STEP_1:
                clock.requestStep(1);
                return true;
            case STEP_10:
                clock.requestStep(10);
                return true;
            case STEP_60:
                clock.requestStep(60);
                return true;
            case SPEED_DOWN:
                clock.decreaseSpeed();
                runtime.setStatusToast("Speed: " + clock.getSpeedLabel());
                return true;
            case SPEED_UP:
                clock.increaseSpeed();
                runtime.setStatusToast("Speed: " + clock.getSpeedLabel());
                return true;
            case TURBO:
                clock.toggleTurbo();
                runtime.setStatusToast(clock.isTurbo() ? "TURBO ON" : ("Speed: " + clock.getSpeedLabel()));
                return true;
            case HUD_CYCLE:
                if (shiftDown) {
                    boolean enabled = runtime.getHudOverlay().toggleWaypointOverlay();
                    runtime.setStatusToast(enabled ? "WAYPOINT OVERLAY ON" : "WAYPOINT OVERLAY OFF");
                } else {
                    runtime.getHudOverlay().cycleDisplayMode();
                }
                return true;
            case OVERLAY_TOGGLE: {
                boolean enabled = runtime.getHudOverlay().toggleWaypointOverlay();
                runtime.setStatusToast(enabled ? "WAYPOINT OVERLAY ON" : "WAYPOINT OVERLAY OFF");
                return true;
            }
            case HASH_CAPTURE: {
                StateHasher.Snapshot snap = StateHasher.capture(engine, runtime.getTasRng());
                runtime.setLastSnapshot(snap);
                String shortHash = snap.combinedSha256.substring(0, Math.min(12, snap.combinedSha256.length()));
                runtime.setStatusToast("HASH@" + snap.tick + " sha=" + shortHash + " cs=" + snap.replayChecksum);
                return true;
            }
            case MOVIE_MODE: {
                String msg = shiftDown
                        ? runtime.getMovieManager().toggleStartStopRecording(engine, runtime.getConfig())
                        : runtime.getMovieManager().toggleReadOnlyOrBranch(engine, runtime.getConfig());
                runtime.setStatusToast(msg);
                return true;
            }
            case MOVIE_SAVE:
                handleMovieSaveOrReload(shiftDown, engine);
                return true;
            case REPLAY_EXPORT:
                handleReplayExportHotkey(shiftDown, engine, clock);
                return true;
            case CLEAR_STAGED: {
                int cleared = runtime.getMovieManager().clearStagedPlayerCommands(engine);
                runtime.setStatusToast(cleared > 0
                        ? ("Cleared " + cleared + " staged player order(s)")
                        : "No staged player orders to clear");
                return true;
            }
            default:
                return false;
        }
    }

    private void handleMovieSaveOrReload(boolean shiftDown, Object engine) {
        if (shiftDown) {
            boolean ok = runtime.getMovieManager().reloadMovieFromDisk(engine, runtime.getTasRng());
            if (ok) {
                int curTick = EngineBridge.getTick(engine);
                if (curTick == 0) {
                    runtime.getSavestateManager().captureTickZeroAnchor(engine, runtime.getTasRng());
                    runtime.setStatusToast("RELOADED .rwtas -> PLAYBACK @T0 (seed=" + EngineBridge.getGlobalSeed(engine) + ")");
                } else {
                    runtime.setStatusToast("RELOADED -> PLAYBACK ([Shift+"
                            + hotkeyConfig.getShortLabel(HotkeyConfig.Action.GREENZONE_REWIND) + "] -> T0)");
                }
            } else {
                runtime.setStatusToast("NO .rwtas FILE TO RELOAD");
            }
        } else {
            File saved = runtime.getMovieManager().saveActiveMovie(null);
            runtime.setStatusToast(saved != null
                    ? ("SAVED " + saved.getName() + " (" + runtime.getMovieManager().getMovieCommandCount() + " cmds)")
                    : "NO ACTIVE MOVIE TO SAVE");
        }
    }

    private void handleReplayExportHotkey(boolean shiftDown, Object engine, TickController clock) {
        ReplayExporter exporter = runtime.getReplayExporter();
        if (shiftDown) {
            if (exporter.isExporting() || exporter.isPendingMovieExportFromT0()) {
                exporter.clearPendingMovieExport();
                exporter.abortExport("user_cancelled");
                runtime.setStatusToast("CANCELLED .replay EXPORT");
            } else {
                int curTick = EngineBridge.getTick(engine);
                int diff = EngineBridge.getSettingsAiDifficulty(engine);
                boolean ok = exporter.startExport(engine, null, diff, 0, true, false);
                if (ok) {
                    runtime.setStatusToast(curTick == 0
                            ? ("LIVE .replay REC -> " + exporter.getTargetFile().getName())
                            : ("LIVE .replay REC @T" + curTick + " (partial; "
                                    + hotkeyConfig.getShortLabel(HotkeyConfig.Action.REPLAY_EXPORT) + " to finish)"));
                } else {
                    runtime.setStatusToast("EXPORT FAILED: " + exporter.getLastError());
                }
            }
            return;
        }
        if (exporter.isExporting()) {
            ReplayExporter.ExportSummary done = exporter.finishExport(engine);
            if (done != null) {
                runtime.setStatusToast("EXPORTED " + done.outputFile.getName()
                        + " (T" + done.endTick + ", " + done.totalCommands + " cmds)");
            } else {
                runtime.setStatusToast("EXPORT FINISH FAILED: " + exporter.getLastError());
            }
            return;
        }
        MovieManager mm = runtime.getMovieManager();
        TasMovie movie = mm.getActiveMovie();
        if (movie != null) {
            int endTick = Math.max(movie.getHeader().getTotalTicks(), movie.getLastCommandTick() + 1);
            if (endTick <= 0) {
                runtime.setStatusToast("ACTIVE MOVIE HAS 0 TICKS TO EXPORT");
                return;
            }
            File outFile = exporter.deriveReplayFileForMovie(mm.getMovieFile(), movie.getHeader().getMapName());
            int aiDiff = movie.getHeader().getAiDifficulty();
            mm.armLoadedMovie(engine, runtime.getTasRng(), movie, MovieMode.PLAYBACK);
            mm.setPauseAtMovieEnd(false);
            if (EngineBridge.getTick(engine) == 0) {
                boolean ok = exporter.startExport(engine, outFile, aiDiff, endTick, true, true);
                if (ok) {
                    clock.setTurbo(true);
                    clock.setPaused(false);
                    runtime.setStatusToast("EXPORTING " + outFile.getName() + " (0 -> T" + endTick + ")...");
                } else {
                    runtime.setStatusToast("EXPORT FAILED: " + exporter.getLastError());
                }
            } else if (runtime.getSavestateManager().getTickZeroAnchor() != null) {
                exporter.armMovieExportAfterT0Rewind(outFile, aiDiff, endTick, true);
                runtime.getSavestateManager().requestRewindToTickZero();
                runtime.setStatusToast("REWINDING TO T0 -> EXPORT " + outFile.getName() + "...");
            } else {
                runtime.setStatusToast("NO T0 ANCHOR — restart map & press ["
                        + hotkeyConfig.getShortLabel(HotkeyConfig.Action.REPLAY_EXPORT) + "]");
            }
        } else if (EngineBridge.getTick(engine) == 0) {
            int diff = EngineBridge.getSettingsAiDifficulty(engine);
            boolean ok = exporter.startExport(engine, null, diff, 0, true, false);
            runtime.setStatusToast(ok
                    ? ("RECORDING .replay -> " + exporter.getTargetFile().getName() + " (["
                            + hotkeyConfig.getShortLabel(HotkeyConfig.Action.REPLAY_EXPORT) + "] stop)")
                    : ("EXPORT FAILED: " + exporter.getLastError()));
        } else {
            runtime.setStatusToast("LOAD .rwtas OR [Shift+"
                    + hotkeyConfig.getShortLabel(HotkeyConfig.Action.GREENZONE_REWIND) + "] -> T0 BEFORE ["
                    + hotkeyConfig.getShortLabel(HotkeyConfig.Action.REPLAY_EXPORT) + "]");
        }
    }

    public boolean handleKeyReleased(Object slickGame, int keyCode, char ch) {
        synchronized (consumedKeys) {
            return consumedKeys.remove(Integer.valueOf(keyCode));
        }
    }
}
