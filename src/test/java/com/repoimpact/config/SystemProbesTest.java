package com.repoimpact.config;

import com.repoimpact.config.StartupProbes.DbKind;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Maps JDBC failures to start-up diagnoses. Uses fabricated exceptions only: no database is contacted. */
class SystemProbesTest {

    @Test
    void wrongCredentialsAreRecognisedByCodeOrSqlState() {
        assertEquals(DbKind.AUTH_FAILED, SystemProbes.classify(new SQLException("Access denied for user", "28000", 1045)).kind());
        assertEquals(DbKind.AUTH_FAILED, SystemProbes.classify(new SQLException("x", "28000", 0)).kind());
    }

    @Test
    void aMissingSchemaIsRecognised() {
        assertEquals(DbKind.UNKNOWN_DATABASE, SystemProbes.classify(new SQLException("Unknown database 'x'", "42000", 1049)).kind());
    }

    @Test
    void aMissingDriverIsRecognised() {
        assertEquals(DbKind.DRIVER_MISSING, SystemProbes.classify(new SQLException("No suitable driver found for jdbc:foo:x")).kind());
    }

    @Test
    void connectionFailuresAreUnreachable() {
        assertEquals(DbKind.UNREACHABLE, SystemProbes.classify(new SQLException("Communications link failure", "08S01", 0)).kind());
        assertEquals(DbKind.UNREACHABLE,
                SystemProbes.classify(new SQLException("boom", "HY000", 0, new java.net.ConnectException("refused"))).kind());
        assertEquals(DbKind.UNREACHABLE,
                SystemProbes.classify(new SQLException("boom", "HY000", 0, new java.net.UnknownHostException("mysql"))).kind());
    }

    @Test
    void anythingElseIsOtherAndTheDetailHoldsNoMessageText() {
        StartupProbes.DbResult r = SystemProbes.classify(new SQLException("password=hunter2 exploded", "HY000", 7));
        assertEquals(DbKind.OTHER, r.kind());
        assertEquals("SQLState HY000, code 7", r.detail());
        assertFalse(r.detail().contains("hunter2"));
    }

    @Test
    void theGitProbeAndWorkspaceProbeAnswerWithoutThrowing() throws Exception {
        SystemProbes probes = new SystemProbes();
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("p8ws");
        assertTrue(probes.workspaceWritable(dir.resolve("new/sub").toString()), "a missing directory is created");
        java.nio.file.Path file = java.nio.file.Files.createTempFile("p8-file", ".tmp");
        assertFalse(probes.workspaceWritable(file.toString()), "an existing regular file is not a usable workspace directory");
        java.nio.file.Files.deleteIfExists(file);
        probes.gitAvailable(); // either answer is valid on a given machine; it must simply not throw
    }
}
