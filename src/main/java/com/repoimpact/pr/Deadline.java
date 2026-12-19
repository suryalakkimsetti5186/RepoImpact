package com.repoimpact.pr;

import java.time.Duration;
import java.util.function.LongSupplier;

/** The total time one publish call may take, shared by every HTTP call and every wait inside it. */
public final class Deadline {

    private final long endNanos;
    private final LongSupplier nanoClock;

    private Deadline(long endNanos, LongSupplier nanoClock) {
        this.endNanos = endNanos;
        this.nanoClock = nanoClock;
    }

    public static Deadline after(Duration budget) {
        return after(budget, System::nanoTime);
    }

    public static Deadline after(Duration budget, LongSupplier nanoClock) {
        return new Deadline(nanoClock.getAsLong() + budget.toNanos(), nanoClock);
    }

    public long remainingMillis() {
        return Math.max(0, (endNanos - nanoClock.getAsLong()) / 1_000_000L);
    }

    public boolean expired() {
        return remainingMillis() <= 0;
    }
}
