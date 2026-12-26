package rwtas.movie;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Package-private collaborator for {@link MovieLinter} responsible for static command-intent
 * profiling (used for untagged {@code .replay} imports), expected-actor metadata lookup,
 * identity verification, and symbolic {@code unitTags} backfilling.
 */
final class LintIntentAnalyzer {

    private LintIntentAnalyzer() {
    }

    /**
     * Scans all commands in {@code movie} together with Tick-0 live units to build per-unit
     * intent profiles (building vs. mobile constraints, action IDs, co-selections, T0 ID bounds).
     */
    static MovieLinter.LintSessionState buildSessionState(
            TasMovie movie, List<UnitTracker.LiveUnitInfo> t0Units) {
        MovieLinter.LintSessionState st = new MovieLinter.LintSessionState();
        if (t0Units != null) {
            for (UnitTracker.LiveUnitInfo u : t0Units) {
                if (u != null) {
                    st.t0UnitIds.add(Long.valueOf(u.unitId));
                    if (u.unitId > st.maxT0UnitId) {
                        st.maxT0UnitId = u.unitId;
                    }
                }
            }
        }
        if (movie == null) {
            return st;
        }
        for (TasCommand cmd : movie.getAllCommandsSorted()) {
            if (cmd != null) {
                profileCommand(st, cmd);
            }
        }
        return st;
    }

    private static void profileCommand(MovieLinter.LintSessionState st, TasCommand cmd) {
        for (int i = 0; i < cmd.unitIds.length; i++) {
            profileActorUnit(st, cmd, i);
        }
        if (cmd.waypoint != null && cmd.waypoint.targetUnitId >= 0L) {
            Long tidObj = Long.valueOf(cmd.waypoint.targetUnitId);
            MovieLinter.UnitIntentProfile tp = getOrCreateProfile(st, tidObj);
            if (cmd.tick < tp.firstCommandTick) {
                tp.firstCommandTick = cmd.tick;
            }
            if ("repair".equals(cmd.waypoint.type) && cmd.unitIds.length == 1
                    && st.t0UnitIds.contains(Long.valueOf(cmd.unitIds[0]))
                    && cmd.waypoint.targetUnitId > st.maxT0UnitId) {
                // Repair bay / builder repairing a newly constructed building
                tp.mustBeBuilding = true;
            }
        }
    }

    private static void profileActorUnit(MovieLinter.LintSessionState st, TasCommand cmd, int index) {
        Long idObj = Long.valueOf(cmd.unitIds[index]);
        st.allMovieUnitIds.add(idObj);
        MovieLinter.UnitIntentProfile p = getOrCreateProfile(st, idObj);
        if (cmd.tick < p.firstCommandTick) {
            p.firstCommandTick = cmd.tick;
        }
        if (cmd.actionId != null && !cmd.actionId.isEmpty()) {
            p.actionIds.add(cmd.actionId);
            if (cmd.actionId.startsWith("u_")) {
                p.mustBeBuilding = true;
            }
        }
        if (cmd.rallyX != null && cmd.rallyY != null) {
            p.mustBeBuilding = true;
        }
        if (cmd.waypoint != null && isMobileWaypointType(cmd.waypoint.type)) {
            p.mustBeMobile = true;
        }
        for (int j = 0; j < cmd.unitIds.length; j++) {
            if (j != index) {
                p.coSelectedIds.add(Long.valueOf(cmd.unitIds[j]));
            }
        }
    }

    private static boolean isMobileWaypointType(String wt) {
        return "move".equals(wt) || "attackMove".equals(wt) || "patrol".equals(wt)
                || "build".equals(wt) || "reclaim".equals(wt);
    }

    private static MovieLinter.UnitIntentProfile getOrCreateProfile(
            MovieLinter.LintSessionState st, Long idObj) {
        MovieLinter.UnitIntentProfile p = st.profiles.get(idObj);
        if (p == null) {
            p = new MovieLinter.UnitIntentProfile();
            st.profiles.put(idObj, p);
        }
        return p;
    }

    static boolean conflictsWithIntent(
            UnitTracker.LiveUnitInfo actual,
            TasCommand cmd,
            MovieLinter.UnitIntentProfile profile,
            MovieLinter.LintSessionState session) {
        if (actual == null) {
            return false;
        }
        if (profile != null) {
            if (profile.mustBeBuilding && !actual.building) {
                return true;
            }
            if (profile.mustBeMobile && actual.building) {
                return true;
            }
        }
        if (cmd != null && cmd.actionId != null && !cmd.actionId.isEmpty() && session != null) {
            Set<String> supported = session.supportedActionsByUnitType.get(actual.unitType);
            if (supported != null && !supported.isEmpty() && !supported.contains(cmd.actionId)) {
                return true;
            }
        }
        return false;
    }

    static boolean supportsAllProfileActions(
            String unitType, Set<String> actionIds, MovieLinter.LintSessionState session) {
        if (actionIds == null || actionIds.isEmpty() || session == null) {
            return true;
        }
        Set<String> supported = session.supportedActionsByUnitType.get(unitType);
        if (supported == null || supported.isEmpty()) {
            return true;
        }
        for (String aid : actionIds) {
            if (!supported.contains(aid)) {
                return false;
            }
        }
        return true;
    }

    static UnitMetadata lookupExpectedActorMetadata(
            TasMovie movie, long unitId, String tagHint, int commandTeamId) {
        UnitMetadata meta = lookupExpectedMetadata(movie, unitId, tagHint);
        if (meta != null
                && (tagHint == null || tagHint.isEmpty())
                && meta.teamId >= 0
                && meta.teamId != commandTeamId) {
            return null;
        }
        return meta;
    }

    static UnitMetadata lookupExpectedMetadata(TasMovie movie, long unitId, String tagHint) {
        if (movie == null) {
            return null;
        }
        UnitMetadata meta = movie.getUnitMetadata(unitId);
        if (meta == null && tagHint != null && !tagHint.isEmpty()) {
            meta = movie.findUnitMetadataByTag(tagHint);
        }
        return meta;
    }

    /**
     * Returns {@code true} when {@code actual} matches {@code expected}'s identity, allowing
     * legitimate neutral-unit captures ({@code expected.teamId < 0} captured onto {@code commandTeamId}).
     */
    static boolean isMatchingActorIdentity(
            UnitMetadata expected,
            UnitTracker.LiveUnitInfo actual,
            int commandTeamId,
            UnitTracker tracker,
            List<UnitTracker.LiveUnitInfo> liveUnits) {
        if (!expected.unitType.equals(actual.unitType)) {
            return false;
        }
        boolean teamMatches = expected.teamId == actual.teamId
                || (expected.teamId < 0 && actual.teamId == commandTeamId);
        if (!teamMatches) {
            return false;
        }
        if (expected.teamId == actual.teamId
                && tracker != null
                && expected.tag != null
                && !expected.tag.isEmpty()) {
            String liveTag = tracker.getTagForId(actual.unitId);
            if (liveTag != null && !liveTag.isEmpty() && !expected.tag.equals(liveTag)) {
                UnitTracker.RemapMatch sym = tracker.findBestMatchDetailed(expected, liveUnits, true, null);
                if (sym != null && "symbolic_tag".equals(sym.reason) && sym.unitId != actual.unitId) {
                    return false;
                }
            }
        }
        return true;
    }

    static String[] backfillUnitTags(
            long[] unitIds,
            String[] existingTags,
            int commandTeamId,
            UnitTracker tracker,
            Map<Long, UnitTracker.LiveUnitInfo> liveById,
            Set<Long> seenUnitIds) {
        String[] out = existingTags != null ? existingTags.clone() : new String[unitIds.length];
        boolean anyFilled = false;
        boolean anyPresent = false;
        for (int i = 0; i < unitIds.length; i++) {
            if (out[i] != null && !out[i].isEmpty()) {
                anyPresent = true;
                continue;
            }
            Long key = Long.valueOf(unitIds[i]);
            boolean knownLive = liveById.containsKey(key);
            boolean knownSeen = seenUnitIds != null && seenUnitIds.contains(key);
            if (knownLive || knownSeen) {
                UnitMetadata meta = tracker.getById(unitIds[i]);
                if (meta != null && meta.teamId >= 0 && meta.teamId != commandTeamId) {
                    continue;
                }
                String liveTag = tracker.getTagForId(unitIds[i]);
                if (liveTag != null && !liveTag.isEmpty()) {
                    out[i] = liveTag;
                    anyFilled = true;
                    anyPresent = true;
                }
            }
        }
        return (anyFilled && anyPresent) ? out : null;
    }
}
