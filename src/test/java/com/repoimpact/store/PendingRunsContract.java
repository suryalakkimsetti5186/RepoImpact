package com.repoimpact.store;

import com.repoimpact.github.WebhookEvent;
import com.repoimpact.impact.CommitImpact;
import com.repoimpact.git.ChangeSet;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link AnalysisStore#pendingBefore} for every implementation. The factory receives the clock the store must use. */
final class PendingRunsContract {

    static final Instant T0 = Instant.parse("2026-01-01T10:00:00Z");

    /** A clock the test moves by hand. */
    static final class Hand extends Clock {
        Instant now = T0;

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private PendingRunsContract() {
    }

    private static long accept(AnalysisStore s, Hand clock, String delivery, Instant at) {
        clock.now = at;
        return s.accept(new RunRequest(delivery, WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "feature", 3, "a".repeat(40), "b".repeat(40)))
                .runId();
    }

    static void onlyPendingRunsCreatedBeforeTheCutoffAreListed(Function<Clock, AnalysisStore> factory) {
        Hand clock = new Hand();
        AnalysisStore s = factory.apply(clock);
        long early = accept(s, clock, "d1", T0);
        long late = accept(s, clock, "d2", T0.plusSeconds(600));
        List<RunRecord> found = s.pendingBefore(T0.plusSeconds(300), 10);
        assertEquals(List.of(early), found.stream().map(RunRecord::id).toList());
        assertTrue(s.pendingBefore(T0, 10).isEmpty(), "the cutoff itself is exclusive");
        assertEquals(2, s.pendingBefore(T0.plusSeconds(601), 10).size());
        assertTrue(late > early);
    }

    static void otherStatusesAreNotListed(Function<Clock, AnalysisStore> factory) {
        Hand clock = new Hand();
        AnalysisStore s = factory.apply(clock);
        long running = accept(s, clock, "d1", T0);
        long done = accept(s, clock, "d2", T0);
        long failed = accept(s, clock, "d3", T0);
        long pending = accept(s, clock, "d4", T0);
        s.markRunning(running);
        s.markRunning(done);
        s.complete(done, new CommitImpact(new ChangeSet(List.of(), List.of(), List.of(), List.of()), List.of()));
        s.fail(failed, "boom");
        assertEquals(List.of(pending), s.pendingBefore(T0.plusSeconds(60), 10).stream().map(RunRecord::id).toList());
        s.requeue(failed);
        assertEquals(List.of(failed, pending), s.pendingBefore(T0.plusSeconds(60), 10).stream().map(RunRecord::id).toList());
    }

    static void oldestFirstAndLimited(Function<Clock, AnalysisStore> factory) {
        Hand clock = new Hand();
        AnalysisStore s = factory.apply(clock);
        long a = accept(s, clock, "d1", T0);
        long b = accept(s, clock, "d2", T0.plusSeconds(1));
        accept(s, clock, "d3", T0.plusSeconds(2));
        List<RunRecord> two = s.pendingBefore(T0.plusSeconds(60), 2);
        assertEquals(List.of(a, b), two.stream().map(RunRecord::id).toList());
        assertTrue(s.pendingBefore(T0.plusSeconds(60), 0).isEmpty());
    }

    static void listedRunsCarryEverythingNeededToRebuildTheEvent(Function<Clock, AnalysisStore> factory) {
        Hand clock = new Hand();
        AnalysisStore s = factory.apply(clock);
        accept(s, clock, "delivery-7", T0);
        RunRecord r = s.pendingBefore(T0.plusSeconds(60), 10).get(0);
        assertEquals("delivery-7", r.deliveryId());
        assertEquals(WebhookEvent.Kind.PULL_REQUEST, r.kind());
        assertEquals("acme/shop", r.repository());
        assertEquals("feature", r.branch());
        assertEquals(Integer.valueOf(3), r.prNumber());
        assertEquals("a".repeat(40), r.baseSha());
        assertEquals("b".repeat(40), r.headSha());
        assertEquals(RunStatus.PENDING, r.status());
    }
}
