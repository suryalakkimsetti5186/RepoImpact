package com.repoimpact.pr;

import java.time.Instant;

/**
 * What RepoImpact remembers about the comment of one pull request. It is a cache of what GitHub holds: if it is lost,
 * the comment is found again by its marker. {@code error} is always redacted text.
 */
public record PrCommentState(
        String repository,
        int prNumber,
        Long commentId,
        String commentUrl,
        String bodyHash,
        long analysisId,
        String headSha,
        PrCommentStatus status,
        String error,
        int attempts,
        Instant createdAt,
        Instant updatedAt) {
}
