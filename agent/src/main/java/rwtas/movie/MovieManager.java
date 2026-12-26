package rwtas.movie;

import rwtas.bridge.EngineBridge;
import rwtas.core.TasConfig;
import rwtas.core.TasLogger;
import rwtas.core.TasRuntime;
import rwtas.core.TickController;
import rwtas.determinism.TasRng;

import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Coordinates Phase 3 command recording, tick-exact {@code .rwtas} playback,
 * {@code RECORD} / {@code PLAYBACK} / {@code READ_WRITE} branching, rerecord tracking,
 * order staging control while paused, and symbolic unit metadata tracking.
 */
public final class MovieManager {

    /** Abstraction over RW engine reflection calls so MovieManager can be thoroughly unit-tested offline. */
    public interface EngineAccessor {
        int getTick(Object engine);
        int getGlobalSeed(Object engine);
        void setGlobalSeed(Object engine, int seed);
        String getMapPath(Object engine);
        String computeMapHash(Object engine);
        String getGameModeName(Object engine);
        String getRwVersion(Object engine);
        int getAiDifficulty(Object engine);
        void syncAiDifficulty(Object engine, int difficulty);
        int getPlayerTeamId(Object engine);
        List<MovieHeader.ModEntry> getEnabledMods(Object engine);
        List<Object> getPendingCommandList(Object engine);
        boolean isPlayerCommand(Object engine, Object rwCommand);
        TasCommand captureCommand(Object engine, Object rwCommand, int tick, int seq, UnitTracker tracker);
        Object buildEngineCommand(Object engine, TasCommand cmd);
        List<UnitTracker.LiveUnitInfo> listLiveUnits(Object engine);

        /**
         * Fast O(1) live unit count used to skip full reflective {@link #listLiveUnits} scans on
         * unchanged ticks; defaults to {@code listLiveUnits(engine).size()} for existing test doubles.
         */
        default int getLiveUnitCount(Object engine) {
            List<UnitTracker.LiveUnitInfo> units = listLiveUnits(engine);
            return units != null ? units.size() : 0;
        }

        EngineAccessor LIVE = new EngineAccessor() {
            @Override
            public int getTick(Object engine) {
                return EngineBridge.getTick(engine);
            }

            @Override
            public int getGlobalSeed(Object engine) {
                return EngineBridge.getGlobalSeed(engine);
            }

            @Override
            public void setGlobalSeed(Object engine, int seed) {
                EngineBridge.setGlobalSeed(engine, seed);
            }

            @Override
            public String getMapPath(Object engine) {
                return EngineBridge.getMapPath(engine);
            }

            @Override
            public String computeMapHash(Object engine) {
                return EngineBridge.computeMapResourceSha256(engine);
            }

            @Override
            public String getGameModeName(Object engine) {
                return EngineBridge.getGameModeName(engine);
            }

            @Override
            public String getRwVersion(Object engine) {
                return EngineBridge.getRwVersionString(engine);
            }

            @Override
            public int getAiDifficulty(Object engine) {
                return EngineBridge.getSettingsAiDifficulty(engine);
            }

            @Override
            public void syncAiDifficulty(Object engine, int difficulty) {
                EngineBridge.syncUnlockedAiDifficulty(engine, difficulty);
            }

            @Override
            public int getPlayerTeamId(Object engine) {
                return EngineBridge.getPlayerTeamId(engine);
            }

            @Override
            public List<MovieHeader.ModEntry> getEnabledMods(Object engine) {
                return EngineBridge.getEnabledMods(engine);
            }

            @Override
            public List<Object> getPendingCommandList(Object engine) {
                return EngineBridge.getPendingCommandList(engine);
            }

            @Override
            public boolean isPlayerCommand(Object engine, Object rwCommand) {
                return EngineBridge.isPlayerCommand(engine, rwCommand);
            }

            @Override
            public TasCommand captureCommand(Object engine, Object rwCommand, int tick, int seq, UnitTracker tracker) {
                return EngineBridge.captureEngineCommand(rwCommand, tick, seq, tracker);
            }

            @Override
            public Object buildEngineCommand(Object engine, TasCommand cmd) {
                return EngineBridge.buildEngineCommand(engine, cmd);
            }

            @Override
            public List<UnitTracker.LiveUnitInfo> listLiveUnits(Object engine) {
                return EngineBridge.listLiveUnits(engine);
            }

            @Override
            public int getLiveUnitCount(Object engine) {
                return EngineBridge.getLiveUnitCount(engine);
            }
        };
    }

    private final EngineAccessor accessor;
    private final UnitTracker unitTracker = new UnitTracker();
    private final String configuredRunsDir;
    private final String configuredLogFile;

    private MovieMode mode = MovieMode.OFF;
    private TasMovie activeMovie;
    private File movieFile;
    private boolean startupModeApplied;
    private String lastLoadedMapPath;
    private boolean pauseAtMovieEnd;
    private boolean autoRemapShiftedUnits;
    private boolean movieEndNotified;

    private int commandsRecorded;
    private int commandsPlayed;
    private int blockedPlayerCommands;
    private int unitShiftWarnings;
    private int lintOverrideTick = -1;
    private List<TasCommand> lintOverrideCommands;
    private int lastScannedTick = -1;
    private int lastObservedLiveUnitCount = -1;

    public MovieManager(TasConfig config) {
        this(config, EngineAccessor.LIVE);
    }

    public MovieManager(TasConfig config, EngineAccessor accessor) {
        this.accessor = accessor != null ? accessor : EngineAccessor.LIVE;
        this.configuredRunsDir = config != null ? config.getRunsDirPath() : null;
        this.configuredLogFile = config != null ? config.getLogFilePath() : null;
        this.pauseAtMovieEnd = config == null || config.isPauseAtMovieEnd();
        this.autoRemapShiftedUnits = config != null && config.isAutoRemapShiftedUnits();
        if (config != null && config.getMovieFilePath() != null && !config.getMovieFilePath().isEmpty()) {
            this.movieFile = new File(config.getMovieFilePath());
        }
    }

    public synchronized MovieMode getMode() {
        return mode;
    }

    public synchronized TasMovie getActiveMovie() {
        return activeMovie;
    }

    public synchronized File getMovieFile() {
        return movieFile;
    }

    public synchronized void setMovieFile(File file) {
        this.movieFile = file;
    }

    public UnitTracker getUnitTracker() {
        return unitTracker;
    }

    public synchronized int getCommandsRecorded() {
        return commandsRecorded;
    }

    public synchronized int getCommandsPlayed() {
        return commandsPlayed;
    }

    public synchronized int getBlockedPlayerCommands() {
        return blockedPlayerCommands;
    }

    public synchronized int getUnitShiftWarnings() {
        return unitShiftWarnings;
    }

    public synchronized int getRerecordCount() {
        return activeMovie != null ? activeMovie.getHeader().getRerecordCount() : 0;
    }

    public synchronized int getMovieCommandCount() {
        return activeMovie != null ? activeMovie.getTotalCommandCount() : 0;
    }

    public synchronized long getMovieRevision() {
        return activeMovie != null ? activeMovie.getRevision() : 0L;
    }

    public synchronized void setLintTickOverrides(int tick, List<TasCommand> commands) {
        this.lintOverrideTick = tick;
        this.lintOverrideCommands = commands != null ? new ArrayList<TasCommand>(commands) : null;
    }

    public synchronized void clearLintTickOverrides() {
        this.lintOverrideTick = -1;
        this.lintOverrideCommands = null;
    }

    public synchronized boolean isActive() {
        return mode != MovieMode.OFF && activeMovie != null;
    }

    /**
     * Initializes unit tracking and movie state when a singleplayer level finishes loading.
     *
     * <p>On the first eligible level load after JVM startup, honors {@code cfg.getStartupMovieMode()}.
     * On subsequent same-JVM level restarts of the same map, preserves an active {@code PLAYBACK}
     * or {@code READ_WRITE} movie (re-arming its seed and AI difficulty from tick 0) instead of
     * clobbering it back to startup {@code RECORD} mode.</p>
     */
    public synchronized void onLevelLoaded(Object engine, TasConfig cfg, TasRng rng) {
        unitTracker.reset();
        lastScannedTick = -1;
        lastObservedLiveUnitCount = -1;
        List<UnitTracker.LiveUnitInfo> initialUnits = engine != null ? accessor.listLiveUnits(engine) : null;
        List<UnitMetadata> discovered = unitTracker.scan(initialUnits, 0);
        if (initialUnits != null) {
            lastObservedLiveUnitCount = initialUnits.size();
        }

        commandsRecorded = 0;
        commandsPlayed = 0;
        blockedPlayerCommands = 0;
        unitShiftWarnings = 0;
        movieEndNotified = false;
        clearLintTickOverrides();

        String currentMap = engine != null ? accessor.getMapPath(engine) : "";

        if (!startupModeApplied) {
            startupModeApplied = true;
            lastLoadedMapPath = currentMap;

            MovieMode startupMode = cfg != null ? cfg.getStartupMovieMode() : MovieMode.OFF;
            String cfgPath = cfg != null ? cfg.getMovieFilePath() : null;
            if (cfgPath != null && !cfgPath.isEmpty()) {
                movieFile = new File(cfgPath);
            }

            if (startupMode == MovieMode.PLAYBACK || startupMode == MovieMode.READ_WRITE) {
                if (movieFile != null && movieFile.isFile()) {
                    try {
                        TasMovie loaded = RwtasCodec.readFile(movieFile);
                        armLoadedMovie(engine, rng, loaded, startupMode);
                        return;
                    } catch (IOException e) {
                        TasLogger.error("Failed to load startup .rwtas movie from " + movieFile.getAbsolutePath(), e);
                    }
                } else {
                    TasLogger.warn("Startup movieMode=" + startupMode + " requested but movieFile not found: " + movieFile);
                }
                mode = MovieMode.OFF;
                activeMovie = null;
                return;
            }

            if (startupMode == MovieMode.RECORD) {
                startNewRecording(engine, cfg, discovered);
                return;
            }

            mode = MovieMode.OFF;
            activeMovie = null;
            return;
        }

        // Subsequent same-JVM level load (e.g. in-game Restart or Main Menu -> relaunch map).
        boolean sameAsLastMap = sameMapPath(currentMap, lastLoadedMapPath);
        lastLoadedMapPath = currentMap;

        if (activeMovie != null
                && (mode == MovieMode.PLAYBACK || mode == MovieMode.READ_WRITE)
                && sameMapPath(currentMap, activeMovie.getHeader().getMapPath())) {
            armLoadedMovie(engine, rng, activeMovie, mode);
            TasLogger.info("Same-session level reload preserved " + mode + " movie from T0 (seed="
                    + activeMovie.getHeader().getInitialSeed() + ", cmds=" + activeMovie.getTotalCommandCount() + ").");
            return;
        }

        if (mode == MovieMode.RECORD && sameAsLastMap) {
            startNewRecording(engine, cfg, discovered);
            return;
        }

        if (!sameAsLastMap) {
            mode = MovieMode.OFF;
            activeMovie = null;
        }
    }

    /** Arms an already-loaded {@link TasMovie} in {@code PLAYBACK} or {@code READ_WRITE} mode and applies its seed &amp; AI difficulty. */
    public synchronized void armLoadedMovie(Object engine, TasRng rng, TasMovie movie, MovieMode targetMode) {
        if (movie == null) {
            return;
        }
        this.activeMovie = movie;
        this.mode = (targetMode == MovieMode.READ_WRITE) ? MovieMode.READ_WRITE : MovieMode.PLAYBACK;
        this.movieEndNotified = false;
        this.commandsPlayed = 0;
        this.blockedPlayerCommands = 0;
        this.unitShiftWarnings = 0;

        MovieHeader hdr = movie.getHeader();
        int seed = hdr.getInitialSeed();
        if (engine != null) {
            String currentMap = accessor.getMapPath(engine);
            String movieMap = hdr.getMapPath();
            if (currentMap != null && !currentMap.isEmpty() && !movieMap.isEmpty() && !currentMap.equals(movieMap)) {
                TasLogger.warn("Movie map mismatch! loaded='" + currentMap + "' movie='" + movieMap + "'");
            }
            String liveHash = accessor.computeMapHash(engine);
            String movieHash = hdr.getMapHash();
            if (liveHash != null && !liveHash.isEmpty() && movieHash != null && !movieHash.isEmpty() && !liveHash.equals(movieHash)) {
                TasLogger.warn("Movie mapHash mismatch! loaded=" + liveHash + " movie=" + movieHash);
            }
            List<MovieHeader.ModEntry> liveMods = accessor.getEnabledMods(engine);
            if (liveMods != null && !liveMods.equals(hdr.getMods())) {
                TasLogger.warn("Movie enabled mods differ from live session (live=" + liveMods.size()
                        + ", movie=" + hdr.getMods().size() + ").");
            }
            accessor.setGlobalSeed(engine, seed);
            accessor.syncAiDifficulty(engine, hdr.getAiDifficulty());
        }
        if (rng != null) {
            rng.seed(seed);
        }
        TasLogger.info("Movie armed (" + mode + "): map=" + hdr.getMapPath()
                + " seed=" + seed
                + " aiDiff=" + hdr.getAiDifficulty()
                + " cmds=" + movie.getTotalCommandCount()
                + " totalTicks=" + hdr.getTotalTicks()
                + " rerecords=" + hdr.getRerecordCount());
    }

    /** Starts a fresh {@code RECORD} movie capturing the current level's header & initial unit metadata. */
    public synchronized TasMovie startNewRecording(Object engine, TasConfig cfg) {
        List<UnitMetadata> discovered = unitTracker.getAllKnownUnits();
        if (discovered.isEmpty() && engine != null) {
            List<UnitTracker.LiveUnitInfo> liveUnits = accessor.listLiveUnits(engine);
            discovered = unitTracker.scan(liveUnits, accessor.getTick(engine));
            lastObservedLiveUnitCount = liveUnits != null ? liveUnits.size() : -1;
        }
        lastScannedTick = -1;
        return startNewRecording(engine, cfg, discovered);
    }

    private TasMovie startNewRecording(Object engine, TasConfig cfg, List<UnitMetadata> initialUnits) {
        String mapPath = engine != null ? accessor.getMapPath(engine) : "";
        String mapHash = engine != null ? accessor.computeMapHash(engine) : "";
        String gameMode = engine != null ? accessor.getGameModeName(engine) : "campaign";
        String rwVer = engine != null ? accessor.getRwVersion(engine) : "1.15";
        int seed = engine != null ? accessor.getGlobalSeed(engine) : 0;
        float fixedDt = cfg != null ? cfg.getFixedTickDt() : 1.0f;
        int aiDiff = engine != null ? accessor.getAiDifficulty(engine) : 0;
        List<MovieHeader.ModEntry> mods = engine != null ? accessor.getEnabledMods(engine) : null;

        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT);
        fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
        String createdUtc = fmt.format(new Date());

        MovieHeader header = new MovieHeader(
                MovieHeader.CURRENT_FORMAT_VERSION,
                rwVer,
                MovieHeader.RW_115_GAME_CODE,
                MovieHeader.RW_115_SAVE_VERSION,
                mapPath,
                MovieHeader.deriveMapName(mapPath),
                mapHash,
                mods,
                gameMode,
                seed,
                fixedDt,
                aiDiff,
                0,
                engine != null ? accessor.getTick(engine) : 0,
                "",
                "",
                createdUtc);

        int playerTeamId = engine != null ? accessor.getPlayerTeamId(engine) : 0;
        TasMovie movie = new TasMovie(header);
        if (initialUnits != null) {
            for (int i = 0; i < initialUnits.size(); i++) {
                UnitMetadata u = initialUnits.get(i);
                if (u != null && u.teamId == playerTeamId) {
                    movie.registerUnit(u);
                }
            }
        }
        this.activeMovie = movie;
        this.mode = MovieMode.RECORD;
        this.commandsRecorded = 0;
        this.commandsPlayed = 0;
        this.blockedPlayerCommands = 0;
        this.unitShiftWarnings = 0;
        this.movieEndNotified = false;
        this.lastScannedTick = -1;
        TasLogger.info("Started .rwtas recording: map=" + mapPath + " seed=" + seed + " aiDiff=" + aiDiff);
        return movie;
    }

    /**
     * Hook 2 callback invoked at entry of RW's singleplayer {@code CommandController} dispatch
     * on the exact current simulation tick, right before RW executes pending commands.
     *
     * @return number of manual player commands blocked on this tick (only non-zero in {@code PLAYBACK})
     */
    public synchronized int onBeforeCommandDispatch(Object engine, TickController clock) {
        if (engine == null || mode == MovieMode.OFF || activeMovie == null) {
            return 0;
        }
        List<Object> pending = accessor.getPendingCommandList(engine);
        if (pending == null) {
            return 0;
        }
        int tick = accessor.getTick(engine);

        List<Object> aiCommands = new ArrayList<Object>();
        List<Object> playerCommands = new ArrayList<Object>();
        for (int i = 0; i < pending.size(); i++) {
            Object cmd = pending.get(i);
            if (cmd == null) {
                continue;
            }
            if (accessor.isPlayerCommand(engine, cmd)) {
                playerCommands.add(cmd);
            } else {
                aiCommands.add(cmd);
            }
        }

        if (mode == MovieMode.PLAYBACK) {
            int blockedNow = playerCommands.size();
            if (blockedNow > 0) {
                blockedPlayerCommands += blockedNow;
                TasLogger.info("Blocked " + blockedNow + " manual player command(s) during PLAYBACK at tick " + tick);
            }
            injectRecordedCommands(engine, pending, aiCommands, tick);
            checkPlaybackEnd(tick, clock);
            return blockedNow;
        }

        if (mode == MovieMode.RECORD) {
            if (activeMovie.hasCommandsAtOrAfter(tick)) {
                activeMovie.truncateAtOrAfter(tick);
            }
            recordPlayerCommands(engine, playerCommands, tick);
            activeMovie.getHeader().advanceTotalTicks(tick + 1);
            return 0;
        }

        if (mode == MovieMode.READ_WRITE) {
            if (!playerCommands.isEmpty()) {
                // Live user input overrides/branches the timeline at this tick!
                if (activeMovie.hasCommandsAtOrAfter(tick)) {
                    int dropped = activeMovie.truncateAtOrAfter(tick);
                    int rr = activeMovie.incrementRerecordCount();
                    TasLogger.info("READ_WRITE input branch at T" + tick + " (truncated " + dropped + " cmd(s), rerecords=" + rr + ").");
                }
                recordPlayerCommands(engine, playerCommands, tick);
                activeMovie.getHeader().advanceTotalTicks(tick + 1);
            } else {
                // No manual input staged -> replay any existing timeline commands at this tick.
                if (activeMovie.hasCommandsAtOrAfter(tick)) {
                    injectRecordedCommands(engine, pending, aiCommands, tick);
                }
                activeMovie.getHeader().advanceTotalTicks(tick + 1);
            }
        }
        return 0;
    }

    private void recordPlayerCommands(Object engine, List<Object> playerCommands, int tick) {
        if (playerCommands.isEmpty()) {
            return;
        }
        // Ensure newly spawned units up to this tick are known before tagging.
        scanAndRegisterUnits(engine, tick, true);
        int seq = 0;
        for (int i = 0; i < playerCommands.size(); i++) {
            TasCommand captured = accessor.captureCommand(engine, playerCommands.get(i), tick, seq, unitTracker);
            if (captured == null || captured.isNoOp()) {
                continue;
            }
            registerCommandUnits(captured);
            activeMovie.addCommand(captured);
            commandsRecorded++;
            seq++;
        }
    }

    private void registerCommandUnits(TasCommand cmd) {
        for (int i = 0; i < cmd.unitIds.length; i++) {
            UnitMetadata meta = unitTracker.getById(cmd.unitIds[i]);
            if (meta != null) {
                activeMovie.registerUnit(meta);
            }
        }
        if (cmd.waypoint != null && cmd.waypoint.targetUnitId >= 0L) {
            UnitMetadata meta = unitTracker.getById(cmd.waypoint.targetUnitId);
            if (meta != null) {
                activeMovie.registerUnit(meta);
            }
        }
        if (cmd.actionTargetUnitId >= 0L) {
            UnitMetadata meta = unitTracker.getById(cmd.actionTargetUnitId);
            if (meta != null) {
                activeMovie.registerUnit(meta);
            }
        }
    }

    private void injectRecordedCommands(Object engine, List<Object> pending, List<Object> aiCommands, int tick) {
        List<TasCommand> scripted;
        if (lintOverrideTick == tick && lintOverrideCommands != null) {
            scripted = lintOverrideCommands;
            lintOverrideTick = -1;
            lintOverrideCommands = null;
        } else {
            scripted = activeMovie.getCommandsAtTick(tick);
        }
        pending.clear();
        pending.addAll(aiCommands);
        if (scripted.isEmpty()) {
            return;
        }
        List<UnitTracker.LiveUnitInfo> liveUnits = accessor.listLiveUnits(engine);
        boolean recording = activeMovie != null && (mode == MovieMode.RECORD || mode == MovieMode.READ_WRITE);
        List<UnitMetadata> newlySpawned = unitTracker.scan(liveUnits, tick);
        lastScannedTick = tick;
        lastObservedLiveUnitCount = liveUnits != null ? liveUnits.size() : -1;
        if (recording && !newlySpawned.isEmpty()) {
            registerDiscoveredPlayerUnits(engine, newlySpawned);
        }

        for (int i = 0; i < scripted.size(); i++) {
            TasCommand cmd = scripted.get(i);
            TasCommand effective = cmd;
            if (cmd.unitIds.length > 0) {
                long[] resolvedIds = new long[cmd.unitIds.length];
                int warns = unitTracker.validateAgainstMovie(cmd, activeMovie, liveUnits, autoRemapShiftedUnits, resolvedIds);
                unitShiftWarnings += warns;
                if (autoRemapShiftedUnits && warns > 0) {
                    effective = cmd.withRemappedUnitIds(resolvedIds);
                }
            }
            Object rwCmd = accessor.buildEngineCommand(engine, effective);
            if (rwCmd != null) {
                pending.add(rwCmd);
                commandsPlayed++;
            } else {
                TasLogger.warn("Failed to instantiate RW Command for movie entry " + cmd);
            }
        }
    }

    private void checkPlaybackEnd(int tick, TickController clock) {
        if (movieEndNotified || activeMovie == null) {
            return;
        }
        int endTick = Math.max(activeMovie.getHeader().getTotalTicks(), activeMovie.getLastCommandTick() + 1);
        if (endTick > 0 && tick >= endTick) {
            movieEndNotified = true;
            TasLogger.info("Movie playback reached end at tick " + tick + " (played " + commandsPlayed + " cmd(s)).");
            if (pauseAtMovieEnd && clock != null) {
                clock.pauseAtExactBoundary();
            }
        }
    }

    /**
     * Scans newly spawned units after each simulation tick and registers player units into the active movie.
     *
     * <p>Skips full reflective {@link EngineAccessor#listLiveUnits} scans completely in {@code OFF} mode,
     * avoids duplicate scans on ticks already scanned by command dispatch, and gates unchanged-count ticks
     * via fast {@link EngineAccessor#getLiveUnitCount}.</p>
     */
    public synchronized void onAfterSimTick(Object engine) {
        if (engine == null) {
            return;
        }
        if (mode == MovieMode.OFF) {
            lastScannedTick = -1;
            lastObservedLiveUnitCount = -1;
            return;
        }
        int tick = accessor.getTick(engine);
        boolean recording = activeMovie != null && (mode == MovieMode.RECORD || mode == MovieMode.READ_WRITE);
        int liveCount = accessor.getLiveUnitCount(engine);
        boolean countChanged = lastObservedLiveUnitCount < 0
                || liveCount < 0
                || liveCount != lastObservedLiveUnitCount;
        boolean alreadyScannedThisTick = tick == lastScannedTick;

        boolean shouldScan;
        if (alreadyScannedThisTick) {
            shouldScan = countChanged;
        } else if (recording) {
            shouldScan = lastScannedTick < 0 || countChanged;
        } else {
            shouldScan = countChanged;
        }

        if (shouldScan) {
            scanAndRegisterUnits(engine, tick, recording);
        }
        if (recording) {
            activeMovie.getHeader().advanceTotalTicks(tick);
        }
    }

    private void scanAndRegisterUnits(Object engine, int tick, boolean registerPlayerUnits) {
        List<UnitTracker.LiveUnitInfo> liveUnits = accessor.listLiveUnits(engine);
        List<UnitMetadata> newlySpawned = unitTracker.scan(liveUnits, tick);
        lastScannedTick = tick;
        lastObservedLiveUnitCount = liveUnits != null ? liveUnits.size() : -1;
        if (registerPlayerUnits && !newlySpawned.isEmpty()) {
            registerDiscoveredPlayerUnits(engine, newlySpawned);
        }
    }

    private void registerDiscoveredPlayerUnits(Object engine, List<UnitMetadata> newlySpawned) {
        if (activeMovie == null) {
            return;
        }
        int playerTeamId = accessor.getPlayerTeamId(engine);
        for (int i = 0; i < newlySpawned.size(); i++) {
            UnitMetadata u = newlySpawned.get(i);
            if (u.teamId == playerTeamId) {
                activeMovie.registerUnit(u);
            }
        }
    }

    /**
     * Called immediately after a savestate is restored at {@code restoredTick}.
     * In {@code RECORD} or {@code READ_WRITE}, truncates movie timeline {@code >= restoredTick}
     * and increments the rerecord counter. In {@code PLAYBACK}, preserves the movie untouched.
     */
    public synchronized void onSavestateLoaded(Object engine, int restoredTick, TasRuntime runtime) {
        onSavestateLoaded(engine, restoredTick, runtime, false);
    }

    /**
     * Called immediately after a savestate is restored at {@code restoredTick}.
     * When {@code preserveMovie} is {@code true} (e.g. during a TAStudio timeline seek),
     * the active movie is never truncated and rerecord count is not incremented.
     */
    public synchronized void onSavestateLoaded(Object engine, int restoredTick, TasRuntime runtime, boolean preserveMovie) {
        clearLintTickOverrides();
        lastScannedTick = -1;
        lastObservedLiveUnitCount = -1;
        if (engine != null) {
            List<UnitTracker.LiveUnitInfo> restoredUnits = accessor.listLiveUnits(engine);
            unitTracker.resyncAfterSavestateLoad(restoredUnits, restoredTick);
            lastObservedLiveUnitCount = restoredUnits != null ? restoredUnits.size() : -1;
        }
        if (activeMovie == null || mode == MovieMode.OFF) {
            return;
        }
        if (mode == MovieMode.PLAYBACK || preserveMovie) {
            if (restoredTick == 0 && engine != null) {
                // Ensure Tick-0 rewind always uses the movie header's exact seed & AI difficulty
                // even if the Tick-0 anchor was captured under a different seed before Shift+F11 reload.
                int seed = activeMovie.getHeader().getInitialSeed();
                accessor.setGlobalSeed(engine, seed);
                accessor.syncAiDifficulty(engine, activeMovie.getHeader().getAiDifficulty());
                if (runtime != null) {
                    runtime.getTasRng().seed(seed);
                }
                commandsPlayed = 0;
                blockedPlayerCommands = 0;
                unitShiftWarnings = 0;
            }
            if (restoredTick <= activeMovie.getHeader().getTotalTicks()) {
                movieEndNotified = false;
            }
            TasLogger.info("Savestate loaded at T" + restoredTick
                    + (preserveMovie ? " (seek; movie preserved)." : " in PLAYBACK (read-only; movie preserved)."));
            return;
        }
        // RECORD or READ_WRITE: branch timeline & increment rerecord count.
        if (restoredTick == 0 && engine != null) {
            int seed = activeMovie.getHeader().getInitialSeed();
            accessor.setGlobalSeed(engine, seed);
            accessor.syncAiDifficulty(engine, activeMovie.getHeader().getAiDifficulty());
            if (runtime != null) {
                runtime.getTasRng().seed(seed);
            }
        }
        int truncated = activeMovie.truncateAtOrAfter(restoredTick);
        int rr = activeMovie.incrementRerecordCount();
        movieEndNotified = false;
        TasLogger.info("Savestate branch at T" + restoredTick + " (" + mode
                + "): truncated " + truncated + " cmd(s), rerecords=" + rr);
        if (runtime != null) {
            runtime.setStatusToast("BRANCH @T" + restoredTick + " (RR:" + rr + ", -" + truncated + " cmds)");
        }
    }

    /**
     * Strips accidental manual player commands queued while paused in {@code PLAYBACK} mode
     * so staged count stays accurate and read-only enforcement gives immediate visual feedback.
     */
    public synchronized int discardManualPlayerCommandsIfPlayback(Object engine) {
        if (engine == null || mode != MovieMode.PLAYBACK) {
            return 0;
        }
        int removed = removeStagedPlayerCommandsInternal(engine);
        if (removed > 0) {
            blockedPlayerCommands += removed;
        }
        return removed;
    }

    /** Removes staged player commands from CommandController's pending queue while preserving pending AI commands. */
    public synchronized int clearStagedPlayerCommands(Object engine) {
        if (engine == null) {
            return 0;
        }
        return removeStagedPlayerCommandsInternal(engine);
    }

    /** Counts currently staged player commands waiting in CommandController's pending queue (excluding pending AI commands). */
    public synchronized int getStagedPlayerCommandCount(Object engine) {
        if (engine == null) {
            return 0;
        }
        List<Object> pending = accessor.getPendingCommandList(engine);
        if (pending == null || pending.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (int i = 0; i < pending.size(); i++) {
            Object cmd = pending.get(i);
            if (cmd != null && accessor.isPlayerCommand(engine, cmd)) {
                count++;
            }
        }
        return count;
    }

    private int removeStagedPlayerCommandsInternal(Object engine) {
        List<Object> pending = accessor.getPendingCommandList(engine);
        if (pending == null || pending.isEmpty()) {
            return 0;
        }
        int removed = 0;
        for (int i = pending.size() - 1; i >= 0; i--) {
            Object cmd = pending.get(i);
            if (cmd != null && accessor.isPlayerCommand(engine, cmd)) {
                pending.remove(i);
                removed++;
            }
        }
        return removed;
    }

    /** Switches between {@code PLAYBACK} and {@code READ_WRITE} (or starts {@code RECORD} if no movie exists). */
    public synchronized String toggleReadOnlyOrBranch(Object engine, TasConfig cfg) {
        if (activeMovie == null) {
            startNewRecording(engine, cfg);
            return "MOVIE RECORDING STARTED";
        }
        if (mode == MovieMode.PLAYBACK) {
            mode = MovieMode.READ_WRITE;
            lastScannedTick = -1;
            return "MOVIE MODE: READ+WRITE (RR:" + activeMovie.getHeader().getRerecordCount() + ")";
        }
        if (mode == MovieMode.READ_WRITE || mode == MovieMode.RECORD) {
            mode = MovieMode.PLAYBACK;
            movieEndNotified = false;
            return "MOVIE MODE: PLAYBACK (Read-Only)";
        }
        mode = MovieMode.PLAYBACK;
        movieEndNotified = false;
        return "MOVIE MODE: PLAYBACK (Read-Only)";
    }

    /** Starts a fresh recording if {@code OFF}, or saves and stops the active movie. */
    public synchronized String toggleStartStopRecording(Object engine, TasConfig cfg) {
        if (mode == MovieMode.OFF || activeMovie == null) {
            int tick = engine != null ? accessor.getTick(engine) : 0;
            startNewRecording(engine, cfg);
            if (tick > 0) {
                TasLogger.warn("Started .rwtas recording mid-match at tick " + tick
                        + "; replay from T0 requires recording from tick 0.");
                return "REC STARTED @T" + tick + " (partial; Shift+Bksp -> T0)";
            }
            return "RECORDING .rwtas (@T0)";
        }
        File saved = saveActiveMovie(null);
        mode = MovieMode.OFF;
        if (saved != null) {
            return "STOPPED & SAVED " + saved.getName() + " (" + activeMovie.getTotalCommandCount() + " cmds)";
        }
        return "MOVIE STOPPED (" + activeMovie.getTotalCommandCount() + " cmds)";
    }

    /** Saves the active {@link TasMovie} to {@code targetFile} (or configured/default {@code runs/*.rwtas}). */
    public synchronized File saveActiveMovie(File targetFile) {
        if (activeMovie == null) {
            return null;
        }
        File out = targetFile != null ? targetFile : movieFile;
        if (out == null) {
            out = buildDefaultMovieFile(activeMovie.getHeader().getMapName());
        }
        this.movieFile = out;
        try {
            RwtasCodec.writeFile(out, activeMovie);
            TasLogger.info("Saved .rwtas movie: " + out.getAbsolutePath()
                    + " (cmds=" + activeMovie.getTotalCommandCount()
                    + ", units=" + activeMovie.getAllUnitMetadata().size()
                    + ", rerecords=" + activeMovie.getHeader().getRerecordCount()
                    + ", totalTicks=" + activeMovie.getHeader().getTotalTicks() + ")");
            return out;
        } catch (IOException e) {
            TasLogger.error("Failed to save .rwtas movie to " + out.getAbsolutePath(), e);
            return null;
        }
    }

    /**
     * Reloads {@code movieFile} from disk into {@code PLAYBACK} mode.
     * When currently at tick {@code 0}, immediately applies the movie header's {@code initialSeed}
     * and {@code aiDifficulty} to the live engine and {@link TasRng} so same-session replay stays
     * 100% bit-exact without relaunching the JVM.
     */
    public synchronized boolean reloadMovieFromDisk(Object engine, TasRng rng) {
        if (movieFile == null || !movieFile.isFile()) {
            return false;
        }
        try {
            TasMovie loaded = RwtasCodec.readFile(movieFile);
            int tick = engine != null ? accessor.getTick(engine) : 0;
            if (tick == 0) {
                armLoadedMovie(engine, rng, loaded, MovieMode.PLAYBACK);
            } else {
                this.activeMovie = loaded;
                this.mode = MovieMode.PLAYBACK;
                this.movieEndNotified = false;
                this.commandsPlayed = 0;
                this.blockedPlayerCommands = 0;
                this.unitShiftWarnings = 0;
                if (engine != null && accessor.getGlobalSeed(engine) != loaded.getHeader().getInitialSeed()) {
                    TasLogger.warn("Reloaded .rwtas mid-match at T" + tick + " with different seed (live="
                            + accessor.getGlobalSeed(engine) + ", movie=" + loaded.getHeader().getInitialSeed()
                            + "); press Shift+Backspace to rewind cleanly to T0.");
                }
            }
            TasLogger.info("Reloaded .rwtas movie from disk: " + movieFile.getAbsolutePath()
                    + " (tick=" + tick
                    + ", seed=" + loaded.getHeader().getInitialSeed()
                    + ", cmds=" + loaded.getTotalCommandCount() + ")");
            return true;
        } catch (IOException e) {
            TasLogger.error("Failed to reload .rwtas movie from " + movieFile.getAbsolutePath(), e);
            return false;
        }
    }

    public static boolean sameMapPath(String a, String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) {
            return false;
        }
        return a.replace('\\', '/').equals(b.replace('\\', '/'));
    }

    public synchronized boolean isPauseAtMovieEnd() {
        return pauseAtMovieEnd;
    }

    public synchronized void setPauseAtMovieEnd(boolean pauseAtMovieEnd) {
        this.pauseAtMovieEnd = pauseAtMovieEnd;
    }

    /** Internal mode switch used by {@link rwtas.core.SeekController} during non-destructive timeline seeks. */
    public synchronized void setModeForSeek(MovieMode newMode) {
        if (newMode != null) {
            this.mode = newMode;
            this.movieEndNotified = false;
        }
    }

    public synchronized void setAutoRemapShiftedUnits(boolean autoRemap) {
        this.autoRemapShiftedUnits = autoRemap;
    }

    private File buildDefaultMovieFile(String mapName) {
        String safeMap = (mapName != null && !mapName.isEmpty())
                ? mapName.replaceAll("[^A-Za-z0-9._-]", "_")
                : "match";
        if (safeMap.length() > 48) {
            safeMap = safeMap.substring(0, 48);
        }
        String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(new Date());
        File runsDir;
        if (configuredRunsDir != null && !configuredRunsDir.isEmpty()) {
            runsDir = new File(configuredRunsDir);
        } else if (configuredLogFile != null && !configuredLogFile.isEmpty()) {
            File logParent = new File(configuredLogFile).getAbsoluteFile().getParentFile();
            File repoRoot = (logParent != null && logParent.getParentFile() != null)
                    ? logParent.getParentFile()
                    : logParent;
            runsDir = new File(repoRoot, "runs");
        } else {
            runsDir = new File("runs");
        }
        // Hard safety guard: never write inside the read-only Steam game directory.
        if (runsDir.getAbsolutePath().toLowerCase(Locale.ROOT).contains("steamapps")) {
            String tmp = System.getProperty("java.io.tmpdir", ".");
            runsDir = new File(tmp, "rwtas-runs");
        }
        return new File(runsDir, safeMap + "_" + ts + ".rwtas");
    }
}
