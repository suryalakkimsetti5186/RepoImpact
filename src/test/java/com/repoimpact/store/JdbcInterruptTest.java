package com.repoimpact.store;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.UUID;
import java.util.function.Function;

import com.repoimpact.store.InterruptContract.Stores;

class JdbcInterruptTest {

    private static Function<Clock, Stores> factory() {
        return clock -> {
            JdbcDataSource ds = new JdbcDataSource();
            ds.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
            JdbcAnalysisStoreTest.applySchema(ds);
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
