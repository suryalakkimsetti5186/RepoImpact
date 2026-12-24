package com.repoimpact.workflow;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LeaseSettingsTest {

    private static LeaseSettings defaults() {
        return LeaseSettings.parse("true", "120", "30", "300", "60", "");
    }

    @Test
    void theDefaultsAreValid() {
        LeaseSettings s = defaults();
        assertTrue(s.enabled());
        assertEquals(Duration.ofSeconds(120), s.ttl());
        assertEquals(Duration.ofSeconds(30), s.heartbeat());
        assertEquals(Duration.ofSeconds(300), s.orphanGrace());
        assertEquals(Duration.ofSeconds(60), s.recoveryInterval());
        assertEquals("", s.instanceId());
    }

    @Test
    void leasesCanBeSwitchedOffAndTheSweepMadeStartupOnly() {
        LeaseSettings s = LeaseSettings.parse("false", "120", "30", "300", "0", " node-1 ");
        assertFalse(s.enabled());
        assertTrue(s.recoveryInterval().isZero());
        assertEquals("node-1", s.instanceId());
    }

    @Test
    void theSwitchMustBeExactlyTrueOrFalse() {
        for (String bad : new String[] {"yes", "TRUE", "", "1"}) {
            assertThrows(IllegalArgumentException.class, () -> LeaseSettings.parse(bad, "120", "30", "300", "60", ""), bad);
        }
    }

    @Test
    void numbersMustBeWholeNonNegativeSeconds() {
        assertThrows(IllegalArgumentException.class, () -> LeaseSettings.parse("true", "abc", "30", "300", "60", ""));
        assertThrows(IllegalArgumentException.class, () -> LeaseSettings.parse("true", "-1", "30", "300", "60", ""));
        assertThrows(IllegalArgumentException.class, () -> LeaseSettings.parse("true", "120", "1.5", "300", "60", ""));
    }

    @Test
    void theTtlMustBeBetweenThreeSecondsAndAnHour() {
        assertThrows(IllegalArgumentException.class, () -> LeaseSettings.parse("true", "2", "1", "300", "60", ""));
        assertThrows(IllegalArgumentException.class, () -> LeaseSettings.parse("true", "3601", "30", "3601", "60", ""));
    }

    @Test
    void theHeartbeatMustFitAtLeastThreeTimesIntoTheTtl() {
        assertThrows(IllegalArgumentException.class, () -> LeaseSettings.parse("true", "120", "0", "300", "60", ""));
        assertThrows(IllegalArgumentException.class, () -> LeaseSettings.parse("true", "120", "41", "300", "60", ""));
        assertEquals(Duration.ofSeconds(40), LeaseSettings.parse("true", "120", "40", "300", "60", "").heartbeat());
    }

    @Test
    void theOrphanGraceMustNotBeShorterThanTheTtl() {
        assertThrows(IllegalArgumentException.class, () -> LeaseSettings.parse("true", "120", "30", "119", "60", ""));
    }

    @Test
    void theSweepIntervalIsZeroOrAtLeastFiveSeconds() {
        assertThrows(IllegalArgumentException.class, () -> LeaseSettings.parse("true", "120", "30", "300", "4", ""));
        assertEquals(Duration.ofSeconds(5), LeaseSettings.parse("true", "120", "30", "300", "5", "").recoveryInterval());
    }

    @Test
    void theInstanceIdIsRestrictedToSafeCharacters() {
        assertThrows(IllegalArgumentException.class, () -> LeaseSettings.parse("true", "120", "30", "300", "60", "a b"));
        assertThrows(IllegalArgumentException.class, () -> LeaseSettings.parse("true", "120", "30", "300", "60", "x/y"));
        assertThrows(IllegalArgumentException.class, () -> LeaseSettings.parse("true", "120", "30", "300", "60", "a".repeat(61)));
        assertEquals("a.b_c-1", LeaseSettings.parse("true", "120", "30", "300", "60", "a.b_c-1").instanceId());
    }
}
