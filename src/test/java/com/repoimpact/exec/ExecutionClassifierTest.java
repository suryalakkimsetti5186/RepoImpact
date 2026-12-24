package com.repoimpact.exec;

import com.repoimpact.exec.ExecutionClassifier.Verdict;
import com.repoimpact.exec.SandboxResult.Kind;
import com.repoimpact.exec.SurefireReportParser.Parsed;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The rule: success is only reported when tests really ran. */
class ExecutionClassifierTest {

    private static SandboxResult exited(Integer exit, String log) {
        return new SandboxResult(Kind.EXITED, exit, new byte[]{1}, false, log, false, 10, null);
    }

    private static Parsed parsed(Integer maven, int reports) {
        return new Parsed(maven, List.of(), reports, List.of());
    }

    @Test
    void testsRanAndPassed() {
        assertEquals(ExecutionStatus.COMPLETED, ExecutionClassifier.classify(exited(0, ""), parsed(0, 2), null, 3).status());
    }

    @Test
    void failingTestsStillCountAsAnExecutedRun() {
        Verdict v = ExecutionClassifier.classify(exited(0, ""), parsed(1, 2), null, 3);
        assertEquals(ExecutionStatus.COMPLETED, v.status());
        assertTrue(v.reason().contains("Maven exited with 1"));
    }

    @Test
    void buildFailureWithoutReportsIsABuildFailureNotATestFailure() {
        Verdict v = ExecutionClassifier.classify(exited(0, "[ERROR] COMPILATION ERROR"), parsed(1, 0), null, 3);
        assertEquals(ExecutionStatus.BUILD_FAILED, v.status());
    }

    @Test
    void missingDependenciesAreNamedAsSuch() {
        Verdict v = ExecutionClassifier.classify(exited(0, "[ERROR] Could not resolve dependencies for project"), parsed(1, 0), null, 3);
        assertEquals(ExecutionStatus.BUILD_FAILED, v.status());
        assertTrue(v.reason().startsWith("DEPENDENCIES_UNAVAILABLE"));
    }

    @Test
    void successfulBuildWithNoReportsIsNeverSuccess() {
        Verdict v = ExecutionClassifier.classify(exited(0, ""), parsed(0, 0), null, 3);
        assertEquals(ExecutionStatus.FAILED, v.status());
        assertTrue(v.reason().startsWith("NO_TESTS_EXECUTED"));
    }

    @Test
    void timeoutAndInterruptionAndStartFailureAreDistinct() {
        assertEquals(ExecutionStatus.TIMED_OUT, ExecutionClassifier.classify(
                new SandboxResult(Kind.TIMED_OUT, null, null, false, "", false, 5, null), null, null, 1).status());
        assertEquals(ExecutionStatus.INTERRUPTED, ExecutionClassifier.classify(
                new SandboxResult(Kind.INTERRUPTED, null, null, false, "", false, 5, null), null, null, 1).status());
        assertEquals(ExecutionStatus.FAILED, ExecutionClassifier.classify(SandboxResult.startFailed("no docker", 1), null, null, 1).status());
    }

    @Test
    void dockerStartupExitCodesAreInfrastructureFailures() {
        for (int code : new int[]{125, 126, 127}) {
            Verdict v = ExecutionClassifier.classify(exited(code, "Unable to find image"), null, "x", 1);
            assertEquals(ExecutionStatus.FAILED, v.status(), "exit " + code);
            assertTrue(v.reason().startsWith("SANDBOX_START_FAILED"));
        }
    }

    @Test
    void killedContainerIsReportedAsKilled() {
        Verdict v = ExecutionClassifier.classify(exited(137, ""), null, null, 1);
        assertEquals(ExecutionStatus.FAILED, v.status());
        assertTrue(v.reason().startsWith("CONTAINER_KILLED"));
    }

    @Test
    void oversizedOrUnreadableResultsFail() {
        SandboxResult big = new SandboxResult(Kind.EXITED, 0, new byte[]{1}, true, "", false, 1, null);
        assertEquals(ExecutionStatus.FAILED, ExecutionClassifier.classify(big, null, null, 1).status());
        assertEquals(ExecutionStatus.FAILED, ExecutionClassifier.classify(exited(0, ""), null, "result is not a readable zip", 1).status());
    }

    @Test
    void unpackFailureCodeIsASetupFailure() {
        Verdict v = ExecutionClassifier.classify(exited(0, ""), parsed(97, 0), null, 1);
        assertEquals(ExecutionStatus.FAILED, v.status());
        assertTrue(v.reason().startsWith("SANDBOX_SETUP_FAILED"));
    }

    @Test
    void nothingSelectedWithAnEmptySuccessfulBuildIsStillCompleted() {
        assertEquals(ExecutionStatus.COMPLETED, ExecutionClassifier.classify(exited(0, ""), parsed(0, 0), null, 0).status());
    }
}
