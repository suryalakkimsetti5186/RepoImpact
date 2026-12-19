package com.repoimpact.store;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.function.Function;

class InMemoryPendingRunsTest {

    private static Function<Clock, AnalysisStore> factory() {
        return InMemoryAnalysisStore::new;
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
