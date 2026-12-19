package com.repoimpact.github;

/**
 * A push or pull-request event reduced to what the analysis needs.
 *
 * @param kind       push or pull request
 * @param repository {@code owner/name}, validated
 * @param branch     pushed branch, or the pull request's head branch
 * @param baseSha    commit to compare against: the push's {@code before}, or the pull request's base commit;
 *                   null when the push created a branch (there is no previous commit)
 * @param headSha    the new tip
 * @param prNumber   pull request number, null for pushes
 * @param action     pull request action ({@code opened}, {@code synchronize}, {@code reopened}), null for pushes
 * @param deliveryId GitHub's unique id for this delivery ({@code X-GitHub-Delivery})
 */
public record WebhookEvent(
        Kind kind,
        String repository,
        String branch,
        String baseSha,
        String headSha,
        Integer prNumber,
        String action,
        String deliveryId) {

    public enum Kind { PUSH, PULL_REQUEST }
}
