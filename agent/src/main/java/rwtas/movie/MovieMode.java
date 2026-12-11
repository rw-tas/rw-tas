package rwtas.movie;

/**
 * Active timeline authoring/execution mode for {@code .rwtas} movies.
 */
public enum MovieMode {
    /** No movie active (normal Phase 1/2 tick control and savestates). */
    OFF,
    /** Recording fresh player commands; loading a savestate truncates {@code >= K} and increments rerecords. */
    RECORD,
    /** Strictly read-only playback; manual player orders are blocked and savestate loads never mutate the movie. */
    PLAYBACK,
    /** Playback + live branching; loading a savestate or staging new player input truncates {@code >= K} and increments rerecords. */
    READ_WRITE;

    public static MovieMode parseOrDefault(String value, MovieMode fallback) {
        if (value == null || value.trim().isEmpty()) {
            return fallback;
        }
        String norm = value.trim().toUpperCase(java.util.Locale.ROOT).replace('-', '_').replace('+', '_');
        if ("OFF".equals(norm) || "NONE".equals(norm)) {
            return OFF;
        }
        if ("RECORD".equals(norm) || "REC".equals(norm)) {
            return RECORD;
        }
        if ("PLAYBACK".equals(norm) || "PLAY".equals(norm) || "READ_ONLY".equals(norm) || "RO".equals(norm)) {
            return PLAYBACK;
        }
        if ("READ_WRITE".equals(norm) || "READWRITE".equals(norm) || "RW".equals(norm)) {
            return READ_WRITE;
        }
        return fallback;
    }

    public String shortLabel() {
        switch (this) {
            case RECORD:
                return "REC";
            case PLAYBACK:
                return "PLAY";
            case READ_WRITE:
                return "R+W";
            default:
                return "OFF";
        }
    }
}
