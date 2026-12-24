package com.repoimpact.store;

import java.time.Duration;
import java.util.Optional;

/**
 * Exclusive, expiring ownership, shared by every application instance that uses the same database.
 *
 * <p>All decisions about time are taken by the store: the JDBC implementation uses the database clock, so the clocks of
 * the application instances do not have to agree. An expired lease can be taken over; a valid one cannot, whoever asks.
 */
public interface LeaseStore {

    /**
     * Takes the lease when nobody holds it, or when the holder's lease has expired. Atomic: of any number of concurrent
     * callers, at most one gets a lease.
     *
     * @param owner unique for this acquisition (see {@code LeaseKeeper})
     * @return the lease, or empty when someone else holds a valid one
     */
    Optional<Lease> acquire(String key, String owner, Duration ttl);

    /**
     * Extends a lease that is still valid and still owned by the caller. Returns false when it has expired (even if nobody
     * has taken it over), was taken over, or was released: ownership that lapsed is never revived.
     */
    boolean renew(Lease lease, Duration ttl);

    /** Gives the lease up. Returns false when the caller no longer owned it; a lease owned by someone else is never removed. */
    boolean release(Lease lease);

    /** True while the caller still owns a valid lease. */
    boolean isHeld(Lease lease);

    /** What is stored under the key, if anything, including whether it has expired. */
    Optional<Info> find(String key);

    /** @param lease the stored lease; @param expired true when it has run out (decided by the store's clock) */
    record Info(Lease lease, boolean expired) {
    }
}
