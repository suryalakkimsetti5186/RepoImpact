package com.repoimpact.workflow;

import com.repoimpact.store.FailureCategory;
import com.repoimpact.store.RetryDecision;
import com.repoimpact.store.RetryKind;
import com.repoimpact.store.RetryState;
import com.repoimpact.workflow.FailureClassifier.Classification;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RetryPolicyTest {

    private static RetrySettings settings(String enabled, String attempts, String initial, String max, String mult, String jitter,
                                          String unknown) {
        return RetrySettings.parse(enabled, attempts, initial, max, mult, jitter, unknown, "15", "300");
    }

    private static Classification c(FailureCategory category) {
        return new Classification(category, "CODE", "IOException");
    }

    @Test
    void theDelayDoublesFromTheInitialDelayAndStopsAtTheMaximum() {
        RetryPolicy p = new RetryPolicy(settings("true", "10", "30", "600", "2.0", "0", "false"), () -> 0.5);
        assertEquals(List.of(30L, 60L, 120L, 240L, 480L, 600L, 600L, 600L), List.of(1, 2, 3, 4, 5, 6, 7, 8).stream().map(p::delaySeconds).toList());
    }

    @Test
    void aMultiplierOfOneGivesAConstantDelay() {
        RetryPolicy p = new RetryPolicy(settings("true", "10", "45", "600", "1.0", "0", "false"), () -> 0.0);
        assertEquals(45, p.delaySeconds(1));
        assertEquals(45, p.delaySeconds(9));
    }

    @Test
    void jitterOnlyShortensADelayByUpToItsFraction() {
        RetrySettings s = settings("true", "10", "100", "1000", "2.0", "0.5", "false");
        assertEquals(100, new RetryPolicy(s, () -> 0.0).delaySeconds(1), "no random share: the full delay");
        assertEquals(50, new RetryPolicy(s, () -> 1.0).delaySeconds(1), "the whole share: half the delay");
        assertEquals(75, new RetryPolicy(s, () -> 0.5).delaySeconds(1));
    }

    /** The cap applies before jitter: a capped delay is shortened from the maximum, never from the uncapped value. */
    @Test
    void jitterIsAppliedToTheCappedDelay() {
        RetrySettings s = settings("true", "10", "300", "1000", "4.0", "0.5", "false");
        assertEquals(500, new RetryPolicy(s, () -> 1.0).delaySeconds(2), "300 x 4 = 1200 is capped to 1000, then halved");
        assertEquals(1000, new RetryPolicy(s, () -> 0.0).delaySeconds(2));
    }

    @Test
    void noDelayEverExceedsTheMaximumOrFallsBelowOneSecond() {
        for (double jitter : new double[] {0, 0.3, 1}) {
            for (double r : new double[] {-5, 0, 0.25, 0.999, 1, 9}) {
                RetryPolicy p = new RetryPolicy(settings("true", "10", "1", "50", "10.0", String.valueOf(jitter), "false"), () -> r);
                for (int attempt = 1; attempt <= 30; attempt++) {
                    long d = p.delaySeconds(attempt);
                    assertTrue(d >= 1 && d <= 50, "jitter " + jitter + " r " + r + " attempt " + attempt + " -> " + d);
                }
            }
        }
    }

    @Test
    void theAttemptNumberStartsAtOne() {
        assertThrows(IllegalArgumentException.class, () -> new RetryPolicy(RetrySettings.defaults()).delaySeconds(0));
    }

    @Test
    void retryableCategoriesAreScheduledAndPermanentOnesAreNot() {
        RetryPolicy p = new RetryPolicy(settings("true", "3", "30", "600", "2.0", "0", "false"), () -> 0);
        for (FailureCategory category : new FailureCategory[] {FailureCategory.TRANSIENT, FailureCategory.RATE_LIMITED, FailureCategory.RESOURCE_FAILURE}) {
            RetryDecision d = p.decide(RetryKind.ANALYSIS, 1, c(category));
            assertEquals(RetryState.SCHEDULED, d.state(), category.name());
            assertEquals(30, d.delaySeconds());
        }
        RetryDecision permanent = p.decide(RetryKind.ANALYSIS, 1, c(FailureCategory.PERMANENT));
        assertEquals(RetryState.NOT_RETRYABLE, permanent.state());
        assertEquals(0, permanent.delaySeconds());
        assertEquals("CODE", permanent.code());
    }

    @Test
    void unknownFailuresAreRetriedOnlyWhenSwitchedOn() {
        assertEquals(RetryState.NOT_RETRYABLE,
                new RetryPolicy(settings("true", "3", "30", "600", "2.0", "0", "false")).decide(RetryKind.ANALYSIS, 1, c(FailureCategory.UNKNOWN)).state());
        assertEquals(RetryState.SCHEDULED,
                new RetryPolicy(settings("true", "3", "30", "600", "2.0", "0", "true")).decide(RetryKind.ANALYSIS, 1, c(FailureCategory.UNKNOWN)).state());
    }

    @Test
    void theLastAllowedAttemptExhaustsInsteadOfScheduling() {
        RetryPolicy p = new RetryPolicy(settings("true", "3", "30", "600", "2.0", "0", "false"), () -> 0);
        assertEquals(RetryState.SCHEDULED, p.decide(RetryKind.ANALYSIS, 1, c(FailureCategory.TRANSIENT)).state());
        assertEquals(RetryState.SCHEDULED, p.decide(RetryKind.ANALYSIS, 2, c(FailureCategory.TRANSIENT)).state());
        RetryDecision last = p.decide(RetryKind.ANALYSIS, 3, c(FailureCategory.TRANSIENT));
        assertEquals(RetryState.EXHAUSTED, last.state());
        assertEquals(3, last.attempt());
        assertEquals(3, last.maxAttempts());
        assertEquals(RetryState.EXHAUSTED, p.decide(RetryKind.ANALYSIS, 99, c(FailureCategory.TRANSIENT)).state(), "never schedules past the limit");
    }

    @Test
    void oneAttemptInTotalMeansNeverRetry() {
        RetryPolicy p = new RetryPolicy(settings("true", "1", "30", "600", "2.0", "0", "false"));
        assertEquals(RetryState.EXHAUSTED, p.decide(RetryKind.ANALYSIS, 1, c(FailureCategory.TRANSIENT)).state());
    }

    @Test
    void switchedOffNothingIsRetried() {
        RetryPolicy p = new RetryPolicy(settings("false", "3", "30", "600", "2.0", "0", "false"));
        RetryDecision d = p.decide(RetryKind.ANALYSIS, 1, c(FailureCategory.TRANSIENT));
        assertEquals(RetryState.NOT_RETRYABLE, d.state());
        assertEquals("RETRY_DISABLED", d.code());
    }

    @Test
    void aTestExecutionIsNeverRetriedWhateverTheCategory() {
        RetryPolicy p = new RetryPolicy(settings("true", "10", "30", "600", "2.0", "0", "true"));
        for (FailureCategory category : FailureCategory.values()) {
            RetryDecision d = p.decide(RetryKind.EXECUTION, 1, c(category));
            assertEquals(RetryState.NOT_RETRYABLE, d.state(), category.name());
            assertEquals("EXECUTIONS_NEVER_RETRIED", d.code());
            assertEquals(category, d.category(), "the category is still recorded");
        }
    }

    @Test
    void theSummaryAndReasonCarryOnlyCategoriesNumbersAndCodes() {
        RetryPolicy p = new RetryPolicy(settings("true", "3", "30", "600", "2.0", "0", "false"), () -> 0);
        assertEquals("TRANSIENT, attempt 1 of 3, retry in 30s", p.decide(RetryKind.ANALYSIS, 1, c(FailureCategory.TRANSIENT)).summary());
        assertEquals("TRANSIENT, attempts exhausted (3 of 3)", p.decide(RetryKind.ANALYSIS, 3, c(FailureCategory.TRANSIENT)).summary());
        assertEquals("PERMANENT, not retried (CODE)", p.decide(RetryKind.ANALYSIS, 1, c(FailureCategory.PERMANENT)).summary());
        assertEquals("IOException: CODE", p.decide(RetryKind.ANALYSIS, 1, c(FailureCategory.TRANSIENT)).reason());
        assertFalse(p.settings() == null);
    }
}
