package com.repoimpact.exec;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutionSettingsFactoryTest {

    private static final String IMAGE = "repoimpact/runner:1.0.0";

    @Test
    void blankModeMeansTheOfflineCache() {
        ExecutionSettings s = ExecutionSettingsFactory.create("", IMAGE, "m2vol", null, null, "", 7, "");
        assertEquals(ExecutionSettings.NetworkMode.OFFLINE_CACHE, s.networkMode());
        assertEquals("m2vol", s.cacheVolume());
        assertEquals("docker", s.dockerBinary());
        assertEquals(Duration.ofMinutes(7), s.timeout());
        assertNull(s.runtime());
    }

    @Test
    void mirrorModeNeedsItsNetworkAndUrl() {
        ExecutionSettings s = ExecutionSettingsFactory.create(" internal_mirror ", IMAGE, "", "mirror-net",
                "http://nexus:8081/repository/maven-public/", "/usr/bin/docker", 10, "runsc");
        assertEquals(ExecutionSettings.NetworkMode.INTERNAL_MIRROR, s.networkMode());
        assertEquals("mirror-net", s.mirrorNetwork());
        assertEquals("runsc", s.runtime());
        assertEquals("/usr/bin/docker", s.dockerBinary());
    }

    @Test
    void unsafeOrIncompleteConfigurationIsRefusedWithoutEchoingValues() {
        assertThrows(IllegalArgumentException.class,
                () -> ExecutionSettingsFactory.create("OFFLINE_CACHE", IMAGE, "", null, null, "", 10, ""));
        assertThrows(IllegalArgumentException.class,
                () -> ExecutionSettingsFactory.create("OFFLINE_CACHE", "repoimpact/runner:latest", "vol", null, null, "", 10, ""));
        assertThrows(IllegalArgumentException.class,
                () -> ExecutionSettingsFactory.create("INTERNAL_MIRROR", IMAGE, "", "bridge", "http://m/", "", 10, ""));
        IllegalArgumentException badMode = assertThrows(IllegalArgumentException.class,
                () -> ExecutionSettingsFactory.create("TRUST_ME", IMAGE, "vol", null, null, "", 10, ""));
        assertTrue(!badMode.getMessage().contains("TRUST_ME"));
    }

    @Test
    void anAbsurdTimeoutIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> ExecutionSettingsFactory.create("OFFLINE_CACHE", IMAGE, "vol", null, null, "", 0, ""));
        assertThrows(IllegalArgumentException.class,
                () -> ExecutionSettingsFactory.create("OFFLINE_CACHE", IMAGE, "vol", null, null, "", 100_000, ""));
    }
}
