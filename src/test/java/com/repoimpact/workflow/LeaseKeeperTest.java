package com.repoimpact.workflow;

import com.repoimpact.store.InMemoryLeaseStore;
import com.repoimpact.store.Lease;
import com.repoimpact.store.LeaseKeys;
import com.repoimpact.store.LeaseLostException;
import com.repoimpact.store.LeaseStore;
import com.repoimpact.store.LeaseTestKit.Hand;
import com.repoimpact.store.StoreException;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LeaseKeeperTest {

    private static final Duration TTL = Duration.ofSeconds(120);
    private final Hand clock = new Hand();
    private final InMemoryLeaseStore store = new InMemoryLeaseStore(clock);

    private LeaseKeeper keeper(String id) {
        return new LeaseKeeper(store, id, TTL, Duration.ofSeconds(30));
    }

    @Test
    void everyAcquisitionGetsItsOwnOwnerNamedAfterTheInstance() {
        LeaseKeeper k = keeper("node-a");
        Lease one = k.acquire(LeaseKeys.analysis(1)).orElseThrow().lease();
        Lease two = k.acquire(LeaseKeys.analysis(2)).orElseThrow().lease();
        assertTrue(one.owner().startsWith("node-a/"));
        assertNotEquals(one.owner(), two.owner());
    }

    @Test
    void aGeneratedInstanceIdIsDifferentForEveryProcessStart() {
        assertNotEquals(LeaseKeeper.newInstanceId(), LeaseKeeper.newInstanceId());
        assertTrue(LeaseKeeper.newInstanceId().matches("[A-Za-z0-9._-]{1,60}"));
    }

    @Test
    void twoInstancesNeverBothHoldTheSameLease() {
        LeaseKeeper a = keeper("node-a");
        LeaseKeeper b = keeper("node-b");
        assertTrue(a.acquire(LeaseKeys.analysis(1)).isPresent());
        assertTrue(b.acquire(LeaseKeys.analysis(1)).isEmpty());
        assertTrue(b.acquire(LeaseKeys.analysis(2)).isPresent());
    }

    @Test
    void aHeartbeatKeepsALeaseAliveBeyondItsOriginalTtl() {
        LeaseKeeper k = keeper("node-a");
        LeaseKeeper.Held held = k.acquire(LeaseKeys.analysis(1)).orElseThrow();
        for (int i = 0; i < 5; i++) {
            clock.advance(Duration.ofSeconds(100)); // far more than a ttl in total
            assertEquals(0, k.renewAll());
        }
        assertTrue(store.isHeld(held.lease()));
        assertFalse(held.lost());
        assertTrue(keeper("node-b").acquire(LeaseKeys.analysis(1)).isEmpty());
    }

    @Test
    void withoutAHeartbeatTheLeaseExpiresAndAnotherInstanceTakesOver() {
        LeaseKeeper a = keeper("node-a");
        a.acquire(LeaseKeys.analysis(1)).orElseThrow();
        clock.advance(Duration.ofSeconds(121));
        assertTrue(keeper("node-b").acquire(LeaseKeys.analysis(1)).isPresent());
    }

    @Test
    void aWorkerThatLostItsLeaseIsToldSoAndStopsBeingOwner() {
        LeaseKeeper a = keeper("node-a");
        LeaseKeeper.Held held = a.acquire(LeaseKeys.analysis(1)).orElseThrow();
        clock.advance(Duration.ofSeconds(121));
        keeper("node-b").acquire(LeaseKeys.analysis(1)).orElseThrow();

        assertEquals(1, a.renewAll());
        assertTrue(held.lost());
        assertThrows(LeaseLostException.class, held::assertHeld);
        assertEquals(0, a.renewAll(), "a lost lease is reported once and never revived");
    }

    @Test
    void closingALostHeldLeaseDoesNotRemoveTheNewOwnersLease() {
        LeaseKeeper a = keeper("node-a");
        LeaseKeeper.Held held = a.acquire(LeaseKeys.analysis(1)).orElseThrow();
        clock.advance(Duration.ofSeconds(121));
        Lease newer = keeper("node-b").acquire(LeaseKeys.analysis(1)).orElseThrow().lease();
        a.renewAll();
        held.close();
        assertTrue(store.isHeld(newer));
    }

    @Test
    void closingReleasesTheLeaseAndStopsRenewingIt() {
        LeaseKeeper a = keeper("node-a");
        LeaseKeeper.Held held = a.acquire(LeaseKeys.analysis(1)).orElseThrow();
        held.close();
        assertTrue(store.find(LeaseKeys.analysis(1)).isEmpty());
        assertEquals(0, a.renewAll());
        assertTrue(keeper("node-b").acquire(LeaseKeys.analysis(1)).isPresent());
    }

    @Test
    void closingTheKeeperReleasesEveryLeaseItStillHolds() {
        LeaseKeeper a = keeper("node-a");
        a.acquire(LeaseKeys.analysis(1)).orElseThrow();
        a.acquire(LeaseKeys.execution(5)).orElseThrow();
        a.close();
        assertTrue(store.find(LeaseKeys.analysis(1)).isEmpty());
        assertTrue(store.find(LeaseKeys.execution(5)).isEmpty());
    }

    /** A store that cannot be reached: the lease may still be valid, but nobody can prove it for longer than a ttl. */
    @Test
    void anUnreachableDatabaseMakesTheWorkerStopAfterAWholeTtlWithoutProof() {
        AtomicBoolean down = new AtomicBoolean();
        LeaseStore flaky = new LeaseStore() {
            public Optional<Lease> acquire(String k, String o, Duration t) { return store.acquire(k, o, t); }
            public boolean renew(Lease l, Duration t) {
                if (down.get()) {
                    throw new StoreException("db down", null);
                }
                return store.renew(l, t);
            }
            public boolean release(Lease l) { return store.release(l); }
            public boolean isHeld(Lease l) { return store.isHeld(l); }
            public Optional<Info> find(String k) { return store.find(k); }
        };
        AtomicLong nanos = new AtomicLong();
        LeaseKeeper a = new LeaseKeeper(flaky, "node-a", TTL, Duration.ofSeconds(30), nanos::get);
        LeaseKeeper.Held held = a.acquire(LeaseKeys.analysis(1)).orElseThrow();

        down.set(true);
        nanos.addAndGet(Duration.ofSeconds(60).toNanos());
        assertEquals(0, a.renewAll(), "still within the ttl: keep trying");
        assertFalse(held.lost());
        nanos.addAndGet(Duration.ofSeconds(61).toNanos());
        assertEquals(1, a.renewAll());
        assertTrue(held.lost());
        assertThrows(LeaseLostException.class, held::assertHeld);
    }

    @Test
    void aRecoveredConnectionResumesRenewingWithinTheTtl() {
        AtomicBoolean down = new AtomicBoolean();
        LeaseStore flaky = new LeaseStore() {
            public Optional<Lease> acquire(String k, String o, Duration t) { return store.acquire(k, o, t); }
            public boolean renew(Lease l, Duration t) {
                if (down.get()) {
                    throw new StoreException("db down", null);
                }
                return store.renew(l, t);
            }
            public boolean release(Lease l) { return store.release(l); }
            public boolean isHeld(Lease l) { return store.isHeld(l); }
            public Optional<Info> find(String k) { return store.find(k); }
        };
        AtomicLong nanos = new AtomicLong();
        LeaseKeeper a = new LeaseKeeper(flaky, "node-a", TTL, Duration.ofSeconds(30), nanos::get);
        LeaseKeeper.Held held = a.acquire(LeaseKeys.analysis(1)).orElseThrow();
        down.set(true);
        nanos.addAndGet(Duration.ofSeconds(50).toNanos());
        a.renewAll();
        down.set(false);
        assertEquals(0, a.renewAll());
        nanos.addAndGet(Duration.ofSeconds(100).toNanos());
        assertFalse(held.lost(), "the successful renewal restarted the proof window");
    }

    @Test
    void onlyTheKindOfALeaseIsEverNamedInLogs() {
        assertEquals("COMMENT", LeaseKeeper.kindOf(LeaseKeys.comment("secret-org/private-repo", 3)));
        assertEquals("ANALYSIS", LeaseKeeper.kindOf(LeaseKeys.analysis(4)));
    }
}
