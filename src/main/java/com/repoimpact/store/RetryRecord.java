package com.repoimpact.store;

import java.time.Instant;

/** The retry state of one piece of work: the latest failure, how many attempts were made and when the next one is due. */
public record RetryRecord(RetryKind kind, long runId, RetryState state, int attempt, int maxAttempts, FailureCategory category,
                          String reason, Instant nextRetryAt, Instant createdAt, Instant updatedAt) {
}
