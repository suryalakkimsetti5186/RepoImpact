package com.repoimpact.store;

import com.repoimpact.exec.ExecutionStatus;

/** How an active run ended. Counts come from the reconciliation of selected tests with the reports. */
public record ExecutionFinish(
        ExecutionStatus status,
        String reason,
        String buildTool,
        int selected,
        int executed,
        int passed,
        int failed,
        int errors,
        int skipped,
        int notRun,
        long durationMillis,
        String log,
        String error) {

    public ExecutionFinish {
        if (status == null || status.isActive() || status == ExecutionStatus.SUPERSEDED
                || status == ExecutionStatus.CANCELLED) {
            throw new IllegalArgumentException("a run ends in a result status (cancelling uses cancel), not " + status);
        }
    }

    /** A run that ended without any test results (all counts zero except {@code selected}, which are all not-run). */
    public static ExecutionFinish withoutResults(ExecutionStatus status, String reason, String buildTool, int selected,
                                                 long durationMillis, String log, String error) {
        return new ExecutionFinish(status, reason, buildTool, selected, 0, 0, 0, 0, 0, selected, durationMillis, log, error);
    }
}
