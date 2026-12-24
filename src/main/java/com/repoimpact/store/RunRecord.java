package com.repoimpact.store;

import com.repoimpact.github.WebhookEvent;

import java.time.Instant;

/**
 * One analysis run as stored.
 *
 * @param baseSha        base commit named by the event (null for a new branch)
 * @param compareBaseSha commit the head was actually compared against (merge base for pull requests)
 * @param changedMethods number of added, modified and deleted methods
 * @param affectedMethods number of methods that may be affected
 * @param warnings       files that could not be analysed, one per line (empty when none)
 */
public record RunRecord(
        long id,
        String deliveryId,
        WebhookEvent.Kind kind,
        String repository,
        String branch,
        Integer prNumber,
        String baseSha,
        String compareBaseSha,
        String headSha,
        RunStatus status,
        String error,
        int changedFiles,
        int changedMethods,
        int affectedMethods,
        String warnings,
        Instant createdAt,
        Instant startedAt,
        Instant finishedAt) {
}
