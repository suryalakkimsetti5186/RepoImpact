package com.repoimpact.exec;

import com.repoimpact.exec.ExecutionEligibility.Decision;
import com.repoimpact.exec.ExecutionEligibility.Facts;
import com.repoimpact.exec.ExecutionEligibility.Outcome;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The pure rules: one decision per rule, with its stable code, and the order in which rules win. */
class ExecutionEligibilityTest {

    /** Everything fine: a same-repository pull request with selected tests. */
    private static Facts ok() {
        return new Facts(true, true, false, true, true, Optional.of("acme/shop"), "acme/shop", 2, false, true);
    }

    private static Facts with(Facts f, java.util.function.UnaryOperator<Builder> change) {
        return change.apply(new Builder(f)).build();
    }

    /** A tiny mutable copy, because records have no withers. */
    private static final class Builder {
        boolean enabled, pullRequest, pushAllowed, impactReady, headMatches, superseded, room;
        Optional<String> head;
        String base;
        int selected;

        Builder(Facts f) {
            enabled = f.enabled();
            pullRequest = f.pullRequest();
            pushAllowed = f.pushExecutionAllowed();
            impactReady = f.impactReady();
            headMatches = f.impactHeadMatches();
            head = f.headRepository();
            base = f.baseRepository();
            selected = f.selectedTests();
            superseded = f.superseded();
            room = f.queueHasRoom();
        }

        Facts build() {
            return new Facts(enabled, pullRequest, pushAllowed, impactReady, headMatches, head, base, selected, superseded, room);
        }
    }

    private static void declined(String code, Facts f) {
        Decision d = ExecutionEligibility.decide(f);
        assertEquals(Outcome.DECLINE, d.outcome(), code);
        assertEquals(code, d.code());
        assertTrue(d.reason().startsWith(code + ": "), d.reason());
        assertTrue(!d.run());
    }

    @Test
    void aSameRepositoryPullRequestWithSelectedTestsRuns() {
        Decision d = ExecutionEligibility.decide(ok());
        assertEquals(Outcome.RUN, d.outcome());
        assertTrue(d.run());
        assertNull(d.code());
        assertNull(d.reason());
    }

    @Test
    void disabledExecutionIsDeclined() {
        declined("EXECUTION_DISABLED", with(ok(), b -> {
            b.enabled = false;
            return b;
        }));
    }

    @Test
    void anIncompleteTestImpactResultIsNotReadyAndNotADecline() {
        Decision d = ExecutionEligibility.decide(with(ok(), b -> {
            b.impactReady = false;
            return b;
        }));
        assertEquals(Outcome.NOT_READY, d.outcome());
        assertEquals("TEST_IMPACT_NOT_READY", d.code());
    }

    @Test
    void aTestImpactResultForAnotherCommitIsStaleAndNotReady() {
        Decision d = ExecutionEligibility.decide(with(ok(), b -> {
            b.headMatches = false;
            return b;
        }));
        assertEquals(Outcome.NOT_READY, d.outcome());
        assertEquals("TEST_IMPACT_STALE", d.code());
    }

    @Test
    void anUnknownHeadRepositoryIsTreatedAsAFork() {
        declined("HEAD_REPOSITORY_UNKNOWN", with(ok(), b -> {
            b.head = Optional.empty();
            return b;
        }));
        declined("HEAD_REPOSITORY_UNKNOWN", with(ok(), b -> {
            b.head = Optional.of("  ");
            return b;
        }));
    }

    @Test
    void aDifferentHeadRepositoryIsAForkAndIsDeclined() {
        declined("FORK_PR_NOT_ALLOWED", with(ok(), b -> {
            b.head = Optional.of("mallory/shop");
            return b;
        }));
    }

    @Test
    void repositoryNamesAreComparedIgnoringCase() {
        Decision d = ExecutionEligibility.decide(with(ok(), b -> {
            b.head = Optional.of("ACME/Shop");
            return b;
        }));
        assertTrue(d.run());
    }

    @Test
    void pushesAreDeclinedUnlessTheyAreAllowed() {
        Facts push = with(ok(), b -> {
            b.pullRequest = false;
            b.head = Optional.empty();
            return b;
        });
        declined("PUSH_EXECUTION_DISABLED", push);
        assertTrue(ExecutionEligibility.decide(with(push, b -> {
            b.pushAllowed = true;
            return b;
        })).run());
    }

    @Test
    void aSelectionOfNothingIsDeclined() {
        declined("NOTHING_SELECTED", with(ok(), b -> {
            b.selected = 0;
            return b;
        }));
    }

    @Test
    void aSupersededAnalysisIsDeclined() {
        declined("SUPERSEDED_BY_NEWER_ANALYSIS", with(ok(), b -> {
            b.superseded = true;
            return b;
        }));
    }

    @Test
    void aFullQueueIsDeclined() {
        declined("QUEUE_FULL", with(ok(), b -> {
            b.room = false;
            return b;
        }));
    }

    @Test
    void theFirstFailingRuleWins() {
        Facts everythingWrong = new Facts(false, true, false, false, false, Optional.empty(), "acme/shop", 0, true, false);
        assertEquals("EXECUTION_DISABLED", ExecutionEligibility.decide(everythingWrong).code());
        Facts enabled = with(everythingWrong, b -> {
            b.enabled = true;
            return b;
        });
        assertEquals("TEST_IMPACT_NOT_READY", ExecutionEligibility.decide(enabled).code());
        Facts ready = with(enabled, b -> {
            b.impactReady = true;
            return b;
        });
        assertEquals("TEST_IMPACT_STALE", ExecutionEligibility.decide(ready).code());
        Facts matching = with(ready, b -> {
            b.headMatches = true;
            return b;
        });
        assertEquals("HEAD_REPOSITORY_UNKNOWN", ExecutionEligibility.decide(matching).code());
        Facts sameRepo = with(matching, b -> {
            b.head = Optional.of("acme/shop");
            return b;
        });
        assertEquals("NOTHING_SELECTED", ExecutionEligibility.decide(sameRepo).code());
        Facts selected = with(sameRepo, b -> {
            b.selected = 3;
            return b;
        });
        assertEquals("SUPERSEDED_BY_NEWER_ANALYSIS", ExecutionEligibility.decide(selected).code());
        Facts current = with(selected, b -> {
            b.superseded = false;
            return b;
        });
        assertEquals("QUEUE_FULL", ExecutionEligibility.decide(current).code());
    }

    @Test
    void aForkIsDeclinedEvenWhenEverythingElseIsFine() {
        Facts fork = with(ok(), b -> {
            b.head = Optional.of("mallory/shop");
            b.superseded = true;
            b.room = false;
            return b;
        });
        assertEquals("FORK_PR_NOT_ALLOWED", ExecutionEligibility.decide(fork).code());
    }
}
