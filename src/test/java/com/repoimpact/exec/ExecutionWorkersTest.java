package com.repoimpact.exec;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutionWorkersTest {

    @Test
    void runsWorkOnItsOwnDaemonThread() throws Exception {
        try (ExecutionWorkers w = new ExecutionWorkers(1, 1)) {
            CountDownLatch done = new CountDownLatch(1);
            AtomicBoolean daemon = new AtomicBoolean();
            w.execute(() -> {
                daemon.set(Thread.currentThread().isDaemon() && Thread.currentThread().getName().equals("test-execution"));
                done.countDown();
            });
            assertTrue(done.await(5, TimeUnit.SECONDS));
            assertTrue(daemon.get());
        }
    }

    @Test
    void theQueueIsBoundedAndRefusesInsteadOfGrowing() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(1);
        try (ExecutionWorkers w = new ExecutionWorkers(1, 1)) {
            w.execute(() -> {
                started.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            w.execute(() -> { });
            assertThrows(RejectedExecutionException.class, () -> w.execute(() -> { }));
            release.countDown();
        }
    }

    @Test
    void closingInterruptsRunningWork() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        ExecutionWorkers w = new ExecutionWorkers(1, 1);
        w.execute(() -> {
            started.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                interrupted.countDown();
            }
        });
        assertTrue(started.await(5, TimeUnit.SECONDS));
        w.close();
        assertTrue(interrupted.await(5, TimeUnit.SECONDS));
    }

    @Test
    void invalidSizesAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> new ExecutionWorkers(0, 1));
        assertThrows(IllegalArgumentException.class, () -> new ExecutionWorkers(1, -1));
    }
}
