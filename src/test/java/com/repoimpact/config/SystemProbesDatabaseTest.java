package com.repoimpact.config;

import com.repoimpact.config.StartupProbes.DbKind;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Real JDBC connections against in-memory H2 and against ports where nothing listens. No MySQL needed. */
class SystemProbesDatabaseTest {

    @Test
    void aReachableDatabaseIsOk() {
        assertEquals(DbKind.OK, new SystemProbes().connect("jdbc:h2:mem:p8probe;DB_CLOSE_DELAY=-1", "sa", "").kind());
    }

    @Test
    void aPortWithNothingListeningIsUnreachable() {
        assertEquals(DbKind.UNREACHABLE, new SystemProbes().connect("jdbc:mysql://127.0.0.1:1/x", "u", "p").kind());
    }

    @Test
    void anUnknownJdbcSubprotocolIsAMissingDriver() {
        assertEquals(DbKind.DRIVER_MISSING, new SystemProbes().connect("jdbc:nonexistent:x", "u", "p").kind());
    }
}
