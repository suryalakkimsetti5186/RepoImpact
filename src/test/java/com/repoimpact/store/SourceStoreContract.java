package com.repoimpact.store;

import com.repoimpact.github.PullRequestSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Behaviour every {@link SourceStore} must have. */
final class SourceStoreContract {

    private SourceStoreContract() {
    }

    static void unknownDeliveryHasNoSource(SourceStore store) {
        assertTrue(store.find("nope").isEmpty());
    }

    static void savedSourceRoundTrips(SourceStore store) {
        store.save("d1", new PullRequestSource("mallory/shop", 200L, 100L));
        PullRequestSource s = store.find("d1").orElseThrow();
        assertEquals("mallory/shop", s.headRepository());
        assertEquals(200L, s.headRepositoryId().longValue());
        assertEquals(100L, s.baseRepositoryId().longValue());
        assertFalse(s.sameRepository());
    }

    static void nullsArePreserved(SourceStore store) {
        store.save("d1", PullRequestSource.unknown());
        PullRequestSource s = store.find("d1").orElseThrow();
        assertNull(s.headRepository());
        assertNull(s.headRepositoryId());
        assertNull(s.baseRepositoryId());
        assertFalse(s.known());
    }

    static void theFirstWriteWinsSoARedeliveryCannotChangeTheAnswer(SourceStore store) {
        store.save("d1", new PullRequestSource("acme/shop", 100L, 100L));
        store.save("d1", new PullRequestSource("mallory/shop", 200L, 100L));
        PullRequestSource s = store.find("d1").orElseThrow();
        assertTrue(s.sameRepository());
        assertEquals("acme/shop", s.headRepository());
    }

    static void deliveriesAreKeptApart(SourceStore store) {
        store.save("d1", new PullRequestSource("acme/shop", 100L, 100L));
        store.save("d2", new PullRequestSource("mallory/shop", 200L, 100L));
        assertTrue(store.find("d1").orElseThrow().sameRepository());
        assertFalse(store.find("d2").orElseThrow().sameRepository());
    }
}
