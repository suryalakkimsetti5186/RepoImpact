package com.repoimpact.github;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PullRequestSourceTest {

    @Test
    void equalIdsMeanSameRepository() {
        PullRequestSource s = new PullRequestSource("acme/shop", 100L, 100L);
        assertTrue(s.known());
        assertTrue(s.sameRepository());
    }

    @Test
    void differentIdsMeanAForkEvenWithTheSameName() {
        PullRequestSource s = new PullRequestSource("acme/shop", 200L, 100L);
        assertTrue(s.known());
        assertFalse(s.sameRepository(), "names never decide, ids do");
    }

    @Test
    void aMissingIdMeansUnknownAndNeverSameRepository() {
        assertFalse(new PullRequestSource("acme/shop", null, 100L).known());
        assertFalse(new PullRequestSource("acme/shop", 100L, null).known());
        assertFalse(new PullRequestSource("acme/shop", null, 100L).sameRepository());
        assertFalse(new PullRequestSource("acme/shop", 100L, null).sameRepository());
    }

    @Test
    void unknownIsNotKnownAndNotSame() {
        PullRequestSource u = PullRequestSource.unknown();
        assertFalse(u.known());
        assertFalse(u.sameRepository());
    }
}
