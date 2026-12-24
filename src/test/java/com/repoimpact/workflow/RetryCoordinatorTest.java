package com.repoimpact.workflow;

import com.repoimpact.pr.GitHubApiException;
import com.repoimpact.store.FailureCategory;
import com.repoimpact.store.InMemoryLeaseStore;
import com.repoimpact.store.InMemoryRetryStore;
import com.repoimpact.store.Lease;
import com.repoimpact.store.LeaseLostException;
import com.repoimpact.store.LeaseTestKit;
import com.repoimpact.store.RetryDecision;
import com.repoimpact.store.RetryKind;
import com.repoimpact.store.RetryRecord;
import com.repoimpact.store.RetryState;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RetryCoordinatorTest {

    private final LeaseTestKit.Hand clock = new LeaseTestKit.Hand();
    private final InMemoryLeaseStore leases = new InMemoryLeaseStore(clock);
    private final InMemoryRetryStore store = new InMemoryRetryStore(clock, leases);
    private final RetryCoordinator coordinator = new RetryCoordinator(store,
            new RetryPolicy(RetrySettings.parse("true", "3", "30", "600", "2.0", "0", "false", "15", "300"), () -> 0), new FailureClassifier());

    @Test
    void planDecidesWithoutWritingAnything() {
        RetryDecision d = coordinator.plan(RetryKind.ANALYSIS, 1, new SocketTimeoutException("x"));
        assertEquals(RetryState.SCHEDULED, d.state());
        assertEquals(1, d.attempt());
        assertTrue(store.find(RetryKind.ANALYSIS, 1).isEmpty());
    }

    @Test
    void theAttemptNumberContinuesOnlyFromARetryThatIsInProgress() {
        coordinator.commit(RetryKind.ANALYSIS, 1, coordinator.plan(RetryKind.ANALYSIS, 1, new SocketTimeoutException()), null);
        assertEquals(1, coordinator.plan(RetryKind.ANALYSIS, 1, new SocketTimeoutException()).attempt(), "scheduled, not yet started");
        clock.advance(Duration.ofMinutes(5));
        store.claimDue(10, 300);
        assertEquals(2, coordinator.plan(RetryKind.ANALYSIS, 1, new SocketTimeoutException()).attempt());
    }

    @Test
    void githubFailuresAreDecidedByTheirKind() {
        assertEquals(RetryState.SCHEDULED, coordinator.plan(RetryKind.COMMENT, 1, GitHubApiException.Kind.TEMPORARY_FAILURE).state());
        assertEquals(RetryState.NOT_RETRYABLE, coordinator.plan(RetryKind.COMMENT, 1, GitHubApiException.Kind.UNAUTHORIZED).state());
    }

    @Test
    void commitStoresTheDecisionAndReturnsTheRecord() {
        RetryDecision d = coordinator.plan(RetryKind.ANALYSIS, 1, new IOException("Authentication failed"));
        Optional<RetryRecord> r = coordinator.commit(RetryKind.ANALYSIS, 1, d, null);
        assertEquals(RetryState.NOT_RETRYABLE, r.orElseThrow().state());
        assertEquals(FailureCategory.PERMANENT, r.orElseThrow().category());
    }

    @Test
    void aCommitByAWorkerThatLostItsLeaseIsRefusedAndPropagates() {
        Lease old = leases.acquire("analysis:1", "a", Duration.ofMinutes(1)).orElseThrow();
        clock.advance(Duration.ofMinutes(2));
        leases.acquire("analysis:1", "b", Duration.ofMinutes(1)).orElseThrow();
        RetryDecision d = coordinator.plan(RetryKind.ANALYSIS, 1, new SocketTimeoutException());
        assertThrows(LeaseLostException.class, () -> coordinator.commit(RetryKind.ANALYSIS, 1, d, old));
        assertTrue(store.find(RetryKind.ANALYSIS, 1).isEmpty());
    }

    @Test
    void aBrokenStoreNeverTurnsIntoANewFailure() {
        InMemoryRetryStore broken = new InMemoryRetryStore() {
            @Override
            public RetryRecord record(RetryKind kind, long runId, RetryDecision d, Lease lease) {
                throw new IllegalStateException("db down ghp_SECRET");
            }

            @Override
            public int attemptsInProgress(RetryKind kind, long runId) {
                throw new IllegalStateException("db down");
            }

            @Override
            public boolean markSucceeded(RetryKind kind, long runId) {
                throw new IllegalStateException("db down");
            }

            @Override
            public boolean cancel(RetryKind kind, long runId, String code) {
                throw new IllegalStateException("db down");
            }
        };
        RetryCoordinator c = new RetryCoordinator(broken, new RetryPolicy(RetrySettings.defaults()), new FailureClassifier());
        RetryDecision d = c.plan(RetryKind.ANALYSIS, 1, new SocketTimeoutException());
        assertEquals(1, d.attempt(), "an unreadable attempt count starts over rather than failing");
        assertTrue(c.commit(RetryKind.ANALYSIS, 1, d, null).isEmpty());
        c.succeeded(RetryKind.ANALYSIS, 1);
        assertFalse(c.cancel(RetryKind.ANALYSIS, 1, "X"));
    }

    @Test
    void successOfARetryAndCancellationAreForwarded() {
        coordinator.commit(RetryKind.ANALYSIS, 1, coordinator.plan(RetryKind.ANALYSIS, 1, new SocketTimeoutException()), null);
        assertTrue(coordinator.cancel(RetryKind.ANALYSIS, 1, "WORKFLOW_CANCELLED"));
        assertEquals(RetryState.CANCELLED, store.find(RetryKind.ANALYSIS, 1).orElseThrow().state());
        assertEquals(List.of(), store.byState(RetryState.SCHEDULED, 10));
    }
}
