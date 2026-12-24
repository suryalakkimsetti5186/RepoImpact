package com.repoimpact.pr;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Behaviour every {@link PrCommentStore} must have; run against the in-memory and the JDBC implementation. */
final class PrCommentStoreContract {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

    private PrCommentStoreContract() {
    }

    static PrCommentState state(String repo, int pr, long analysis, Long commentId, PrCommentStatus status, String error) {
        return new PrCommentState(repo, pr, commentId, commentId == null ? null : "https://example.test/c/" + commentId,
                "hash" + analysis, analysis, "b".repeat(40), status, error, 1, T0, T0.plusSeconds(analysis));
    }

    static void unknownPullRequestHasNoState(PrCommentStore store) {
        assertTrue(store.find("acme/shop", 3).isEmpty());
    }

    static void savedStateRoundTrips(PrCommentStore store) {
        assertTrue(store.save(state("acme/shop", 3, 5, 77L, PrCommentStatus.POSTED, null)));
        PrCommentState s = store.find("acme/shop", 3).orElseThrow();
        assertEquals(77L, s.commentId().longValue());
        assertEquals("https://example.test/c/77", s.commentUrl());
        assertEquals("hash5", s.bodyHash());
        assertEquals(5L, s.analysisId());
        assertEquals("b".repeat(40), s.headSha());
        assertEquals(PrCommentStatus.POSTED, s.status());
        assertNull(s.error());
        assertEquals(1, s.attempts());
        assertEquals(T0, s.createdAt());
        assertEquals(T0.plusSeconds(5), s.updatedAt());
    }

    static void aSecondSaveReplacesTheFirstForTheSamePullRequest(PrCommentStore store) {
        store.save(state("acme/shop", 3, 5, 77L, PrCommentStatus.POSTED, null));
        assertTrue(store.save(state("acme/shop", 3, 6, 77L, PrCommentStatus.UPDATED, null)));
        PrCommentState s = store.find("acme/shop", 3).orElseThrow();
        assertEquals(PrCommentStatus.UPDATED, s.status());
        assertEquals(6L, s.analysisId());
        assertTrue(store.save(state("acme/shop", 3, 6, 77L, PrCommentStatus.UNCHANGED, null)), "the same analysis may save again");
        assertEquals(PrCommentStatus.UNCHANGED, store.find("acme/shop", 3).orElseThrow().status());
    }

    static void anOlderAnalysisCannotOverwriteANewerOne(PrCommentStore store) {
        store.save(state("acme/shop", 3, 9, 77L, PrCommentStatus.UPDATED, null));
        assertFalse(store.save(state("acme/shop", 3, 4, 78L, PrCommentStatus.POSTED, null)));
        PrCommentState s = store.find("acme/shop", 3).orElseThrow();
        assertEquals(9L, s.analysisId());
        assertEquals(77L, s.commentId().longValue());
    }

    static void pullRequestsAndRepositoriesAreKeptApart(PrCommentStore store) {
        store.save(state("acme/shop", 3, 1, 10L, PrCommentStatus.POSTED, null));
        store.save(state("acme/shop", 4, 2, 11L, PrCommentStatus.POSTED, null));
        store.save(state("acme/other", 3, 3, 12L, PrCommentStatus.POSTED, null));
        assertEquals(10L, store.find("acme/shop", 3).orElseThrow().commentId().longValue());
        assertEquals(11L, store.find("acme/shop", 4).orElseThrow().commentId().longValue());
        assertEquals(12L, store.find("acme/other", 3).orElseThrow().commentId().longValue());
    }

    static void aFailureCanBeStoredWithoutACommentId(PrCommentStore store) {
        assertTrue(store.save(state("acme/shop", 3, 5, null, PrCommentStatus.FAILED, "GitHub answered 403")));
        PrCommentState s = store.find("acme/shop", 3).orElseThrow();
        assertNull(s.commentId());
        assertNull(s.commentUrl());
        assertEquals("GitHub answered 403", s.error());
        assertEquals(PrCommentStatus.FAILED, s.status());
    }

    static void aKnownCommentIdIsKeptWhenOnlyTheErrorChanges(PrCommentStore store) {
        store.save(state("acme/shop", 3, 5, 77L, PrCommentStatus.POSTED, null));
        store.save(new PrCommentState("acme/shop", 3, 77L, "https://example.test/c/77", "hash5", 6, "c".repeat(40),
                PrCommentStatus.FAILED, "temporary", 2, T0, T0.plusSeconds(9)));
        PrCommentState s = store.find("acme/shop", 3).orElseThrow();
        assertEquals(77L, s.commentId().longValue());
        assertEquals(2, s.attempts());
        assertEquals("c".repeat(40), s.headSha());
    }
}
