package com.repoimpact.exec;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * The dedicated, bounded worker pool for test executions, kept apart from the analysis pool. It is deliberately not a
 * {@link ThreadPoolExecutor} bean so it cannot be mistaken for the analysis executor when beans are injected by type.
 * Closing it interrupts running work, which makes the sandbox stop and remove its container.
 */
public final class ExecutionWorkers implements Executor, AutoCloseable {

    private final ThreadPoolExecutor pool;

    /** @param concurrency runs executing at once; @param queueCapacity runs allowed to wait behind them */
    public ExecutionWorkers(int concurrency, int queueCapacity) {
        if (concurrency < 1 || queueCapacity < 0) {
            throw new IllegalArgumentException("concurrency must be at least 1 and the queue capacity 0 or more");
        }
        this.pool = new ThreadPoolExecutor(concurrency, concurrency, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(Math.max(1, queueCapacity)), r -> {
                    Thread t = new Thread(r, "test-execution");
                    t.setDaemon(true);
                    return t;
                });
    }

    @Override
    public void execute(Runnable command) {
        pool.execute(command);
    }

    @Override
    public void close() {
        pool.shutdownNow();
    }
}
