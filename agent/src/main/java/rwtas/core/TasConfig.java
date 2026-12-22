package rwtas.core;

import rwtas.ipc.TasIpcServer;
import rwtas.movie.MovieMode;
import rwtas.savestate.GreenzoneBuffer;

/**
 * Immutable startup configuration loaded from JVM system properties ({@code -Drwtas.*})
 * or {@code -javaagent:rw-tas-agent.jar=key=value,...} arguments.
 */
public final class TasConfig {

    private final boolean enabled;
    private final boolean startPaused;
    private final boolean suppressAutosave;
    private final boolean suppressSettingsSave;
    private final boolean forceWindowed;
    private final boolean autoDismissBriefing;
    private final float fixedTickDt;
    private final int maxTurboTicksPerFrame;
    private final long turboFrameBudgetNanos;
    private final Integer fixedSeed;
    private final Integer aiDifficulty;
    private final String autoLoadMap;
    private final String logFilePath;
    private final String runsDirPath;
    private final MovieMode startupMovieMode;
    private final String movieFilePath;
    private final boolean pauseAtMovieEnd;
    private final boolean autoRemapShiftedUnits;
    private final String exportReplayPath;
    private final int exportEndTick;
    private final String verifyMode;
    private final int verifySaveTick;
    private final int verifyTargetTicks;
    private final int verifyCheckpointInterval;
    private final String verifyOutputPath;
    private final boolean verifyExitOnComplete;
    private final int greenzoneIntervalTicks;
    private final int greenzoneMaxSnapshots;
    private final long greenzoneMaxMemoryBytes;
    private final int ipcPort;
    private final String hotkeysFilePath;
    private final String hotkeyPreset;
    private final boolean trailBufferEnabled;
    private final int trailSampleIntervalTicks;

    private TasConfig(
            boolean enabled,
            boolean startPaused,
            boolean suppressAutosave,
            boolean suppressSettingsSave,
            boolean forceWindowed,
            boolean autoDismissBriefing,
            float fixedTickDt,
            int maxTurboTicksPerFrame,
            long turboFrameBudgetNanos,
            Integer fixedSeed,
            Integer aiDifficulty,
            String autoLoadMap,
            String logFilePath,
            String runsDirPath,
            MovieMode startupMovieMode,
            String movieFilePath,
            boolean pauseAtMovieEnd,
            boolean autoRemapShiftedUnits,
            String exportReplayPath,
            int exportEndTick,
            String verifyMode,
            int verifySaveTick,
            int verifyTargetTicks,
            int verifyCheckpointInterval,
            String verifyOutputPath,
            boolean verifyExitOnComplete,
            int greenzoneIntervalTicks,
            int greenzoneMaxSnapshots,
            long greenzoneMaxMemoryBytes,
            int ipcPort,
            String hotkeysFilePath,
            String hotkeyPreset,
            boolean trailBufferEnabled,
            int trailSampleIntervalTicks) {
        this.enabled = enabled;
        this.startPaused = startPaused;
        this.suppressAutosave = suppressAutosave;
        this.suppressSettingsSave = suppressSettingsSave;
        this.forceWindowed = forceWindowed;
        this.autoDismissBriefing = autoDismissBriefing;
        this.fixedTickDt = fixedTickDt;
        this.maxTurboTicksPerFrame = maxTurboTicksPerFrame;
        this.turboFrameBudgetNanos = turboFrameBudgetNanos;
        this.fixedSeed = fixedSeed;
        this.aiDifficulty = aiDifficulty;
        this.autoLoadMap = autoLoadMap;
        this.logFilePath = logFilePath;
        this.runsDirPath = runsDirPath;
        this.startupMovieMode = startupMovieMode != null ? startupMovieMode : MovieMode.OFF;
        this.movieFilePath = movieFilePath;
        this.pauseAtMovieEnd = pauseAtMovieEnd;
        this.autoRemapShiftedUnits = autoRemapShiftedUnits;
        this.exportReplayPath = exportReplayPath;
        this.exportEndTick = exportEndTick;
        this.verifyMode = verifyMode;
        this.verifySaveTick = verifySaveTick;
        this.verifyTargetTicks = verifyTargetTicks;
        this.verifyCheckpointInterval = verifyCheckpointInterval;
        this.verifyOutputPath = verifyOutputPath;
        this.verifyExitOnComplete = verifyExitOnComplete;
        this.greenzoneIntervalTicks = greenzoneIntervalTicks;
        this.greenzoneMaxSnapshots = greenzoneMaxSnapshots;
        this.greenzoneMaxMemoryBytes = greenzoneMaxMemoryBytes;
        this.ipcPort = ipcPort;
        this.hotkeysFilePath = hotkeysFilePath;
        this.hotkeyPreset = hotkeyPreset;
        this.trailBufferEnabled = trailBufferEnabled;
        this.trailSampleIntervalTicks = trailSampleIntervalTicks;
    }

    public static TasConfig load(String agentArgs) {
        java.util.Map<String, String> args = parseAgentArgs(agentArgs);
        boolean enabled = parseBool(getPropOrArg("rwtas.enabled", "enabled", args), true);
        boolean startPaused = parseBool(getPropOrArg("rwtas.startPaused", "startPaused", args), false);
        boolean suppressAutosave = parseBool(getPropOrArg("rwtas.suppressAutosave", "suppressAutosave", args), true);
        boolean autoDismissBriefing = parseBool(getPropOrArg("rwtas.autoDismissBriefing", "autoDismissBriefing", args), false);
        float fixedTickDt = parseFloat(getPropOrArg("rwtas.fixedDt", "fixedDt", args), 1.0f);
        int maxTurboTicks = parseInt(getPropOrArg("rwtas.maxTurboTicks", "maxTurboTicks", args), 32);
        long turboBudgetMs = parseInt(getPropOrArg("rwtas.turboBudgetMs", "turboBudgetMs", args), 12);
        Integer fixedSeed = parseNullableInt(getPropOrArg("rwtas.fixedSeed", "fixedSeed", args));
        Integer aiDifficulty = parseNullableInt(getPropOrArg("rwtas.aiDifficulty", "aiDifficulty", args));
        String autoLoadMap = getPropOrArg("rwtas.autoLoadMap", "autoLoadMap", args);
        String logFile = getPropOrArg("rwtas.logFile", "logFile", args);
        String runsDir = getPropOrArg("rwtas.runsDir", "runsDir", args);
        MovieMode movieMode = MovieMode.parseOrDefault(
                getPropOrArg("rwtas.movieMode", "movieMode", args),
                MovieMode.OFF);
        String movieFile = getPropOrArg("rwtas.movieFile", "movieFile", args);
        boolean pauseAtMovieEnd = parseBool(getPropOrArg("rwtas.pauseAtMovieEnd", "pauseAtMovieEnd", args), true);
        boolean autoRemapUnits = parseBool(getPropOrArg("rwtas.autoRemapUnits", "autoRemapUnits", args), false);
        String exportReplayPath = getPropOrArg("rwtas.exportReplay", "exportReplay", args);
        int exportEndTick = parseInt(getPropOrArg("rwtas.exportEndTick", "exportEndTick", args), 0);

        String verifyMode = getPropOrArg("rwtas.verifyMode", "verifyMode", args);
        boolean defaultSuppressSettingsSave = verifyMode != null && !verifyMode.trim().isEmpty();
        boolean suppressSettingsSave = parseBool(
                getPropOrArg("rwtas.suppressSettingsSave", "suppressSettingsSave", args),
                defaultSuppressSettingsSave);
        boolean forceWindowed = parseBool(
                getPropOrArg("rwtas.forceWindowed", "forceWindowed", args),
                defaultSuppressSettingsSave);
        String vmLower = verifyMode != null ? verifyMode.trim().toLowerCase(java.util.Locale.ROOT) : "";
        boolean isLongVerify = "savestate".equals(vmLower)
                || vmLower.startsWith("movie_")
                || vmLower.startsWith("replay_");
        int verifySaveTick = parseInt(getPropOrArg("rwtas.verifySaveTick", "verifySaveTick", args), 600);
        int defaultVerifyTicks = isLongVerify ? 1200 : 300;
        int verifyTicks = parseInt(getPropOrArg("rwtas.verifyTicks", "verifyTicks", args), defaultVerifyTicks);
        int verifyCheckpointInterval = parseInt(
                getPropOrArg("rwtas.verifyCheckpointInterval", "verifyCheckpointInterval", args), 600);
        String verifyOut = getPropOrArg("rwtas.verifyOutput", "verifyOutput", args);
        boolean verifyExit = parseBool(getPropOrArg("rwtas.verifyExit", "verifyExit", args), false);

        boolean is32Bit = GreenzoneBuffer.is32BitJvm();
        int gzInterval = parseInt(getPropOrArg("rwtas.greenzoneInterval", "greenzoneInterval", args), GreenzoneBuffer.DEFAULT_INTERVAL_TICKS);
        int gzMaxSlots = parseInt(
                getPropOrArg("rwtas.greenzoneMaxSlots", "greenzoneMaxSlots", args),
                GreenzoneBuffer.defaultMaxSnapshots(is32Bit));
        long defaultMaxMb = GreenzoneBuffer.defaultMaxMemoryBytes(is32Bit) / (1024L * 1024L);
        int gzMaxMb = parseInt(getPropOrArg("rwtas.greenzoneMaxMb", "greenzoneMaxMb", args), (int) defaultMaxMb);
        int defaultIpcPort = defaultSuppressSettingsSave ? 0 : TasIpcServer.DEFAULT_PORT;
        int ipcPort = parseInt(getPropOrArg("rwtas.ipcPort", "ipcPort", args), defaultIpcPort);
        String hotkeysFile = getPropOrArg("rwtas.hotkeysFile", "hotkeysFile", args);
        String hotkeyPreset = getPropOrArg("rwtas.hotkeyPreset", "hotkeyPreset", args);
        int trailInterval = parseInt(
                getPropOrArg("rwtas.trailSampleInterval", "trailSampleInterval", args),
                UnitTrailBuffer.DEFAULT_SAMPLE_INTERVAL_TICKS);
        boolean trailEnabled = !defaultSuppressSettingsSave && trailInterval > 0;

        return new TasConfig(
                enabled,
                startPaused,
                suppressAutosave,
                suppressSettingsSave,
                forceWindowed,
                autoDismissBriefing,
                fixedTickDt,
                Math.max(1, maxTurboTicks),
                Math.max(1L, turboBudgetMs) * 1_000_000L,
                fixedSeed,
                aiDifficulty,
                autoLoadMap,
                logFile,
                runsDir,
                movieMode,
                movieFile,
                pauseAtMovieEnd,
                autoRemapUnits,
                exportReplayPath,
                Math.max(0, exportEndTick),
                verifyMode,
                Math.max(1, verifySaveTick),
                Math.max(1, verifyTicks),
                Math.max(1, verifyCheckpointInterval),
                verifyOut,
                verifyExit,
                Math.max(0, gzInterval),
                Math.max(1, gzMaxSlots),
                Math.max(1L, (long) gzMaxMb) * 1024L * 1024L,
                Math.max(0, ipcPort),
                hotkeysFile,
                hotkeyPreset,
                trailEnabled,
                Math.max(0, trailInterval));
    }

    private static java.util.Map<String, String> parseAgentArgs(String agentArgs) {
        java.util.Map<String, String> map = new java.util.HashMap<String, String>();
        if (agentArgs == null || agentArgs.trim().isEmpty()) {
            return map;
        }
        String[] parts = agentArgs.split(",");
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i].trim();
            int eq = p.indexOf('=');
            if (eq > 0 && eq < p.length() - 1) {
                map.put(p.substring(0, eq).trim(), p.substring(eq + 1).trim());
            }
        }
        return map;
    }

    private static String getPropOrArg(String sysProp, String argKey, java.util.Map<String, String> args) {
        String v = System.getProperty(sysProp);
        if (v != null && !v.trim().isEmpty()) {
            return v.trim();
        }
        return args.get(argKey);
    }

    private static boolean parseBool(String value, boolean defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        return "true".equalsIgnoreCase(value) || "1".equals(value) || "yes".equalsIgnoreCase(value);
    }

    private static int parseInt(String value, int defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    private static Integer parseNullableInt(String value) {
        if (value == null) {
            return null;
        }
        try {
            return Integer.valueOf(Integer.parseInt(value));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static float parseFloat(String value, float defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        try {
            float parsed = Float.parseFloat(value);
            return parsed > 0.0f ? parsed : defaultValue;
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    public boolean isStartPaused() {
        return startPaused;
    }

    public boolean isSuppressAutosave() {
        return suppressAutosave;
    }

    public boolean isSuppressSettingsSave() {
        return suppressSettingsSave;
    }

    public boolean isForceWindowed() {
        return forceWindowed;
    }

    public boolean isAutoDismissBriefing() {
        return autoDismissBriefing;
    }

    public float getFixedTickDt() {
        return fixedTickDt;
    }

    public int getMaxTurboTicksPerFrame() {
        return maxTurboTicksPerFrame;
    }

    public long getTurboFrameBudgetNanos() {
        return turboFrameBudgetNanos;
    }

    public Integer getFixedSeed() {
        return fixedSeed;
    }

    public Integer getAiDifficulty() {
        return aiDifficulty;
    }

    public String getAutoLoadMap() {
        return autoLoadMap;
    }

    public String getLogFilePath() {
        return logFilePath;
    }

    public String getRunsDirPath() {
        return runsDirPath;
    }

    public MovieMode getStartupMovieMode() {
        return startupMovieMode;
    }

    public String getMovieFilePath() {
        return movieFilePath;
    }

    public boolean isPauseAtMovieEnd() {
        return pauseAtMovieEnd;
    }

    public boolean isAutoRemapShiftedUnits() {
        return autoRemapShiftedUnits;
    }

    public String getExportReplayPath() {
        return exportReplayPath;
    }

    public int getExportEndTick() {
        return exportEndTick;
    }

    public String getVerifyMode() {
        return verifyMode;
    }

    public int getVerifySaveTick() {
        return verifySaveTick;
    }

    public int getVerifyTargetTicks() {
        return verifyTargetTicks;
    }

    public int getVerifyCheckpointInterval() {
        return verifyCheckpointInterval;
    }

    public String getVerifyOutputPath() {
        return verifyOutputPath;
    }

    public boolean isVerifyExitOnComplete() {
        return verifyExitOnComplete;
    }

    public int getGreenzoneIntervalTicks() {
        return greenzoneIntervalTicks;
    }

    public int getGreenzoneMaxSnapshots() {
        return greenzoneMaxSnapshots;
    }

    public long getGreenzoneMaxMemoryBytes() {
        return greenzoneMaxMemoryBytes;
    }

    public int getIpcPort() {
        return ipcPort;
    }

    public String getHotkeysFilePath() {
        return hotkeysFilePath;
    }

    public String getHotkeyPreset() {
        return hotkeyPreset;
    }

    public boolean isTrailBufferEnabled() {
        return trailBufferEnabled;
    }

    public int getTrailSampleIntervalTicks() {
        return trailSampleIntervalTicks;
    }
}
