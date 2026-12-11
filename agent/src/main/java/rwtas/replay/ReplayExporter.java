package rwtas.replay;

import rwtas.bridge.EngineBridge;
import rwtas.core.TasConfig;
import rwtas.core.TasLogger;
import rwtas.determinism.StateHasher;
import rwtas.movie.MovieHeader;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Phase 4 native Rusted Warfare {@code .replay} binary exporter (Game Code 176, Save Version 96).
 *
 * <p>Captures a standards-compliant tick-0 {@code "gamesave"} (with {@code "gameSetup"} enabled so
 * unmodified vanilla RW restores the exact RNG seed and singleplayer unit-cap rules), records every
 * executed player AND AI {@code "rc"} command on its exact simulation tick, emits periodic and
 * final {@code "cs"} checksums matching RW's {@code ReplayEngine} checksum, and writes the {@code "wait"} /
 * {@code "end"} / {@code "endReplayMetaData"} footer atomically via a temporary file.</p>
 *
 * <p>Strictly refuses to write inside Steam's read-only Rusted Warfare directory.</p>
 */
public final class ReplayExporter {

    public static final int CHECKSUM_EVERY_N_COMMANDS = 6;

    /** Abstraction over RW reflection calls so ReplayExporter can be unit-tested offline. */
    public interface ReplayStreamBackend {
        Object openStream(DataOutputStream dataOut) throws IOException;
        int writeHeaderAndTickZeroSave(Object rwOutStream, Object engine, int aiDifficulty) throws IOException;
        void writeCommandBlock(Object rwOutStream, int tick, Object rwCommand) throws IOException;
        void writeChecksumBlock(Object rwOutStream, int tick, long checksum) throws IOException;
        void writeWaitBlock(Object rwOutStream, int targetTick) throws IOException;
        void writeEndAndMetaData(Object rwOutStream, int endTick, int endIgtMs, int commandCount, int resyncCount) throws IOException;
        int getTick(Object engine);
        int getIgtMs(Object engine);
        long getReplayChecksum(Object engine);
        boolean isVictory(Object engine);
        boolean isDefeat(Object engine);
        String getMapPath(Object engine);
        int getSettingsAiDifficulty(Object engine);
        List<Object> getPendingCommands(Object engine);
        boolean isPlayerCommand(Object engine, Object rwCommand);

        ReplayStreamBackend LIVE = new ReplayStreamBackend() {
            @Override
            public Object openStream(DataOutputStream dataOut) throws IOException {
                return EngineBridge.createReplayOutputStream(dataOut);
            }

            @Override
            public int writeHeaderAndTickZeroSave(Object rwOutStream, Object engine, int aiDifficulty) throws IOException {
                return EngineBridge.writeReplayHeaderAndTickZeroSave(rwOutStream, engine, aiDifficulty);
            }

            @Override
            public void writeCommandBlock(Object rwOutStream, int tick, Object rwCommand) throws IOException {
                EngineBridge.writeReplayCommandBlock(rwOutStream, tick, rwCommand);
            }

            @Override
            public void writeChecksumBlock(Object rwOutStream, int tick, long checksum) throws IOException {
                EngineBridge.writeReplayChecksumBlock(rwOutStream, tick, checksum);
            }

            @Override
            public void writeWaitBlock(Object rwOutStream, int targetTick) throws IOException {
                EngineBridge.writeReplayWaitBlock(rwOutStream, targetTick);
            }

            @Override
            public void writeEndAndMetaData(Object rwOutStream, int endTick, int endIgtMs, int commandCount, int resyncCount) throws IOException {
                EngineBridge.writeReplayEndAndMetaData(rwOutStream, endTick, endIgtMs, commandCount, resyncCount);
            }

            @Override
            public int getTick(Object engine) {
                return EngineBridge.getTick(engine);
            }

            @Override
            public int getIgtMs(Object engine) {
                return EngineBridge.getIgtMs(engine);
            }

            @Override
            public long getReplayChecksum(Object engine) {
                return EngineBridge.getReplayChecksum(engine);
            }

            @Override
            public boolean isVictory(Object engine) {
                return EngineBridge.isVictory(engine);
            }

            @Override
            public boolean isDefeat(Object engine) {
                return EngineBridge.isDefeat(engine);
            }

            @Override
            public String getMapPath(Object engine) {
                return EngineBridge.getMapPath(engine);
            }

            @Override
            public int getSettingsAiDifficulty(Object engine) {
                return EngineBridge.getSettingsAiDifficulty(engine);
            }

            @Override
            public List<Object> getPendingCommands(Object engine) {
                return EngineBridge.getPendingCommandList(engine);
            }

            @Override
            public boolean isPlayerCommand(Object engine, Object rwCommand) {
                return EngineBridge.isPlayerCommand(engine, rwCommand);
            }
        };
    }

    /** Immutable telemetry summary produced when a {@code .replay} export finishes cleanly. */
    public static final class ExportSummary {
        public final File outputFile;
        public final int startTick;
        public final int endTick;
        public final int endIgtMs;
        public final int totalCommands;
        public final int playerCommands;
        public final int aiCommands;
        public final int checksumBlocks;
        public final long finalReplayChecksum;
        public final boolean victory;
        public final int victoryTick;
        public final int victoryIgtMs;
        public final long fileSizeBytes;
        public final String fileSha256;

        public ExportSummary(
                File outputFile,
                int startTick,
                int endTick,
                int endIgtMs,
                int totalCommands,
                int playerCommands,
                int aiCommands,
                int checksumBlocks,
                long finalReplayChecksum,
                boolean victory,
                int victoryTick,
                int victoryIgtMs,
                long fileSizeBytes,
                String fileSha256) {
            this.outputFile = outputFile;
            this.startTick = startTick;
            this.endTick = endTick;
            this.endIgtMs = endIgtMs;
            this.totalCommands = totalCommands;
            this.playerCommands = playerCommands;
            this.aiCommands = aiCommands;
            this.checksumBlocks = checksumBlocks;
            this.finalReplayChecksum = finalReplayChecksum;
            this.victory = victory;
            this.victoryTick = victoryTick;
            this.victoryIgtMs = victoryIgtMs;
            this.fileSizeBytes = fileSizeBytes;
            this.fileSha256 = fileSha256;
        }
    }

    private final ReplayStreamBackend backend;
    private final String configuredRunsDir;
    private final String configuredLogFile;

    private volatile boolean active;
    private boolean autoFinishEnabled;
    private int targetEndTick;
    private boolean stopOnVictory;

    private File targetFile;
    private File tempFile;
    private OutputStream fileOut;
    private BufferedOutputStream bufOut;
    private DataOutputStream dataOut;
    private Object rwOutStream;

    private int startTick;
    private int resyncCount;
    private int totalCommands;
    private int playerCommands;
    private int aiCommands;
    private int checksumBlocksWritten;
    private int cmdsSinceLastChecksum;
    private boolean emittedOnCurrentTick;
    private long lastChecksum;
    private boolean victorySeen;
    private int victoryTick;
    private int victoryIgtMs;

    private ExportSummary lastSummary;
    private String lastError;

    // Pending interactive F12 movie export armed across Tick-0 Anchor rewind
    private boolean pendingMovieExportFromT0;
    private File pendingExportFile;
    private int pendingExportEndTick;
    private int pendingExportAiDifficulty;
    private boolean pendingExportStopOnVictory;

    public ReplayExporter(TasConfig config) {
        this(config, ReplayStreamBackend.LIVE);
    }

    public ReplayExporter(TasConfig config, ReplayStreamBackend backend) {
        this.backend = backend != null ? backend : ReplayStreamBackend.LIVE;
        this.configuredRunsDir = config != null ? config.getRunsDirPath() : null;
        this.configuredLogFile = config != null ? config.getLogFilePath() : null;
    }

    public boolean isExporting() {
        return active;
    }

    public synchronized int getTotalCommands() {
        return totalCommands;
    }

    public synchronized int getPlayerCommands() {
        return playerCommands;
    }

    public synchronized int getAiCommands() {
        return aiCommands;
    }

    public synchronized int getChecksumBlocksWritten() {
        return checksumBlocksWritten;
    }

    public synchronized int getTargetEndTick() {
        return targetEndTick;
    }

    public synchronized File getTargetFile() {
        return targetFile;
    }

    public synchronized ExportSummary getLastSummary() {
        return lastSummary;
    }

    public synchronized String getLastError() {
        return lastError;
    }

    public synchronized boolean isPendingMovieExportFromT0() {
        return pendingMovieExportFromT0;
    }

    /**
     * Arms an interactive movie export that will start automatically as soon as the Tick-0 Anchor
     * savestate finishes restoring at tick 0.
     */
    public synchronized void armMovieExportAfterT0Rewind(
            File outFile,
            int aiDifficulty,
            int endTick,
            boolean stopOnVictory) {
        this.pendingMovieExportFromT0 = true;
        this.pendingExportFile = outFile;
        this.pendingExportAiDifficulty = aiDifficulty;
        this.pendingExportEndTick = endTick;
        this.pendingExportStopOnVictory = stopOnVictory;
    }

    /** Clears any armed pending T0 movie export. */
    public synchronized void clearPendingMovieExport() {
        this.pendingMovieExportFromT0 = false;
        this.pendingExportFile = null;
    }

    /**
     * If an interactive T0 movie export was armed, starts it immediately at Tick 0.
     *
     * @return {@code true} if export started cleanly
     */
    public synchronized boolean startPendingMovieExportIfArmed(Object engine) {
        if (!pendingMovieExportFromT0) {
            return false;
        }
        File out = pendingExportFile;
        int diff = pendingExportAiDifficulty;
        int endTick = pendingExportEndTick;
        boolean stopVic = pendingExportStopOnVictory;
        clearPendingMovieExport();
        return startExport(engine, out, diff, endTick, stopVic, true);
    }

    /**
     * Begins streaming a native {@code .replay} file from the current simulation state (ideally tick 0).
     *
     * @param engine           live RW GameEngine
     * @param outFile          destination {@code .replay} file (or {@code null} for default {@code runs/*.replay})
     * @param aiDifficulty     effective AI difficulty to embed in {@code "gameSetup"}
     * @param endTick          optional auto-finish tick ({@code <= 0} disables fixed tick stop)
     * @param stopOnVictory    whether to auto-finish as soon as Campaign Victory triggers
     * @param autoFinish       whether {@link #onAfterSimTick} should finalize automatically at {@code endTick}/Victory
     * @return {@code true} if stream opened and tick-0 {@code "gamesave"} was written
     */
    public synchronized boolean startExport(
            Object engine,
            File outFile,
            int aiDifficulty,
            int endTick,
            boolean stopOnVictory,
            boolean autoFinish) {
        if (engine == null) {
            lastError = "engine_null";
            return false;
        }
        if (active) {
            abortExport("restarted");
        }
        lastError = null;

        File resolved = outFile != null ? outFile : buildDefaultReplayFile(MovieHeader.deriveMapName(backend.getMapPath(engine)));
        if (isInsideSteamGameDirectory(resolved)) {
            lastError = "Refused to write .replay inside read-only Steam directory: " + resolved.getAbsolutePath();
            TasLogger.error(lastError, null);
            return false;
        }

        File absTarget = resolved.getAbsoluteFile();
        File parent = absTarget.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            lastError = "Failed to create output directory: " + parent.getAbsolutePath();
            TasLogger.error(lastError, null);
            return false;
        }
        File tmp = new File(parent, absTarget.getName() + ".tmp");

        try {
            OutputStream fos = new FileOutputStream(tmp);
            BufferedOutputStream bos = new BufferedOutputStream(fos, 32768);
            DataOutputStream dos = new DataOutputStream(bos);
            Object rwStream = backend.openStream(dos);

            int effectiveDiff = aiDifficulty;
            int initialResyncs = backend.writeHeaderAndTickZeroSave(rwStream, engine, effectiveDiff);
            dos.flush();

            this.targetFile = absTarget;
            this.tempFile = tmp;
            this.fileOut = fos;
            this.bufOut = bos;
            this.dataOut = dos;
            this.rwOutStream = rwStream;
            this.startTick = backend.getTick(engine);
            this.resyncCount = initialResyncs;
            this.totalCommands = 0;
            this.playerCommands = 0;
            this.aiCommands = 0;
            this.checksumBlocksWritten = 0;
            this.cmdsSinceLastChecksum = 0;
            this.emittedOnCurrentTick = false;
            this.lastChecksum = backend.getReplayChecksum(engine);
            this.victorySeen = backend.isVictory(engine);
            this.victoryTick = victorySeen ? startTick : -1;
            this.victoryIgtMs = victorySeen ? backend.getIgtMs(engine) : -1;
            this.targetEndTick = endTick;
            this.stopOnVictory = stopOnVictory;
            this.autoFinishEnabled = autoFinish;
            this.active = true;

            TasLogger.info("ReplayExporter started: file=" + absTarget.getAbsolutePath()
                    + " startTick=" + startTick
                    + " targetEndTick=" + endTick
                    + " stopOnVictory=" + stopOnVictory
                    + " aiDiff=" + effectiveDiff);
            return true;
        } catch (Throwable t) {
            lastError = "start_failed:" + t.getMessage();
            TasLogger.error("ReplayExporter failed to start export to " + absTarget.getAbsolutePath(), t);
            closeQuietly();
            deleteQuietly(tmp);
            return false;
        }
    }

    /**
     * Hook 2 entry callback invoked right after {@code MovieManager} prepares pending commands
     * on tick {@code T} and BEFORE RW executes them.
     * Records EVERY command (both player and AI teams) as an {@code "rc"} block.
     */
    public synchronized void onBeforeCommandExecute(Object engine) {
        if (!active || engine == null) {
            return;
        }
        emittedOnCurrentTick = false;
        List<Object> pending = backend.getPendingCommands(engine);
        if (pending == null || pending.isEmpty()) {
            return;
        }
        int tick = backend.getTick(engine);
        try {
            for (int i = 0; i < pending.size(); i++) {
                Object cmd = pending.get(i);
                if (cmd == null) {
                    continue;
                }
                backend.writeCommandBlock(rwOutStream, tick, cmd);
                totalCommands++;
                cmdsSinceLastChecksum++;
                if (backend.isPlayerCommand(engine, cmd)) {
                    playerCommands++;
                } else {
                    aiCommands++;
                }
                emittedOnCurrentTick = true;
            }
        } catch (Throwable t) {
            lastError = "write_rc_failed:" + t.getMessage();
            TasLogger.error("ReplayExporter error writing 'rc' block at T" + tick, t);
            abortExport("io_error");
        }
    }

    /**
     * Hook 2 exit callback invoked immediately after RW finishes executing all commands on tick {@code T}
     * (and BEFORE the tick counter increments and units update). Emits periodic {@code "cs"} checksums
     * at the exact same tick-phase point that vanilla {@code ReplayEngine} evaluates them during playback.
     */
    public synchronized void onAfterCommandExecute(Object engine) {
        if (!active || engine == null) {
            return;
        }
        if (emittedOnCurrentTick && cmdsSinceLastChecksum >= CHECKSUM_EVERY_N_COMMANDS) {
            int tick = backend.getTick(engine);
            try {
                long cs = backend.getReplayChecksum(engine);
                backend.writeChecksumBlock(rwOutStream, tick, cs);
                checksumBlocksWritten++;
                cmdsSinceLastChecksum = 0;
                lastChecksum = cs;
            } catch (Throwable t) {
                lastError = "write_cs_failed:" + t.getMessage();
                TasLogger.error("ReplayExporter error writing 'cs' block at T" + tick, t);
                abortExport("io_error");
            }
        }
    }

    /**
     * Post-tick callback invoked immediately after a simulation tick completes (so the engine tick counter
     * has just incremented from {@code T} to {@code T+1}). Tracks Victory and auto-finalizes when
     * {@code targetEndTick} or Victory is reached.
     *
     * @return completed {@link ExportSummary} if this tick finalized the export, otherwise {@code null}
     */
    public synchronized ExportSummary onAfterSimTick(Object engine) {
        if (!active || engine == null) {
            return null;
        }
        int tick = backend.getTick(engine);
        int igtMs = backend.getIgtMs(engine);
        if (!victorySeen && backend.isVictory(engine)) {
            victorySeen = true;
            victoryTick = tick;
            victoryIgtMs = igtMs;
            TasLogger.info("ReplayExporter detected Victory at T" + tick + " (IGT=" + igtMs + "ms).");
        }
        if (autoFinishEnabled) {
            boolean hitEndTick = (targetEndTick > 0 && tick >= targetEndTick);
            boolean hitVictory = (stopOnVictory && victorySeen);
            if (hitEndTick || hitVictory) {
                return finishExport(engine);
            }
        }
        return null;
    }

    /**
     * Finalizes the active {@code .replay} stream with {@code "wait"}, a final {@code "cs"} checksum
     * at the exact ending tick (whenever {@code totalCommands > 0}), {@code "end"}, and
     * {@code "endReplayMetaData"}, then atomically renames the temp file into place.
     */
    public synchronized ExportSummary finishExport(Object engine) {
        if (!active) {
            return null;
        }
        active = false;
        int endTick = engine != null ? backend.getTick(engine) : startTick;
        int endIgtMs = engine != null ? backend.getIgtMs(engine) : 0;
        long finalCs = engine != null ? backend.getReplayChecksum(engine) : lastChecksum;
        if (!victorySeen && engine != null && backend.isVictory(engine)) {
            victorySeen = true;
            victoryTick = endTick;
            victoryIgtMs = endIgtMs;
        }

        File out = targetFile;
        File tmp = tempFile;
        try {
            backend.writeWaitBlock(rwOutStream, endTick);
            // Note: vanilla ReplayEngine skips "wait" when issued command count == 0,
            // so emit the terminal tick-aligned "cs" block only when >= 1 command was written.
            if (totalCommands > 0) {
                backend.writeChecksumBlock(rwOutStream, endTick, finalCs);
                checksumBlocksWritten++;
                lastChecksum = finalCs;
            }
            backend.writeEndAndMetaData(rwOutStream, endTick, endIgtMs, totalCommands, resyncCount);
            dataOut.flush();
            bufOut.flush();
            fileOut.flush();
            closeQuietly();

            if (out.exists() && !out.delete()) {
                // On Windows renameTo fails if destination exists; delete first.
                TasLogger.warn("Could not delete existing replay before replace: " + out.getAbsolutePath());
            }
            if (!tmp.renameTo(out)) {
                throw new IOException("Failed to rename " + tmp.getAbsolutePath() + " -> " + out.getAbsolutePath());
            }

            long size = out.length();
            String sha = sha256File(out);
            ExportSummary summary = new ExportSummary(
                    out,
                    startTick,
                    endTick,
                    endIgtMs,
                    totalCommands,
                    playerCommands,
                    aiCommands,
                    checksumBlocksWritten,
                    finalCs,
                    victorySeen,
                    victoryTick,
                    victoryIgtMs,
                    size,
                    sha);
            lastSummary = summary;
            TasLogger.info("ReplayExporter finished: file=" + out.getAbsolutePath()
                    + " ticks=" + startTick + "->" + endTick
                    + " igtMs=" + endIgtMs
                    + " cmds=" + totalCommands + " (player=" + playerCommands + ", ai=" + aiCommands + ")"
                    + " csBlocks=" + checksumBlocksWritten
                    + " finalCs=" + finalCs
                    + " victory=" + victorySeen
                    + " bytes=" + size
                    + " sha256=" + sha);
            return summary;
        } catch (Throwable t) {
            lastError = "finish_failed:" + t.getMessage();
            TasLogger.error("ReplayExporter failed to finalize " + (out != null ? out.getAbsolutePath() : "null"), t);
            closeQuietly();
            deleteQuietly(tmp);
            return null;
        }
    }

    /** Aborts any active export and deletes its partial temp file. */
    public synchronized void abortExport(String reason) {
        if (!active && tempFile == null) {
            return;
        }
        active = false;
        File tmp = tempFile;
        closeQuietly();
        deleteQuietly(tmp);
        TasLogger.warn("ReplayExporter aborted (" + reason + ").");
    }

    /** Builds a safe default {@code runs/<map>_<timestamp>.replay} path outside the Steam directory. */
    public File buildDefaultReplayFile(String mapName) {
        File dir = resolveSafeRunsDir();
        String safeMap = (mapName != null ? mapName : "match").replaceAll("[^A-Za-z0-9._-]", "_");
        if (safeMap.isEmpty()) {
            safeMap = "match";
        }
        SimpleDateFormat fmt = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT);
        fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
        return new File(dir, safeMap + "_" + fmt.format(new Date()) + ".replay");
    }

    /** Derives a sibling {@code .replay} path next to a given {@code .rwtas} file (falling back to safe {@code runs/}). */
    public File deriveReplayFileForMovie(File movieFile, String mapName) {
        if (movieFile != null) {
            File abs = movieFile.getAbsoluteFile();
            String name = abs.getName();
            String base = name.endsWith(".rwtas") ? name.substring(0, name.length() - 6) : name;
            File candidate = new File(abs.getParentFile(), base + ".replay");
            if (!isInsideSteamGameDirectory(candidate)) {
                return candidate;
            }
        }
        return buildDefaultReplayFile(mapName);
    }

    private File resolveSafeRunsDir() {
        if (configuredRunsDir != null && !configuredRunsDir.isEmpty()) {
            File f = new File(configuredRunsDir);
            if (!isInsideSteamGameDirectory(f)) {
                return f;
            }
        }
        if (configuredLogFile != null && !configuredLogFile.isEmpty()) {
            File logParent = new File(configuredLogFile).getAbsoluteFile().getParentFile();
            if (logParent != null) {
                File repoRoot = logParent.getParentFile();
                File candidate = new File(repoRoot != null ? repoRoot : logParent, "runs");
                if (!isInsideSteamGameDirectory(candidate)) {
                    return candidate;
                }
            }
        }
        File cwd = new File(".").getAbsoluteFile();
        if (isInsideSteamGameDirectory(cwd)) {
            return new File(System.getProperty("user.home"), "rw-tas-runs");
        }
        return new File(cwd, "runs");
    }

    /** Returns {@code true} if {@code file} resolves inside a Steam Rusted Warfare installation directory. */
    public static boolean isInsideSteamGameDirectory(File file) {
        if (file == null) {
            return false;
        }
        String norm;
        try {
            norm = file.getCanonicalPath().replace('\\', '/').toLowerCase(Locale.ROOT);
        } catch (IOException e) {
            norm = file.getAbsolutePath().replace('\\', '/').toLowerCase(Locale.ROOT);
        }
        return norm.contains("/steamapps/common/rusted warfare/")
                || norm.endsWith("/steamapps/common/rusted warfare");
    }

    private void closeQuietly() {
        if (dataOut != null) {
            try {
                dataOut.close();
            } catch (Throwable ignored) {
            }
        } else if (bufOut != null) {
            try {
                bufOut.close();
            } catch (Throwable ignored) {
            }
        } else if (fileOut != null) {
            try {
                fileOut.close();
            } catch (Throwable ignored) {
            }
        }
        dataOut = null;
        bufOut = null;
        fileOut = null;
        rwOutStream = null;
        tempFile = null;
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.exists() && !file.delete()) {
            TasLogger.warn("Failed to delete temporary replay file: " + file.getAbsolutePath());
        }
    }

    private static String sha256File(File file) throws IOException {
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] all = new byte[(int) file.length()];
            int offset = 0;
            while (offset < all.length) {
                int r = in.read(all, offset, all.length - offset);
                if (r < 0) {
                    break;
                }
                offset += r;
            }
            if (offset == all.length) {
                return StateHasher.sha256Hex(all);
            }
            byte[] exact = new byte[offset];
            System.arraycopy(all, 0, exact, 0, offset);
            return StateHasher.sha256Hex(exact);
        }
    }
}
