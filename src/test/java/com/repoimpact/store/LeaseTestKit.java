package com.repoimpact.store;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** A clock that only moves when a test says so, usable from every test package (leases are tested without sleeping). */
public final class LeaseTestKit {

    public static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

    private LeaseTestKit() {
    }

    public static final class Hand extends Clock {
        private volatile Instant now = T0;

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

        public void advance(Duration d) {
            now = now.plus(d);
        }

        public void set(Instant at) {
            now = at;
        }
    }
}
