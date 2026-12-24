/*
 * GENERATED from JdbcSourceStoreTest.java: the same tests, run on a real MySQL (InnoDB) instead of H2. Only the database set-up differs.
 * Part of the integration tests (run with: mvn -Pintegration clean verify). Do not edit the logic here; change the original.
 */
package com.repoimpact.store;

import com.repoimpact.it.MySqlSupport;
import com.repoimpact.it.MySqlTestKit;
import javax.sql.DataSource;

import org.junit.jupiter.api.Test;

import java.util.UUID;

class MySqlSourceStoreIT {

    /** Runs against a real MySQL (InnoDB) with the real schema.sql and JDBC code. */
    private static SourceStore store() {
        DataSource ds = MySqlTestKit.newDatabase();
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
