package com.repoimpact.exec;

import com.repoimpact.github.WebhookEvent;
import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.RunRecord;
import com.repoimpact.store.RunRequest;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnalysisSupersessionTest {

    private static final String BASE = "a".repeat(40);

    private final AnalysisStore runs = new InMemoryAnalysisStore();
    private final AnalysisSupersession check = new AnalysisSupersession(runs);

    private RunRecord pr(String delivery, String repo, int number, String head) {
        long id = runs.accept(new RunRequest(delivery, WebhookEvent.Kind.PULL_REQUEST, repo, "feature", number, BASE, head))
                .runId();
        return runs.find(id).orElseThrow();
    }

    private static String sha(char c) {
        return String.valueOf(c).repeat(40);
    }

    @Test
    void aNewerAnalysisOfTheSamePullRequestForAnotherCommitSupersedes() {
        RunRecord old = pr("d1", "acme/shop", 3, sha('b'));
        assertFalse(check.test(old));
        pr("d2", "acme/shop", 3, sha('c'));
        assertTrue(check.test(old));
    }

    @Test
    void aNewerAnalysisIsNotSupersededByAnOlderOne() {
        pr("d1", "acme/shop", 3, sha('b'));
        RunRecord newer = pr("d2", "acme/shop", 3, sha('c'));
        assertFalse(check.test(newer));
    }

    @Test
    void aRedeliveryForTheSameCommitDoesNotSupersede() {
        RunRecord old = pr("d1", "acme/shop", 3, sha('b'));
        pr("d2", "acme/shop", 3, sha('B'));
        assertFalse(check.test(old));
    }

    @Test
    void otherPullRequestsAndRepositoriesDoNotSupersede() {
        RunRecord old = pr("d1", "acme/shop", 3, sha('b'));
        pr("d2", "acme/shop", 4, sha('c'));
        pr("d3", "acme/other", 3, sha('d'));
        assertFalse(check.test(old));
    }

    @Test
    void aNewerPendingOrFailedAnalysisStillSupersedes() {
        RunRecord old = pr("d1", "acme/shop", 3, sha('b'));
        RunRecord newer = pr("d2", "acme/shop", 3, sha('c'));
        runs.fail(newer.id(), "boom");
        assertTrue(check.test(old), "the pull request moved on, so the old commit's tests are no longer the point");
    }

    @Test
    void pushesAreNeverSuperseded() {
        long id = runs.accept(new RunRequest("p1", WebhookEvent.Kind.PUSH, "acme/shop", "main", null, BASE, sha('b'))).runId();
        runs.accept(new RunRequest("p2", WebhookEvent.Kind.PUSH, "acme/shop", "main", null, sha('b'), sha('c')));
        assertFalse(check.test(runs.find(id).orElseThrow()));
    }

    @Test
    void aFailingLookupDoesNotBlockTheRun() {
        RunRecord old = pr("d1", "acme/shop", 3, sha('b'));
        AnalysisStore broken = new InMemoryAnalysisStore() {
            @Override
            public synchronized java.util.List<RunRecord> recent(String repository, int limit) {
                throw new IllegalStateException("db down");
            }
        };
        assertFalse(new AnalysisSupersession(broken).test(old));
    }
}
