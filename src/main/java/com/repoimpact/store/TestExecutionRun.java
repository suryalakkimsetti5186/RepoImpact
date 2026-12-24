package com.repoimpact.store;

import com.repoimpact.exec.ExecutionStatus;

import java.time.Instant;
import java.util.List;

/**
 * One request to execute the selected tests of an analysis, and what became of it. Rows are never overwritten by a
 * rerun: a new run is added and the earlier ones become SUPERSEDED.
 *
 * @param headSha         the exact analysed commit the tests run against
 * @param prNumber        null for pushes
 * @param reason          machine-friendly code and text for the status, already redacted
 * @param selectedTestIds Phase 5 test ids that were selected for this run
 * @param log             redacted tail of the build output; ADMIN-only through the API
 * @param error           redacted detail of an internal failure; ADMIN-only through the API
 */
public record TestExecutionRun(
        long id,
        long analysisId,
        String repository,
        Integer prNumber,
        String headSha,
        ExecutionStatus status,
        String reason,
        String buildTool,
        boolean includeOptional,
        List<String> selectedTestIds,
        int selected,
        int executed,
        int passed,
        int failed,
        int errors,
        int skipped,
        int notRun,
        Instant queuedAt,
        Instant startedAt,
        Instant finishedAt,
        Long durationMillis,
        String log,
        String error) {
}
