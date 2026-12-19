package com.repoimpact.github;

import com.repoimpact.github.WebhookResult.Outcome;
import com.repoimpact.store.AcceptResult;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemorySourceStore;
import com.repoimpact.store.RunRequest;
import com.repoimpact.store.SourceStore;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static com.repoimpact.github.SourcePayloads.forkPr;
import static com.repoimpact.github.SourcePayloads.sameRepoPr;
import static com.repoimpact.github.WebhookPayloadParserTest.A;
import static com.repoimpact.github.WebhookPayloadParserTest.B;
import static com.repoimpact.github.WebhookPayloadParserTest.push;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The order source -> acceptance -> dispatch, and what is (not) stored. */
class WebhookServiceSourceTest {

    private static final String SECRET = "s3cret";

    private final List<String> order = new ArrayList<>();
    private final List<WebhookEvent> analysed = new ArrayList<>();
    private final InMemorySourceStore sources = new InMemorySourceStore() {
        @Override
        public synchronized void save(String deliveryId, PullRequestSource source) {
            order.add("source");
            super.save(deliveryId, source);
        }
    };
    private final InMemoryAnalysisStore store = new InMemoryAnalysisStore() {
        @Override
        public synchronized AcceptResult accept(RunRequest r) {
            order.add("accept");
            return super.accept(r);
        }

        @Override
        public AcceptResult acceptEvent(RunRequest r) {
            order.add("accept");
            return super.acceptEvent(r);
        }
    };
    private final ImpactJob job = new ImpactJob(null, null) {
        @Override
        public void run(long runId, WebhookEvent event) {
            order.add("dispatch");
            analysed.add(event);
        }
    };

    private WebhookService service(SourceStore s, Set<String> allowed) {
        return new WebhookService(SECRET, allowed, store, job, Runnable::run, s);
    }

    private WebhookResult send(WebhookService svc, String event, String delivery, String json) {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        return svc.handle(event, delivery, WebhookSignature.sign(SECRET, body), body);
    }

    @Test
    void theSourceIsOnRecordBeforeTheRunIsAcceptedAndBeforeItIsDispatched() {
        assertEquals(Outcome.ACCEPTED, send(service(sources, Set.of()), "pull_request", "d1", sameRepoPr("opened", 3)).outcome());
        assertEquals(List.of("source", "accept", "dispatch"), order);
    }

    @Test
    void aForkSourceIsStoredAsAFork() {
        send(service(sources, Set.of()), "pull_request", "d1", forkPr("opened", 3));
        PullRequestSource s = sources.find("d1").orElseThrow();
        assertFalse(s.sameRepository());
        assertEquals("mallory/shop", s.headRepository());
        assertEquals(1, analysed.size());
    }

    @Test
    void aSameRepositorySourceIsStoredAsSame() {
        send(service(sources, Set.of()), "pull_request", "d1", sameRepoPr("synchronize", 3));
        assertTrue(sources.find("d1").orElseThrow().sameRepository());
    }

    @Test
    void pushesStoreNoSource() {
        send(service(sources, Set.of()), "push", "d1", push("refs/heads/main", A, B, false));
        assertTrue(sources.find("d1").isEmpty());
        assertEquals(List.of("accept", "dispatch"), order);
    }

    @Test
    void aRedeliveryNeverChangesTheStoredSource() {
        WebhookService svc = service(sources, Set.of());
        send(svc, "pull_request", "d1", forkPr("opened", 3));
        WebhookResult second = send(svc, "pull_request", "d1", sameRepoPr("opened", 3));
        assertEquals(Outcome.DUPLICATE, second.outcome());
        assertFalse(sources.find("d1").orElseThrow().sameRepository(), "the first answer stays");
        assertEquals(1, analysed.size());
    }

    @Test
    void refusedOrIgnoredDeliveriesStoreNothing() {
        WebhookService svc = service(sources, Set.of("other/repo"));
        assertEquals(Outcome.IGNORED, send(svc, "pull_request", "d1", sameRepoPr("opened", 3)).outcome());
        assertEquals(Outcome.IGNORED, send(service(sources, Set.of()), "pull_request", "d2", sameRepoPr("closed", 3)).outcome());
        byte[] body = sameRepoPr("opened", 3).getBytes(StandardCharsets.UTF_8);
        assertEquals(Outcome.UNAUTHORIZED, service(sources, Set.of()).handle("pull_request", "d3", "sha256=bad", body).outcome());
        assertTrue(sources.find("d1").isEmpty());
        assertTrue(sources.find("d2").isEmpty());
        assertTrue(sources.find("d3").isEmpty());
        assertTrue(order.isEmpty());
    }

    @Test
    void ifTheSourceCannotBeStoredNoRunIsAcceptedAndNothingIsDispatched() {
        SourceStore broken = new SourceStore() {
            @Override
            public void save(String deliveryId, PullRequestSource source) {
                throw new IllegalStateException("database down");
            }

            @Override
            public Optional<PullRequestSource> find(String deliveryId) {
                return Optional.empty();
            }
        };
        assertThrows(IllegalStateException.class, () -> send(service(broken, Set.of()), "pull_request", "d1", sameRepoPr("opened", 3)));
        assertTrue(store.recent(null, 10).isEmpty(), "no run exists without its source");
        assertTrue(analysed.isEmpty());
    }

    @Test
    void theOriginalFiveArgumentConstructorStillWorks() {
        WebhookService legacy = new WebhookService(SECRET, Set.of(), store, job, Runnable::run);
        assertEquals(Outcome.ACCEPTED, send(legacy, "pull_request", "d1", forkPr("opened", 3)).outcome());
        assertEquals(1, analysed.size());
    }

    @Test
    void aRunFailedAtDispatchKeepsItsSourceForTheRetry() {
        WebhookService svc = new WebhookService(SECRET, Set.of(), store, job, r -> {
            throw new java.util.concurrent.RejectedExecutionException("full");
        }, sources);
        assertEquals(Outcome.BUSY, send(svc, "pull_request", "d1", forkPr("opened", 3)).outcome());
        assertTrue(sources.find("d1").isPresent());
    }
}
