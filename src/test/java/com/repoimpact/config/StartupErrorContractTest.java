package com.repoimpact.config;

import com.repoimpact.config.StartupProbes.DbKind;
import com.repoimpact.config.StartupProbes.DbResult;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The error-code contract that scripts/startup-drills.ps1 checks inside real containers. If a code here changes, the drill
 * script and docs/phase-9-startup-drills.md must change with it.
 *
 * <pre>
 * Scenario A  wrong database password        -> DB_AUTH_FAILED   (MySQL error 1045, SQLState 28000)
 * Scenario B  administrator hash missing     -> ADMIN_INCOMPLETE (name set, hash empty; both empty is ADMIN_MISSING)
 * Scenario C  database endpoint unreachable  -> DB_UNREACHABLE   (connection refused / unknown host, after the bounded wait)
 * </pre>
 */
class StartupErrorContractTest {

    private final FakeProbes probes = new FakeProbes();

    private StartupReport run(SettingsBuilder b) {
        return new StartupValidator(probes).validate(b.build());
    }

    private static List<String> errorCodes(StartupReport r) {
        return r.errors().stream().map(Finding::code).toList();
    }

    @Test
    void scenarioAWrongDatabasePasswordProducesExactlyDbAuthFailedFromARealMysqlAccessDeniedError() {
        DbResult fromDriver = SystemProbes.classify(new SQLException("Access denied for user 'repoimpact'@'172.18.0.3'", "28000", 1045));
        assertEquals(DbKind.AUTH_FAILED, fromDriver.kind());
        probes.dbDefault = fromDriver;
        assertEquals(List.of("DB_AUTH_FAILED"), errorCodes(run(SettingsBuilder.valid())));
        assertEquals(1, probes.dbCalls.size(), "a wrong password is not retried");
    }

    @Test
    void scenarioBMissingAdminHashProducesExactlyAdminIncompleteAndBothMissingProducesAdminMissing() {
        SettingsBuilder hashOnly = SettingsBuilder.valid();
        hashOnly.adminHash = "";
        assertEquals(List.of("ADMIN_INCOMPLETE"), errorCodes(run(hashOnly)));
        SettingsBuilder neither = SettingsBuilder.valid();
        neither.admin = "";
        neither.adminHash = "";
        assertEquals(List.of("ADMIN_MISSING"), errorCodes(run(neither)));
    }

    @Test
    void scenarioCUnreachableDatabaseProducesExactlyDbUnreachableAfterABoundedWait() {
        DbResult refused = SystemProbes.classify(new SQLException("Communications link failure", "08S01", 0,
                new java.net.ConnectException("Connection refused")));
        assertEquals(DbKind.UNREACHABLE, refused.kind());
        probes.dbDefault = refused;
        SettingsBuilder b = SettingsBuilder.valid();
        b.dbWait = 5;
        assertEquals(List.of("DB_UNREACHABLE"), errorCodes(run(b)));
        long slept = probes.sleeps.stream().mapToLong(Long::longValue).sum();
        assertTrue(slept <= 5_000 + 2_000, "the wait is bounded by REPOIMPACT_STARTUP_DB_WAIT_SECONDS plus one 2 s retry step, slept " + slept + " ms");
        assertTrue(slept >= 5_000, "the configured wait is really used, slept " + slept + " ms");
    }

    @Test
    void theCodesAppearInTheTextThatReachesTheContainerLogInTheFormTheDrillScriptSearchesFor() {
        probes.dbDefault = new DbResult(DbKind.AUTH_FAILED, "SQLState 28000, code 1045");
        // The application logs every finding with Finding.render(); that line is what the drill script greps in `docker logs`.
        String text = run(SettingsBuilder.valid()).render();
        assertTrue(text.contains("[ERROR] DB_AUTH_FAILED:"), text);
        SettingsBuilder b = SettingsBuilder.valid();
        b.adminHash = "";
        assertTrue(run(b).render().contains("[ERROR] ADMIN_INCOMPLETE:"));
        // Spring Boot's failure-analysis block prints the same findings without the "[ERROR] " prefix; the drill accepts both.
        assertTrue(run(b).describeErrors().contains("ADMIN_INCOMPLETE:"));
        probes.dbDefault = new DbResult(DbKind.AUTH_FAILED, "SQLState 28000, code 1045");
        assertTrue(run(SettingsBuilder.valid()).describeErrors().contains("DB_AUTH_FAILED:"));
    }

    @Test
    void theDrillScriptAndTheContractNameTheSameCodes() throws Exception {
        String script = java.nio.file.Files.readString(java.nio.file.Path.of("scripts", "startup-drills.ps1"));
        for (String code : new String[]{"DB_AUTH_FAILED", "ADMIN_INCOMPLETE", "DB_UNREACHABLE"}) {
            assertTrue(script.contains("'" + code + "'"), "scripts/startup-drills.ps1 must expect " + code);
        }
    }
}
