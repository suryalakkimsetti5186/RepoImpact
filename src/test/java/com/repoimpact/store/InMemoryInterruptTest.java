package com.repoimpact.store;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.function.Function;

import com.repoimpact.store.InterruptContract.Stores;

class InMemoryInterruptTest {

    private static Function<Clock, Stores> factory() {
        return clock -> new Stores(new InMemoryAnalysisStore(clock), new InMemoryTestImpactStore(clock));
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
