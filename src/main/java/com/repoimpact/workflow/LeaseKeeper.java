package com.repoimpact.workflow;

import com.repoimpact.metrics.Metrics;
import com.repoimpact.metrics.MetricsRegistry;
import com.repoimpact.store.Lease;
import com.repoimpact.store.LeaseLostException;
import com.repoimpact.store.LeaseStore;

import java.net.InetAddress;
import java.time.Duration;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Takes leases for this application instance and keeps them alive.
 *
 * <p>Every acquisition gets its own owner name ({@code <instance>/<random>}), so two workers are never mistaken for each
 * other, not even two workers of one instance, and a worker that lost a lease cannot be confused with the one that holds it
 * now. {@link #renewAll()} is the heartbeat: it renews every lease this keeper holds, and a lease that cannot be renewed
 * (it expired, was taken over, or the database cannot be reached for a whole ttl) is marked lost. A lost lease is never
 * revived. The owner of a lost lease must stop and write nothing more; the stores enforce that independently by checking
 * the lease inside the write ({@code markRunning/complete/fail/finish} with a lease), so a worker that did not look still
 * cannot overwrite a run that another instance has recovered.
 */
public final class LeaseKeeper implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(LeaseKeeper.class.getName());

    /** A lease held by this keeper. */
    public final class Held implements AutoCloseable {
        private final Lease lease;
        private volatile boolean lost;
        private volatile long lastRenewedNanos;

        private Held(Lease lease) {
            this.lease = lease;
            this.lastRenewedNanos = nanoClock.getAsLong();
        }

        public Lease lease() {
            return lease;
        }

        /** True once the lease could not be renewed, or could not be proven to be held for a whole ttl. */
        public boolean lost() {
            return lost || nanoClock.getAsLong() - lastRenewedNanos >= ttl.toNanos();
        }

        /** @throws LeaseLostException when {@link #lost()} */
        public void assertHeld() {
            if (lost()) {
                throw new LeaseLostException(lease.key());
            }
        }

        /** Stops the heartbeat for this lease and gives the lease up (unless it was lost; nobody else's lease is removed). */
        @Override
        public void close() {
            held.remove(this);
            if (lost) {
                return;
            }
            try {
                leases.release(lease);
            } catch (RuntimeException e) {
                // the lease expires by itself; nothing else can be done here
                LOG.log(System.Logger.Level.WARNING, "Could not release a {0} lease: {1}", kindOf(lease.key()),
                        e.getClass().getSimpleName());
            }
        }
    }

    private final LeaseStore leases;
    private final String instanceId;
    private final Duration ttl;
    private final Duration interval;
    private final LongSupplier nanoClock;
    private final Set<Held> held = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
    private ScheduledExecutorService scheduler;

    public LeaseKeeper(LeaseStore leases, String instanceId, Duration ttl, Duration interval) {
        this(leases, instanceId, ttl, interval, System::nanoTime);
    }

    public LeaseKeeper(LeaseStore leases, String instanceId, Duration ttl, Duration interval, LongSupplier nanoClock) {
        this.leases = leases;
        this.instanceId = instanceId == null || instanceId.isBlank() ? newInstanceId() : instanceId;
        this.ttl = ttl;
        this.interval = interval;
        this.nanoClock = nanoClock;
    }

    /** A name for this process: host, then a random part, so a restarted instance never reuses an old name. */
    public static String newInstanceId() {
        String host;
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            host = "host";
        }
        host = host.replaceAll("[^A-Za-z0-9._-]", "").toLowerCase();
        if (host.length() > 30) {
            host = host.substring(0, 30);
        }
        return (host.isEmpty() ? "host" : host) + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    public String instanceId() {
        return instanceId;
    }

    public Duration ttl() {
        return ttl;
    }

    /** A fresh owner name for one acquisition. */
    public String newOwner() {
        return instanceId + "/" + UUID.randomUUID();
    }

    /** Takes the lease and starts keeping it alive. Empty when someone else holds a valid lease. */
    public Optional<Held> acquire(String key) {
        Optional<Lease> lease;
        try {
            lease = leases.acquire(key, newOwner(), ttl);
        } catch (RuntimeException e) {
            MetricsRegistry.count(metrics, Metrics.LEASE_ACQUIRE_FAILURES, metricKind(key), "error");
            throw e;
        }
        if (lease.isEmpty()) {
            MetricsRegistry.count(metrics, Metrics.LEASE_ACQUIRE_FAILURES, metricKind(key), "held");
            return Optional.empty();
        }
        Held h = new Held(lease.get());
        held.add(h);
        return Optional.of(h);
    }

    /**
     * One heartbeat round. Public so tests can drive it without a thread; the scheduler calls it every interval.
     *
     * @return how many leases were found lost in this round
     */
    public int renewAll() {
        int lostNow = 0;
        Held[] snapshot = held.toArray(new Held[0]);
        for (Held h : snapshot) {
            if (h.lost) {
                continue;
            }
            try {
                if (leases.renew(h.lease, ttl)) {
                    h.lastRenewedNanos = nanoClock.getAsLong();
                } else {
                    h.lost = true;
                    lostNow++;
                    MetricsRegistry.count(metrics, Metrics.LEASE_LOST, metricKind(h.lease.key()));
                    LOG.log(System.Logger.Level.WARNING, "A {0} lease was lost; its worker must stop", kindOf(h.lease.key()));
                }
            } catch (RuntimeException e) {
                // The database could not be reached. The lease may still be valid, so try again next round, but a worker
                // cannot keep working for longer than a ttl without proof (see Held.lost()).
                LOG.log(System.Logger.Level.WARNING, "Could not renew a {0} lease: {1}", kindOf(h.lease.key()),
                        e.getClass().getSimpleName());
                if (h.lost()) {
                    h.lost = true;
                    lostNow++;
                }
            }
        }
        return lostNow;
    }

    /** Starts the heartbeat thread. Safe to call more than once. */
    public synchronized void start() {
        if (scheduler != null) {
            return;
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "lease-heartbeat");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                renewAll();
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.ERROR, "Heartbeat round failed: {0}", e.getClass().getSimpleName());
            }
        }, interval.toMillis(), interval.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** Stops the heartbeat and gives every lease this keeper still holds back. */
    @Override
    public synchronized void close() {
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
        for (Held h : held.toArray(new Held[0])) {
            h.close();
        }
    }

    /** Only the kind of lease (ANALYSIS, EXECUTION, ...) goes into logs: a comment lease key names a repository. */
    private volatile MetricsRegistry metrics;

    /** Optional per-instance counters; without a registry nothing is counted. */
    public void setMetrics(MetricsRegistry metrics) {
        this.metrics = metrics;
    }

    private static String metricKind(String key) {
        String k = kindOf(key).toLowerCase(java.util.Locale.ROOT);
        return k.replace('-', '_');
    }

    static String kindOf(String key) {
        int colon = key.indexOf(':');
        return colon < 0 ? "UNKNOWN" : key.substring(0, colon);
    }
}
