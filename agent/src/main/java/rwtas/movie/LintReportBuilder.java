package rwtas.movie;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Package-private collaborator for {@link MovieLinter} responsible for encoding lint reports,
 * status summaries, issue/checkpoint maps, proposed command lists, and checkpoint merging.
 */
final class LintReportBuilder {

    private LintReportBuilder() {
    }

    static Map<String, Object> issueToMap(MovieLinter.LintIssue issue) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("tick", Integer.valueOf(issue.tick));
        m.put("seq", Integer.valueOf(issue.seq));
        m.put("severity", issue.severity);
        m.put("category", issue.category);
        m.put("field", issue.field);
        if (issue.unitId >= 0L) {
            m.put("unitId", Long.valueOf(issue.unitId));
        }
        if (issue.expectedTag != null) {
            m.put("expectedTag", issue.expectedTag);
        }
        if (issue.expectedType != null) {
            m.put("expectedType", issue.expectedType);
        }
        if (issue.actualType != null) {
            m.put("actualType", issue.actualType);
        }
        if (issue.hasProposal()) {
            m.put("proposedUnitId", Long.valueOf(issue.proposedUnitId));
            if (issue.proposedTag != null) {
                m.put("proposedTag", issue.proposedTag);
            }
            if (issue.matchReason != null) {
                m.put("matchReason", issue.matchReason);
            }
        }
        m.put("detail", issue.detail != null ? issue.detail : "");
        return m;
    }

    static Map<String, Object> checkpointToMap(MovieLinter.CheckpointCheck cp) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("tick", Integer.valueOf(cp.tick));
        if (cp.expectedSha256 != null) {
            m.put("expectedSha256", cp.expectedSha256);
        }
        m.put("actualSha256", cp.actualSha256);
        m.put("status", cp.expectedSha256 == null ? "captured" : (cp.matched ? "matched" : "mismatch"));
        m.put("matched", Boolean.valueOf(cp.matched));
        return m;
    }

    static Map<String, Object> buildStatusSummary(
            boolean active,
            int currentTick,
            int endTick,
            boolean applyOnComplete,
            List<MovieLinter.LintIssue> activeIssues,
            MovieLinter.LintReport lastReport) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("active", Boolean.valueOf(active));
        m.put("currentTick", Integer.valueOf(currentTick));
        m.put("endTick", Integer.valueOf(endTick));
        m.put("apply", Boolean.valueOf(applyOnComplete));
        m.put("hasReport", Boolean.valueOf(lastReport != null));
        m.put("completed", Boolean.valueOf(lastReport != null && lastReport.completed && !lastReport.cancelled));
        m.put("applied", Boolean.valueOf(lastReport != null && lastReport.applied));
        m.put("issueCount", Integer.valueOf(
                active ? activeIssues.size() : (lastReport != null ? lastReport.issues.size() : 0)));
        m.put("remappableCount", Integer.valueOf(
                active ? countProposals(activeIssues)
                        : (lastReport != null ? lastReport.getRemappableIssueCount() : 0)));
        m.put("checkpointMismatchCount", Integer.valueOf(
                lastReport != null ? lastReport.getCheckpointMismatchCount() : 0));
        return m;
    }

    static Map<String, Object> buildReportMap(
            boolean active,
            int currentTick,
            int endTick,
            int commandsChecked,
            int remappedCommandCount,
            long startNanos,
            List<MovieLinter.LintIssue> activeIssues,
            List<MovieLinter.CheckpointCheck> activeCheckpoints,
            MovieLinter.LintReport lastReport,
            boolean includeProposedCommands) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("active", Boolean.valueOf(active));
        m.put("currentTick", Integer.valueOf(currentTick));
        m.put("endTick", Integer.valueOf(endTick));
        if (active || lastReport == null) {
            m.put("completed", Boolean.FALSE);
            m.put("cancelled", Boolean.FALSE);
            m.put("applied", Boolean.FALSE);
            m.put("commandsChecked", Integer.valueOf(commandsChecked));
            m.put("remappedCommandCount", Integer.valueOf(remappedCommandCount));
            m.put("issueCount", Integer.valueOf(activeIssues.size()));
            m.put("remappableCount", Integer.valueOf(countProposals(activeIssues)));
            m.put("checkpointCheckedCount", Integer.valueOf(activeCheckpoints.size()));
            m.put("checkpointMismatchCount", Integer.valueOf(0));
            m.put("elapsedMs", Long.valueOf(active ? Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L) : 0L));
            m.put("issues", encodeIssues(activeIssues));
            m.put("checkpoints", encodeCheckpoints(activeCheckpoints));
            return m;
        }
        m.put("completed", Boolean.valueOf(lastReport.completed));
        m.put("cancelled", Boolean.valueOf(lastReport.cancelled));
        m.put("applied", Boolean.valueOf(lastReport.applied));
        m.put("commandsChecked", Integer.valueOf(lastReport.commandsChecked));
        m.put("remappedCommandCount", Integer.valueOf(lastReport.remappedCommandCount));
        m.put("tagsBackfilledCount", Integer.valueOf(lastReport.tagsBackfilledCount));
        m.put("issueCount", Integer.valueOf(lastReport.issues.size()));
        m.put("remappableCount", Integer.valueOf(lastReport.getRemappableIssueCount()));
        m.put("checkpointCheckedCount", Integer.valueOf(lastReport.checkpoints.size()));
        m.put("checkpointMismatchCount", Integer.valueOf(lastReport.getCheckpointMismatchCount()));
        m.put("elapsedMs", Long.valueOf(lastReport.elapsedMs));
        m.put("issues", encodeIssues(lastReport.issues));
        m.put("checkpoints", encodeCheckpoints(lastReport.checkpoints));
        m.put("proposedCommandCount", Integer.valueOf(lastReport.proposedCommands.size()));
        if (includeProposedCommands) {
            List<Object> arr = new ArrayList<Object>(lastReport.proposedCommands.size());
            for (TasCommand cmd : lastReport.proposedCommands) {
                arr.add(RwtasCodec.encodeCommand(cmd));
            }
            m.put("proposedCommands", arr);
        }
        return m;
    }

    static List<TasCommand> assembleProposedCommands(TasMovie movie, Map<String, TasCommand> remappedByTickSeq) {
        List<TasCommand> proposedAll = new ArrayList<TasCommand>();
        if (movie == null) {
            return proposedAll;
        }
        for (TasCommand c : movie.getAllCommandsSorted()) {
            TasCommand replacement = remappedByTickSeq.get(c.tick + ":" + c.seq);
            proposedAll.add(replacement != null ? replacement : c);
        }
        return proposedAll;
    }

    static int findEarliestRemapTick(List<MovieLinter.LintIssue> issues) {
        if (issues == null || issues.isEmpty()) {
            return -1;
        }
        int earliest = Integer.MAX_VALUE;
        for (MovieLinter.LintIssue iss : issues) {
            if (iss != null && iss.hasProposal() && iss.tick < earliest) {
                earliest = iss.tick;
            }
        }
        return earliest == Integer.MAX_VALUE ? -1 : earliest;
    }

    /**
     * Merges computed dry-run checkpoints into {@code movie}.
     * When commands were remapped starting at {@code earliestEditedTick >= 0}, only checkpoints
     * strictly before {@code earliestEditedTick} are written so existing valid checkpoints at or
     * after the repaired tick are not overwritten with stale pre-remap hashes.
     */
    static int mergeAppliedCheckpoints(
            TasMovie movie,
            Map<Integer, String> computedCheckpoints,
            int remappedCommands,
            int earliestEditedTick) {
        if (movie == null || computedCheckpoints == null || computedCheckpoints.isEmpty()) {
            return 0;
        }
        if (remappedCommands <= 0 || earliestEditedTick < 0) {
            movie.replaceCheckpoints(computedCheckpoints);
            return computedCheckpoints.size();
        }
        int written = 0;
        for (Map.Entry<Integer, String> e : computedCheckpoints.entrySet()) {
            if (e.getKey() != null && e.getKey().intValue() < earliestEditedTick
                    && e.getValue() != null && !e.getValue().isEmpty()) {
                movie.putCheckpoint(e.getKey().intValue(), e.getValue());
                written++;
            }
        }
        return written;
    }

    static int countProposals(List<MovieLinter.LintIssue> issues) {
        int n = 0;
        for (MovieLinter.LintIssue issue : issues) {
            if (issue.hasProposal()) {
                n++;
            }
        }
        return n;
    }

    static List<Object> encodeIssues(List<MovieLinter.LintIssue> issues) {
        List<Object> arr = new ArrayList<Object>(issues.size());
        for (MovieLinter.LintIssue issue : issues) {
            arr.add(issue.toMap());
        }
        return arr;
    }

    static List<Object> encodeCheckpoints(List<MovieLinter.CheckpointCheck> cps) {
        List<Object> arr = new ArrayList<Object>(cps.size());
        for (MovieLinter.CheckpointCheck cp : cps) {
            arr.add(cp.toMap());
        }
        return arr;
    }

    static String shortHash(String h) {
        return h != null && h.length() > 12 ? h.substring(0, 12) : String.valueOf(h);
    }
}
