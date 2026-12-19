package com.repoimpact.pr;

import com.repoimpact.exec.ExecutionStatus;
import com.repoimpact.exec.Redactor;
import com.repoimpact.exec.TestOutcome;
import com.repoimpact.store.RunStatus;
import com.repoimpact.store.TestExecutionResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.repoimpact.pr.PrFixtures.execution;
import static com.repoimpact.pr.PrFixtures.failure;
import static com.repoimpact.pr.PrFixtures.input;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PrCommentRendererTest {

    private final PrCommentRenderer renderer = new PrCommentRenderer();

    private String render(PrCommentInput in) {
        return renderer.render(in);
    }

    private static int count(String text, String part) {
        int n = 0;
        for (int i = text.indexOf(part); i >= 0; i = text.indexOf(part, i + 1)) {
            n++;
        }
        return n;
    }

    @Test
    void theMarkerIsTheVeryFirstLineAndAppearsOnce() {
        String body = render(input(null, List.of()));
        assertTrue(body.startsWith(PrCommentRenderer.MARKER + "\n"));
        assertEquals(1, count(body, "repoimpact:pr-report"));
    }

    @Test
    void theSameInputGivesTheSameText() {
        assertEquals(render(input(execution(ExecutionStatus.COMPLETED, null), List.of())),
                render(input(execution(ExecutionStatus.COMPLETED, null), List.of())));
    }

    @Test
    void withoutAnExecutionItSaysTestsWereNotExecuted() {
        String body = render(input(null, List.of()));
        assertTrue(body.contains("Tests were not executed"));
        assertTrue(body.contains("Selected tests: 7"));
        assertTrue(body.contains("Changed methods: 2"));
        assertTrue(body.contains("`bbbbbbbbbbbb`"));
        assertTrue(body.contains("pull request #3"));
    }

    @Test
    void notExecutedReasonsAreExplainedInPlainWords() {
        String disabled = render(input(execution(ExecutionStatus.NOT_EXECUTED, "EXECUTION_DISABLED: whatever internal text"), List.of()));
        assertTrue(disabled.contains("Tests were not executed: test execution is turned off on this server."));
        assertFalse(disabled.contains("whatever internal text"));
        String fork = render(input(execution(ExecutionStatus.NOT_EXECUTED, "HEAD_REPOSITORY_UNKNOWN: x"), List.of()));
        assertTrue(fork.contains("may come from a fork"));
        String forkBlocked = render(input(execution(ExecutionStatus.NOT_EXECUTED, "FORK_PR_NOT_ALLOWED: x"), List.of()));
        assertTrue(forkBlocked.contains("pull requests from forks are not executed"));
        String unknown = render(input(execution(ExecutionStatus.NOT_EXECUTED, "SOMETHING_NEW: /srv/secret/path"), List.of()));
        assertTrue(unknown.contains("the run was not started"));
        assertFalse(unknown.contains("/srv/secret/path"));
        assertTrue(render(input(execution(ExecutionStatus.NOT_EXECUTED, null), List.of())).contains("the run was not started"));
    }

    @Test
    void everyExecutionStatusHasAnHonestHeadlineAndNeverClaimsSuccessWithoutResults() {
        for (ExecutionStatus st : ExecutionStatus.values()) {
            String body = render(input(execution(st, "NOTHING_SELECTED: x"), List.of()));
            assertTrue(body.contains("### Test execution"), st.name());
            if (st != ExecutionStatus.COMPLETED) {
                assertFalse(body.contains("passed.**"), st.name());
                assertFalse(body.contains("Passed:"), st.name());
            }
            assertFalse(body.contains("secret build log"), st.name());
        }
        assertTrue(render(input(execution(ExecutionStatus.BUILD_FAILED, null), List.of())).contains("**The build failed**"));
        assertTrue(render(input(execution(ExecutionStatus.TIMED_OUT, null), List.of())).contains("timed out"));
        assertTrue(render(input(execution(ExecutionStatus.RUNNING, null), List.of())).contains("in progress"));
        assertTrue(render(input(execution(ExecutionStatus.FAILED, null), List.of())).contains("could not be completed"));
        assertTrue(render(input(execution(ExecutionStatus.INTERRUPTED, null), List.of())).contains("could not be completed"));
        assertTrue(render(input(execution(ExecutionStatus.SUPERSEDED, null), List.of())).contains("newer execution run"));
    }

    @Test
    void aCompletedRunShowsCountsAndTheOnlySelectedTestsNotice() {
        String body = render(input(execution(ExecutionStatus.COMPLETED, null), List.of()));
        assertTrue(body.contains("Executed: 7"));
        assertTrue(body.contains("Passed: 5"));
        assertTrue(body.contains("Failed: 1"));
        assertTrue(body.contains("Errors: 1"));
        assertTrue(body.contains("Skipped: 0"));
        assertTrue(body.contains("Not run (no report found): 0"));
        assertTrue(body.contains("Only the tests selected by the impact analysis were run"));
        assertTrue(body.contains("**Selected tests failed** (2 of 7 executed)."));
    }

    @Test
    void anAllGreenRunSaysSoAndKeepsTheLimitation() {
        var ex = new com.repoimpact.store.TestExecutionRun(9L, 1L, "acme/shop", 3, PrFixtures.HEAD, ExecutionStatus.COMPLETED, null,
                "MAVEN", false, List.of(), 4, 4, 4, 0, 0, 0, 0, null, null, null, null, null, null);
        String body = render(input(ex, List.of()));
        assertTrue(body.contains("**All 4 executed selected tests passed.**"));
        assertTrue(body.contains("does not prove that the other tests pass"));
    }

    @Test
    void failuresAreCappedAtTwentyAndShowOneLineMessagesWithoutStackTraces() {
        List<TestExecutionResult> many = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            many.add(failure("p.T#t" + i + "()", "expected 1\nbut was 2\n\tat Foo.bar(Foo.java:1)", TestOutcome.FAILED));
        }
        many.add(failure("p.T#passed()", "x", TestOutcome.PASSED));
        String body = render(input(execution(ExecutionStatus.COMPLETED, null), many));
        assertEquals(20, count(body, "- `p.T#t"));
        assertTrue(body.contains("… and 5 more not listed here"));
        assertTrue(body.contains("`expected 1 but was 2 at Foo.bar(Foo.java:1)`"));
        assertFalse(body.contains("p.T#passed"));
        assertFalse(body.contains("com.secret.Stack"));
    }

    @Test
    void failuresNotInTheListAreStillCountedFromTheRunTotals() {
        String body = render(input(execution(ExecutionStatus.COMPLETED, null), List.of(failure("p.T#a()", "boom", TestOutcome.FAILED))));
        assertTrue(body.contains("and 1 more not listed here"), "the run reports 2 failed or errored tests but only 1 was supplied");
    }

    @Test
    void errorOutcomesAreLabelledAndMissingMessagesFallBack() {
        String body = render(input(execution(ExecutionStatus.COMPLETED, null), List.of(
                failure("p.T#a()", null, TestOutcome.ERROR),
                new TestExecutionResult("p.T#b()", TestOutcome.FAILED, 1, null, " ", null))));
        assertTrue(body.contains("`p.T#a()` (error): `java.lang.AssertionError`"));
        assertTrue(body.contains("`p.T#b()` (failed): _no message_"));
    }

    @Test
    void prControlledTextCannotInjectMarkdownHtmlMentionsOrTheMarker() {
        String evil = "`</details><img src=x onerror=alert(1)> @everyone @octocat [click](http://evil) ![i](http://evil/p.png)\n"
                + "<!-- repoimpact:pr-report --> # heading | table |";
        String body = render(input(execution(ExecutionStatus.COMPLETED, null), List.of(failure(evil, evil, TestOutcome.FAILED))));
        assertTrue(body.startsWith(PrCommentRenderer.MARKER + "\n"));
        for (String line : body.split("\n")) {
            if (line.contains("repoimpact:pr-report") && !line.equals(PrCommentRenderer.MARKER)) {
                assertTrue(line.startsWith("- `"), "a forged marker is only visible text inside code: " + line);
            }
        }
        for (String line : body.split("\n")) {
            if (line.contains("@everyone")) {
                assertTrue(line.startsWith("- `"), "mentions only occur inside code spans: " + line);
                assertEquals(0, count(line, "`") % 2);
                assertEquals(4, count(line, "`"));
            }
        }
        assertFalse(body.contains("\n# heading"), "no heading can start a line");
        for (String line : body.split("\n")) {
            if (line.contains("</details>") && !line.equals("</details>")) {
                assertTrue(line.startsWith("- `"), "a closing tag in text stays inside code: " + line);
            }
        }
        assertFalse(body.contains("`</details>"), "the first backtick became an apostrophe");
    }

    @Test
    void methodNamesInTheDetailsAreAlsoInert() {
        var run = PrFixtures.run(RunStatus.COMPLETED);
        var changed = List.of(new com.repoimpact.git.ChangedMethod("p.C#<script>alert(1)</script>@all`x", "p.C", "f", com.repoimpact.git.ChangeType.ADDED, 1, 2));
        String body = render(new PrCommentInput(run, changed, List.of(), null, null, List.of()));
        assertTrue(body.contains("`p.C#<script>alert(1)</script>@all'x` — added"));
        assertTrue(body.contains("No test selection is available"));
    }

    @Test
    void controlAndBidiCharactersAreRemoved() {
        String body = render(input(execution(ExecutionStatus.COMPLETED, null), List.of(
                failure("p.T#a()", "a\u0000b‮c d\re​f", TestOutcome.FAILED))));
        assertTrue(body.contains("`a b c d e f`"));
        assertFalse(body.contains("‮"));
        assertFalse(body.contains("\u0000"));
    }

    @Test
    void longMessagesAreShortened() {
        String body = render(input(execution(ExecutionStatus.COMPLETED, null), List.of(
                failure("p.T#a()", "x".repeat(5000), TestOutcome.FAILED))));
        assertTrue(body.contains("`" + "x".repeat(200) + "…`"));
        assertFalse(body.contains("x".repeat(201)));
    }

    @Test
    void detailsListsTopTenOfEach() {
        var run = PrFixtures.run(RunStatus.COMPLETED);
        String body = render(new PrCommentInput(run, PrFixtures.changed(15), PrFixtures.impacted(12), null, null, List.of()));
        assertTrue(body.contains("<details>\n<summary>Changed and impacted methods</summary>"));
        assertTrue(body.contains("(top 10 of 15)"));
        assertTrue(body.contains("(top 10 of 12)"));
        assertEquals(10, count(body, "p.C#m"));
        assertEquals(10, count(body, "p.D#u"));
        assertTrue(body.indexOf("<details>") < body.indexOf("p.C#m0"));
        assertTrue(body.indexOf("p.D#u9") < body.indexOf("</details>"));
    }

    @Test
    void noMethodsMeansNoDetailsBlock() {
        var run = PrFixtures.run(RunStatus.COMPLETED);
        assertFalse(render(new PrCommentInput(run, List.of(), List.of(), null, null, List.of())).contains("<details>"));
    }

    @Test
    void aNotCompletedAnalysisIsStatedAndShowsNoNumbersAsResults() {
        String body = render(new PrCommentInput(PrFixtures.run(RunStatus.FAILED), List.of(), List.of(), null, null, List.of()));
        assertTrue(body.contains("**The impact analysis did not complete.**"));
    }

    @Test
    void analysisWarningsAreCountedNotQuoted() {
        var base = PrFixtures.run(RunStatus.COMPLETED);
        var run = new com.repoimpact.store.RunRecord(base.id(), base.deliveryId(), base.kind(), base.repository(), base.branch(), base.prNumber(),
                base.baseSha(), null, base.headSha(), base.status(), null, 1, 1, 1, "src/A.java: boom @evil\nsrc/B.java: bang", base.createdAt(), null, null);
        String body = render(new PrCommentInput(run, List.of(), List.of(), null, null, List.of()));
        assertTrue(body.contains("Files that could not be analysed: 2"));
        assertFalse(body.contains("@evil"));
    }

    @Test
    void secretsThatSlipIntoTextAreMaskedByTheFinalPass() {
        String token = "ghp_" + "A".repeat(36);
        String body = render(input(execution(ExecutionStatus.COMPLETED, null), List.of(
                failure("p.T#a()", "login failed with " + token, TestOutcome.FAILED))));
        assertFalse(body.contains(token));
        assertTrue(body.contains(Redactor.MASK));
        PrCommentRenderer custom = new PrCommentRenderer(new Redactor(List.of("hunter2hunter2")));
        assertFalse(custom.render(input(execution(ExecutionStatus.COMPLETED, null), List.of(
                failure("p.T#a()", "pw hunter2hunter2", TestOutcome.FAILED)))).contains("hunter2hunter2"));
    }

    @Test
    void aHugeReportIsKeptUnderTheLimit() {
        var run = PrFixtures.run(RunStatus.COMPLETED);
        var big = new ArrayList<com.repoimpact.git.ChangedMethod>();
        for (int i = 0; i < 10; i++) {
            big.add(new com.repoimpact.git.ChangedMethod("m" + i, "c", "f", com.repoimpact.git.ChangeType.ADDED, 1, 2));
        }
        List<TestExecutionResult> many = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            many.add(failure("t" + i, "x".repeat(300), TestOutcome.FAILED));
        }
        String body = render(new PrCommentInput(run, big, List.of(), PrFixtures.tia(), execution(ExecutionStatus.COMPLETED, null), many));
        assertTrue(body.length() < PrCommentRenderer.MAX_CHARS, "caps keep normal reports far below the limit");
    }

    @Test
    void goldenSnapshot() {
        String body = render(input(execution(ExecutionStatus.COMPLETED, null), List.of(
                failure("p.T#a()", "boom", TestOutcome.FAILED), failure("p.T#b()", "bad", TestOutcome.ERROR))));
        String expected = """
                <!-- repoimpact:pr-report -->
                ## RepoImpact report

                **Selected tests failed** (2 of 7 executed).

                Commit `bbbbbbbbbbbb` of `acme/shop`, pull request #3

                ### Impact
                - Changed files: 4
                - Changed methods: 2
                - Potentially affected methods: 5

                ### Test selection
                - Selected tests: 7
                - Optional tests: 3
                - Tests that could not be mapped: 2
                - Tests not affected: 17
                - Total tests found: 30

                ### Test execution
                - Selected: 7
                - Executed: 7
                - Passed: 5
                - Failed: 1
                - Errors: 1
                - Skipped: 0
                - Not run (no report found): 0

                Only the tests selected by the impact analysis were run, not the whole test suite. A passing result here does not prove that the other tests pass.

                **Failed tests**
                - `p.T#a()` (failed): `boom`
                - `p.T#b()` (error): `bad`

                <details>
                <summary>Changed and impacted methods</summary>

                **Changed methods** (top 2 of 2)
                - `p.C#m0()` — modified
                - `p.C#m1()` — modified

                **Impacted methods** (top 2 of 2)
                - `p.D#u0()` — direct, distance 1
                - `p.D#u1()` — direct, distance 1

                </details>

                ---
                _Generated by RepoImpact. The result describes the analyzed commit only and is updated when the pull request changes._
                """;
        assertEquals(expected, body);
    }
}
