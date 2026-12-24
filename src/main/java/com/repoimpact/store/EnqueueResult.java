package com.repoimpact.store;

/**
 * @param created false when an active run of the analysis already existed; {@code run} is then that run and nothing
 *                was changed
 */
public record EnqueueResult(TestExecutionRun run, boolean created) {
}
