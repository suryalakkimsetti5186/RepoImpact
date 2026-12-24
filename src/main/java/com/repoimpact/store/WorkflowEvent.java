package com.repoimpact.store;

import java.time.Instant;

/**
 * One recorded status change. Events are only ever appended, so they are the history of a run.
 *
 * @param kind       which run changed; this is also the pipeline stage
 * @param runId      id of the run in its own table (for TEST_IMPACT this is the analysis id)
 * @param analysisId the analysis the run belongs to, so one query returns the whole history of a pull request commit
 * @param fromStatus null when the run was created
 * @param reason     redacted and at most 1000 characters; null when there is nothing to say
 */
public record WorkflowEvent(
        long id,
        WorkflowKind kind,
        long runId,
        long analysisId,
        String fromStatus,
        String toStatus,
        String reason,
        Instant at) {
}
