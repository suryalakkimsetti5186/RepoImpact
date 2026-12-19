package com.repoimpact.workflow;

import com.repoimpact.pr.GitHubApiException;
import com.repoimpact.pr.PrCommentService;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/** Test doubles for the comment scheduler: a manual executor and a recording publisher. */
public final class CommentFakes {

    private CommentFakes() {
    }

    /** Collects what would run, so a test decides when the background work happens. */
    public static final class Manual implements Executor {
        public final List<Runnable> tasks = new ArrayList<>();
        public boolean full;

        @Override
        public void execute(Runnable r) {
            if (full) {
                throw new RejectedExecutionException("full");
            }
            tasks.add(r);
        }

        public void runAll() {
            List<Runnable> copy = new ArrayList<>(tasks);
            tasks.clear();
            copy.forEach(Runnable::run);
        }
    }

    public static class FakePublisher implements CommentScheduler.Publisher {
        public boolean enabled = true;
        public final List<Long> published = new ArrayList<>();
        public RuntimeException runtimeFailure;
        public GitHubApiException apiFailure;

        @Override
        public boolean enabled() {
            return enabled;
        }

        @Override
        public PrCommentService.Result publish(long analysisId) throws GitHubApiException {
            published.add(analysisId);
            if (apiFailure != null) {
                throw apiFailure;
            }
            if (runtimeFailure != null) {
                throw runtimeFailure;
            }
            return new PrCommentService.Result(PrCommentService.Outcome.POSTED, null, "https://example.test/c/1");
        }
    }
}
