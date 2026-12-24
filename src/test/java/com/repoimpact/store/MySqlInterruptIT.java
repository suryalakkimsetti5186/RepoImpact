/*
 * GENERATED from JdbcInterruptTest.java: the same tests, run on a real MySQL (InnoDB) instead of H2. Only the database set-up differs.
 * Part of the integration tests (run with: mvn -Pintegration clean verify). Do not edit the logic here; change the original.
 */
package com.repoimpact.store;

import com.repoimpact.it.MySqlSupport;
import com.repoimpact.it.MySqlTestKit;
import javax.sql.DataSource;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.UUID;
import java.util.function.Function;

import com.repoimpact.store.InterruptContract.Stores;

class MySqlInterruptIT {

    private static Function<Clock, Stores> factory() {
        return clock -> {
            DataSource ds = MySqlTestKit.newDatabase();
            return new Stores(new JdbcAnalysisStore(ds, clock), new JdbcTestImpactStore(ds, clock));
        };
    }

    @Test
    void staleRunningAnalysesBecomeInterruptedAndFreshOnesDoNot() {
        InterruptContract.staleRunningAnalysesBecomeInterruptedAndFreshOnesDoNot(factory());
    }

    @Test
    void onlyRunningAnalysesAreTouched() {
        InterruptContract.onlyRunningAnalysesAreTouched(factory());
    }

    @Test
    void interruptingTwiceChangesNothingTheSecondTime() {
        InterruptContract.interruptingTwiceChangesNothingTheSecondTime(factory());
    }

    @Test
    void anInterruptedAnalysisIsRetriedByRequeueAndRedeliveryShowsItsStatus() {
        InterruptContract.anInterruptedAnalysisIsRetriedByRequeueAndRedeliveryShowsItsStatus(factory());
    }

    @Test
    void staleTestImpactRunsBecomeInterruptedAndKeepEarlierResults() {
        InterruptContract.staleTestImpactRunsBecomeInterruptedAndKeepEarlierResults(factory());
    }

}
