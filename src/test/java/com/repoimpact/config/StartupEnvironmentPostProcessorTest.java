package com.repoimpact.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.logging.DeferredLogs;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.mock.env.MockPropertySource;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The hook that runs before the DataSource and the web server exist. Uses H2, so no MySQL is needed. */
class StartupEnvironmentPostProcessorTest {

    @TempDir
    Path workspace;

    private StandardEnvironment env(String adminHash, String webhookSecret) {
        StandardEnvironment e = new StandardEnvironment();
        e.getPropertySources().addFirst(new MockPropertySource("test")
                .withProperty("spring.datasource.url", "jdbc:h2:mem:p8epp;DB_CLOSE_DELAY=-1")
                .withProperty("spring.datasource.username", "sa")
                .withProperty("repoimpact.workspace", workspace.toString())
                .withProperty("repoimpact.security.users[0].username", "admin")
                .withProperty("repoimpact.security.users[0].password-hash", adminHash)
                .withProperty("repoimpact.github.webhook-secret", webhookSecret)
                .withProperty("repoimpact.github.token", "")
                .withProperty("repoimpact.startup.check-github", "false"));
        return e;
    }

    private static void run(StandardEnvironment e) {
        new StartupEnvironmentPostProcessor(new DeferredLogs()).postProcessEnvironment(e, null);
    }

    @Test
    void aValidConfigurationRecordsTheValidatedState() {
        StandardEnvironment e = env(SettingsBuilder.HASH, "");
        e.getPropertySources().addFirst(new MockPropertySource("repos").withProperty("repoimpact.github.allowed-repositories", ""));
        run(e);
        assertEquals("VALIDATED", e.getProperty("repoimpact.startup.state"));
    }

    @Test
    void aMissingAdminHashStopsTheStartupAndNothingIsRecorded() {
        StandardEnvironment e = env("", "");
        StartupValidationException ex = assertThrows(StartupValidationException.class, () -> run(e));
        assertTrue(ex.report().has("ADMIN_INCOMPLETE"), ex.getMessage());
        assertEquals(null, e.getProperty("repoimpact.startup.state"));
    }

    @Test
    void disablingTheGitHubCheckDoesNotDisableTheDatabaseCheck() {
        StandardEnvironment e = env(SettingsBuilder.HASH, "");
        e.getPropertySources().addFirst(new MockPropertySource("db")
                .withProperty("spring.datasource.url", "jdbc:mysql://127.0.0.1:1/x")
                .withProperty("spring.datasource.password", "pw")
                .withProperty("repoimpact.startup.db-wait-seconds", "0"));
        StartupValidationException ex = assertThrows(StartupValidationException.class, () -> run(e));
        assertTrue(ex.report().has("DB_UNREACHABLE") || ex.report().has("DB_USER_MISSING"), ex.getMessage());
        assertFalse(ex.getMessage().contains("pw\n"));
    }
}
