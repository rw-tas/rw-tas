package rwtas.hud;

import rwtas.bridge.EngineBridge;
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
 * Handles TAS hotkeys intercepted from Slick2D {@code keyPressed}/{@code keyReleased}
 * using LWJGL / {@code org.newdawn.slick.Input} key scan codes chosen to avoid RW gameplay bindings.
 */
public final class HotkeyManager {

    // LWJGL 2 / org.newdawn.slick.Input scan codes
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
    public static final int KEY_F7 = 65;         // F7 Toggle HUD detail/visibility
    public static final int KEY_F8 = 66;         // F8 Toggle TAS Pause / Resume
    public static final int KEY_F9 = 67;         // F9 Capture & log SHA-256 state hash
    public static final int KEY_F10 = 68;        // F10 Toggle PLAYBACK / READ+WRITE (Shift+F10 Start/Stop Rec)
    public static final int KEY_F11 = 87;        // F11 Save active .rwtas movie (Shift+F11 Reload .rwtas)
    public static final int KEY_F12 = 88;        // F12 Export active .rwtas -> .replay (Shift+F12 Cancel/Live Rec)
    public static final int KEY_PAUSE = 197;     // Pause/Break Toggle TAS Pause / Resume
    public static final int KEY_DELETE = 211;    // Delete Clear staged player orders while paused

    private final TasRuntime runtime;
    private final Set<Integer> consumedKeys = new HashSet<Integer>();

    public HotkeyManager(TasRuntime runtime) {
        this.runtime = runtime;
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

        TickController clock = runtime.getTickController();
        boolean handled = true;

        switch (keyCode) {
            case KEY_F1:
            case KEY_F2:
            case KEY_F3:
            case KEY_F4:
            case KEY_F5:
            case KEY_F6: {
                int slot = keyCode - KEY_F1;
                boolean shiftDown = EngineBridge.isSlickKeyDown(slickGame, KEY_LSHIFT)
                        || EngineBridge.isSlickKeyDown(slickGame, KEY_RSHIFT);
                if (shiftDown) {
                    runtime.getSavestateManager().requestSaveSlot(slot);
                } else {
                    runtime.getSavestateManager().requestLoadSlot(slot);
                }
                break;
            }
            case KEY_BACK: {
                boolean shiftDown = EngineBridge.isSlickKeyDown(slickGame, KEY_LSHIFT)
                        || EngineBridge.isSlickKeyDown(slickGame, KEY_RSHIFT);
                if (shiftDown) {
                    runtime.getSavestateManager().requestRewindToTickZero();
                } else {
                    runtime.getSavestateManager().requestRewindGreenzone();
                }
                break;
            }
            case KEY_F8:
            case KEY_PAUSE:
                if (runtime.getSeekController().isActive()) {
                    runtime.getSeekController().cancel(runtime, "hotkey_pause");
                    break;
                }
                clock.togglePause();
                runtime.setStatusToast(clock.isPaused() ? "TAS PAUSED" : ("TAS RESUMED (" + clock.getSpeedLabel() + ")"));
                break;
            case KEY_PERIOD:
                clock.requestStep(1);
                break;
            case KEY_COMMA:
                clock.requestStep(10);
                break;
            case KEY_SLASH:
                clock.requestStep(60);
                break;
            case KEY_LBRACKET:
                clock.decreaseSpeed();
                runtime.setStatusToast("Speed: " + clock.getSpeedLabel());
                break;
            case KEY_RBRACKET:
                clock.increaseSpeed();
                runtime.setStatusToast("Speed: " + clock.getSpeedLabel());
                break;
            case KEY_BACKSLASH:
                clock.toggleTurbo();
                runtime.setStatusToast(clock.isTurbo() ? "TURBO ON" : ("Speed: " + clock.getSpeedLabel()));
                break;
            case KEY_F7:
                runtime.getHudOverlay().cycleDisplayMode();
                break;
            case KEY_F9:
                StateHasher.Snapshot snap = StateHasher.capture(engine, runtime.getTasRng());
                runtime.setLastSnapshot(snap);
                String shortHash = snap.combinedSha256.substring(0, Math.min(12, snap.combinedSha256.length()));
                runtime.setStatusToast("HASH@" + snap.tick + " sha=" + shortHash + " cs=" + snap.replayChecksum);
                break;
            case KEY_F10: {
                boolean shiftDown = EngineBridge.isSlickKeyDown(slickGame, KEY_LSHIFT)
                        || EngineBridge.isSlickKeyDown(slickGame, KEY_RSHIFT);
                String msg = shiftDown
                        ? runtime.getMovieManager().toggleStartStopRecording(engine, runtime.getConfig())
                        : runtime.getMovieManager().toggleReadOnlyOrBranch(engine, runtime.getConfig());
                runtime.setStatusToast(msg);
                break;
            }
            case KEY_F11: {
                boolean shiftDown = EngineBridge.isSlickKeyDown(slickGame, KEY_LSHIFT)
                        || EngineBridge.isSlickKeyDown(slickGame, KEY_RSHIFT);
                if (shiftDown) {
                    boolean ok = runtime.getMovieManager().reloadMovieFromDisk(engine, runtime.getTasRng());
                    if (ok) {
                        int curTick = EngineBridge.getTick(engine);
                        if (curTick == 0) {
                            runtime.getSavestateManager().captureTickZeroAnchor(engine, runtime.getTasRng());
                            runtime.setStatusToast("RELOADED .rwtas -> PLAYBACK @T0 (seed=" + EngineBridge.getGlobalSeed(engine) + ")");
                        } else {
                            runtime.setStatusToast("RELOADED -> PLAYBACK ([Shift+Bksp] -> T0)");
                        }
                    } else {
                        runtime.setStatusToast("NO .rwtas FILE TO RELOAD");
                    }
                } else {
                    java.io.File saved = runtime.getMovieManager().saveActiveMovie(null);
                    runtime.setStatusToast(saved != null
                            ? ("SAVED " + saved.getName() + " (" + runtime.getMovieManager().getMovieCommandCount() + " cmds)")
                            : "NO ACTIVE MOVIE TO SAVE");
                }
                break;
            }
            case KEY_F12: {
                boolean shiftDown = EngineBridge.isSlickKeyDown(slickGame, KEY_LSHIFT)
                        || EngineBridge.isSlickKeyDown(slickGame, KEY_RSHIFT);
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
                                    : ("LIVE .replay REC @T" + curTick + " (partial; F12 to finish)"));
                        } else {
                            runtime.setStatusToast("EXPORT FAILED: " + exporter.getLastError());
                        }
                    }
                    break;
                }
                if (exporter.isExporting()) {
                    ReplayExporter.ExportSummary done = exporter.finishExport(engine);
                    if (done != null) {
                        runtime.setStatusToast("EXPORTED " + done.outputFile.getName()
                                + " (T" + done.endTick + ", " + done.totalCommands + " cmds)");
                    } else {
                        runtime.setStatusToast("EXPORT FINISH FAILED: " + exporter.getLastError());
                    }
                    break;
                }
                MovieManager mm = runtime.getMovieManager();
                TasMovie movie = mm.getActiveMovie();
                if (movie != null) {
                    int endTick = Math.max(movie.getHeader().getTotalTicks(), movie.getLastCommandTick() + 1);
                    if (endTick <= 0) {
                        runtime.setStatusToast("ACTIVE MOVIE HAS 0 TICKS TO EXPORT");
                        break;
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
                        runtime.setStatusToast("NO T0 ANCHOR — restart map & press [F12]");
                    }
                } else if (EngineBridge.getTick(engine) == 0) {
                    int diff = EngineBridge.getSettingsAiDifficulty(engine);
                    boolean ok = exporter.startExport(engine, null, diff, 0, true, false);
                    runtime.setStatusToast(ok
                            ? ("RECORDING .replay -> " + exporter.getTargetFile().getName() + " ([F12] stop)")
                            : ("EXPORT FAILED: " + exporter.getLastError()));
                } else {
                    runtime.setStatusToast("LOAD .rwtas OR [Shift+Bksp] -> T0 BEFORE [F12]");
                }
                break;
            }
            case KEY_DELETE: {
                int cleared = runtime.getMovieManager().clearStagedPlayerCommands(engine);
                runtime.setStatusToast(cleared > 0
                        ? ("Cleared " + cleared + " staged player order(s)")
                        : "No staged player orders to clear");
                break;
            }
            default:
                handled = false;
                break;
        }

        if (handled) {
            synchronized (consumedKeys) {
                consumedKeys.add(Integer.valueOf(keyCode));
            }
        }
        return handled;
    }

    public boolean handleKeyReleased(Object slickGame, int keyCode, char ch) {
        synchronized (consumedKeys) {
            return consumedKeys.remove(Integer.valueOf(keyCode));
        }
    }
}
