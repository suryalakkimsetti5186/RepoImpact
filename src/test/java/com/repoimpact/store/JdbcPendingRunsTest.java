package com.repoimpact.store;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.UUID;
import java.util.function.Function;

class JdbcPendingRunsTest {

    /** Real schema.sql and JDBC code on H2 in MySQL mode: strong evidence for MySQL, but not a MySQL run. */
    private static Function<Clock, AnalysisStore> factory() {
        return clock -> {
            JdbcDataSource ds = new JdbcDataSource();
            ds.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
            JdbcAnalysisStoreTest.applySchema(ds);
            return new JdbcAnalysisStore(ds, clock);
        };
    }

    @Test
    void onlyPendingRunsCreatedBeforeTheCutoffAreListed() {
        PendingRunsContract.onlyPendingRunsCreatedBeforeTheCutoffAreListed(factory());
    }

    @Test
    void otherStatusesAreNotListed() {
        PendingRunsContract.otherStatusesAreNotListed(factory());
    }

    @Test
    void oldestFirstAndLimited() {
        PendingRunsContract.oldestFirstAndLimited(factory());
    }

    @Test
    void listedRunsCarryEverythingNeededToRebuildTheEvent() {
        PendingRunsContract.listedRunsCarryEverythingNeededToRebuildTheEvent(factory());
    }
}
