package rwtas.replay;

import rwtas.bridge.EngineBridge;
import rwtas.core.TasLogger;
import rwtas.movie.MovieHeader;
import rwtas.movie.RwtasCodec;
import rwtas.movie.TasCommand;
import rwtas.movie.TasMovie;

import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * Vanilla Rusted Warfare v1.15 {@code .replay} to editable {@code .rwtas} importer (v1.2.0).
 *
 * <p>Delegates binary stream parsing to RW's own {@code GameInputStream} / {@code GameSetup} /
 * {@code UnitWaypoint} classes isolated behind {@link EngineBridge}, filters player-team commands,
 * produces a clean editable {@link TasMovie}, and strictly refuses writing output inside the
 * read-only Steam Rusted Warfare directory.</p>
 */
public final class ReplayImporter {

    /** Abstraction over RW reflection parsing so ReplayImporter can be unit-tested offline. */
    public interface ReplayImportBackend {
        ParsedReplay parseReplay(
                File replayFile,
                Integer filterTeamOverride,
                boolean includeAllTeams,
                boolean includeSystemCommands) throws IOException;

        ReplayImportBackend LIVE = new ReplayImportBackend() {
            @Override
            public ParsedReplay parseReplay(
                    File replayFile,
                    Integer filterTeamOverride,
                    boolean includeAllTeams,
                    boolean includeSystemCommands) throws IOException {
                return EngineBridge.parseReplayFile(
                        replayFile, filterTeamOverride, includeAllTeams, includeSystemCommands);
            }
        };
    }

    /** Pure-data result returned by the binary `.replay` stream parser. */
    public static final class ParsedReplay {
        public final File sourceFile;
        public final String replayRwVersion;
        public final int replayGameCode;
        public final int replaySaveVersion;
        public final String mapPath;
        public final String mapName;
        public final String gameMode;
        public final boolean hasGameSetup;
        public final int initialSeed;
        public final int aiDifficulty;
        public final int initialIgtMs;
        public final boolean sandboxMode;
        public final int detectedPlayerTeamId;
        public final int filterTeamId;
        public final boolean includeAllTeams;
        public final int totalRcCommands;
        public final int skippedOtherTeamCommands;
        public final int skippedSystemOrNoOpCommands;
        public final int checksumBlocks;
        public final int resyncBlocks;
        public final int endTick;
        public final int endIgtMs;
        public final Map<Integer, Integer> commandsByTeam;
        public final List<TasCommand> importedCommands;
        public final List<String> warnings;

        public ParsedReplay(
                File sourceFile,
                String replayRwVersion,
                int replayGameCode,
                int replaySaveVersion,
                String mapPath,
                String mapName,
                String gameMode,
                boolean hasGameSetup,
                int initialSeed,
                int aiDifficulty,
                int detectedPlayerTeamId,
                int filterTeamId,
                boolean includeAllTeams,
                int totalRcCommands,
                int skippedOtherTeamCommands,
                int skippedSystemOrNoOpCommands,
                int checksumBlocks,
                int resyncBlocks,
                int endTick,
                int endIgtMs,
                Map<Integer, Integer> commandsByTeam,
                List<TasCommand> importedCommands,
                List<String> warnings) {
            this(
                    sourceFile,
                    replayRwVersion,
                    replayGameCode,
                    replaySaveVersion,
                    mapPath,
                    mapName,
                    gameMode,
                    hasGameSetup,
                    initialSeed,
                    aiDifficulty,
                    0,
                    false,
                    detectedPlayerTeamId,
                    filterTeamId,
                    includeAllTeams,
                    totalRcCommands,
                    skippedOtherTeamCommands,
                    skippedSystemOrNoOpCommands,
                    checksumBlocks,
                    resyncBlocks,
                    endTick,
                    endIgtMs,
                    commandsByTeam,
                    importedCommands,
                    warnings);
        }

        public ParsedReplay(
                File sourceFile,
                String replayRwVersion,
                int replayGameCode,
                int replaySaveVersion,
                String mapPath,
                String mapName,
                String gameMode,
                boolean hasGameSetup,
                int initialSeed,
                int aiDifficulty,
                int initialIgtMs,
                boolean sandboxMode,
                int detectedPlayerTeamId,
                int filterTeamId,
                boolean includeAllTeams,
                int totalRcCommands,
                int skippedOtherTeamCommands,
                int skippedSystemOrNoOpCommands,
                int checksumBlocks,
                int resyncBlocks,
                int endTick,
                int endIgtMs,
                Map<Integer, Integer> commandsByTeam,
                List<TasCommand> importedCommands,
                List<String> warnings) {
            this.sourceFile = sourceFile;
            this.replayRwVersion = replayRwVersion != null ? replayRwVersion : "1.15";
            this.replayGameCode = replayGameCode;
            this.replaySaveVersion = replaySaveVersion;
            this.mapPath = mapPath != null ? mapPath : "";
            this.mapName = (mapName != null && !mapName.isEmpty())
                    ? mapName
                    : MovieHeader.deriveMapName(this.mapPath);
            this.gameMode = (gameMode != null && !gameMode.isEmpty()) ? gameMode : "campaign";
            this.hasGameSetup = hasGameSetup;
            this.initialSeed = initialSeed;
            this.aiDifficulty = aiDifficulty;
            this.initialIgtMs = initialIgtMs;
            this.sandboxMode = sandboxMode;
            this.detectedPlayerTeamId = detectedPlayerTeamId;
            this.filterTeamId = filterTeamId;
            this.includeAllTeams = includeAllTeams;
            this.totalRcCommands = totalRcCommands;
            this.skippedOtherTeamCommands = skippedOtherTeamCommands;
            this.skippedSystemOrNoOpCommands = skippedSystemOrNoOpCommands;
            this.checksumBlocks = checksumBlocks;
            this.resyncBlocks = resyncBlocks;
            this.endTick = endTick;
            this.endIgtMs = endIgtMs;
            this.commandsByTeam = commandsByTeam != null
                    ? Collections.unmodifiableMap(new LinkedHashMap<Integer, Integer>(commandsByTeam))
                    : Collections.<Integer, Integer>emptyMap();
            this.importedCommands = importedCommands != null
                    ? Collections.unmodifiableList(new ArrayList<TasCommand>(importedCommands))
                    : Collections.<TasCommand>emptyList();
            this.warnings = warnings != null
                    ? Collections.unmodifiableList(new ArrayList<String>(warnings))
                    : Collections.<String>emptyList();
        }
    }

    /** Complete import outcome containing the constructed {@link TasMovie} and metadata summary. */
    public static final class ImportResult {
        public final ParsedReplay parsed;
        private final TasMovie movie;
        public final File outputFile;

        public ImportResult(ParsedReplay parsed, TasMovie movie, File outputFile) {
            this.parsed = parsed;
            this.movie = movie;
            this.outputFile = outputFile;
        }

        public TasMovie getMovie() {
            return movie;
        }

        public Map<String, Object> toTelemetryMap(boolean includeMovie) {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("ok", Boolean.TRUE);
            out.put("sourcePath", parsed.sourceFile != null ? parsed.sourceFile.getAbsolutePath() : "");
            out.put("outputPath", outputFile != null ? outputFile.getAbsolutePath() : "");
            out.put("rwVersion", parsed.replayRwVersion);
            out.put("rwGameCode", Integer.valueOf(parsed.replayGameCode));
            out.put("rwSaveVersion", Integer.valueOf(parsed.replaySaveVersion));
            out.put("mapPath", parsed.mapPath);
            out.put("mapName", parsed.mapName);
            out.put("gameMode", parsed.gameMode);
            out.put("hasGameSetup", Boolean.valueOf(parsed.hasGameSetup));
            out.put("initialSeed", Integer.valueOf(parsed.initialSeed));
            out.put("aiDifficulty", Integer.valueOf(parsed.aiDifficulty));
            out.put("initialIgtMs", Integer.valueOf(parsed.initialIgtMs));
            out.put("sandboxMode", Boolean.valueOf(parsed.sandboxMode));
            out.put("detectedPlayerTeamId", Integer.valueOf(parsed.detectedPlayerTeamId));
            out.put("filterTeamId", Integer.valueOf(parsed.filterTeamId));
            out.put("includeAllTeams", Boolean.valueOf(parsed.includeAllTeams));
            out.put("totalRcCommands", Integer.valueOf(parsed.totalRcCommands));
            out.put("importedCommands", Integer.valueOf(movie.getTotalCommandCount()));
            out.put("skippedOtherTeamCommands", Integer.valueOf(parsed.skippedOtherTeamCommands));
            out.put("skippedSystemOrNoOpCommands", Integer.valueOf(parsed.skippedSystemOrNoOpCommands));
            out.put("checksumBlocks", Integer.valueOf(parsed.checksumBlocks));
            out.put("resyncBlocks", Integer.valueOf(parsed.resyncBlocks));
            out.put("endTick", Integer.valueOf(parsed.endTick));
            out.put("endIgtMs", Integer.valueOf(parsed.endIgtMs));

            Map<String, Object> byTeam = new LinkedHashMap<String, Object>();
            for (Map.Entry<Integer, Integer> e : parsed.commandsByTeam.entrySet()) {
                byTeam.put(String.valueOf(e.getKey()), e.getValue());
            }
            out.put("commandsByTeam", byTeam);
            out.put("warnings", new ArrayList<Object>(parsed.warnings));

            if (includeMovie) {
                Map<String, Object> mvMap = new LinkedHashMap<String, Object>();
                mvMap.put("header", RwtasCodec.encodeHeader(movie.getHeader()));
                List<TasCommand> cmds = movie.getAllCommandsSorted();
                List<Object> cArr = new ArrayList<Object>(cmds.size());
                for (int i = 0; i < cmds.size(); i++) {
                    cArr.add(RwtasCodec.encodeCommand(cmds.get(i)));
                }
                mvMap.put("commands", cArr);
                out.put("movie", mvMap);
            }
            return out;
        }
    }

    private final ReplayImportBackend backend;

    public ReplayImporter() {
        this(ReplayImportBackend.LIVE);
    }

    public ReplayImporter(ReplayImportBackend backend) {
        this.backend = backend != null ? backend : ReplayImportBackend.LIVE;
    }

    /**
     * Parses a RW v1.15 {@code .replay} file into an editable {@link TasMovie}, optionally
     * saving it to {@code outputFile} (refusing any write inside Steam's RW directory).
     */
    public ImportResult importReplay(
            File replayFile,
            File outputFile,
            Integer filterTeamOverride,
            boolean includeAllTeams,
            boolean includeSystemCommands) throws IOException {
        if (replayFile == null || !replayFile.isFile()) {
            throw new IOException("Replay file does not exist: " + (replayFile != null ? replayFile.getPath() : "null"));
        }
        File safeOutput = null;
        if (outputFile != null) {
            if (ReplayExporter.isInsideSteamGameDirectory(outputFile)
                    || TasLogger.isInsideReadOnlyGameInstallDir(outputFile)) {
                throw new IOException(
                        "Refused to write imported .rwtas inside the read-only Steam Rusted Warfare directory: "
                                + outputFile.getAbsolutePath());
            }
            safeOutput = outputFile.getAbsoluteFile();
        }

        ParsedReplay parsed = backend.parseReplay(
                replayFile, filterTeamOverride, includeAllTeams, includeSystemCommands);

        int lastCmdTick = 0;
        for (int i = 0; i < parsed.importedCommands.size(); i++) {
            int t = parsed.importedCommands.get(i).tick;
            if (t > lastCmdTick) {
                lastCmdTick = t;
            }
        }
        int totalTicks = Math.max(parsed.endTick, parsed.importedCommands.isEmpty() ? 0 : (lastCmdTick + 1));

        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT);
        fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
        String createdUtc = fmt.format(new Date());

        MovieHeader header = new MovieHeader(
                MovieHeader.CURRENT_FORMAT_VERSION,
                parsed.replayRwVersion,
                parsed.replayGameCode > 0 ? parsed.replayGameCode : MovieHeader.RW_115_GAME_CODE,
                parsed.replaySaveVersion > 0 ? parsed.replaySaveVersion : MovieHeader.RW_115_SAVE_VERSION,
                parsed.mapPath,
                parsed.mapName,
                "",
                Collections.<MovieHeader.ModEntry>emptyList(),
                parsed.gameMode,
                parsed.initialSeed,
                1.0f,
                parsed.aiDifficulty,
                0,
                totalTicks,
                "RW-TAS Import",
                "Imported from " + replayFile.getName(),
                createdUtc);

        TasMovie movie = new TasMovie(header);
        for (int i = 0; i < parsed.importedCommands.size(); i++) {
            TasCommand cmd = parsed.importedCommands.get(i);
            if (cmd != null && !cmd.isNoOp()) {
                movie.addCommand(cmd);
            }
        }

        if (safeOutput != null) {
            RwtasCodec.writeFile(safeOutput, movie);
        }

        TasLogger.info("ReplayImporter parsed " + replayFile.getName()
                + ": map=" + parsed.mapName
                + " mode=" + parsed.gameMode
                + " seed=" + parsed.initialSeed + " (hasGameSetup=" + parsed.hasGameSetup + ")"
                + " aiDiff=" + parsed.aiDifficulty
                + " teamFilter=" + (parsed.includeAllTeams ? "ALL" : String.valueOf(parsed.filterTeamId))
                + " importedCmds=" + movie.getTotalCommandCount()
                + " (skippedOtherTeam=" + parsed.skippedOtherTeamCommands
                + ", totalRc=" + parsed.totalRcCommands + ")"
                + " endTick=" + totalTicks
                + (safeOutput != null ? (" saved=" + safeOutput.getAbsolutePath()) : ""));

        return new ImportResult(parsed, movie, safeOutput);
    }
}
