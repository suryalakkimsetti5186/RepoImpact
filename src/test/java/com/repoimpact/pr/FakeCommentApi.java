package com.repoimpact.pr;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** An in-memory stand-in for the comments of one pull request, with scripted failures. */
final class FakeCommentApi implements PullRequestCommentApi {

    final List<RemoteComment> comments = new ArrayList<>();
    final List<String> calls = new ArrayList<>();
    final Set<Long> foreign = new HashSet<>();
    private final AtomicLong ids = new AtomicLong(1000);
    GitHubApiException failNext;
    long createDelayMillis;
    Runnable beforeList = () -> {
    };

    synchronized long add(String body) {
        long id = ids.incrementAndGet();
        comments.add(new RemoteComment(id, body, "https://example.test/c/" + id));
        return id;
    }

    synchronized long addForeign(String body) {
        long id = add(body);
        foreign.add(id);
        return id;
    }

    synchronized int callCount() {
        return calls.size();
    }

    synchronized long callsOf(String prefix) {
        return calls.stream().filter(c -> c.startsWith(prefix)).count();
    }

    synchronized RemoteComment get(long id) {
        return comments.stream().filter(c -> c.id() == id).findFirst().orElse(null);
    }

    private synchronized void maybeFail() throws GitHubApiException {
        if (failNext != null) {
            GitHubApiException e = failNext;
            failNext = null;
            throw e;
        }
    }

    @Override
    public List<RemoteComment> listComments(String repository, int prNumber, Deadline deadline) throws GitHubApiException {
        beforeList.run();
        synchronized (this) {
            calls.add("list");
            maybeFail();
            return List.copyOf(comments);
        }
    }

    @Override
    public RemoteComment create(String repository, int prNumber, String body, Deadline deadline) throws GitHubApiException {
        synchronized (this) {
            calls.add("create");
            maybeFail();
        }
        if (createDelayMillis > 0) {
            try {
                Thread.sleep(createDelayMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        synchronized (this) {
            long id = add(body);
            return get(id);
        }
    }

    @Override
    public synchronized RemoteComment update(String repository, long commentId, String body, Deadline deadline) throws GitHubApiException {
        calls.add("update:" + commentId);
        maybeFail();
        RemoteComment old = get(commentId);
        if (old == null) {
            throw new GitHubApiException(GitHubApiException.Kind.NOT_FOUND, 404, 0, "GitHub answered 404");
        }
        if (foreign.contains(commentId)) {
            throw new GitHubApiException(GitHubApiException.Kind.FORBIDDEN, 403, 0, "GitHub answered 403");
        }
        comments.remove(old);
        RemoteComment fresh = new RemoteComment(commentId, body, old.htmlUrl());
        comments.add(fresh);
        return fresh;
    }
}
