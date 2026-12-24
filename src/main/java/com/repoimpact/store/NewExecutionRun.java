package com.repoimpact.store;

import com.repoimpact.exec.ExecutionStatus;

import java.util.List;

/**
 * A run to register. {@code status} is QUEUED for a run that will be executed, or a final status (NOT_EXECUTED) for a
 * run that was decided without executing anything; a final run is stored as finished at once.
 */
public record NewExecutionRun(
        long analysisId,
        String repository,
        Integer prNumber,
        String headSha,
        boolean includeOptional,
        ExecutionStatus status,
        String reason,
        List<String> selectedTestIds) {

    public NewExecutionRun {
        if (status == null || status.isActive() && status != ExecutionStatus.QUEUED || status == ExecutionStatus.SUPERSEDED) {
            throw new IllegalArgumentException("a new run is QUEUED or already final, not " + status);
        }
        selectedTestIds = selectedTestIds == null ? List.of() : List.copyOf(selectedTestIds);
    }
}
