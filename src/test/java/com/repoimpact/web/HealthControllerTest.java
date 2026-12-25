package com.repoimpact.web;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HealthControllerTest {

    private static int statusFor(String state) {
        HealthController c = new HealthController();
        MockEnvironment env = new MockEnvironment();
        if (state != null) {
            env.setProperty("repoimpact.startup.state", state);
        }
        c.setEnvironment(env);
        return c.health().getStatusCode().value();
    }

    @Test
    void withoutARecordedStateTheLegacyAnswerIsKept() {
        assertEquals(200, statusFor(null));
        HealthController c = new HealthController();
        assertEquals("ok", c.health().getBody().get("status"));
        assertEquals("repoimpact", c.health().getBody().get("service"));
    }

    @Test
    void aValidatedStartupIsHealthy() {
        assertEquals(200, statusFor("VALIDATED"));
    }

    @Test
    void anyOtherRecordedStateIsReportedUnhealthyWith503() {
        assertEquals(503, statusFor("FAILED"));
        assertEquals(503, statusFor("PENDING"));
        HealthController c = new HealthController();
        MockEnvironment env = new MockEnvironment();
        env.setProperty("repoimpact.startup.state", "FAILED");
        c.setEnvironment(env);
        assertEquals("unhealthy", c.health().getBody().get("status"));
    }
}
