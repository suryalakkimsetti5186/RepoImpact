package com.repoimpact.pr;

import com.repoimpact.exec.ExecutionStatus;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.repoimpact.pr.PrFixtures.execution;
import static com.repoimpact.pr.PrFixtures.input;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The decline codes of milestone 7.4b are shown as fixed sentences, never as the stored text. */
class PrCommentDeclineReasonsTest {

    private final PrCommentRenderer renderer = new PrCommentRenderer();

    private String render(String reason) {
        return renderer.render(input(execution(ExecutionStatus.NOT_EXECUTED, reason), List.of()));
    }

    @Test
    void queueFullIsExplained() {
        String body = render("QUEUE_FULL: internal detail /srv/secret");
        assertTrue(body.contains("too many test executions were queued"));
        assertFalse(body.contains("/srv/secret"));
    }

    @Test
    void supersededIsExplained() {
        String body = render("SUPERSEDED_BY_NEWER_ANALYSIS: internal detail /srv/secret");
        assertTrue(body.contains("a newer analysis of this pull request replaced this one"));
        assertFalse(body.contains("/srv/secret"));
    }

    @Test
    void pushExecutionDisabledIsExplained() {
        assertTrue(render("PUSH_EXECUTION_DISABLED: x").contains("tests of pushes are not executed on this server"));
    }
}
