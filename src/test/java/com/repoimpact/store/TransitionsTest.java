package com.repoimpact.store;

import com.repoimpact.exec.ExecutionStatus;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The lifecycle rules as pure data: no store and no database. */
class TransitionsTest {

    private static boolean analysis(RunStatus from, RunStatus to) {
        return Transitions.allowed(WorkflowKind.ANALYSIS, from.name(), to.name());
    }

    private static boolean execution(ExecutionStatus from, ExecutionStatus to) {
        return Transitions.allowed(WorkflowKind.EXECUTION, from.name(), to.name());
    }

    @Test
    void everyAnalysisStatusHasARuleRow() {
        Set<String> all = Arrays.stream(RunStatus.values()).map(Enum::name).collect(Collectors.toSet());
        assertEquals(all, Transitions.statuses(WorkflowKind.ANALYSIS), "a new status must be added to the table");
    }

    @Test
    void everyExecutionStatusExceptTheStartHasARuleRow() {
        Set<String> all = Arrays.stream(ExecutionStatus.values()).map(Enum::name).collect(Collectors.toSet());
        assertEquals(all, Transitions.statuses(WorkflowKind.EXECUTION), "a new status must be added to the table");
    }

    @Test
    void theNormalAnalysisPathIsAllowed() {
        assertTrue(analysis(RunStatus.PENDING, RunStatus.RUNNING));
        assertTrue(analysis(RunStatus.RUNNING, RunStatus.COMPLETED));
        assertTrue(analysis(RunStatus.RUNNING, RunStatus.FAILED));
        assertTrue(analysis(RunStatus.RUNNING, RunStatus.INTERRUPTED));
    }

    @Test
    void theMovesTheStoreAlwaysAllowedStayAllowed() {
        assertTrue(analysis(RunStatus.PENDING, RunStatus.COMPLETED), "the store always allowed completing a pending run");
        assertTrue(analysis(RunStatus.PENDING, RunStatus.FAILED), "e.g. when the analysis queue is full");
        assertTrue(analysis(RunStatus.COMPLETED, RunStatus.COMPLETED), "a repeated completion replaces the report");
        assertTrue(analysis(RunStatus.FAILED, RunStatus.PENDING), "retry");
        assertTrue(analysis(RunStatus.INTERRUPTED, RunStatus.PENDING), "retry");
    }

    @Test
    void aFinishedAnalysisDoesNotChangeExceptByRetryOrRecompletion() {
        for (RunStatus from : new RunStatus[]{RunStatus.COMPLETED, RunStatus.FAILED, RunStatus.INTERRUPTED, RunStatus.CANCELLED}) {
            for (RunStatus to : RunStatus.values()) {
                boolean retry = (from == RunStatus.FAILED || from == RunStatus.INTERRUPTED) && to == RunStatus.PENDING;
                boolean again = from == RunStatus.COMPLETED && to == RunStatus.COMPLETED;
                assertEquals(retry || again, analysis(from, to), from + " -> " + to);
            }
        }
    }

    @Test
    void cancelledIsFinalAndOnlyAPendingAnalysisCanBeCancelled() {
        for (RunStatus to : RunStatus.values()) {
            assertFalse(analysis(RunStatus.CANCELLED, to), "CANCELLED -> " + to);
        }
        for (RunStatus from : RunStatus.values()) {
            assertEquals(from == RunStatus.PENDING, analysis(from, RunStatus.CANCELLED), from + " -> CANCELLED");
        }
        assertEquals(Set.of("PENDING"), Transitions.sources(WorkflowKind.ANALYSIS, "CANCELLED"));
    }

    @Test
    void aRunningAnalysisIsNotStartedAgainNorMovedBackToPending() {
        assertFalse(analysis(RunStatus.RUNNING, RunStatus.RUNNING));
        assertFalse(analysis(RunStatus.RUNNING, RunStatus.PENDING));
        assertFalse(analysis(RunStatus.COMPLETED, RunStatus.RUNNING));
        assertFalse(analysis(RunStatus.INTERRUPTED, RunStatus.COMPLETED), "a late finish after recovery is refused");
        assertFalse(analysis(RunStatus.INTERRUPTED, RunStatus.FAILED));
    }

    @Test
    void anExecutionStartsOnlyFromQueuedAndEndsInAResultStatus() {
        assertTrue(execution(ExecutionStatus.QUEUED, ExecutionStatus.RUNNING));
        for (ExecutionStatus from : ExecutionStatus.values()) {
            assertEquals(from == ExecutionStatus.QUEUED, execution(from, ExecutionStatus.RUNNING), from + " -> RUNNING");
        }
        for (ExecutionStatus to : new ExecutionStatus[]{ExecutionStatus.COMPLETED, ExecutionStatus.BUILD_FAILED,
                ExecutionStatus.TIMED_OUT, ExecutionStatus.FAILED, ExecutionStatus.INTERRUPTED}) {
            assertTrue(execution(ExecutionStatus.RUNNING, to), "RUNNING -> " + to);
            assertTrue(execution(ExecutionStatus.QUEUED, to), "QUEUED -> " + to);
        }
    }

    @Test
    void aRunningExecutionCannotBeCancelledAndOnlyAQueuedOneCan() {
        for (ExecutionStatus from : ExecutionStatus.values()) {
            assertEquals(from == ExecutionStatus.QUEUED, execution(from, ExecutionStatus.CANCELLED), from + " -> CANCELLED");
        }
        assertEquals(Set.of("QUEUED"), Transitions.sources(WorkflowKind.EXECUTION, "CANCELLED"));
    }

    @Test
    void aFinishedExecutionCanOnlyBeSupersededAndSupersededIsFinal() {
        for (ExecutionStatus from : new ExecutionStatus[]{ExecutionStatus.NOT_EXECUTED, ExecutionStatus.COMPLETED,
                ExecutionStatus.BUILD_FAILED, ExecutionStatus.TIMED_OUT, ExecutionStatus.FAILED,
                ExecutionStatus.INTERRUPTED, ExecutionStatus.CANCELLED}) {
            for (ExecutionStatus to : ExecutionStatus.values()) {
                assertEquals(to == ExecutionStatus.SUPERSEDED, execution(from, to), from + " -> " + to);
            }
        }
        for (ExecutionStatus to : ExecutionStatus.values()) {
            assertFalse(execution(ExecutionStatus.SUPERSEDED, to), "SUPERSEDED -> " + to);
        }
        assertFalse(execution(ExecutionStatus.QUEUED, ExecutionStatus.SUPERSEDED), "an active run is never superseded");
        assertFalse(execution(ExecutionStatus.RUNNING, ExecutionStatus.SUPERSEDED));
    }

    @Test
    void unknownStatusesAndKindsAreNeverAllowed() {
        assertFalse(Transitions.allowed(WorkflowKind.ANALYSIS, "NOPE", "RUNNING"));
        assertFalse(Transitions.allowed(WorkflowKind.ANALYSIS, "PENDING", "NOPE"));
        assertFalse(Transitions.allowed(WorkflowKind.ANALYSIS, null, "PENDING"));
        assertFalse(Transitions.allowed(WorkflowKind.TEST_IMPACT, "RUNNING", "COMPLETED"),
                "test impact runs are recomputed from any state, so they have no table");
        assertTrue(Transitions.statuses(WorkflowKind.TEST_IMPACT).isEmpty());
    }

    @Test
    void requireNamesTheKindTheRunAndBothStatuses() {
        Transitions.require(WorkflowKind.ANALYSIS, 5, "PENDING", "RUNNING");
        IllegalTransitionException e = assertThrows(IllegalTransitionException.class,
                () -> Transitions.require(WorkflowKind.EXECUTION, 12, "COMPLETED", "RUNNING"));
        assertEquals(WorkflowKind.EXECUTION, e.kind());
        assertEquals(12, e.runId());
        assertEquals("COMPLETED", e.from());
        assertEquals("RUNNING", e.to());
        assertTrue(e.getMessage().contains("12") && e.getMessage().contains("COMPLETED") && e.getMessage().contains("RUNNING"));
    }

    @Test
    void sourcesListEveryStatusThatMayMoveToATarget() {
        assertEquals(Set.of("PENDING"), Transitions.sources(WorkflowKind.ANALYSIS, "RUNNING"));
        assertEquals(Set.of("FAILED", "INTERRUPTED"), Transitions.sources(WorkflowKind.ANALYSIS, "PENDING"));
        assertEquals(Set.of("PENDING", "RUNNING"), Transitions.sources(WorkflowKind.ANALYSIS, "FAILED"));
        assertEquals(Set.of("QUEUED"), Transitions.sources(WorkflowKind.EXECUTION, "RUNNING"));
    }

    @Test
    void isFinalIsTrueForStatusesThatOnlyRecoveryCanChange() {
        assertTrue(Transitions.isFinal(WorkflowKind.EXECUTION, "COMPLETED"));
        assertTrue(Transitions.isFinal(WorkflowKind.EXECUTION, "SUPERSEDED"));
        assertFalse(Transitions.isFinal(WorkflowKind.EXECUTION, "QUEUED"));
        assertTrue(Transitions.isFinal(WorkflowKind.ANALYSIS, "CANCELLED"));
        assertFalse(Transitions.isFinal(WorkflowKind.ANALYSIS, "RUNNING"));
        assertFalse(Transitions.isFinal(WorkflowKind.ANALYSIS, "FAILED"), "a failed analysis can be retried");
    }
}
