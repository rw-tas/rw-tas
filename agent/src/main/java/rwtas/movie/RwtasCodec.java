package rwtas.movie;

import rwtas.core.TasLogger;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.StringReader;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Human-readable, editable {@code .rwtas} serializer and parser (JSONL canonical output,
 * also accepts single-document JSON or JSONL with blank / {@code #} / {@code //} comment lines).
 */
public final class RwtasCodec {

    private RwtasCodec() {
    }

    public static void writeFile(File file, TasMovie movie) throws IOException {
        File absFile = file.getAbsoluteFile();
        File parent = absFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("Failed to create parent directory: " + parent.getAbsolutePath());
        }
        File tmp = new File(parent, absFile.getName() + ".tmp");
        try (BufferedWriter w = new BufferedWriter(
                new OutputStreamWriter(new FileOutputStream(tmp, false), StandardCharsets.UTF_8))) {
            write(w, movie);
        }
        if (absFile.exists() && !absFile.delete()) {
            // Fall back to direct overwrite if atomic rename target cannot be deleted on Windows.
            try (BufferedWriter w = new BufferedWriter(
                    new OutputStreamWriter(new FileOutputStream(absFile, false), StandardCharsets.UTF_8))) {
                write(w, movie);
            }
            if (tmp.exists() && !tmp.delete()) {
                TasLogger.warn("Failed to remove temporary movie file: " + tmp.getAbsolutePath());
            }
            return;
        }
        if (!tmp.renameTo(absFile)) {
            try (BufferedWriter w = new BufferedWriter(
                    new OutputStreamWriter(new FileOutputStream(absFile, false), StandardCharsets.UTF_8))) {
                write(w, movie);
            }
            if (tmp.exists() && !tmp.delete()) {
                TasLogger.warn("Failed to remove temporary movie file: " + tmp.getAbsolutePath());
            }
        }
    }

    public static TasMovie readFile(File file) throws IOException {
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            return read(r);
        }
    }

    public static String writeToString(TasMovie movie) {
        StringWriter sw = new StringWriter(1024);
        try {
            write(sw, movie);
        } catch (IOException ignored) {
        }
        return sw.toString();
    }

    public static TasMovie readFromString(String content) throws IOException {
        return read(new StringReader(content));
    }

    /** Writes canonical JSONL format: header line, unit metadata lines, tick-sorted command lines, checkpoints. */
    public static void write(Writer writer, TasMovie movie) throws IOException {
        BufferedWriter bw = (writer instanceof BufferedWriter) ? (BufferedWriter) writer : new BufferedWriter(writer);

        bw.write(MinimalJson.stringify(encodeHeader(movie.getHeader())));
        bw.newLine();

        List<UnitMetadata> units = movie.getAllUnitMetadata();
        for (int i = 0; i < units.size(); i++) {
            bw.write(MinimalJson.stringify(encodeUnit(units.get(i))));
            bw.newLine();
        }

        List<TasCommand> cmds = movie.getAllCommandsSorted();
        for (int i = 0; i < cmds.size(); i++) {
            bw.write(MinimalJson.stringify(encodeCommand(cmds.get(i))));
            bw.newLine();
        }

        for (Map.Entry<Integer, String> cp : movie.getCheckpoints().entrySet()) {
            Map<String, Object> obj = new LinkedHashMap<String, Object>();
            obj.put("record", "checkpoint");
            obj.put("tick", cp.getKey());
            obj.put("combinedSha256", cp.getValue());
            bw.write(MinimalJson.stringify(obj));
            bw.newLine();
        }
        bw.flush();
    }

    public static TasMovie read(Reader reader) throws IOException {
        BufferedReader br = (reader instanceof BufferedReader) ? (BufferedReader) reader : new BufferedReader(reader);
        List<String> nonEmptyLines = new ArrayList<String>();
        String line;
        while ((line = br.readLine()) != null) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//")) {
                continue;
            }
            nonEmptyLines.add(trimmed);
        }
        if (nonEmptyLines.isEmpty()) {
            throw new IOException("Empty .rwtas movie file");
        }

        // Check if file is a single multi-line JSON document (e.g. {"header":..., "commands":[...]})
        // vs JSONL (each non-empty line is a standalone JSON object with "record").
        try {
            Map<String, Object> firstObj = MinimalJson.parseObject(nonEmptyLines.get(0));
            if (firstObj.containsKey("record")) {
                return decodeJsonlLines(nonEmptyLines);
            }
            if (nonEmptyLines.size() == 1 && firstObj.containsKey("header")) {
                return decodeSingleDocument(firstObj);
            }
        } catch (IllegalArgumentException ignored) {
            // Fall through and try parsing the entire content as a single pretty-printed JSON document.
        }

        StringBuilder all = new StringBuilder();
        for (int i = 0; i < nonEmptyLines.size(); i++) {
            all.append(nonEmptyLines.get(i)).append('\n');
        }
        try {
            Map<String, Object> doc = MinimalJson.parseObject(all.toString());
            return decodeSingleDocument(doc);
        } catch (IllegalArgumentException e) {
            throw new IOException("Failed to parse .rwtas content: " + e.getMessage(), e);
        }
    }

    private static TasMovie decodeJsonlLines(List<String> lines) throws IOException {
        MovieHeader header = null;
        List<UnitMetadata> units = new ArrayList<UnitMetadata>();
        List<TasCommand> cmds = new ArrayList<TasCommand>();
        Map<Integer, String> checkpoints = new LinkedHashMap<Integer, String>();

        for (int i = 0; i < lines.size(); i++) {
            Map<String, Object> obj;
            try {
                obj = MinimalJson.parseObject(lines.get(i));
            } catch (IllegalArgumentException e) {
                throw new IOException("Invalid JSON on .rwtas line " + (i + 1) + ": " + e.getMessage(), e);
            }
            String rec = MinimalJson.getString(obj, "record", "");
            if ("header".equals(rec)) {
                header = decodeHeader(obj);
            } else if ("unit".equals(rec)) {
                units.add(decodeUnit(obj));
            } else if ("cmd".equals(rec) || "command".equals(rec)) {
                cmds.add(decodeCommand(obj));
            } else if ("checkpoint".equals(rec)) {
                int tick = MinimalJson.getInt(obj, "tick", -1);
                String sha = MinimalJson.getString(obj, "combinedSha256", "");
                if (tick >= 0 && !sha.isEmpty()) {
                    checkpoints.put(Integer.valueOf(tick), sha);
                }
            }
        }
        if (header == null) {
            throw new IOException("Missing header record in .rwtas file");
        }
        return assembleMovie(header, units, cmds, checkpoints);
    }

    @SuppressWarnings("unchecked")
    private static TasMovie decodeSingleDocument(Map<String, Object> doc) throws IOException {
        Map<String, Object> headerObj = MinimalJson.getObject(doc, "header");
        if (headerObj == null) {
            throw new IOException("Missing 'header' object in .rwtas document");
        }
        MovieHeader header = decodeHeader(headerObj);
        List<UnitMetadata> units = new ArrayList<UnitMetadata>();
        List<Object> unitArr = MinimalJson.getArray(doc, "units");
        if (unitArr != null) {
            for (int i = 0; i < unitArr.size(); i++) {
                if (unitArr.get(i) instanceof Map) {
                    units.add(decodeUnit((Map<String, Object>) unitArr.get(i)));
                }
            }
        }
        List<TasCommand> cmds = new ArrayList<TasCommand>();
        List<Object> cmdArr = MinimalJson.getArray(doc, "commands");
        if (cmdArr != null) {
            for (int i = 0; i < cmdArr.size(); i++) {
                if (cmdArr.get(i) instanceof Map) {
                    cmds.add(decodeCommand((Map<String, Object>) cmdArr.get(i)));
                }
            }
        }
        Map<Integer, String> checkpoints = new LinkedHashMap<Integer, String>();
        List<Object> cpArr = MinimalJson.getArray(doc, "checkpoints");
        if (cpArr != null) {
            for (int i = 0; i < cpArr.size(); i++) {
                if (cpArr.get(i) instanceof Map) {
                    Map<String, Object> cp = (Map<String, Object>) cpArr.get(i);
                    int tick = MinimalJson.getInt(cp, "tick", -1);
                    String sha = MinimalJson.getString(cp, "combinedSha256", "");
                    if (tick >= 0 && !sha.isEmpty()) {
                        checkpoints.put(Integer.valueOf(tick), sha);
                    }
                }
            }
        }
        return assembleMovie(header, units, cmds, checkpoints);
    }

    private static TasMovie assembleMovie(
            MovieHeader header,
            List<UnitMetadata> units,
            List<TasCommand> cmds,
            Map<Integer, String> checkpoints) {
        int savedTotalTicks = header.getTotalTicks();
        TasMovie movie = new TasMovie(header);
        for (int i = 0; i < units.size(); i++) {
            movie.registerUnit(units.get(i));
        }
        for (int i = 0; i < cmds.size(); i++) {
            movie.addCommand(cmds.get(i));
        }
        for (Map.Entry<Integer, String> cp : checkpoints.entrySet()) {
            movie.putCheckpoint(cp.getKey().intValue(), cp.getValue());
        }
        if (savedTotalTicks > header.getTotalTicks()) {
            header.setTotalTicks(savedTotalTicks);
        }
        return movie;
    }

    public static Map<String, Object> encodeHeader(MovieHeader h) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("record", "header");
        m.put("formatVersion", Integer.valueOf(h.getFormatVersion()));
        m.put("rwVersion", h.getRwVersion());
        m.put("gameCode", Integer.valueOf(h.getGameCode()));
        m.put("saveVersion", Integer.valueOf(h.getSaveVersion()));
        m.put("mapPath", h.getMapPath());
        m.put("mapName", h.getMapName());
        m.put("mapHash", h.getMapHash());

        List<Object> modsArr = new ArrayList<Object>();
        List<MovieHeader.ModEntry> mods = h.getMods();
        for (int i = 0; i < mods.size(); i++) {
            MovieHeader.ModEntry mod = mods.get(i);
            Map<String, Object> mm = new LinkedHashMap<String, Object>();
            mm.put("id", mod.id);
            mm.put("name", mod.name);
            mm.put("hash", mod.hash);
            modsArr.add(mm);
        }
        m.put("mods", modsArr);
        m.put("gameMode", h.getGameMode());
        m.put("initialSeed", Integer.valueOf(h.getInitialSeed()));
        m.put("fixedTickDt", Float.valueOf(h.getFixedTickDt()));
        m.put("aiDifficulty", Integer.valueOf(h.getAiDifficulty()));
        m.put("rerecordCount", Integer.valueOf(h.getRerecordCount()));
        m.put("totalTicks", Integer.valueOf(h.getTotalTicks()));
        if (!h.getAuthor().isEmpty()) {
            m.put("author", h.getAuthor());
        }
        if (!h.getDescription().isEmpty()) {
            m.put("description", h.getDescription());
        }
        if (!h.getCreatedUtc().isEmpty()) {
            m.put("createdUtc", h.getCreatedUtc());
        }
        return m;
    }

    @SuppressWarnings("unchecked")
    private static MovieHeader decodeHeader(Map<String, Object> m) {
        List<MovieHeader.ModEntry> mods = new ArrayList<MovieHeader.ModEntry>();
        List<Object> modsArr = MinimalJson.getArray(m, "mods");
        if (modsArr != null) {
            for (int i = 0; i < modsArr.size(); i++) {
                if (modsArr.get(i) instanceof Map) {
                    Map<String, Object> mm = (Map<String, Object>) modsArr.get(i);
                    mods.add(new MovieHeader.ModEntry(
                            MinimalJson.getString(mm, "id", ""),
                            MinimalJson.getString(mm, "name", ""),
                            MinimalJson.getString(mm, "hash", "")));
                }
            }
        }
        int fmtVer = MinimalJson.getInt(m, "formatVersion", MovieHeader.CURRENT_FORMAT_VERSION);
        if (fmtVer > MovieHeader.CURRENT_FORMAT_VERSION) {
            TasLogger.warn(".rwtas formatVersion=" + fmtVer
                    + " is newer than supported version " + MovieHeader.CURRENT_FORMAT_VERSION
                    + "; unknown fields will be ignored.");
        }
        return new MovieHeader(
                fmtVer,
                MinimalJson.getString(m, "rwVersion", "1.15"),
                MinimalJson.getInt(m, "gameCode", MovieHeader.RW_115_GAME_CODE),
                MinimalJson.getInt(m, "saveVersion", MovieHeader.RW_115_SAVE_VERSION),
                MinimalJson.getString(m, "mapPath", ""),
                MinimalJson.getString(m, "mapName", ""),
                MinimalJson.getString(m, "mapHash", ""),
                mods,
                MinimalJson.getString(m, "gameMode", "campaign"),
                MinimalJson.getInt(m, "initialSeed", 0),
                MinimalJson.getFloat(m, "fixedTickDt", 1.0f),
                MinimalJson.getInt(m, "aiDifficulty", 0),
                MinimalJson.getInt(m, "rerecordCount", 0),
                MinimalJson.getInt(m, "totalTicks", 0),
                MinimalJson.getString(m, "author", ""),
                MinimalJson.getString(m, "description", ""),
                MinimalJson.getString(m, "createdUtc", ""));
    }

    public static Map<String, Object> encodeUnit(UnitMetadata u) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("record", "unit");
        m.put("id", Long.valueOf(u.unitId));
        m.put("tag", u.tag);
        m.put("type", u.unitType);
        m.put("team", Integer.valueOf(u.teamId));
        m.put("tick", Integer.valueOf(u.firstSeenTick));
        m.put("x", Float.valueOf(u.spawnX));
        m.put("y", Float.valueOf(u.spawnY));
        return m;
    }

    private static UnitMetadata decodeUnit(Map<String, Object> m) {
        return new UnitMetadata(
                MinimalJson.getLong(m, "id", -1L),
                MinimalJson.getString(m, "tag", null),
                MinimalJson.getString(m, "type", "unknown"),
                MinimalJson.getInt(m, "team", 0),
                MinimalJson.getInt(m, "tick", 0),
                MinimalJson.getFloat(m, "x", 0.0f),
                MinimalJson.getFloat(m, "y", 0.0f));
    }

    public static Map<String, Object> encodeCommand(TasCommand c) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("record", "cmd");
        m.put("tick", Integer.valueOf(c.tick));
        if (c.seq > 0) {
            m.put("seq", Integer.valueOf(c.seq));
        }
        m.put("team", Integer.valueOf(c.teamId));
        if (c.commandingPlayerId != null) {
            m.put("player", c.commandingPlayerId);
        }
        if (c.unitIds.length > 0) {
            List<Object> ids = new ArrayList<Object>(c.unitIds.length);
            for (int i = 0; i < c.unitIds.length; i++) {
                ids.add(Long.valueOf(c.unitIds[i]));
            }
            m.put("units", ids);
        }
        if (c.unitTags != null && c.unitTags.length > 0) {
            List<Object> tags = new ArrayList<Object>(c.unitTags.length);
            for (int i = 0; i < c.unitTags.length; i++) {
                tags.add(c.unitTags[i]);
            }
            m.put("unitTags", tags);
        }
        if (c.waypoint != null) {
            m.put("wp", encodeWaypoint(c.waypoint));
        }
        if (c.actionId != null) {
            m.put("action", c.actionId);
        }
        if (c.actionX != null && c.actionY != null) {
            m.put("actionX", c.actionX);
            m.put("actionY", c.actionY);
        }
        if (c.actionTargetUnitId >= 0L) {
            m.put("actionTarget", Long.valueOf(c.actionTargetUnitId));
        }
        if (c.attackMode != null) {
            m.put("attackMode", c.attackMode);
        }
        if (c.rallyX != null && c.rallyY != null) {
            m.put("rallyX", c.rallyX);
            m.put("rallyY", c.rallyY);
        }
        if (c.stop) {
            m.put("stop", Boolean.TRUE);
        }
        if (c.addToQueue) {
            m.put("queue", Boolean.TRUE);
        }
        if (c.replaceActive) {
            m.put("replace", Boolean.TRUE);
        }
        if (c.stopOrUndo) {
            m.put("undo", Boolean.TRUE);
        }
        if (c.dedupWaypoint) {
            m.put("dedup", Boolean.TRUE);
        }
        if (c.sharedControlMask != 0) {
            m.put("sharedMask", Integer.valueOf(c.sharedControlMask));
        }
        if (c.systemCommand) {
            m.put("system", Boolean.TRUE);
            if (c.systemStepRate != 0.0f) {
                m.put("sysStepRate", Float.valueOf(c.systemStepRate));
            }
            if (c.systemFloatT != 0.0f) {
                m.put("sysFloatT", Float.valueOf(c.systemFloatT));
            }
            if (c.systemAction != 0) {
                m.put("sysAction", Integer.valueOf(c.systemAction));
            }
        }
        return m;
    }

    public static TasCommand decodeCommand(Map<String, Object> m) {
        int tick = MinimalJson.getInt(m, "tick", 0);
        int seq = MinimalJson.getInt(m, "seq", 0);
        int team = MinimalJson.getInt(m, "team", 0);
        Integer player = MinimalJson.getNullableInt(m, "player");

        long[] unitIds = new long[0];
        List<Object> uArr = MinimalJson.getArray(m, "units");
        if (uArr != null && !uArr.isEmpty()) {
            unitIds = new long[uArr.size()];
            for (int i = 0; i < uArr.size(); i++) {
                Object v = uArr.get(i);
                unitIds[i] = v instanceof Number ? ((Number) v).longValue() : -1L;
            }
        }

        String[] unitTags = null;
        List<Object> tArr = MinimalJson.getArray(m, "unitTags");
        if (tArr != null && !tArr.isEmpty()) {
            unitTags = new String[tArr.size()];
            for (int i = 0; i < tArr.size(); i++) {
                Object v = tArr.get(i);
                unitTags[i] = v != null ? v.toString() : null;
            }
        }

        Map<String, Object> wpObj = MinimalJson.getObject(m, "wp");
        TasWaypoint wp = wpObj != null ? decodeWaypoint(wpObj) : null;

        return new TasCommand(
                tick,
                seq,
                team,
                player,
                unitIds,
                unitTags,
                wp,
                MinimalJson.getString(m, "action", null),
                MinimalJson.getNullableFloat(m, "actionX"),
                MinimalJson.getNullableFloat(m, "actionY"),
                MinimalJson.getLong(m, "actionTarget", -1L),
                MinimalJson.getString(m, "attackMode", null),
                MinimalJson.getNullableFloat(m, "rallyX"),
                MinimalJson.getNullableFloat(m, "rallyY"),
                MinimalJson.getBoolean(m, "stop", false),
                MinimalJson.getBoolean(m, "queue", false),
                MinimalJson.getBoolean(m, "replace", false),
                MinimalJson.getBoolean(m, "undo", false),
                MinimalJson.getBoolean(m, "dedup", false),
                (short) MinimalJson.getInt(m, "sharedMask", 0),
                MinimalJson.getBoolean(m, "system", false),
                MinimalJson.getFloat(m, "sysStepRate", 0.0f),
                MinimalJson.getFloat(m, "sysFloatT", 0.0f),
                MinimalJson.getInt(m, "sysAction", 0));
    }

    private static Map<String, Object> encodeWaypoint(TasWaypoint wp) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("type", wp.type);
        if (wp.buildType != null) {
            m.put("buildType", wp.buildType);
            m.put("buildQueue", Integer.valueOf(wp.buildQueueIndex));
        } else if (wp.buildQueueIndex != 1) {
            m.put("buildQueue", Integer.valueOf(wp.buildQueueIndex));
        }
        m.put("x", Float.valueOf(wp.x));
        m.put("y", Float.valueOf(wp.y));
        if (wp.targetUnitId >= 0L) {
            m.put("targetUnit", Long.valueOf(wp.targetUnitId));
        }
        if (wp.forceHighPriority) {
            m.put("force", Boolean.TRUE);
        }
        if (Float.floatToIntBits(wp.extraX) != Float.floatToIntBits(-1.0f)
                || Float.floatToIntBits(wp.extraY) != Float.floatToIntBits(-1.0f)) {
            m.put("extraX", Float.valueOf(wp.extraX));
            m.put("extraY", Float.valueOf(wp.extraY));
        }
        if (wp.flagM) {
            m.put("flagM", Boolean.TRUE);
        }
        if (wp.addedByAction) {
            m.put("addedByAction", Boolean.TRUE);
        }
        if (wp.waypointActionId != null) {
            m.put("wpAction", wp.waypointActionId);
        }
        return m;
    }

    private static TasWaypoint decodeWaypoint(Map<String, Object> m) {
        return new TasWaypoint(
                MinimalJson.getString(m, "type", "move"),
                MinimalJson.getString(m, "buildType", null),
                MinimalJson.getInt(m, "buildQueue", 1),
                MinimalJson.getFloat(m, "x", 1.0f),
                MinimalJson.getFloat(m, "y", 1.0f),
                MinimalJson.getLong(m, "targetUnit", -1L),
                MinimalJson.getBoolean(m, "force", false),
                MinimalJson.getFloat(m, "extraX", -1.0f),
                MinimalJson.getFloat(m, "extraY", -1.0f),
                MinimalJson.getBoolean(m, "flagM", false),
                MinimalJson.getBoolean(m, "addedByAction", false),
                MinimalJson.getString(m, "wpAction", null));
    }
}
