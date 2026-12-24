package com.repoimpact.github;

/**
 * Where the commits of a pull request come from, as stated by GitHub in the (signature-checked) webhook.
 *
 * <p>Identity is decided by the numeric repository ids, never by names: names can be renamed, transferred or reused.
 * A pull request is from the same repository only if both ids are present and equal. Everything else, including a
 * deleted fork ({@code head.repo} is null) and a payload without ids, is "not known to be the same", and callers must
 * treat it as a fork.
 *
 * @param headRepository   {@code owner/name} of the head repository for display only; null when GitHub sent none
 * @param headRepositoryId numeric id of the head repository; null when unknown
 * @param baseRepositoryId numeric id of the base repository (the one the webhook belongs to); null when unknown
 */
public record PullRequestSource(String headRepository, Long headRepositoryId, Long baseRepositoryId) {

    /** Nothing is known: handled like a fork. */
    public static PullRequestSource unknown() {
        return new PullRequestSource(null, null, null);
    }

    /** Both ids are present, so the question "same repository?" has a real answer. */
    public boolean known() {
        return headRepositoryId != null && baseRepositoryId != null;
    }

    /** True only when the ids are known and equal. */
    public boolean sameRepository() {
        return known() && headRepositoryId.equals(baseRepositoryId);
    }
}
