package com.repoimpact.store;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.util.UUID;

class JdbcSourceStoreTest {

    /** Real schema.sql and JDBC code on H2 in MySQL mode: strong evidence for MySQL, but not a MySQL run. */
    private static SourceStore store() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        JdbcAnalysisStoreTest.applySchema(ds);
        return new JdbcSourceStore(ds);
    }

    @Test
    void unknownDeliveryHasNoSource() {
        SourceStoreContract.unknownDeliveryHasNoSource(store());
    }

    @Test
    void savedSourceRoundTrips() {
        SourceStoreContract.savedSourceRoundTrips(store());
    }

    @Test
    void nullsArePreserved() {
        SourceStoreContract.nullsArePreserved(store());
    }

    @Test
    void theFirstWriteWinsSoARedeliveryCannotChangeTheAnswer() {
        SourceStoreContract.theFirstWriteWinsSoARedeliveryCannotChangeTheAnswer(store());
    }

    @Test
    void deliveriesAreKeptApart() {
        SourceStoreContract.deliveriesAreKeptApart(store());
    }
}
