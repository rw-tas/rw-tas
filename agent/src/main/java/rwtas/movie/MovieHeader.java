package rwtas.movie;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Editable {@code .rwtas} movie header metadata.
 */
public final class MovieHeader {

    public static final int CURRENT_FORMAT_VERSION = 1;
    public static final int RW_115_GAME_CODE = 176;
    public static final int RW_115_SAVE_VERSION = 96;

    public static final class ModEntry {
        public final String id;
        public final String name;
        public final String hash;

        public ModEntry(String id, String name, String hash) {
            this.id = id != null ? id : "";
            this.name = name != null ? name : "";
            this.hash = hash != null ? hash : "";
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof ModEntry)) {
                return false;
            }
            ModEntry o = (ModEntry) obj;
            return id.equals(o.id) && name.equals(o.name) && hash.equals(o.hash);
        }

        @Override
        public int hashCode() {
            int h = id.hashCode();
            h = 31 * h + name.hashCode();
            h = 31 * h + hash.hashCode();
            return h;
        }
    }

    private final int formatVersion;
    private final String rwVersion;
    private final int gameCode;
    private final int saveVersion;
    private final String mapPath;
    private final String mapName;
    private final String mapHash;
    private final List<ModEntry> mods;
    private final String gameMode;
    private int initialSeed;
    private final float fixedTickDt;
    private int aiDifficulty;
    private int rerecordCount;
    private int totalTicks;
    private String author;
    private String description;
    private final String createdUtc;

    public MovieHeader(
            int formatVersion,
            String rwVersion,
            int gameCode,
            int saveVersion,
            String mapPath,
            String mapName,
            String mapHash,
            List<ModEntry> mods,
            String gameMode,
            int initialSeed,
            float fixedTickDt,
            int aiDifficulty,
            int rerecordCount,
            int totalTicks,
            String author,
            String description,
            String createdUtc) {
        this.formatVersion = formatVersion > 0 ? formatVersion : CURRENT_FORMAT_VERSION;
        this.rwVersion = rwVersion != null ? rwVersion : "1.15";
        this.gameCode = gameCode > 0 ? gameCode : RW_115_GAME_CODE;
        this.saveVersion = saveVersion > 0 ? saveVersion : RW_115_SAVE_VERSION;
        this.mapPath = mapPath != null ? mapPath : "";
        this.mapName = (mapName != null && !mapName.isEmpty()) ? mapName : deriveMapName(this.mapPath);
        this.mapHash = mapHash != null ? mapHash : "";
        this.mods = mods != null
                ? Collections.unmodifiableList(new ArrayList<ModEntry>(mods))
                : Collections.<ModEntry>emptyList();
        this.gameMode = (gameMode != null && !gameMode.isEmpty()) ? gameMode : "campaign";
        this.initialSeed = initialSeed;
        this.fixedTickDt = fixedTickDt > 0.0f ? fixedTickDt : 1.0f;
        this.aiDifficulty = aiDifficulty;
        this.rerecordCount = Math.max(0, rerecordCount);
        this.totalTicks = Math.max(0, totalTicks);
        this.author = author != null ? author : "";
        this.description = description != null ? description : "";
        this.createdUtc = createdUtc != null ? createdUtc : "";
    }

    public static String deriveMapName(String mapPath) {
        if (mapPath == null || mapPath.isEmpty()) {
            return "";
        }
        int slash = Math.max(mapPath.lastIndexOf('/'), mapPath.lastIndexOf('\\'));
        String base = slash >= 0 ? mapPath.substring(slash + 1) : mapPath;
        if (base.endsWith(".tmx")) {
            base = base.substring(0, base.length() - 4);
        }
        return base;
    }

    public int getFormatVersion() {
        return formatVersion;
    }

    public String getRwVersion() {
        return rwVersion;
    }

    public int getGameCode() {
        return gameCode;
    }

    public int getSaveVersion() {
        return saveVersion;
    }

    public String getMapPath() {
        return mapPath;
    }

    public String getMapName() {
        return mapName;
    }

    public String getMapHash() {
        return mapHash;
    }

    public List<ModEntry> getMods() {
        return mods;
    }

    public String getGameMode() {
        return gameMode;
    }

    public synchronized int getInitialSeed() {
        return initialSeed;
    }

    public synchronized void setInitialSeed(int seed) {
        this.initialSeed = seed;
    }

    public float getFixedTickDt() {
        return fixedTickDt;
    }

    public synchronized int getAiDifficulty() {
        return aiDifficulty;
    }

    public synchronized void setAiDifficulty(int difficulty) {
        this.aiDifficulty = difficulty;
    }

    public synchronized int getRerecordCount() {
        return rerecordCount;
    }

    public synchronized void setRerecordCount(int count) {
        this.rerecordCount = Math.max(0, count);
    }

    public synchronized int incrementRerecordCount() {
        this.rerecordCount++;
        return this.rerecordCount;
    }

    public synchronized int getTotalTicks() {
        return totalTicks;
    }

    public synchronized void setTotalTicks(int ticks) {
        this.totalTicks = Math.max(0, ticks);
    }

    public synchronized void advanceTotalTicks(int tick) {
        if (tick > this.totalTicks) {
            this.totalTicks = tick;
        }
    }

    public synchronized String getAuthor() {
        return author;
    }

    public synchronized void setAuthor(String author) {
        this.author = author != null ? author : "";
    }

    public synchronized String getDescription() {
        return description;
    }

    public synchronized void setDescription(String description) {
        this.description = description != null ? description : "";
    }

    public String getCreatedUtc() {
        return createdUtc;
    }
}
