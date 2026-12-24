package com.repoimpact.workflow;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RetrySettingsTest {

    private static RetrySettings parse(String enabled, String attempts, String initial, String max, String mult, String jitter,
                                       String unknown, String sweep, String stale) {
        return RetrySettings.parse(enabled, attempts, initial, max, mult, jitter, unknown, sweep, stale);
    }

    private static RetrySettings ok() {
        return parse("true", "3", "30", "600", "2.0", "0.2", "false", "15", "300");
    }

    @Test
    void theDefaultsAreSensibleAndSafe() {
        RetrySettings s = RetrySettings.defaults();
        assertTrue(s.enabled());
        assertEquals(3, s.maxAttempts());
        assertEquals(Duration.ofSeconds(30), s.initialDelay());
        assertEquals(Duration.ofSeconds(600), s.maxDelay());
        assertEquals(2.0, s.multiplier());
        assertEquals(0.2, s.jitter());
        assertFalse(s.retryUnknown(), "an unrecognised failure is not repeated by default");
        assertEquals(Duration.ofSeconds(15), s.sweepInterval());
        assertEquals(Duration.ofSeconds(300), s.staleDispatch());
        assertEquals(s, ok());
    }

    @Test
    void theSwitchesMustBeExactlyTrueOrFalse() {
        for (String bad : new String[] {"yes", "TRUE", "", "1", null}) {
            assertThrows(IllegalArgumentException.class, () -> parse(bad, "3", "30", "600", "2.0", "0.2", "false", "15", "300"), String.valueOf(bad));
            assertThrows(IllegalArgumentException.class, () -> parse("true", "3", "30", "600", "2.0", "0.2", bad, "15", "300"), String.valueOf(bad));
        }
    }

    @Test
    void theAttemptLimitIsBounded() {
        assertEquals(1, parse("true", "1", "30", "600", "2.0", "0.2", "false", "15", "300").maxAttempts());
        assertEquals(10, parse("true", "10", "30", "600", "2.0", "0.2", "false", "15", "300").maxAttempts());
        for (String bad : new String[] {"0", "11", "-1", "x", "", "2.5"}) {
            assertThrows(IllegalArgumentException.class, () -> parse("true", bad, "30", "600", "2.0", "0.2", "false", "15", "300"), bad);
        }
    }

    @Test
    void theDelaysAreOrderedAndBounded() {
        assertThrows(IllegalArgumentException.class, () -> parse("true", "3", "0", "600", "2.0", "0.2", "false", "15", "300"));
        assertThrows(IllegalArgumentException.class, () -> parse("true", "3", "3601", "86400", "2.0", "0.2", "false", "15", "300"));
        assertThrows(IllegalArgumentException.class, () -> parse("true", "3", "30", "29", "2.0", "0.2", "false", "15", "300"),
                "the maximum may not be below the initial delay");
        assertThrows(IllegalArgumentException.class, () -> parse("true", "3", "30", "86401", "2.0", "0.2", "false", "15", "300"));
        assertEquals(Duration.ofSeconds(30), parse("true", "3", "30", "30", "2.0", "0.2", "false", "15", "300").maxDelay());
    }

    @Test
    void theMultiplierAndJitterAreInRange() {
        assertThrows(IllegalArgumentException.class, () -> parse("true", "3", "30", "600", "0.9", "0.2", "false", "15", "300"));
        assertThrows(IllegalArgumentException.class, () -> parse("true", "3", "30", "600", "10.1", "0.2", "false", "15", "300"));
        assertThrows(IllegalArgumentException.class, () -> parse("true", "3", "30", "600", "NaN", "0.2", "false", "15", "300"));
        assertThrows(IllegalArgumentException.class, () -> parse("true", "3", "30", "600", "abc", "0.2", "false", "15", "300"));
        assertThrows(IllegalArgumentException.class, () -> parse("true", "3", "30", "600", "2.0", "-0.1", "false", "15", "300"));
        assertThrows(IllegalArgumentException.class, () -> parse("true", "3", "30", "600", "2.0", "1.1", "false", "15", "300"));
        assertEquals(0.0, parse("true", "3", "30", "600", "1.0", "0", "false", "15", "300").jitter());
        assertEquals(1.0, parse("true", "3", "30", "600", "2", "1", "false", "15", "300").jitter());
    }

    @Test
    void theSweepIsOffOrAtLeastFiveSecondsAndTheStaleClaimIsAtLeastHalfAMinute() {
        assertTrue(parse("true", "3", "30", "600", "2.0", "0.2", "false", "0", "300").sweepInterval().isZero());
        assertThrows(IllegalArgumentException.class, () -> parse("true", "3", "30", "600", "2.0", "0.2", "false", "4", "300"));
        assertThrows(IllegalArgumentException.class, () -> parse("true", "3", "30", "600", "2.0", "0.2", "false", "15", "29"));
        assertThrows(IllegalArgumentException.class, () -> parse("true", "3", "30", "600", "2.0", "0.2", "false", "15", "86401"));
    }
}
