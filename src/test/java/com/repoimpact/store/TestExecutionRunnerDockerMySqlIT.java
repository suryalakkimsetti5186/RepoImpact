package com.repoimpact.store;

import com.repoimpact.exec.DockerSandbox;
import com.repoimpact.exec.ExecutionPlanner;
import com.repoimpact.exec.ExecutionStatus;
import com.repoimpact.exec.Redactor;
import com.repoimpact.exec.SandboxRequest;
import com.repoimpact.exec.TestExecutionRunner;
import com.repoimpact.exec.TestOutcome;
import com.repoimpact.it.DockerSupport;
import com.repoimpact.it.MySqlSupport;
import com.repoimpact.tia.DiscoveredTest;
import com.repoimpact.tia.ImpactType;
import com.repoimpact.tia.Recommendation;
import com.repoimpact.tia.TestConfidence;
import com.repoimpact.tia.TestFramework;
import com.repoimpact.tia.TestImpact;
import com.repoimpact.tia.TestImpactReport;
import com.repoimpact.tia.TestImpactSummary;
import com.repoimpact.tia.TestKind;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class TestExecutionRunnerDockerMySqlIT {

    @BeforeAll
    static void prepareDocker() throws Exception {
        DockerSupport.prepare();
    }

    @Test
    void runnerExecutesSelectedTestsInRealDockerAndPersistsResultsInMySql() throws Exception {
        try (MySqlSupport.Database db = MySqlSupport.newDatabase()) {
            var dataSource = db.dataSource();

            JdbcAnalysisStore analyses = new JdbcAnalysisStore(dataSource);
            JdbcTestImpactStore tia = new JdbcTestImpactStore(dataSource);
            JdbcTestExecutionStore executions = new JdbcTestExecutionStore(dataSource);

            long analysisId = analyses.accept(
                    StoreContract.pullRequest("docker-mysql-" + UUID.randomUUID())
            ).runId();

            analyses.markRunning(analysisId);
            analyses.complete(analysisId, StoreContract.sampleImpact());

            String headSha = TiaStoreContract.HEAD;
            String className = "fixture.CalcTest";

            DiscoveredTest adds = discoveredTest(className, "adds");
            DiscoveredTest addsNegative = discoveredTest(className, "addsNegative");

            List<DiscoveredTest> tests = List.of(adds, addsNegative);

            List<TestImpact> impacts = tests.stream()
                    .map(test -> new TestImpact(
                            test.testId(),
                            ImpactType.DIRECT,
                            TestConfidence.HIGH,
                            "Direct fixture coverage",
                            Recommendation.SELECTED,
                            1,
                            List.of(test.testId(), "fixture.Calc#add(int,int)")
                    ))
                    .toList();

            TestImpactSummary summary = new TestImpactSummary(
                    2, 0, 1, 1, 2, 0, 0, 0,
                    Map.of("HIGH", 2),
                    Map.of("DIRECT", 2),
                    0.0, 0.0, 1
            );

            TestImpactReport report = new TestImpactReport(
                    tests, List.of(), impacts, summary, List.of()
            );

            tia.markRunning(analysisId, headSha);
            tia.complete(analysisId, headSha, report);

            var settings = DockerSupport.settings(Duration.ofMinutes(8));

            TestExecutionRunner runner = new TestExecutionRunner(
                    analyses,
                    tia,
                    executions,
                    Runnable::run,
                    true,
                    () -> new TestExecutionRunner.Engine(
                            new DockerSandbox(settings),
                            new ExecutionPlanner(settings)
                    ),
                    (run, target) -> exportFixture(target),
                    run -> Optional.of("acme/shop"),
                    new Redactor(),
                    1,
                    null
            );

            TestExecutionRunner.Requested requested = runner.request(analysisId, false);

            assertEquals(TestExecutionRunner.Start.STARTED, requested.start());

            TestExecutionRun run = executions.latest(analysisId).orElseThrow();

            System.out.println("EXECUTION STATUS: " + run.status());
System.out.println("REASON: " + run.reason());
System.out.println("LOG: " + run.log());
System.out.println("ERROR: " + run.error());

assertEquals(ExecutionStatus.COMPLETED, run.status(),
        "Execution failed. Reason: " + run.reason()
                + "\nLog: " + run.log()
                + "\nError: " + run.error());
            assertEquals("MAVEN", run.buildTool());
            assertEquals(2, run.selected());
            assertEquals(2, run.executed());
            assertEquals(2, run.passed());
            assertEquals(0, run.failed());
            assertEquals(0, run.errors());
            assertEquals(0, run.skipped());
            assertEquals(0, run.notRun());
            assertNotNull(run.startedAt());
            assertNotNull(run.finishedAt());

            ResultPage passedResults = executions.results(
                    run.id(), TestOutcome.PASSED, 0, 10
            );

            assertEquals(2, passedResults.total());
            assertEquals(2, passedResults.items().size());

            assertTrue(
                    passedResults.items().stream()
                            .anyMatch(result -> result.testId().contains("#adds"))
            );
            assertTrue(
                    passedResults.items().stream()
                            .anyMatch(result -> result.testId().contains("#addsNegative"))
            );

            assertTrue(
                    DockerSupport.containersNamed(
                            SandboxRequest.newContainerName(run.id())
                    ).isEmpty(),
                    "Docker execution container must be removed after completion"
            );
        }
    }

    private static DiscoveredTest discoveredTest(String className, String method) {
        String testId = className + "#" + method + "()";

        return new DiscoveredTest(
                testId,
                className,
                className,
                null,
                method,
                testId,
                "src/test/java/fixture/CalcTest.java",
                "fixture",
                TestFramework.JUNIT5,
                TestKind.STANDARD,
                List.of("Test"),
                false
        );
    }

    private static void exportFixture(Path target) throws java.io.IOException {
        Path source = DockerSupport.fixture("ok").toAbsolutePath();

        try (Stream<Path> paths = Files.walk(source)) {
            for (Path path : paths.toList()) {
                Path destination = target.resolve(source.relativize(path).toString());

                if (Files.isDirectory(path)) {
                    Files.createDirectories(destination);
                } else {
                    Files.copy(path, destination);
                }
            }
        }
    }
}
