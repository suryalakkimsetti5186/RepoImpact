package com.repoimpact.store;

import java.time.Instant;

/**
 * Proof that one worker owns one run (or one pull request comment) until {@code expiresAt}.
 *
 * <p>{@code owner} is unique for every acquisition, so a worker that lost its lease and a new owner of the same key can
 * never be confused with each other, even when they run in the same application instance. {@code expiresAt} is read from
 * the database clock when the lease is stored in a database; it is for display and logging only, and the decision whether a
 * lease is still valid is always taken by the store.
 */
public record Lease(String key, String owner, Instant expiresAt) {
}
