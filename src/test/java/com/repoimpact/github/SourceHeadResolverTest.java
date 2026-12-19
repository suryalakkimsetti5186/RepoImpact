package com.repoimpact.github;

import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemorySourceStore;
import com.repoimpact.store.RunRecord;
import com.repoimpact.store.RunRequest;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The answer the execution runner gets when it asks "where do these commits come from?". */
class SourceHeadResolverTest {

    private final InMemorySourceStore sources = new InMemorySourceStore();
    private final InMemoryAnalysisStore runs = new InMemoryAnalysisStore();
    private final SourceHeadResolver resolver = new SourceHeadResolver(sources);

    private RunRecord run(String delivery) {
        long id = runs.accept(RunRequest.from(new WebhookEvent(WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "feature",
                "a".repeat(40), "b".repeat(40), 3, "opened", delivery))).runId();
        return runs.find(id).orElseThrow();
    }

    @Test
    void aSameRepositoryPullRequestResolvesToTheBaseRepository() {
        sources.save("d1", new PullRequestSource("acme/shop", 100L, 100L));
        assertEquals(Optional.of("acme/shop"), resolver.headRepository(run("d1")));
    }

    @Test
    void aRenamedRepositoryStillResolvesToTheCurrentBaseName() {
        sources.save("d1", new PullRequestSource("acme/old-name", 100L, 100L));
        assertEquals(Optional.of("acme/shop"), resolver.headRepository(run("d1")));
    }

    @Test
    void aForkNeverResolvesToTheBaseNameEvenWhenTheNamesMatch() {
        sources.save("d1", new PullRequestSource("acme/shop", 200L, 100L));
        String value = resolver.headRepository(run("d1")).orElseThrow();
        assertEquals("fork:acme/shop", value);
        assertFalse(value.equalsIgnoreCase("acme/shop"));
    }

    @Test
    void aDifferentOwnerForkIsMarkedAsAFork() {
        sources.save("d1", new PullRequestSource("mallory/shop", 200L, 100L));
        assertEquals(Optional.of("fork:mallory/shop"), resolver.headRepository(run("d1")));
    }

    @Test
    void aDeletedForkWithKnownIdsIsStillAFork() {
        sources.save("d1", new PullRequestSource(null, 200L, 100L));
        String value = resolver.headRepository(run("d1")).orElseThrow();
        assertTrue(value.startsWith("fork:"));
    }

    @Test
    void anUnknownSourceResolvesToNothing() {
        sources.save("d1", PullRequestSource.unknown());
        assertTrue(resolver.headRepository(run("d1")).isEmpty());
        sources.save("d2", new PullRequestSource("acme/shop", 100L, null));
        assertTrue(resolver.headRepository(run("d2")).isEmpty());
    }

    @Test
    void aMissingSourceResolvesToNothing() {
        assertTrue(resolver.headRepository(run("never-stored")).isEmpty());
    }

    @Test
    void theLookupFollowsTheDeliveryOfTheRun() {
        sources.save("d1", new PullRequestSource("acme/shop", 100L, 100L));
        sources.save("d2", new PullRequestSource("mallory/shop", 200L, 100L));
        assertTrue(resolver.headRepository(run("d1")).get().equals("acme/shop"));
        assertTrue(resolver.headRepository(run("d2")).get().startsWith("fork:"));
    }
}
