package rwtas.bridge;

import rwtas.movie.MovieHeader;

import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Package-internal bridge for native RW v1.15 {@code .replay} binary stream writing
 * (Game Code 176, Save Version 96) and {@code ReplayEngine} state queries.
 */
final class ReplayBridge {

    private ReplayBridge() {
    }

    static Object createReplayOutputStream(DataOutputStream dataOut) throws IOException {
        if (!RwHandles.initialized || dataOut == null) {
            throw new IOException("EngineBridge not initialized for replay stream creation");
        }
        try {
            return RwHandles.outStreamDataCtor.newInstance(dataOut);
        } catch (Throwable t) {
            throw new IOException("Failed to construct RW GameOutputStream: " + t.getMessage(), t);
        }
    }

    static int writeReplayHeaderAndTickZeroSave(Object outStream, Object engine, int aiDifficulty) throws IOException {
        if (!RwHandles.initialized || outStream == null || engine == null) {
            throw new IOException("EngineBridge not ready to write replay header/gamesave");
        }
        try {
            int gameCode = ((Integer) RwHandles.engineGameCodeMethod.invoke(engine, Boolean.TRUE)).intValue();
            String versionStr = CommandBridge.getRwVersionString(engine);
            boolean isDemo = RwHandles.isDemoField.getBoolean(engine);

            RwHandles.outStreamWriteUtfMethod.invoke(outStream, "rustedWarfareReplay");
            RwHandles.outStreamWriteIntMethod.invoke(outStream, Integer.valueOf(gameCode));
            RwHandles.outStreamWriteIntMethod.invoke(outStream, Integer.valueOf(MovieHeader.RW_115_SAVE_VERSION));
            RwHandles.outStreamWriteUtfMethod.invoke(outStream, versionStr);
            RwHandles.outStreamWriteBoolMethod.invoke(outStream, Boolean.valueOf(isDemo));

            Object saver = RwHandles.gameSaverField.get(engine);
            if (saver == null) {
                throw new IOException("GameSaver instance is null");
            }
            Object net = RwHandles.netEngineField.get(engine);
            Object setup = net != null ? RwHandles.netGameSetupField.get(net) : null;
            Object mission = RwHandles.missionEngineField.get(engine);
            Object gameMap = RwHandles.gameMapField.get(engine);

            boolean prevUseSpRules = net != null && RwHandles.netUseSpRulesField.getBoolean(net);
            int prevSetupSeed = setup != null ? RwHandles.setupSeedField.getInt(setup) : 0;
            int prevSetupDiff = setup != null ? RwHandles.setupAiDifficultyField.getInt(setup) : 0;
            int prevSetupFogMode = setup != null ? RwHandles.setupFogModeField.getInt(setup) : 2;
            boolean prevSetupRevealed = setup != null && RwHandles.setupRevealedMapField.getBoolean(setup);
            boolean prevBriefingPending = mission != null && RwHandles.missionBriefingPendingField.getBoolean(mission);
            boolean emitMissionResync = mission != null && !RwHandles.missionIsSkirmishField.getBoolean(mission);

            try {
                applyTickZeroExportSetup(engine, net, setup, gameMap, mission, aiDifficulty);
                RwHandles.outStreamStartBlockMethod.invoke(outStream, "gamesave");
                RwHandles.saverWriteStreamMethod.invoke(saver, outStream);
                RwHandles.outStreamEndBlockMethod.invoke(outStream, "gamesave");

                if (emitMissionResync) {
                    writeMissionResyncBlock(outStream, engine, saver);
                    return 1;
                }
                return 0;
            } finally {
                if (net != null) {
                    RwHandles.netUseSpRulesField.setBoolean(net, prevUseSpRules);
                }
                if (setup != null) {
                    RwHandles.setupSeedField.setInt(setup, prevSetupSeed);
                    RwHandles.setupAiDifficultyField.setInt(setup, prevSetupDiff);
                    RwHandles.setupFogModeField.setInt(setup, prevSetupFogMode);
                    RwHandles.setupRevealedMapField.setBoolean(setup, prevSetupRevealed);
                }
                if (mission != null) {
                    RwHandles.missionBriefingPendingField.setBoolean(mission, prevBriefingPending);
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
            RwHandles.setupSeedField.setInt(setup, RwHandles.globalSeedField.getInt(engine));
            RwHandles.setupAiDifficultyField.setInt(setup, aiDifficulty);
            if (gameMap != null) {
                boolean fogE = RwHandles.mapFogEnabledField.getBoolean(gameMap);
                boolean fogF = RwHandles.mapFogLosField.getBoolean(gameMap);
                boolean fogG = RwHandles.mapFogRevealedField.getBoolean(gameMap);
                int fogMode = !fogE ? 0 : (fogF ? 2 : 1);
                RwHandles.setupFogModeField.setInt(setup, fogMode);
                RwHandles.setupRevealedMapField.setBoolean(setup, fogG);
            }
        }
        if (net != null) {
            RwHandles.netUseSpRulesField.setBoolean(net, true);
        }
        if (mission != null) {
            RwHandles.missionBriefingPendingField.setBoolean(mission, false);
        }
    }

    private static void writeMissionResyncBlock(Object outStream, Object engine, Object saver) throws Throwable {
        Object tempStream = RwHandles.outStreamCtor.newInstance();
        RwHandles.saverWriteStreamMethod.invoke(saver, tempStream);
        RwHandles.outStreamFlushMethod.invoke(tempStream);
        byte[] saveBytes = (byte[]) RwHandles.outStreamToBytesMethod.invoke(tempStream);

        int startTick = RwHandles.tickField.getInt(engine);
        int startIgtMs = RwHandles.igtMsField.getInt(engine);
        float stepRate = EngineBridge.getLockstepDt(engine);

        RwHandles.outStreamStartBlockMethod.invoke(outStream, "resync");
        RwHandles.outStreamWriteIntMethod.invoke(outStream, Integer.valueOf(startTick));
        RwHandles.outStreamWriteIntMethod.invoke(outStream, Integer.valueOf(startTick));
        RwHandles.outStreamWriteIntMethod.invoke(outStream, Integer.valueOf(startIgtMs));
        RwHandles.outStreamWriteFloatMethod.invoke(outStream, Float.valueOf(stepRate));
        RwHandles.outStreamWriteFloatMethod.invoke(outStream, Float.valueOf(0.0f));
        RwHandles.outStreamWriteBytesMethod.invoke(outStream, saveBytes);
        RwHandles.outStreamEndBlockMethod.invoke(outStream, "resync");
    }

    static void writeReplayCommandBlock(Object outStream, int tick, Object rwCommand) throws IOException {
        if (!RwHandles.initialized || outStream == null || rwCommand == null) {
            throw new IOException("Invalid arguments for writeReplayCommandBlock");
        }
        try {
            RwHandles.outStreamStartBlockMethod.invoke(outStream, "rc");
            RwHandles.outStreamWriteIntMethod.invoke(outStream, Integer.valueOf(tick));
            RwHandles.cmdWriteStreamMethod.invoke(rwCommand, outStream);
            RwHandles.outStreamEndBlockMethod.invoke(outStream, "rc");
        } catch (Throwable t) {
            throw new IOException("Failed to write .replay 'rc' block at T" + tick + ": " + t.getMessage(), t);
        }
    }

    static void writeReplayChecksumBlock(Object outStream, int tick, long checksum) throws IOException {
        if (!RwHandles.initialized || outStream == null) {
            throw new IOException("Invalid arguments for writeReplayChecksumBlock");
        }
        try {
            RwHandles.outStreamStartBlockMethod.invoke(outStream, "cs");
            RwHandles.outStreamWriteIntMethod.invoke(outStream, Integer.valueOf(tick));
            RwHandles.outStreamWriteLongMethod.invoke(outStream, Long.valueOf(checksum));
            RwHandles.outStreamEndBlockMethod.invoke(outStream, "cs");
        } catch (Throwable t) {
            throw new IOException("Failed to write .replay 'cs' block at T" + tick + ": " + t.getMessage(), t);
        }
    }

    static void writeReplayWaitBlock(Object outStream, int targetTick) throws IOException {
        if (!RwHandles.initialized || outStream == null) {
            throw new IOException("Invalid arguments for writeReplayWaitBlock");
        }
        try {
            RwHandles.outStreamStartBlockMethod.invoke(outStream, "wait");
            RwHandles.outStreamWriteIntMethod.invoke(outStream, Integer.valueOf(targetTick));
            RwHandles.outStreamEndBlockMethod.invoke(outStream, "wait");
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
        if (!RwHandles.initialized || outStream == null) {
            throw new IOException("Invalid arguments for writeReplayEndAndMetaData");
        }
        try {
            RwHandles.outStreamStartBlockMethod.invoke(outStream, "end");
            RwHandles.outStreamEndBlockMethod.invoke(outStream, "end");

            RwHandles.outStreamStartBlockMethod.invoke(outStream, "endReplayMetaData");
            RwHandles.outStreamWriteByteMethod.invoke(outStream, Integer.valueOf(0));
            RwHandles.outStreamWriteIntMethod.invoke(outStream, Integer.valueOf(endTick));
            RwHandles.outStreamWriteIntMethod.invoke(outStream, Integer.valueOf(endIgtMs));
            RwHandles.outStreamWriteIntMethod.invoke(outStream, Integer.valueOf(commandCount));
            RwHandles.outStreamWriteIntMethod.invoke(outStream, Integer.valueOf(resyncCount));
            String metaJson = "{frames:" + endTick
                    + ",time:" + endIgtMs
                    + ",commandCount:" + commandCount
                    + ",resyncCount:" + resyncCount + "}";
            RwHandles.outStreamWriteUtfMethod.invoke(outStream, metaJson);
            RwHandles.outStreamEndBlockMethod.invoke(outStream, "endReplayMetaData");
            RwHandles.outStreamFlushMethod.invoke(outStream);
        } catch (Throwable t) {
            throw new IOException("Failed to write .replay footer: " + t.getMessage(), t);
        }
    }

    static int getReplayDesyncCount(Object engine) {
        if (!RwHandles.initialized || engine == null) {
            return 0;
        }
        try {
            Object replay = RwHandles.replayEngineField.get(engine);
            return replay != null ? RwHandles.replayDesyncCountField.getInt(replay) : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    static boolean isReplayHasGameSetup(Object engine) {
        if (!RwHandles.initialized || engine == null) {
            return false;
        }
        try {
            Object replay = RwHandles.replayEngineField.get(engine);
            return replay != null && RwHandles.replayHasGameSetupField.getBoolean(replay);
        } catch (Throwable t) {
            return false;
        }
    }
}
