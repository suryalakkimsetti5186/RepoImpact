package com.repoimpact.github;

import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.RunRecord;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * Makes a webhook that was accepted but never analysed survive a crash.
 *
 * <p>{@link WebhookService} records a delivery as PENDING and then hands it to an in-memory queue. If the process dies
 * in between, the PENDING row stays and a GitHub redelivery would only answer "duplicate". At start-up this class takes
 * every PENDING run <em>created before this process started</em> (so it cannot be in this process's own queue) and hands
 * it to the workers again, rebuilding the event from the stored run. Runs created after start-up are never touched.
 * When the queue cannot take them all, the rest are marked FAILED, which makes a redelivery requeue them (the same
 * behaviour as a full queue at webhook time), so nothing is left PENDING forever.
 *
 * <p>Assumes one application instance per database: another instance's own queued runs are indistinguishable from
 * orphans. Runs that were RUNNING when the process died are handled by the interruption recovery of milestone 7.4b.
 */
public class PendingRunDispatcher {

    static final int BATCH = 500;
    static final String QUEUE_FULL_MESSAGE = "Analysis queue was full after a restart; redeliver the webhook to retry";

    private final AnalysisStore store;
    private final ImpactJob job;
    private final Executor executor;
    private final Instant bootTime;

    /** @param bootTime runs created at or after this instant belong to the current process and are left alone */
    public PendingRunDispatcher(AnalysisStore store, ImpactJob job, Executor executor, Instant bootTime) {
        this.store = store;
        this.job = job;
        this.executor = executor;
        this.bootTime = bootTime;
    }

    /** @return how many runs were handed to the workers */
    public int dispatchOrphans() {
        List<RunRecord> orphans = store.pendingBefore(bootTime, BATCH);
        int started = 0;
        boolean full = false;
        for (RunRecord run : orphans) {
            if (full) {
                store.fail(run.id(), QUEUE_FULL_MESSAGE);
                continue;
            }
            WebhookEvent event = eventOf(run);
            try {
                executor.execute(() -> job.run(run.id(), event));
                started++;
            } catch (RejectedExecutionException e) {
                full = true;
                store.fail(run.id(), QUEUE_FULL_MESSAGE);
            }
        }
        return started;
    }

<<<<<<< HEAD
    /**
     * Hands PENDING runs created before {@code cutoff} to the workers again, but only while {@code idle} says the queue has
     * room. A run is left PENDING when its worker died between claiming it and starting it, or when the claim was
     * refused while a dead worker's lease was still valid; nothing else would ever pick it up. A run that is merely
     * waiting in a queue is protected by the lease and by the status check in {@link ImpactJob}, so a second attempt
     * is harmless. Never marks anything FAILED.
     */
    public int redispatchStale(Instant cutoff, java.util.function.BooleanSupplier idle) {
        if (!idle.getAsBoolean()) {
            return 0;
        }
        int started = 0;
        for (RunRecord run : store.pendingBefore(cutoff, BATCH)) {
            WebhookEvent event = eventOf(run);
            try {
                executor.execute(() -> job.run(run.id(), event));
                started++;
            } catch (RejectedExecutionException e) {
                break;
            }
        }
        return started;
    }

    /** The event that produced a run: everything the analysis needs; the pull request action is not needed. */
    public static WebhookEvent eventOf(RunRecord run) {
=======
    /** The event that produced a run: everything the analysis needs; the pull request action is not needed. */
    static WebhookEvent eventOf(RunRecord run) {
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
        return new WebhookEvent(run.kind(), run.repository(), run.branch(), run.baseSha(), run.headSha(), run.prNumber(),
                null, run.deliveryId());
    }
}
