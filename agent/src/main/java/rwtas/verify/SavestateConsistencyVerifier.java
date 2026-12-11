package rwtas.verify;

import rwtas.bridge.EngineBridge;
import rwtas.core.TasConfig;
import rwtas.core.TasLogger;
import rwtas.core.TickController;
import rwtas.determinism.StateHasher;
import rwtas.determinism.TasRng;
import rwtas.savestate.GreenzoneBuffer;
import rwtas.savestate.Savestate;
import rwtas.savestate.SavestateManager;
import rwtas.savestate.SavestateSidecar;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Automated savestate consistency verifier ({@code H1 == H2}):
 *
 * <ol>
 *   <li>Runs continuously from tick {@code 0 -> saveTick} (default {@code 600}) and captures an in-RAM savestate.</li>
 *   <li>Continues from tick {@code saveTick -> targetTicks} (default {@code 1200}) and captures hash {@code H1} + sidecar + plain-text dump.</li>
 *   <li>Reloads the tick {@code saveTick} savestate in RAM and replays {@code saveTick -> targetTicks} to capture {@code H2} + sidecar + plain-text dump.</li>
 *   <li>Asserts {@code H1 == H2} (SHA-256 of {@code GameSaver} stream, combined SHA-256, and every sidecar field bit-for-bit).</li>
 * </ol>
 */
public final class SavestateConsistencyVerifier {

    private enum Phase {
        IDLE,
        RUN_TO_SAVE,
        RUN_TO_H1,
        NEED_RELOAD,
        RUN_TO_H2,
        COMPLETED
    }

    private final boolean active;
    private final int saveTick;
    private final int targetTicks;
    private final String outputPath;
    private final boolean exitOnComplete;

    private Phase phase = Phase.IDLE;
    private Savestate savedState;
    private StateHasher.Snapshot h0Before;
    private String h0BeforePlain;
    private StateHasher.Snapshot h0After;
    private String h0SidecarDiff;
    private StateHasher.Snapshot h1;
    private SavestateSidecar h1Sidecar;
    private StateHasher.Snapshot h2;
    private SavestateSidecar h2Sidecar;
    private double saveLatencyMs;
    private double loadLatencyMs;

    public SavestateConsistencyVerifier(TasConfig config) {
        String vm = config.getVerifyMode() != null ? config.getVerifyMode().trim().toLowerCase(Locale.ROOT) : "";
        this.active = "savestate".equals(vm);
        this.saveTick = config.getVerifySaveTick();
        this.targetTicks = Math.max(this.saveTick + 1, config.getVerifyTargetTicks());
        this.outputPath = config.getVerifyOutputPath();
        this.exitOnComplete = config.isVerifyExitOnComplete();
    }

    public boolean isActive() {
        return active;
    }

    public void onLevelLoaded(Object engine, TickController clock) {
        if (!active) {
            return;
        }
        phase = Phase.RUN_TO_SAVE;
        savedState = null;
        h0Before = null;
        h0BeforePlain = null;
        h0After = null;
        h0SidecarDiff = null;
        h1 = null;
        h1Sidecar = null;
        h2 = null;
        h2Sidecar = null;
        saveLatencyMs = 0.0;
        loadLatencyMs = 0.0;

        EngineBridge.clearModalOpen(engine);
        clock.setSpeedMultiplier(10.0f);
        clock.setPaused(false);
        TasLogger.info("SavestateConsistencyVerifier armed: saveTick=" + saveTick
                + " targetTicks=" + targetTicks
                + " map=" + EngineBridge.getMapPath(engine)
                + " seed=" + EngineBridge.getGlobalSeed(engine));
    }

    /**
     * Called once per render frame before {@link TickController} runs.
     *
     * @return max simulation ticks allowed on this frame ({@code 0} to skip ticking, {@code -1} for no cap)
     */
    public int beforeFrame(Object engine, TickController clock, TasRng rng, SavestateManager savestateManager) {
        if (!active || phase == Phase.IDLE || phase == Phase.COMPLETED) {
            return -1;
        }
        int currentTick = EngineBridge.getTick(engine);

        if (phase == Phase.NEED_RELOAD) {
            boolean ok = savestateManager.restoreNow(engine, savedState, rng, clock, false);
            loadLatencyMs = savestateManager.getLastLoadLatencyMs();
            if (!ok) {
                TasLogger.error("SavestateConsistencyVerifier failed to reload savestate at tick " + saveTick, null);
                finishWithFailure(engine, clock, savestateManager, "reload_failed");
                return 0;
            }
            h0After = StateHasher.capture(engine, rng);
            SavestateSidecar afterSidecar = EngineBridge.captureSidecar(engine, rng);
            h0SidecarDiff = savedState.getSidecar().diffAgainst(afterSidecar);
            boolean h0SaveMatch = h0Before != null && h0Before.saveSha256.equals(h0After.saveSha256);
            if (!h0SaveMatch) {
                writePlainTextString(h0BeforePlain, ".h0before.dump.txt");
                writePlainTextDump(engine, ".h0after.dump.txt");
            }
            TasLogger.info(String.format(
                    Locale.ROOT,
                    "SavestateConsistencyVerifier reloaded tick %d in %.2f ms (h0SaveMatch=%s, h0CombinedMatch=%s, h0SidecarDiff=%s)",
                    Integer.valueOf(EngineBridge.getTick(engine)),
                    Double.valueOf(loadLatencyMs),
                    Boolean.valueOf(h0SaveMatch),
                    Boolean.valueOf(h0Before != null && h0Before.combinedSha256.equals(h0After.combinedSha256)),
                    h0SidecarDiff == null ? "NONE" : h0SidecarDiff));

            clock.setSpeedMultiplier(10.0f);
            clock.setPaused(false);
            phase = Phase.RUN_TO_H2;
            return 0;
        }

        if (phase == Phase.RUN_TO_SAVE) {
            int remaining = saveTick - currentTick;
            return Math.max(0, remaining);
        }
        if (phase == Phase.RUN_TO_H1 || phase == Phase.RUN_TO_H2) {
            int remaining = targetTicks - currentTick;
            return Math.max(0, remaining);
        }
        return -1;
    }

    public void afterFrame(Object engine, TickController clock, TasRng rng, SavestateManager savestateManager) {
        if (!active || phase == Phase.IDLE || phase == Phase.COMPLETED) {
            return;
        }
        int currentTick = EngineBridge.getTick(engine);

        if (phase == Phase.RUN_TO_SAVE && currentTick >= saveTick) {
            savedState = savestateManager.captureNow(engine, rng);
            if (savedState == null) {
                TasLogger.error("SavestateConsistencyVerifier failed to capture savestate at tick " + currentTick, null);
                finishWithFailure(engine, clock, savestateManager, "capture_failed");
                return;
            }
            saveLatencyMs = savedState.getCaptureLatencyMs();
            h0Before = StateHasher.capture(engine, rng);
            h0BeforePlain = EngineBridge.capturePlainTextSave(engine);
            TasLogger.info(String.format(
                    Locale.ROOT,
                    "SavestateConsistencyVerifier captured tick %d (%d bytes, %.2f ms): %s",
                    Integer.valueOf(savedState.getTick()),
                    Integer.valueOf(savedState.getSaveByteCount()),
                    Double.valueOf(saveLatencyMs),
                    savedState.getSidecar().toSummaryString()));
            phase = Phase.RUN_TO_H1;
            return;
        }

        if (phase == Phase.RUN_TO_H1 && currentTick >= targetTicks) {
            h1 = StateHasher.capture(engine, rng);
            h1Sidecar = EngineBridge.captureSidecar(engine, rng);
            writePlainTextDump(engine, ".h1.dump.txt");
            TasLogger.info("SavestateConsistencyVerifier captured H1@" + h1.tick + ": " + h1.toSummaryLine());
            phase = Phase.NEED_RELOAD;
            return;
        }

        if (phase == Phase.RUN_TO_H2 && currentTick >= targetTicks) {
            h2 = StateHasher.capture(engine, rng);
            h2Sidecar = EngineBridge.captureSidecar(engine, rng);
            writePlainTextDump(engine, ".h2.dump.txt");
            TasLogger.info("SavestateConsistencyVerifier captured H2@" + h2.tick + ": " + h2.toSummaryLine());

            String sidecarDiff = (h1Sidecar != null && h2Sidecar != null)
                    ? h1Sidecar.diffAgainst(h2Sidecar)
                    : "missing_sidecar";
            boolean saveMatch = h1.saveSha256.equals(h2.saveSha256);
            boolean combinedMatch = h1.combinedSha256.equals(h2.combinedSha256);
            boolean sidecarMatch = (sidecarDiff == null);
            boolean passed = saveMatch && combinedMatch && sidecarMatch;

            phase = Phase.COMPLETED;
            clock.pauseAtExactBoundary();

            TasLogger.info(String.format(
                    Locale.ROOT,
                    "SAVESTATE_CONSISTENCY_RESULT passed=%s saveTick=%d targetTicks=%d saveBytes=%d saveLatencyMs=%.2f loadLatencyMs=%.2f saveMatch=%s combinedMatch=%s sidecarMatch=%s sidecarDiff=%s",
                    Boolean.valueOf(passed),
                    Integer.valueOf(saveTick),
                    Integer.valueOf(targetTicks),
                    Integer.valueOf(savedState.getSaveByteCount()),
                    Double.valueOf(saveLatencyMs),
                    Double.valueOf(loadLatencyMs),
                    Boolean.valueOf(saveMatch),
                    Boolean.valueOf(combinedMatch),
                    Boolean.valueOf(sidecarMatch),
                    sidecarDiff == null ? "NONE" : sidecarDiff));

            writeReport(engine, savestateManager, passed, saveMatch, combinedMatch, sidecarMatch, sidecarDiff, null);

            if (exitOnComplete) {
                TasLogger.info("SavestateConsistencyVerifier exiting JVM (verifyExit=true, passed=" + passed + ").");
                System.exit(passed ? 0 : 1);
            }
        }
    }

    private void finishWithFailure(Object engine, TickController clock, SavestateManager savestateManager, String reason) {
        phase = Phase.COMPLETED;
        clock.pauseAtExactBoundary();
        writeReport(engine, savestateManager, false, false, false, false, reason, reason);
        if (exitOnComplete) {
            System.exit(1);
        }
    }

    private void writeReport(
            Object engine,
            SavestateManager savestateManager,
            boolean passed,
            boolean saveMatch,
            boolean combinedMatch,
            boolean sidecarMatch,
            String sidecarDiff,
            String errorReason) {
        if (outputPath == null || outputPath.trim().isEmpty()) {
            return;
        }
        File out = new File(outputPath);
        File parent = out.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
            TasLogger.warn("Failed to create report directory: " + parent.getAbsolutePath());
        }
        GreenzoneBuffer gz = savestateManager.getGreenzone();
        try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(out, false), StandardCharsets.UTF_8))) {
            w.write("mode=savestate");
            w.newLine();
            w.write("passed=" + passed);
            w.newLine();
            w.write("saveTick=" + saveTick);
            w.newLine();
            w.write("targetTicks=" + targetTicks);
            w.newLine();
            w.write("map=" + EngineBridge.getMapPath(engine));
            w.newLine();
            w.write("saveByteCount=" + (savedState != null ? savedState.getSaveByteCount() : 0));
            w.newLine();
            w.write("saveLatencyMs=" + String.format(Locale.ROOT, "%.3f", Double.valueOf(saveLatencyMs)));
            w.newLine();
            w.write("loadLatencyMs=" + String.format(Locale.ROOT, "%.3f", Double.valueOf(loadLatencyMs)));
            w.newLine();
            w.write("saveMatch=" + saveMatch);
            w.newLine();
            w.write("combinedMatch=" + combinedMatch);
            w.newLine();
            w.write("sidecarMatch=" + sidecarMatch);
            w.newLine();
            w.write("sidecarDiff=" + (sidecarDiff == null ? "NONE" : sidecarDiff));
            w.newLine();
            if (h0Before != null) {
                w.write("h0BeforeSaveSha256=" + h0Before.saveSha256);
                w.newLine();
                w.write("h0BeforeCombinedSha256=" + h0Before.combinedSha256);
                w.newLine();
            }
            if (h0After != null) {
                w.write("h0AfterSaveSha256=" + h0After.saveSha256);
                w.newLine();
                w.write("h0AfterCombinedSha256=" + h0After.combinedSha256);
                w.newLine();
                w.write("h0SidecarDiff=" + (h0SidecarDiff == null ? "NONE" : h0SidecarDiff));
                w.newLine();
            }
            if (h1 != null) {
                w.write("h1Tick=" + h1.tick);
                w.newLine();
                w.write("h1IgtMs=" + h1.igtMs);
                w.newLine();
                w.write("h1Seed=" + h1.globalSeed);
                w.newLine();
                w.write("h1ReplayChecksum=" + h1.replayChecksum);
                w.newLine();
                w.write("h1RngState=" + Long.toHexString(h1.rngState));
                w.newLine();
                w.write("h1RngCalls=" + h1.rngCalls);
                w.newLine();
                w.write("h1SaveByteCount=" + h1.saveByteCount);
                w.newLine();
                w.write("h1SaveSha256=" + h1.saveSha256);
                w.newLine();
                w.write("h1CombinedSha256=" + h1.combinedSha256);
                w.newLine();
            }
            if (h2 != null) {
                w.write("h2Tick=" + h2.tick);
                w.newLine();
                w.write("h2IgtMs=" + h2.igtMs);
                w.newLine();
                w.write("h2Seed=" + h2.globalSeed);
                w.newLine();
                w.write("h2ReplayChecksum=" + h2.replayChecksum);
                w.newLine();
                w.write("h2RngState=" + Long.toHexString(h2.rngState));
                w.newLine();
                w.write("h2RngCalls=" + h2.rngCalls);
                w.newLine();
                w.write("h2SaveByteCount=" + h2.saveByteCount);
                w.newLine();
                w.write("h2SaveSha256=" + h2.saveSha256);
                w.newLine();
                w.write("h2CombinedSha256=" + h2.combinedSha256);
                w.newLine();
            }
            w.write("greenzoneSnapshots=" + gz.size());
            w.newLine();
            w.write("greenzoneTotalBytes=" + gz.getTotalBytes());
            w.newLine();
            w.write("greenzoneMaxBytes=" + gz.getMaxMemoryBytes());
            w.newLine();
            if (errorReason != null) {
                w.write("error=" + errorReason);
                w.newLine();
            }
        } catch (IOException e) {
            TasLogger.error("Failed to write SavestateConsistencyVerifier report to " + outputPath, e);
        }
    }

    private void writePlainTextDump(Object engine, String suffix) {
        if (outputPath == null || outputPath.trim().isEmpty()) {
            return;
        }
        writePlainTextString(EngineBridge.capturePlainTextSave(engine), suffix);
    }

    private void writePlainTextString(String plain, String suffix) {
        if (outputPath == null || outputPath.trim().isEmpty() || plain == null || plain.isEmpty()) {
            return;
        }
        String dumpPath = outputPath + suffix;
        File out = new File(dumpPath);
        File parent = out.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
            TasLogger.warn("Failed to create report directory: " + parent.getAbsolutePath());
        }
        try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(out, false), StandardCharsets.UTF_8))) {
            w.write(plain);
        } catch (IOException e) {
            TasLogger.error("Failed to write plain-text GameSaver dump to " + dumpPath, e);
        }
    }
}
