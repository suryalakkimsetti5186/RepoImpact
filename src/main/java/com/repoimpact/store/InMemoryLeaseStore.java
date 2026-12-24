package com.repoimpact.store;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/** Leases of one process. Correct for one application instance (tests and the in-memory mode); it cannot coordinate several. */
public class InMemoryLeaseStore implements LeaseStore {

    private final Clock clock;
    private final Map<String, Lease> leases = new HashMap<>();

    public InMemoryLeaseStore() {
        this(Clock.systemUTC());
    }

    public InMemoryLeaseStore(Clock clock) {
        this.clock = clock;
    }

    @Override
    public synchronized Optional<Lease> acquire(String key, String owner, Duration ttl) {
        if (ttl.toSeconds() < 1 || ttl.toSeconds() > 86_400) {
            throw new IllegalArgumentException("A lease lasts between 1 second and 1 day, not " + ttl);
        }
        Instant now = clock.instant();
        Lease existing = leases.get(key);
        if (existing != null && existing.expiresAt().isAfter(now)) {
            return Optional.empty();
        }
        Lease lease = new Lease(key, owner, now.plus(ttl));
        leases.put(key, lease);
        return Optional.of(lease);
    }

    @Override
    public synchronized boolean renew(Lease lease, Duration ttl) {
        Instant now = clock.instant();
        Lease existing = leases.get(lease.key());
        if (existing == null || !existing.owner().equals(lease.owner()) || !existing.expiresAt().isAfter(now)) {
            return false;
        }
        leases.put(lease.key(), new Lease(lease.key(), lease.owner(), now.plus(ttl)));
        return true;
    }

    @Override
    public synchronized boolean release(Lease lease) {
        Lease existing = leases.get(lease.key());
        if (existing == null || !existing.owner().equals(lease.owner())) {
            return false;
        }
        leases.remove(lease.key());
        return true;
    }

    @Override
    public synchronized boolean isHeld(Lease lease) {
        Lease existing = leases.get(lease.key());
        return existing != null && existing.owner().equals(lease.owner()) && existing.expiresAt().isAfter(clock.instant());
    }

    @Override
    public synchronized Optional<Info> find(String key) {
        Lease existing = leases.get(key);
        return existing == null ? Optional.empty()
                : Optional.of(new Info(existing, !existing.expiresAt().isAfter(clock.instant())));
    }
}
