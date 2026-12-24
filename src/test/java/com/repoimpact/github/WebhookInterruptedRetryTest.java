package com.repoimpact.github;

import com.repoimpact.github.WebhookResult.Outcome;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemorySourceStore;
import com.repoimpact.store.RunStatus;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static com.repoimpact.github.SourcePayloads.sameRepoPr;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A webhook redelivered after a restart retries the analysis that was interrupted, once, and nothing else. */
class WebhookInterruptedRetryTest {

    private static final String SECRET = "s3cret";

    private final InMemoryAnalysisStore store = new InMemoryAnalysisStore();
    private final List<Long> analysed = new ArrayList<>();
    private final ImpactJob job = new ImpactJob(null, null) {
        @Override
        public void run(long runId, WebhookEvent event) {
            analysed.add(runId);
        }
    };
    private final WebhookService service =
            new WebhookService(SECRET, Set.of(), store, job, Runnable::run, new InMemorySourceStore());

    private WebhookResult send(String delivery) {
        byte[] body = sameRepoPr("opened", 3).getBytes(StandardCharsets.UTF_8);
        return service.handle("pull_request", delivery, WebhookSignature.sign(SECRET, body), body);
    }

    @Test
    void aRedeliveryRetriesAnInterruptedAnalysisExactlyOnce() {
        assertEquals(Outcome.ACCEPTED, send("d1").outcome());
        long id = analysed.get(0);
        store.markRunning(id);
        store.interruptRunningBefore(Instant.now().plusSeconds(60), "INTERRUPTED: restart");
        assertEquals(RunStatus.INTERRUPTED, store.find(id).orElseThrow().status());

        assertEquals(Outcome.ACCEPTED, send("d1").outcome());
        assertEquals(List.of(id, id), analysed);
        assertEquals(RunStatus.PENDING, store.find(id).orElseThrow().status());

        assertEquals(Outcome.DUPLICATE, send("d1").outcome(), "a second redelivery of a pending run is a duplicate");
        assertEquals(2, analysed.size());
    }

    @Test
    void aRedeliveryOfARunningOrCompletedAnalysisStaysADuplicate() {
        send("d1");
        long id = analysed.get(0);
        store.markRunning(id);
        assertEquals(Outcome.DUPLICATE, send("d1").outcome());
        assertTrue(analysed.size() == 1);
    }
}
