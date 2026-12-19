package com.repoimpact.exec;

import com.repoimpact.exec.TestExecutionRunner.Engine;
import com.repoimpact.exec.TestExecutionRunner.Requested;
import com.repoimpact.exec.TestExecutionRunner.Start;
import com.repoimpact.github.PullRequestSource;
import com.repoimpact.github.SourceHeadResolver;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.InMemorySourceStore;
import com.repoimpact.store.InMemoryTestExecutionStore;
import com.repoimpact.store.InMemoryTestImpactStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The real execution runner decides with the stored webhook source: same repository runs, everything else is recorded
 * as not executed. The sandbox is a fake that must never start for a fork.
 */
class SourceForkGuardTest {

    @TempDir
    Path temp;

    private final InMemoryAnalysisStore runs = new InMemoryAnalysisStore();
    private final InMemoryTestImpactStore tia = new InMemoryTestImpactStore();
    private final InMemoryTestExecutionStore store = new InMemoryTestExecutionStore();
    private final InMemorySourceStore sources = new InMemorySourceStore();
    private final TestExecutionRunnerTest.FakeSandbox sandbox = new TestExecutionRunnerTest.FakeSandbox();
    private final TestExecutionRunnerTest.FakeExporter exporter = new TestExecutionRunnerTest.FakeExporter();
    private final List<Runnable> queue = new ArrayList<>();

    private TestExecutionRunner runner() {
        return new TestExecutionRunner(runs, tia, store, queue::add, true,
                () -> new Engine(sandbox, new ExecutionPlanner(ExecutionSettings.offline("repoimpact/runner:1.0.0", "vol"))),
                exporter, new SourceHeadResolver(sources), new Redactor(), 5, temp);
    }

    private Requested request(String delivery) {
        long id = ExecutionFixtures.completedAnalysis(runs, tia, "acme/shop", delivery);
        return runner().request(id, false);
    }

    @Test
    void aVerifiedSameRepositoryPullRequestMayRun() {
        sources.save("d1", new PullRequestSource("acme/shop", 100L, 100L));
        assertEquals(Start.STARTED, request("d1").start());
        assertEquals(1, queue.size());
    }

    @Test
    void aForkIsRecordedAsNotExecutedAndNothingIsQueued() {
        sources.save("d1", new PullRequestSource("mallory/shop", 200L, 100L));
        Requested r = request("d1");
        assertEquals(Start.RECORDED, r.start());
        assertEquals(ExecutionStatus.NOT_EXECUTED, r.run().status());
        assertTrue(r.run().reason().startsWith("FORK_PR_NOT_ALLOWED"), r.run().reason());
        assertTrue(queue.isEmpty());
        assertTrue(sandbox.requests.isEmpty());
        assertTrue(exporter.shas.isEmpty(), "the fork's code is not even exported");
    }

    @Test
    void aForkWithTheSameNameAsTheBaseIsStillNotExecuted() {
        sources.save("d1", new PullRequestSource("acme/shop", 200L, 100L));
        assertTrue(request("d1").run().reason().startsWith("FORK_PR_NOT_ALLOWED"));
        assertTrue(queue.isEmpty());
    }

    @Test
    void aDeletedForkIsNotExecuted() {
        sources.save("d1", new PullRequestSource(null, 200L, 100L));
        assertTrue(request("d1").run().reason().startsWith("FORK_PR_NOT_ALLOWED"));
    }

    @Test
    void anUnknownSourceFailsClosed() {
        sources.save("d1", PullRequestSource.unknown());
        Requested r = request("d1");
        assertEquals(Start.RECORDED, r.start());
        assertTrue(r.run().reason().startsWith("HEAD_REPOSITORY_UNKNOWN"), r.run().reason());
        assertTrue(queue.isEmpty());
    }

    @Test
    void aMissingSourceFailsClosed() {
        Requested r = request("never-stored");
        assertEquals(Start.RECORDED, r.start());
        assertTrue(r.run().reason().startsWith("HEAD_REPOSITORY_UNKNOWN"), r.run().reason());
        assertTrue(sandbox.requests.isEmpty());
    }
}
