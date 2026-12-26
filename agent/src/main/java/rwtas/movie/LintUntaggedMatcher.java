package rwtas.movie;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Package-private collaborator for {@link LintRemapResolver} implementing heuristic unit matching
 * for untagged {@code .replay} imports (sticky ID maps, co-selected type affinity, running ID offset,
 * and building/mobile/action intent constraints).
 */
final class LintUntaggedMatcher {

    static final String REASON_STICKY = "sticky_remap";
    static final String REASON_STICKY_DEAD = "sticky_remap_dead";
    static final String REASON_INFERRED = "inferred_replay_remap";

    private LintUntaggedMatcher() {
    }

    static UnitTracker.RemapMatch findBestUntaggedMatch(
            int tick,
            long origUid,
            TasCommand cmd,
            int desiredTeamId,
            boolean requireOrderable,
            boolean enemyTargetMode,
            UnitTracker tracker,
            List<UnitTracker.LiveUnitInfo> liveUnits,
            Map<Long, UnitTracker.LiveUnitInfo> liveById,
            Set<Long> seenUnitIds,
            Set<Long> claimedIds,
            MovieLinter.LintSessionState session) {
        if (session == null || liveUnits == null || liveUnits.isEmpty()) {
            return null;
        }
        Long origKey = Long.valueOf(origUid);
        Map<Long, Long> activeStickyMap = enemyTargetMode ? session.enemyStickyIdMap : session.stickyIdMap;
        Set<Long> activeClaimedTargets = enemyTargetMode
                ? session.enemyClaimedRemapTargets
                : session.claimedRemapTargets;

        if (activeStickyMap.containsKey(origKey)) {
            Long mapped = activeStickyMap.get(origKey);
            if (mapped != null) {
                UnitTracker.LiveUnitInfo live = liveById.get(mapped);
                if (live != null && (!requireOrderable || (live.orderable && !live.cannotBeOrdered))
                        && matchesTeamMode(live.teamId, desiredTeamId, enemyTargetMode)) {
                    String tag = tracker != null ? tracker.getTagForId(mapped.longValue()) : null;
                    return new UnitTracker.RemapMatch(mapped.longValue(), tag, REASON_STICKY, 0.0);
                }
                if (seenUnitIds != null && seenUnitIds.contains(mapped)) {
                    return null;
                }
            }
        }

        MovieLinter.UnitIntentProfile profile = session.profiles.get(origKey);
        boolean postT0Expected = session.maxT0UnitId > 0L && origUid > session.maxT0UnitId;
        Set<String> coSelectedTypes = collectCoSelectedTypes(origUid, cmd, desiredTeamId, liveById, session);

        long expectedId = origUid + (postT0Expected ? session.runningIdOffset : 0L);
        CandidateQuery query = new CandidateQuery(
                tick, cmd, desiredTeamId, requireOrderable, enemyTargetMode,
                claimedIds, activeClaimedTargets, profile, postT0Expected, coSelectedTypes, expectedId, session);
        UnitTracker.LiveUnitInfo best = selectBestCandidate(query, tracker, liveUnits);
        if (best == null) {
            return null;
        }

        Long bestKey = Long.valueOf(best.unitId);
        activeStickyMap.put(origKey, bestKey);
        activeClaimedTargets.add(bestKey);
        if (postT0Expected && !enemyTargetMode) {
            session.runningIdOffset = best.unitId - origUid;
            session.hasRunningOffset = true;
        }
        String tag = tracker != null ? tracker.getTagForId(best.unitId) : null;
        return new UnitTracker.RemapMatch(
                best.unitId, tag, REASON_INFERRED, (double) Math.abs(best.unitId - origUid));
    }

    private static final class CandidateQuery {
        final int tick;
        final TasCommand cmd;
        final int desiredTeamId;
        final boolean requireOrderable;
        final boolean enemyTargetMode;
        final Set<Long> claimedIds;
        final Set<Long> activeClaimedTargets;
        final MovieLinter.UnitIntentProfile profile;
        final boolean postT0Expected;
        final Set<String> coSelectedTypes;
        final long expectedId;
        final MovieLinter.LintSessionState session;

        CandidateQuery(
                int tick,
                TasCommand cmd,
                int desiredTeamId,
                boolean requireOrderable,
                boolean enemyTargetMode,
                Set<Long> claimedIds,
                Set<Long> activeClaimedTargets,
                MovieLinter.UnitIntentProfile profile,
                boolean postT0Expected,
                Set<String> coSelectedTypes,
                long expectedId,
                MovieLinter.LintSessionState session) {
            this.tick = tick;
            this.cmd = cmd;
            this.desiredTeamId = desiredTeamId;
            this.requireOrderable = requireOrderable;
            this.enemyTargetMode = enemyTargetMode;
            this.claimedIds = claimedIds;
            this.activeClaimedTargets = activeClaimedTargets;
            this.profile = profile;
            this.postT0Expected = postT0Expected;
            this.coSelectedTypes = coSelectedTypes;
            this.expectedId = expectedId;
            this.session = session;
        }
    }

    private static Set<String> collectCoSelectedTypes(
            long origUid,
            TasCommand cmd,
            int desiredTeamId,
            Map<Long, UnitTracker.LiveUnitInfo> liveById,
            MovieLinter.LintSessionState session) {
        Set<String> coSelectedTypes = new HashSet<String>();
        if (cmd == null) {
            return coSelectedTypes;
        }
        for (long partner : cmd.unitIds) {
            if (partner == origUid) {
                continue;
            }
            Long pKey = Long.valueOf(partner);
            Long resolvedPartner = session.stickyIdMap.containsKey(pKey)
                    ? session.stickyIdMap.get(pKey)
                    : pKey;
            if (resolvedPartner != null) {
                UnitTracker.LiveUnitInfo pLive = liveById.get(resolvedPartner);
                if (pLive != null && pLive.teamId == desiredTeamId) {
                    coSelectedTypes.add(pLive.unitType);
                }
            }
        }
        return coSelectedTypes;
    }

    private static UnitTracker.LiveUnitInfo selectBestCandidate(
            CandidateQuery q, UnitTracker tracker, List<UnitTracker.LiveUnitInfo> liveUnits) {
        UnitTracker.LiveUnitInfo best = null;
        long bestScore = Long.MAX_VALUE;
        for (UnitTracker.LiveUnitInfo cand : liveUnits) {
            if (!isEligibleCandidate(q, cand)) {
                continue;
            }
            long idDist = Math.abs(cand.unitId - q.expectedId);
            if (idDist > 250L) {
                continue;
            }
            UnitMetadata candMeta = tracker != null ? tracker.getById(cand.unitId) : null;
            if (q.postT0Expected
                    && q.session.hasRunningOffset
                    && !cand.building
                    && candMeta != null
                    && idDist > 30L
                    && (q.tick - candMeta.firstSeenTick) > 300) {
                continue;
            }
            long score = scoreCandidate(q, cand, candMeta, idDist);
            if (score < bestScore) {
                bestScore = score;
                best = cand;
            }
        }
        return best;
    }

    private static long scoreCandidate(
            CandidateQuery q, UnitTracker.LiveUnitInfo cand, UnitMetadata candMeta, long idDist) {
        long score = idDist * 20L;
        if (!q.coSelectedTypes.isEmpty() && q.coSelectedTypes.contains(cand.unitType)) {
            score -= 5000L;
        }
        if (candMeta != null && q.profile != null && q.profile.firstCommandTick < Integer.MAX_VALUE) {
            long ageDiff = Math.abs((long) q.profile.firstCommandTick - (long) candMeta.firstSeenTick);
            score += Math.min(2000L, ageDiff / 4L);
        }
        return score;
    }

    private static boolean isEligibleCandidate(CandidateQuery q, UnitTracker.LiveUnitInfo cand) {
        if (cand == null || !matchesTeamMode(cand.teamId, q.desiredTeamId, q.enemyTargetMode)) {
            return false;
        }
        if (q.requireOrderable && (!cand.orderable || cand.cannotBeOrdered)) {
            return false;
        }
        Long candKey = Long.valueOf(cand.unitId);
        if (q.claimedIds != null && q.claimedIds.contains(candKey)) {
            return false;
        }
        if (q.activeClaimedTargets.contains(candKey)
                || (!q.enemyTargetMode && q.session.directlyMatchedOriginalIds.contains(candKey))) {
            return false;
        }
        if (q.postT0Expected && cand.unitId <= q.session.maxT0UnitId) {
            return false;
        }
        if (!q.postT0Expected && q.session.t0UnitIds.contains(candKey) && q.session.allMovieUnitIds.contains(candKey)) {
            return false;
        }
        return matchesProfileAndCommandActions(q, cand);
    }

    private static boolean matchesProfileAndCommandActions(CandidateQuery q, UnitTracker.LiveUnitInfo cand) {
        if (q.profile != null) {
            if (q.profile.mustBeBuilding && !cand.building) {
                return false;
            }
            if (q.profile.mustBeMobile && cand.building) {
                return false;
            }
            if (!LintIntentAnalyzer.supportsAllProfileActions(cand.unitType, q.profile.actionIds, q.session)) {
                return false;
            }
        }
        if (q.cmd != null && q.cmd.actionId != null && !q.cmd.actionId.isEmpty()) {
            Set<String> sup = q.session.supportedActionsByUnitType.get(cand.unitType);
            if (sup != null && !sup.isEmpty() && !sup.contains(q.cmd.actionId)) {
                return false;
            }
        }
        return true;
    }

    static boolean matchesTeamMode(int candTeamId, int desiredTeamId, boolean enemyTargetMode) {
        return enemyTargetMode
                ? (candTeamId >= 0 && candTeamId != desiredTeamId)
                : (candTeamId == desiredTeamId);
    }
}
