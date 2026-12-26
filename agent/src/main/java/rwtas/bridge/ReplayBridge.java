package rwtas.bridge;

import rwtas.movie.MovieHeader;
import rwtas.movie.TasCommand;
import rwtas.movie.TasWaypoint;
import rwtas.replay.ReplayImporter;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Package-internal bridge for native RW v1.15 {@code .replay} binary stream writing
 * (Game Code 176, Save Version 96) and {@code ReplayEngine} state queries.
 */
final class ReplayBridge {

    private ReplayBridge() {
    }

    static Object createReplayOutputStream(DataOutputStream dataOut) throws IOException {
        if (!ReplayHandles.isReady() || dataOut == null) {
            throw new IOException("EngineBridge not initialized for replay stream creation");
        }
        try {
            return ReplayHandles.outStreamDataCtor.newInstance(dataOut);
        } catch (Throwable t) {
            throw new IOException("Failed to construct RW GameOutputStream: " + t.getMessage(), t);
        }
    }

    static int writeReplayHeaderAndTickZeroSave(Object outStream, Object engine, int aiDifficulty) throws IOException {
        if (!CoreHandles.isReady()
                || !ReplayHandles.isReady()
                || !SidecarHandles.isReady()
                || outStream == null
                || engine == null) {
            throw new IOException("EngineBridge not ready to write replay header/gamesave");
        }
        try {
            int gameCode = ((Integer) CoreHandles.engineGameCodeMethod.invoke(engine, Boolean.TRUE)).intValue();
            String versionStr = CommandBridge.getRwVersionString(engine);
            boolean isDemo = CoreHandles.isDemoField.getBoolean(engine);

            ReplayHandles.outStreamWriteUtfMethod.invoke(outStream, "rustedWarfareReplay");
            ReplayHandles.outStreamWriteIntMethod.invoke(outStream, Integer.valueOf(gameCode));
            ReplayHandles.outStreamWriteIntMethod.invoke(outStream, Integer.valueOf(MovieHeader.RW_115_SAVE_VERSION));
            ReplayHandles.outStreamWriteUtfMethod.invoke(outStream, versionStr);
            ReplayHandles.outStreamWriteBoolMethod.invoke(outStream, Boolean.valueOf(isDemo));

            Object saver = CoreHandles.gameSaverField.get(engine);
            if (saver == null) {
                throw new IOException("GameSaver instance is null");
            }
            Object net = CoreHandles.netEngineField.get(engine);
            Object setup = net != null ? CoreHandles.netGameSetupField.get(net) : null;
            Object mission = CoreHandles.missionEngineField.get(engine);
            Object gameMap = CoreHandles.gameMapField.get(engine);

            boolean prevUseSpRules = net != null && CoreHandles.netUseSpRulesField.getBoolean(net);
            int prevSetupSeed = setup != null ? CoreHandles.setupSeedField.getInt(setup) : 0;
            int prevSetupDiff = setup != null ? CoreHandles.setupAiDifficultyField.getInt(setup) : 0;
            int prevSetupFogMode = setup != null ? CoreHandles.setupFogModeField.getInt(setup) : 2;
            boolean prevSetupRevealed = setup != null && CoreHandles.setupRevealedMapField.getBoolean(setup);
            boolean prevBriefingPending =
                    mission != null && CoreHandles.missionBriefingPendingField.getBoolean(mission);
            boolean emitMissionResync = mission != null && !ReplayHandles.missionIsSkirmishField.getBoolean(mission);

            try {
                applyTickZeroExportSetup(engine, net, setup, gameMap, mission, aiDifficulty);
                ReplayHandles.outStreamStartBlockMethod.invoke(outStream, "gamesave");
                SidecarHandles.saverWriteStreamMethod.invoke(saver, outStream);
                ReplayHandles.outStreamEndBlockMethod.invoke(outStream, "gamesave");

                if (emitMissionResync) {
                    writeMissionResyncBlock(outStream, engine, saver);
                    return 1;
                }
                return 0;
            } finally {
                if (net != null) {
                    CoreHandles.netUseSpRulesField.setBoolean(net, prevUseSpRules);
                }
                if (setup != null) {
                    CoreHandles.setupSeedField.setInt(setup, prevSetupSeed);
                    CoreHandles.setupAiDifficultyField.setInt(setup, prevSetupDiff);
                    CoreHandles.setupFogModeField.setInt(setup, prevSetupFogMode);
                    CoreHandles.setupRevealedMapField.setBoolean(setup, prevSetupRevealed);
                }
                if (mission != null) {
                    CoreHandles.missionBriefingPendingField.setBoolean(mission, prevBriefingPending);
                }
            }
        } catch (IOException ioe) {
            throw ioe;
        } catch (Throwable t) {
            throw new IOException("Failed to write .replay header/gamesave: " + t.getMessage(), t);
        }
    }

    private static void applyTickZeroExportSetup(
            Object engine,
            Object net,
            Object setup,
            Object gameMap,
            Object mission,
            int aiDifficulty) throws Throwable {
        if (setup != null) {
            CoreHandles.setupSeedField.setInt(setup, CoreHandles.globalSeedField.getInt(engine));
            CoreHandles.setupAiDifficultyField.setInt(setup, aiDifficulty);
            if (gameMap != null && TelemetryHandles.isReady()) {
                boolean fogE = TelemetryHandles.mapFogEnabledField.getBoolean(gameMap);
                boolean fogF = TelemetryHandles.mapFogLosField.getBoolean(gameMap);
                boolean fogG = TelemetryHandles.mapFogRevealedField.getBoolean(gameMap);
                int fogMode = !fogE ? 0 : (fogF ? 2 : 1);
                CoreHandles.setupFogModeField.setInt(setup, fogMode);
                CoreHandles.setupRevealedMapField.setBoolean(setup, fogG);
            }
        }
        if (net != null) {
            CoreHandles.netUseSpRulesField.setBoolean(net, true);
        }
        if (mission != null) {
            CoreHandles.missionBriefingPendingField.setBoolean(mission, false);
        }
    }

    private static void writeMissionResyncBlock(Object outStream, Object engine, Object saver) throws Throwable {
        Object tempStream = SidecarHandles.outStreamCtor.newInstance();
        SidecarHandles.saverWriteStreamMethod.invoke(saver, tempStream);
        ReplayHandles.outStreamFlushMethod.invoke(tempStream);
        byte[] saveBytes = (byte[]) SidecarHandles.outStreamToBytesMethod.invoke(tempStream);

        int startTick = EngineBridge.getTick(engine);
        int startIgtMs = CoreHandles.igtMsField.getInt(engine);
        float stepRate = EngineBridge.getLockstepDt(engine);

        ReplayHandles.outStreamStartBlockMethod.invoke(outStream, "resync");
        ReplayHandles.outStreamWriteIntMethod.invoke(outStream, Integer.valueOf(startTick));
        ReplayHandles.outStreamWriteIntMethod.invoke(outStream, Integer.valueOf(startTick));
        ReplayHandles.outStreamWriteIntMethod.invoke(outStream, Integer.valueOf(startIgtMs));
        ReplayHandles.outStreamWriteFloatMethod.invoke(outStream, Float.valueOf(stepRate));
        ReplayHandles.outStreamWriteFloatMethod.invoke(outStream, Float.valueOf(0.0f));
        ReplayHandles.outStreamWriteBytesMethod.invoke(outStream, saveBytes);
        ReplayHandles.outStreamEndBlockMethod.invoke(outStream, "resync");
    }

    static void writeReplayCommandBlock(Object outStream, int tick, Object rwCommand) throws IOException {
        if (!ReplayHandles.isReady() || !CommandHandles.isReady() || outStream == null || rwCommand == null) {
            throw new IOException("Invalid arguments for writeReplayCommandBlock");
        }
        try {
            ReplayHandles.outStreamStartBlockMethod.invoke(outStream, "rc");
            ReplayHandles.outStreamWriteIntMethod.invoke(outStream, Integer.valueOf(tick));
            CommandHandles.cmdWriteStreamMethod.invoke(rwCommand, outStream);
            ReplayHandles.outStreamEndBlockMethod.invoke(outStream, "rc");
        } catch (Throwable t) {
            throw new IOException("Failed to write .replay 'rc' block at T" + tick + ": " + t.getMessage(), t);
        }
    }

    static void writeReplayChecksumBlock(Object outStream, int tick, long checksum) throws IOException {
        if (!ReplayHandles.isReady() || outStream == null) {
            throw new IOException("Invalid arguments for writeReplayChecksumBlock");
        }
        try {
            ReplayHandles.outStreamStartBlockMethod.invoke(outStream, "cs");
            ReplayHandles.outStreamWriteIntMethod.invoke(outStream, Integer.valueOf(tick));
            ReplayHandles.outStreamWriteLongMethod.invoke(outStream, Long.valueOf(checksum));
            ReplayHandles.outStreamEndBlockMethod.invoke(outStream, "cs");
        } catch (Throwable t) {
            throw new IOException("Failed to write .replay 'cs' block at T" + tick + ": " + t.getMessage(), t);
        }
    }

    static void writeReplayWaitBlock(Object outStream, int targetTick) throws IOException {
        if (!ReplayHandles.isReady() || outStream == null) {
            throw new IOException("Invalid arguments for writeReplayWaitBlock");
        }
        try {
            ReplayHandles.outStreamStartBlockMethod.invoke(outStream, "wait");
            ReplayHandles.outStreamWriteIntMethod.invoke(outStream, Integer.valueOf(targetTick));
            ReplayHandles.outStreamEndBlockMethod.invoke(outStream, "wait");
        } catch (Throwable t) {
            throw new IOException("Failed to write .replay 'wait' block at T" + targetTick + ": " + t.getMessage(), t);
        }
    }

    static void writeReplayEndAndMetaData(
            Object outStream,
            int endTick,
            int endIgtMs,
            int commandCount,
            int resyncCount) throws IOException {
        if (!ReplayHandles.isReady() || outStream == null) {
            throw new IOException("Invalid arguments for writeReplayEndAndMetaData");
        }
        try {
            ReplayHandles.outStreamStartBlockMethod.invoke(outStream, "end");
            ReplayHandles.outStreamEndBlockMethod.invoke(outStream, "end");

            ReplayHandles.outStreamStartBlockMethod.invoke(outStream, "endReplayMetaData");
            ReplayHandles.outStreamWriteByteMethod.invoke(outStream, Integer.valueOf(0));
            ReplayHandles.outStreamWriteIntMethod.invoke(outStream, Integer.valueOf(endTick));
            ReplayHandles.outStreamWriteIntMethod.invoke(outStream, Integer.valueOf(endIgtMs));
            ReplayHandles.outStreamWriteIntMethod.invoke(outStream, Integer.valueOf(commandCount));
            ReplayHandles.outStreamWriteIntMethod.invoke(outStream, Integer.valueOf(resyncCount));
            String metaJson = "{frames:" + endTick
                    + ",time:" + endIgtMs
                    + ",commandCount:" + commandCount
                    + ",resyncCount:" + resyncCount + "}";
            ReplayHandles.outStreamWriteUtfMethod.invoke(outStream, metaJson);
            ReplayHandles.outStreamEndBlockMethod.invoke(outStream, "endReplayMetaData");
            ReplayHandles.outStreamFlushMethod.invoke(outStream);
        } catch (Throwable t) {
            throw new IOException("Failed to write .replay footer: " + t.getMessage(), t);
        }
    }

    static int getReplayDesyncCount(Object engine) {
        if (!CoreHandles.isReady() || !ReplayHandles.isReady() || engine == null) {
            return 0;
        }
        try {
            Object replay = CoreHandles.replayEngineField.get(engine);
            return replay != null ? ReplayHandles.replayDesyncCountField.getInt(replay) : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    static boolean isReplayHasGameSetup(Object engine) {
        if (!CoreHandles.isReady() || !ReplayHandles.isReady() || engine == null) {
            return false;
        }
        try {
            Object replay = CoreHandles.replayEngineField.get(engine);
            return replay != null && ReplayHandles.replayHasGameSetupField.getBoolean(replay);
        } catch (Throwable t) {
            return false;
        }
    }

    // -------------------------------------------------------------------------
    // Vanilla .replay Stream Parser (v1.2.0 — Read-Only, Zero Engine Mutation)
    // -------------------------------------------------------------------------

    static ReplayImporter.ParsedReplay parseReplayFile(
            File replayFile,
            Integer filterTeamOverride,
            boolean includeAllTeams,
            boolean includeSystemCommands) throws IOException {
        if (!CoreHandles.isReady()
                || !ReplayHandles.isReady()
                || !CommandHandles.isReady()
                || !SidecarHandles.isReady()) {
            throw new IOException("EngineBridge not initialized for .replay parsing");
        }
        if (replayFile == null || !replayFile.isFile()) {
            throw new IOException(
                    "Replay file not found: " + (replayFile != null ? replayFile.getPath() : "null"));
        }

        try (FileInputStream fis = new FileInputStream(replayFile);
             BufferedInputStream bis = new BufferedInputStream(fis, 32768);
             DataInputStream dis = new DataInputStream(bis)) {
            Object in = ReplayHandles.inStreamDataCtor.newInstance(dis);

            String magic = readUtf(in);
            if (!"rustedWarfareReplay".equals(magic)) {
                throw new IOException("Not a valid Rusted Warfare .replay file (header='" + magic + "')");
            }
            int gameCode = readInt(in);
            int saveVersion = readInt(in);
            setStreamVersion(in, saveVersion);
            String rwVersion = readUtf(in);
            readBool(in); // isDemo

            List<String> warnings = new ArrayList<String>();
            if (saveVersion > MovieHeader.RW_115_SAVE_VERSION) {
                warnings.add("Replay saveVersion=" + saveVersion + " is newer than RW 1.15 ("
                        + MovieHeader.RW_115_SAVE_VERSION + "); some fields may not match.");
            }

            GameSaveMeta saveMeta = readInitialGameSaveBlock(in, saveVersion, warnings);
            setStreamVersion(in, saveVersion);

            int effectiveFilterTeam = filterTeamOverride != null
                    ? filterTeamOverride.intValue()
                    : (saveMeta.detectedPlayerTeamId >= 0 ? saveMeta.detectedPlayerTeamId : 0);

            List<TasCommand> importedCommands = new ArrayList<TasCommand>();
            Map<Integer, Integer> commandsByTeam = new LinkedHashMap<Integer, Integer>();
            int totalRc = 0;
            int skippedOtherTeam = 0;
            int skippedSysOrNoOp = 0;
            int checksumBlocks = 0;
            int resyncBlocks = 0;
            int endTick = 0;
            int endIgtMs = 0;

            while (true) {
                String blockName = readNextBlockOrNull(in);
                if (blockName == null) {
                    break;
                }
                if ("rc".equals(blockName)) {
                    int tick = readInt(in);
                    if (tick > endTick) {
                        endTick = tick;
                    }
                    TasCommand cmd = readReplayCommandSubBlock(in, tick, totalRc);
                    endBlock(in, "rc");
                    totalRc++;
                    Integer tidKey = Integer.valueOf(cmd.teamId);
                    Integer prevCnt = commandsByTeam.get(tidKey);
                    commandsByTeam.put(tidKey, Integer.valueOf(prevCnt == null ? 1 : prevCnt.intValue() + 1));
                    if (cmd.isNoOp() || (cmd.systemCommand && !includeSystemCommands)) {
                        skippedSysOrNoOp++;
                    } else if (includeAllTeams
                            || cmd.teamId == effectiveFilterTeam
                            || (cmd.commandingPlayerId != null
                                    && cmd.commandingPlayerId.intValue() == effectiveFilterTeam)) {
                        importedCommands.add(cmd);
                    } else {
                        skippedOtherTeam++;
                    }
                } else if ("wait".equals(blockName)) {
                    int waitTick = readInt(in);
                    if (waitTick > endTick) {
                        endTick = waitTick;
                    }
                    endBlock(in, "wait");
                } else if ("cs".equals(blockName)) {
                    checksumBlocks++;
                    endBlock(in, "cs");
                } else if ("resync".equals(blockName)) {
                    resyncBlocks++;
                    endBlock(in, "resync");
                } else if ("endReplayMetaData".equals(blockName)) {
                    readByte(in); // metadata format version
                    int metaFrames = readInt(in);
                    int metaTimeMs = readInt(in);
                    if (metaFrames > endTick) {
                        endTick = metaFrames;
                    }
                    if (metaTimeMs > endIgtMs) {
                        endIgtMs = metaTimeMs;
                    }
                    endBlock(in, "endReplayMetaData");
                    break;
                } else if ("end".equals(blockName)) {
                    endBlock(in, "end");
                } else {
                    endBlock(in, blockName);
                }
            }

            if (saveMeta.initialIgtMs > 0) {
                warnings.add("Replay started mid-match at IGT=" + saveMeta.initialIgtMs
                        + "ms (not Tick 0); commands issued before recording began only exist in the replay's "
                        + "initial gamesave and cannot be reconstructed from a fresh Tick-0 map start.");
            }
            if (saveMeta.sandboxMode) {
                warnings.add("Replay was recorded in Sandbox mode (extra Sandbox Editor unit shifts starting unit "
                        + "IDs by +1). Run Lint & Remap after loading the map to remap shifted unit IDs.");
            }
            if (!saveMeta.hasGameSetup || saveMeta.initialSeed == 0) {
                warnings.add("Replay has initialSeed=0 (standard for vanilla singleplayer replays recorded without "
                        + "RW-TAS). Run Lint & Remap after loading the map to backfill unitTags and automatically "
                        + "remap shifted unit IDs caused by vanilla unseeded AI RNG.");
            }
            if (saveMeta.initialIgtMs == 0
                    && !saveMeta.sandboxMode
                    && saveMeta.hasGameSetup
                    && saveMeta.initialSeed != 0
                    && hasDuplicateTickZeroProductionPattern(importedCommands)) {
                warnings.add("Detected repeated Tick-0 and T1-T2 unit production queues on the same factory "
                        + "(pre-v1.0 Tick-0 unit-cap export signature). If this replay was exported before "
                        + "RW-TAS v1.2.0, the extra Tick-0 queues can drain starting credits and prevent later "
                        + "buildings/units from spawning even in vanilla RW; remove the duplicate Tick-0 queues "
                        + "in the Timeline to restore the original build order.");
            }
            if (importedCommands.isEmpty() && totalRc > 0 && !includeAllTeams) {
                warnings.add("0 commands matched team " + effectiveFilterTeam + " (seen teams: "
                        + commandsByTeam + "). Retry with an explicit playerTeam or includeAllTeams=true.");
            }

            return new ReplayImporter.ParsedReplay(
                    replayFile,
                    rwVersion,
                    gameCode,
                    saveVersion,
                    saveMeta.mapPath,
                    MovieHeader.deriveMapName(saveMeta.mapPath),
                    saveMeta.gameMode,
                    saveMeta.hasGameSetup,
                    saveMeta.initialSeed,
                    saveMeta.aiDifficulty,
                    saveMeta.initialIgtMs,
                    saveMeta.sandboxMode,
                    saveMeta.detectedPlayerTeamId,
                    effectiveFilterTeam,
                    includeAllTeams,
                    totalRc,
                    skippedOtherTeam,
                    skippedSysOrNoOp,
                    checksumBlocks,
                    resyncBlocks,
                    endTick,
                    endIgtMs,
                    commandsByTeam,
                    importedCommands,
                    warnings);
        } catch (IOException ioe) {
            throw ioe;
        } catch (InvocationTargetException ite) {
            Throwable cause = ite.getCause();
            if (cause instanceof IOException) {
                throw (IOException) cause;
            }
            throw new IOException("Failed to parse .replay stream: "
                    + (cause != null ? cause.getMessage() : ite.getMessage()), cause != null ? cause : ite);
        } catch (Throwable t) {
            throw new IOException("Failed to parse .replay stream: " + t.getMessage(), t);
        }
    }

    private static boolean hasDuplicateTickZeroProductionPattern(List<TasCommand> cmds) {
        if (cmds == null || cmds.size() < 3) {
            return false;
        }
        int t0ProdCount = 0;
        Set<String> t0ExtraProdKeys = new HashSet<String>();
        for (int i = 0; i < cmds.size(); i++) {
            TasCommand c = cmds.get(i);
            if (c == null || c.tick != 0 || c.actionId == null || !c.actionId.startsWith("u_")
                    || c.unitIds.length != 1) {
                continue;
            }
            t0ProdCount++;
            if (t0ProdCount >= 2) {
                t0ExtraProdKeys.add(c.unitIds[0] + ":" + c.actionId);
            }
        }
        if (t0ProdCount < 2 || t0ExtraProdKeys.isEmpty()) {
            return false;
        }
        for (int i = 0; i < cmds.size(); i++) {
            TasCommand c = cmds.get(i);
            if (c == null || c.tick < 1 || c.tick > 2 || c.actionId == null || !c.actionId.startsWith("u_")
                    || c.unitIds.length != 1) {
                continue;
            }
            if (t0ExtraProdKeys.contains(c.unitIds[0] + ":" + c.actionId)) {
                return true;
            }
        }
        return false;
    }

    private static final class GameSaveMeta {
        String mapPath = "";
        String gameMode = "campaign";
        boolean hasGameSetup;
        int initialSeed;
        int aiDifficulty;
        boolean hasSavedAiDifficulty;
        int savedAiDifficulty;
        int initialIgtMs;
        boolean sandboxMode;
        int detectedPlayerTeamId = -1;
    }

    private static GameSaveMeta readInitialGameSaveBlock(
            Object in, int outerSaveVersion, List<String> warnings) throws Throwable {
        GameSaveMeta meta = new GameSaveMeta();
        startBlock(in, "gamesave");
        boolean openedCompression = false;
        try {
            String saveMagic = readUtf(in);
            if (!"rustedWarfareSave".equals(saveMagic)) {
                throw new IOException("Invalid initial gamesave block header: '" + saveMagic + "'");
            }
            int saveGameCode = readInt(in);
            int innerVer = readInt(in);
            setStreamVersion(in, innerVer);
            if (innerVer >= 5) {
                readBool(in); // isDemo
            }
            if (innerVer >= 23) {
                startBlockComp(in, "saveCompression", true);
                openedCompression = true;
            }
            if (innerVer >= 54) {
                startBlock(in, "customUnitsBlock");
                endBlock(in, "customUnitsBlock");
            }
            if (innerVer >= 56) {
                startBlock(in, "gameSetup");
                try {
                    boolean isNet = readBool(in);
                    boolean hasSetup = isNet;
                    if (innerVer >= 94) {
                        readBool(in); // useSpRules
                        hasSetup = readBool(in);
                    }
                    if (hasSetup) {
                        readByte(in); // network setup version byte
                        Object setupObj = ReplayHandles.gameSetupCtor.newInstance();
                        ReplayHandles.gameSetupReadStreamMethod.invoke(setupObj, in);
                        meta.hasGameSetup = true;
                        meta.initialSeed = CoreHandles.setupSeedField.getInt(setupObj);
                        meta.aiDifficulty = CoreHandles.setupAiDifficultyField.getInt(setupObj);
                        readInt(in); // l.bB
                        readInt(in); // l.bC
                    }
                } finally {
                    endBlock(in, "gameSetup");
                }
            }
            String rawMapPath = readUtf(in);
            meta.mapPath = rawMapPath.replace('\\', '/');

            // Best-effort read of mode (campaign vs skirmish), initial IGT, sandbox flag & team metadata
            try {
                if (innerVer >= 72 && readBool(in)) {
                    ReplayHandles.inStreamReadSubStreamMethod.invoke(in); // remote map stream
                }
                meta.initialIgtMs = readInt(in); // l.by (IGT ms)
                readFloat(in); // camera X
                readFloat(in); // camera Y
                readFloat(in); // camera Zoom
                if (innerVer >= 18) {
                    readInt(in); // GroupController counter
                }
                readInt(in); // unused 0
                if (innerVer >= 19) {
                    readShort(in); // mark 12345 ("end of setup")
                }
                // GameMap.a(k): legacy fog array
                if (readBool(in)) {
                    int fw = readInt(in);
                    int fh = readInt(in);
                    for (int x = 0; x < fw; x++) {
                        for (int y = 0; y < fh; y++) {
                            readByte(in);
                        }
                    }
                }
                if (innerVer >= 86) {
                    meta.sandboxMode = readBool(in); // bv
                    readBool(in); // fogE
                    readBool(in); // fogF
                    readBool(in); // fogG
                }
                boolean hasMission = readBool(in);
                meta.gameMode = hasMission ? "campaign" : "skirmish";
                if (hasMission) {
                    skipMissionEngineSave(in);
                }
                if (innerVer >= 19) {
                    readShort(in); // mark 12345 ("start of teams")
                }
                if (innerVer >= 36) {
                    meta.detectedPlayerTeamId = readInt(in);
                }
                readSavedAiDifficultyFromTeams(in, saveGameCode, innerVer, meta);
                if (!meta.hasGameSetup && meta.hasSavedAiDifficulty) {
                    meta.aiDifficulty = meta.savedAiDifficulty;
                }
            } catch (Throwable t) {
                warnings.add("Partial gamesave metadata scan (defaulting playerTeam=0): " + t.getMessage());
            }
        } finally {
            if (openedCompression) {
                endBlock(in, "saveCompression");
            }
            endBlock(in, "gamesave");
            setStreamVersion(in, outerSaveVersion);
        }
        return meta;
    }

    private static void readSavedAiDifficultyFromTeams(
            Object in, int saveGameCode, int innerVer, GameSaveMeta meta) throws Throwable {
        if (innerVer < 2) {
            return;
        }
        int teamCount = innerVer >= 49 ? readInt(in) : 8;
        if (teamCount <= 0 || teamCount > 64) {
            return;
        }
        for (int ti = 0; ti < teamCount; ti++) {
            boolean isAi = readBool(in);
            if (innerVer >= 7) {
                readBool(in); // isNet
            }
            boolean exists = readBool(in);
            if (!exists) {
                continue;
            }
            readByte(in); // teamId
            readInt(in); // credits
            readInt(in); // allianceGroup
            if (readBool(in)) {
                readUtf(in); // name
            }
            readBool(in); // U
            if (innerVer >= 14) {
                readInt(in); // W
                readLong(in); // X
            }
            boolean aiFlag = isAi;
            int aiDiff = 0;
            boolean hasDiff = false;
            if (innerVer >= 34 && saveGameCode >= 55) {
                aiFlag = readBool(in);
                aiDiff = readInt(in);
                hasDiff = true;
            }
            if (innerVer >= 50 && saveGameCode >= 91) {
                readInt(in);
                readByte(in);
            }
            if (innerVer >= 52 && saveGameCode >= 97) {
                readBool(in);
                readBool(in);
            }
            if (innerVer >= 70 && saveGameCode >= 125) {
                readBool(in);
                readBool(in);
                readInt(in);
            }
            if (innerVer >= 90 && saveGameCode >= 149) {
                if (readBool(in)) {
                    readUtf(in);
                }
                readInt(in);
            }
            if (innerVer >= 93 && saveGameCode >= 156) {
                for (int j = 0; j < 4; j++) {
                    if (readBool(in)) {
                        readInt(in);
                    }
                }
                readInt(in);
            }
            if (hasDiff && (isAi || aiFlag) && !meta.hasSavedAiDifficulty) {
                meta.savedAiDifficulty = aiDiff;
                meta.hasSavedAiDifficulty = true;
            }
        }
    }

    private static void skipMissionEngineSave(Object in) throws Throwable {
        readBool(in); // j
        readInt(in); // r
        readInt(in); // u
        readInt(in); // v
        readInt(in); // w
        readInt(in); // x
        readFloat(in); // z
        readFloat(in); // A
        readFloat(in); // B
        readBool(in); // m
        int mVer = readInt(in);
        if (mVer >= 1) {
            int triggerCount = readInt(in);
            for (int i = 0; i < triggerCount; i++) {
                readUtf(in); // trigger id
                readBool(in); // activated
                if (mVer >= 2) {
                    readInt(in);
                    readInt(in);
                }
                if (mVer >= 3) {
                    readBool(in);
                }
                if (mVer >= 4) {
                    readInt(in);
                }
            }
        }
        if (mVer >= 5) {
            readInt(in); // y
        }
        if (mVer >= 6) {
            readBool(in); // l
        }
    }

    private static TasCommand readReplayCommandSubBlock(Object in, int tick, int seq) throws Throwable {
        startBlock(in, "c");
        try {
            int ver = getStreamVersion(in);
            int teamId = readByte(in);
            TasWaypoint wp = null;
            if (readBool(in)) {
                Object rwWp = CommandHandles.waypointCtor.newInstance();
                ReplayHandles.wpReadStreamMethod.invoke(rwWp, in);
                wp = CommandBridge.captureWaypoint(rwWp);
            }
            boolean addToQueue = readBool(in);
            boolean stopOrUndo = readBool(in);
            int legacyActionInt = readInt(in);
            String actionId = TasCommand.normalizeActionId(String.valueOf(legacyActionInt));

            Object atkEnum = readEnum(in, CommandHandles.attackModeClass);
            String attackMode = (atkEnum instanceof Enum) ? ((Enum<?>) atkEnum).name() : null;

            Float rallyX = null;
            Float rallyY = null;
            if (readBool(in)) {
                rallyX = Float.valueOf(readFloat(in));
                rallyY = Float.valueOf(readFloat(in));
            }
            boolean stop = readBool(in);

            int unitCount = readInt(in);
            long[] unitIds = new long[Math.max(0, unitCount)];
            for (int i = 0; i < unitCount; i++) {
                unitIds[i] = readUnitId(in);
            }

            Integer commandingPlayerId = null;
            if (ver >= 16 && readBool(in)) {
                commandingPlayerId = Integer.valueOf(readByte(in));
            }

            Float actionX = null;
            Float actionY = null;
            long actionTargetUnitId = -1L;
            if (ver >= 29) {
                if (readBool(in)) {
                    actionX = Float.valueOf(readFloat(in));
                    actionY = Float.valueOf(readFloat(in));
                }
                actionTargetUnitId = readLong(in);
            }

            if (ver >= 33) {
                actionId = TasCommand.normalizeActionId(readUtf(in));
            }
            boolean replaceActive = ver >= 37 && readBool(in);
            short sharedMask = ver >= 52 ? readShort(in) : (short) 0;
            boolean isSystem = false;
            float sysStepRate = 0.0f;
            float sysFloatT = 0.0f;
            int sysAction = 0;
            if (ver >= 53) {
                isSystem = readBool(in);
                if (isSystem) {
                    readByte(in);
                    sysStepRate = readFloat(in);
                    sysFloatT = readFloat(in);
                    sysAction = readInt(in);
                }
                int pathHintCount = readInt(in);
                for (int i = 0; i < pathHintCount; i++) {
                    skipPathHint(in);
                }
            }
            boolean dedup = ver >= 80 && readBool(in);

            return new TasCommand(
                    tick,
                    seq,
                    teamId,
                    commandingPlayerId,
                    unitIds,
                    null,
                    wp,
                    actionId,
                    actionX,
                    actionY,
                    actionTargetUnitId,
                    attackMode,
                    rallyX,
                    rallyY,
                    stop,
                    addToQueue,
                    replaceActive,
                    stopOrUndo,
                    dedup,
                    sharedMask,
                    isSystem,
                    sysStepRate,
                    sysFloatT,
                    sysAction);
        } finally {
            endBlock(in, "c");
        }
    }

    private static void skipPathHint(Object in) throws Throwable {
        readLong(in); // b
        readFloat(in); // c
        readFloat(in); // d
        readFloat(in); // e
        readFloat(in); // f
        readInt(in); // g
        readEnum(in, SidecarHandles.movementTypeClass); // h
        if (readBool(in) && readBool(in)) {
            startBlockComp(in, "p", true);
            endBlock(in, "p");
        }
    }

    private static String readNextBlockOrNull(Object in) throws Throwable {
        try {
            Object v = ReplayHandles.inStreamNextBlockMethod.invoke(in);
            return v != null ? v.toString() : null;
        } catch (InvocationTargetException ite) {
            if (ite.getCause() instanceof EOFException) {
                return null;
            }
            throw ite;
        }
    }

    private static void setStreamVersion(Object in, int version) throws Throwable {
        ReplayHandles.inStreamSetVersionMethod.invoke(in, Integer.valueOf(version));
    }

    private static int getStreamVersion(Object in) throws Throwable {
        return ((Integer) ReplayHandles.inStreamGetVersionMethod.invoke(in)).intValue();
    }

    private static byte readByte(Object in) throws Throwable {
        return ((Byte) ReplayHandles.inStreamReadByteMethod.invoke(in)).byteValue();
    }

    private static boolean readBool(Object in) throws Throwable {
        return ((Boolean) ReplayHandles.inStreamReadBoolMethod.invoke(in)).booleanValue();
    }

    private static int readInt(Object in) throws Throwable {
        return ((Integer) ReplayHandles.inStreamReadIntMethod.invoke(in)).intValue();
    }

    private static short readShort(Object in) throws Throwable {
        return ((Short) ReplayHandles.inStreamReadShortMethod.invoke(in)).shortValue();
    }

    private static float readFloat(Object in) throws Throwable {
        return ((Float) ReplayHandles.inStreamReadFloatMethod.invoke(in)).floatValue();
    }

    private static long readLong(Object in) throws Throwable {
        return ((Long) ReplayHandles.inStreamReadLongMethod.invoke(in)).longValue();
    }

    private static long readUnitId(Object in) throws Throwable {
        return ((Long) ReplayHandles.inStreamReadUnitIdMethod.invoke(in)).longValue();
    }

    private static String readUtf(Object in) throws Throwable {
        Object v = ReplayHandles.inStreamReadUtfMethod.invoke(in);
        return v != null ? v.toString() : "";
    }

    private static Object readEnum(Object in, Class<?> enumClass) throws Throwable {
        return ReplayHandles.inStreamReadEnumMethod.invoke(in, enumClass);
    }

    private static void startBlock(Object in, String name) throws Throwable {
        ReplayHandles.inStreamStartBlockMethod.invoke(in, name);
    }

    private static void startBlockComp(Object in, String name, boolean compressed) throws Throwable {
        ReplayHandles.inStreamStartBlockCompMethod.invoke(in, name, Boolean.valueOf(compressed));
    }

    private static void endBlock(Object in, String name) throws Throwable {
        ReplayHandles.inStreamEndBlockMethod.invoke(in, name);
    }
}
