package com.repoimpact.ops;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpsSettingsTest {

    @Test
    void defaultsAndValidValues() {
        assertEquals(OpsSettings.defaults(), OpsSettings.parse("true", "900"));
        OpsSettings s = OpsSettings.parse("false", " 30 ");
        assertFalse(s.metricsEnabled());
        assertEquals(30, s.stalePendingSeconds());
        assertTrue(OpsSettings.parse("true", "86400").metricsEnabled());
    }

    @Test
    void invalidValuesFailTheStart() {
        assertThrows(IllegalArgumentException.class, () -> OpsSettings.parse("yes", "900"));
        assertThrows(IllegalArgumentException.class, () -> OpsSettings.parse("TRUE", "900"));
        assertThrows(IllegalArgumentException.class, () -> OpsSettings.parse(null, "900"));
        assertThrows(IllegalArgumentException.class, () -> OpsSettings.parse("true", "29"));
        assertThrows(IllegalArgumentException.class, () -> OpsSettings.parse("true", "86401"));
        assertThrows(IllegalArgumentException.class, () -> OpsSettings.parse("true", "abc"));
        assertThrows(IllegalArgumentException.class, () -> OpsSettings.parse("true", null));
    }
}
