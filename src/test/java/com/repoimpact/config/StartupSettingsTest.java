package com.repoimpact.config;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StartupSettingsTest {

    @Test
    void absentKeysGiveSafeDefaults() {
        StartupSettings s = StartupSettings.from(k -> null);
        assertEquals("", s.dbUrl());
        assertEquals("https://api.github.com", s.githubApiBaseUrl());
        assertTrue(s.checkGithub(), "the GitHub check is on unless switched off");
        assertFalse(s.commentsEnabled());
        assertFalse(s.autoComment());
        assertFalse(s.autoRunTests());
        assertFalse(s.runTestsOnPush());
        assertFalse(s.executionEnabled());
        assertEquals(StartupSettings.DEFAULT_DB_WAIT_SECONDS, s.dbWaitSeconds());
    }

    @Test
    void valuesAreReadFromTheApplicationPropertyKeys() {
        Map<String, String> p = new HashMap<>();
        p.put("spring.datasource.url", " jdbc:mysql://db/x ");
        p.put("spring.datasource.username", "u");
        p.put("spring.datasource.password", "pw");
        p.put("repoimpact.startup.db-wait-seconds", "12");
        p.put("repoimpact.startup.check-github", "false");
        p.put("repoimpact.github.webhook-secret", "sec");
        p.put("repoimpact.github.token", " tok ");
        p.put("repoimpact.github.comments.token", "ctok");
        p.put("repoimpact.github.allowed-repositories", "a/b");
        p.put("repoimpact.github.comments.enabled", "TRUE");
        p.put("repoimpact.auto-comment", "true");
        p.put("repoimpact.execution.enabled", "true");
        p.put("repoimpact.security.users[0].username", "admin");
        p.put("repoimpact.security.users[0].password-hash", "h");
        p.put("repoimpact.security.users[1].username", "reader");
        StartupSettings s = StartupSettings.from(p::get);
        assertEquals("jdbc:mysql://db/x", s.dbUrl());
        assertEquals(12, s.dbWaitSeconds());
        assertFalse(s.checkGithub());
        assertEquals("tok", s.githubToken());
        assertEquals("ctok", s.commentToken());
        assertTrue(s.commentsEnabled());
        assertTrue(s.autoComment());
        assertTrue(s.executionEnabled());
        assertEquals("admin", s.adminUsername());
        assertEquals("reader", s.userUsername());
    }

    @Test
    void theDatabaseWaitIsBoundedAndANonNumberFallsBackToTheDefault() {
        assertEquals(300, StartupSettings.from(k -> "repoimpact.startup.db-wait-seconds".equals(k) ? "99999" : null).dbWaitSeconds());
        assertEquals(0, StartupSettings.from(k -> "repoimpact.startup.db-wait-seconds".equals(k) ? "-5" : null).dbWaitSeconds());
        assertEquals(30, StartupSettings.from(k -> "repoimpact.startup.db-wait-seconds".equals(k) ? "soon" : null).dbWaitSeconds());
    }
}
