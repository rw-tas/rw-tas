package rwtas.verify;

import rwtas.bridge.EngineBridge;
import rwtas.core.TasConfig;
import rwtas.core.TasLogger;
import rwtas.core.TickController;
import rwtas.determinism.StateHasher;
import rwtas.determinism.TasRng;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Automated step-equivalence verifier ({@code step1 == 1x == 10x}):
 * drives a loaded mission for an exact number of ticks using {@code step1}, {@code 1x},
 * {@code 10x}, or {@code turbo} stepping patterns and writes the resulting state hash report.
 */
public final class StepEquivalenceVerifier {

    private final String mode;
    private final int targetTicks;
    private final String outputPath;
    private final boolean exitOnComplete;

    private boolean completed;

    public StepEquivalenceVerifier(TasConfig config) {
        this.mode = config.getVerifyMode() != null ? config.getVerifyMode().trim().toLowerCase(Locale.ROOT) : null;
        this.targetTicks = config.getVerifyTargetTicks();
        this.outputPath = config.getVerifyOutputPath();
        this.exitOnComplete = config.isVerifyExitOnComplete();
        this.completed = false;
    }

    public boolean isActive() {
        return "step1".equals(mode)
                || "1x".equals(mode)
                || "10x".equals(mode)
                || "turbo".equals(mode);
    }

    public void onLevelLoaded(Object engine, TickController clock) {
        if (!isActive()) {
            return;
        }
        completed = false;
        EngineBridge.clearModalOpen(engine);
        if ("step1".equals(mode)) {
            clock.setPaused(true);
        } else if ("1x".equals(mode)) {
            clock.setSpeedMultiplier(1.0f);
            clock.setPaused(false);
        } else if ("10x".equals(mode)) {
            clock.setSpeedMultiplier(10.0f);
            clock.setPaused(false);
        } else if ("turbo".equals(mode)) {
            clock.setTurbo(true);
            clock.setPaused(false);
        } else {
            TasLogger.warn("Unknown verifyMode '" + mode + "'; expected step1, 1x, 10x, or turbo.");
            return;
        }
        TasLogger.info("StepEquivalenceVerifier armed: mode=" + mode
                + " targetTicks=" + targetTicks
                + " map=" + EngineBridge.getMapPath(engine)
                + " seed=" + EngineBridge.getGlobalSeed(engine));
    }

    /**
     * Called once per render frame before TickController runs.
     * Returns the max number of ticks allowed this frame so we stop at {@code targetTicks} exactly.
     */
    public int beforeFrame(Object engine, TickController clock) {
        if (!isActive() || completed) {
            return -1;
        }
        int currentTick = EngineBridge.getTick(engine);
        int remaining = targetTicks - currentTick;
        if (remaining <= 0) {
            return 0;
        }
        if ("step1".equals(mode)) {
            if (clock.getPendingSteps() == 0) {
                clock.requestStep(1);
            }
            return 1;
        }
        return remaining;
    }

    public void afterFrame(Object engine, TickController clock, TasRng rng) {
        if (!isActive() || completed) {
            return;
        }
        int currentTick = EngineBridge.getTick(engine);
        if (currentTick >= targetTicks) {
            completed = true;
            clock.setPaused(true);
            StateHasher.Snapshot snap = StateHasher.capture(engine, rng);
            String report = "STEP_EQUIV_RESULT mode=" + mode
                    + " map=" + EngineBridge.getMapPath(engine)
                    + " cam=(" + EngineBridge.getCameraX(engine) + "," + EngineBridge.getCameraY(engine) + "," + EngineBridge.getCameraZoom(engine) + ")"
                    + " " + snap.toSummaryLine();
            TasLogger.info(report);
            writeReport(engine, report, snap);
            writePlainTextDump(engine);
            if (exitOnComplete) {
                TasLogger.info("StepEquivalenceVerifier exiting JVM cleanly (verifyExit=true).");
                System.exit(0);
            }
        }
    }

    private void writeReport(Object engine, String summaryLine, StateHasher.Snapshot snap) {
        if (outputPath == null || outputPath.trim().isEmpty()) {
            return;
        }
        File out = new File(outputPath);
        File parent = out.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
            TasLogger.warn("Failed to create report directory: " + parent.getAbsolutePath());
        }
        try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(out, false), StandardCharsets.UTF_8))) {
            w.write("mode=" + mode);
            w.newLine();
            w.write("tick=" + snap.tick);
            w.newLine();
            w.write("igtMs=" + snap.igtMs);
            w.newLine();
            w.write("globalSeed=" + snap.globalSeed);
            w.newLine();
            w.write("cameraX=" + EngineBridge.getCameraX(engine));
            w.newLine();
            w.write("cameraY=" + EngineBridge.getCameraY(engine));
            w.newLine();
            w.write("cameraZoom=" + EngineBridge.getCameraZoom(engine));
            w.newLine();
            w.write("corpseCounter=" + snap.corpseCounter);
            w.newLine();
            w.write("replayChecksum=" + snap.replayChecksum);
            w.newLine();
            w.write("rngState=" + Long.toHexString(snap.rngState));
            w.newLine();
            w.write("rngCalls=" + snap.rngCalls);
            w.newLine();
            w.write("saveByteCount=" + snap.saveByteCount);
            w.newLine();
            w.write("saveSha256=" + snap.saveSha256);
            w.newLine();
            w.write("combinedSha256=" + snap.combinedSha256);
            w.newLine();
            w.write("summary=" + summaryLine);
            w.newLine();
        } catch (IOException e) {
            TasLogger.error("Failed to write StepEquivalenceVerifier report to " + outputPath, e);
        }
    }

    private void writePlainTextDump(Object engine) {
        if (outputPath == null || outputPath.trim().isEmpty()) {
            return;
        }
        String dumpPath = outputPath + ".dump.txt";
        String plain = EngineBridge.capturePlainTextSave(engine);
        if (plain == null || plain.isEmpty()) {
            return;
        }
        File out = new File(dumpPath);
        try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(out, false), StandardCharsets.UTF_8))) {
            w.write(plain);
        } catch (IOException e) {
            TasLogger.error("Failed to write plain-text GameSaver dump to " + dumpPath, e);
        }
    }
}
