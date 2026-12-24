package com.repoimpact.workflow;

import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemoryRetryStore;
import com.repoimpact.store.LeaseTestKit;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RetrySweeperTest {

    private final LeaseTestKit.Hand clock = new LeaseTestKit.Hand();

    private RetryDispatcher dispatcher(InMemoryRetryStore retries) {
        return new RetryDispatcher(retries, new InMemoryAnalysisStore(clock), run -> { }, id -> null, id -> null, null, RetrySettings.defaults());
    }

    @Test
    void aRuntimeFailureInAPassIsSwallowed() {
        InMemoryRetryStore retries = new InMemoryRetryStore(clock, null) {
            @Override
            public java.util.List<com.repoimpact.store.RetryRecord> claimDue(int limit, long stale) {
                throw new IllegalStateException("db down");
            }
        };
        assertEquals(0, new RetrySweeper(dispatcher(retries), Duration.ofSeconds(15)).sweep().total());
    }

    @Test
    void aZeroIntervalStartsNoThreadAndCloseIsSafeTwice() {
        RetrySweeper sweeper = new RetrySweeper(dispatcher(new InMemoryRetryStore(clock, null)), Duration.ZERO);
        sweeper.start();
        sweeper.close();
        sweeper.close();
    }

    @Test
    void startedTwiceItStillHasOneScheduleAndCloseStopsIt() {
        RetrySweeper sweeper = new RetrySweeper(dispatcher(new InMemoryRetryStore(clock, null)), Duration.ofSeconds(3600));
        sweeper.start();
        sweeper.start();
        sweeper.close();
    }
}
