package com.repoimpact.github;

import com.repoimpact.git.Git;
import com.repoimpact.git.GitException;
import com.repoimpact.github.RepositoryManager.Prepared;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Clone/fetch and base/head selection against a local stand-in for GitHub. */
class RepositoryManagerTest {

    private static WebhookEvent push(String base, String head) {
        return new WebhookEvent(WebhookEvent.Kind.PUSH, "acme/shop", "main", base, head, null, null, "d");
    }

    private static WebhookEvent pr(int number, String base, String head) {
        return new WebhookEvent(WebhookEvent.Kind.PULL_REQUEST, "acme/shop", "feature", base, head, number, "opened", "d");
    }

    @Test
    void pushIsComparedFromTheCommitItReplaced() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop"); Workspace ws = new Workspace()) {
            remote.write("A.java", "class A {}\n");
            String c1 = remote.commit("one");
            remote.write("A.java", "class A { void m() {} }\n");
            String c2 = remote.commit("two");

            Prepared p = new RepositoryManager(ws.dir, remote.baseUrl(), "").prepare(push(c1, c2));

            assertEquals(c1, p.baseSha());
            assertEquals(c1, p.compareBaseSha());
            assertEquals(c2, p.headSha());
            assertTrue(Files.isDirectory(p.repo().resolve("objects")));
        }
    }

    @Test
    void pullRequestIsComparedFromTheMergeBase() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop"); Workspace ws = new Workspace()) {
            remote.write("A.java", "class A {}\n");
            String fork = remote.commit("start");
            remote.newBranch("feature");
            remote.write("B.java", "class B {}\n");
            String head = remote.commit("feature work");
            remote.checkout("main");
            remote.write("C.java", "class C {}\n");
            String baseTip = remote.commit("someone else merged this meanwhile");

            Prepared p = new RepositoryManager(ws.dir, remote.baseUrl(), "").prepare(pr(5, baseTip, head));

            assertEquals(baseTip, p.baseSha(), "the event's own base is kept");
            assertEquals(fork, p.compareBaseSha(), "the diff must not include what landed on main meanwhile");
            assertEquals(head, p.headSha());
        }
    }

    @Test
    void pullRequestFromAForkIsFetchedThroughThePullRef() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop"); Workspace ws = new Workspace()) {
            remote.write("A.java", "class A {}\n");
            String base = remote.commit("start");
            remote.newBranch("tmp");
            remote.write("B.java", "class B {}\n");
            String head = remote.commit("from a fork");
            remote.pullRef(9, head);
            remote.checkout("main");
            remote.deleteBranch("tmp");

            Prepared p = new RepositoryManager(ws.dir, remote.baseUrl(), "").prepare(pr(9, base, head));

            assertEquals(head, p.headSha());
            assertEquals(base, p.compareBaseSha());
        }
    }

    @Test
    void secondEventFetchesNewCommitsIntoTheSameMirror() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop"); Workspace ws = new Workspace()) {
            remote.write("A.java", "class A {}\n");
            String c1 = remote.commit("one");
            RepositoryManager manager = new RepositoryManager(ws.dir, remote.baseUrl(), "");
            Path first = manager.prepare(push(null, c1)).repo();

            remote.write("A.java", "class A { int x; }\n");
            String c2 = remote.commit("two");
            Prepared second = manager.prepare(push(c1, c2));

            assertEquals(first, second.repo(), "the mirror is reused, not cloned again");
            assertEquals(c2, second.headSha());
        }
    }

    @Test
    void newBranchIsComparedFromWhereItLeftTheDefaultBranch() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop"); Workspace ws = new Workspace()) {
            remote.write("A.java", "class A {}\n");
            String fork = remote.commit("start");
            remote.newBranch("feature");
            remote.write("B.java", "class B {}\n");
            remote.commit("first on branch");
            remote.write("B.java", "class B { int x; }\n");
            String head = remote.commit("second on branch");
            remote.checkout("main"); // GitHub's HEAD is the default branch

            Prepared p = new RepositoryManager(ws.dir, remote.baseUrl(), "").prepare(push(null, head));

            assertEquals(fork, p.compareBaseSha());
        }
    }

    @Test
    void newBranchWithoutDefaultBranchHistoryFallsBackToTheParent() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop"); Workspace ws = new Workspace()) {
            remote.write("A.java", "class A {}\n");
            String c1 = remote.commit("one");
            remote.write("A.java", "class A { int x; }\n");
            String c2 = remote.commit("two on the default branch itself");

            Prepared p = new RepositoryManager(ws.dir, remote.baseUrl(), "").prepare(push(null, c2));

            assertEquals(c1, p.compareBaseSha());
        }
    }

    @Test
    void rootCommitIsComparedFromTheEmptyTree() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop"); Workspace ws = new Workspace()) {
            remote.write("A.java", "class A {}\n");
            String root = remote.commit("root");

            Prepared p = new RepositoryManager(ws.dir, remote.baseUrl(), "").prepare(push(null, root));

            assertEquals(RepositoryManager.EMPTY_TREE, p.compareBaseSha());
        }
    }

    @Test
    void missingCommitsAreReportedClearly() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop"); Workspace ws = new Workspace()) {
            remote.write("A.java", "class A {}\n");
            String c1 = remote.commit("one");
            RepositoryManager manager = new RepositoryManager(ws.dir, remote.baseUrl(), "");

            GitException base = assertThrows(GitException.class, () -> manager.prepare(push("c".repeat(40), c1)));
            assertTrue(base.getMessage().contains("base commit"), base.getMessage());
            GitException head = assertThrows(GitException.class, () -> manager.prepare(push(c1, "d".repeat(40))));
            assertTrue(head.getMessage().contains("head commit"), head.getMessage());
        }
    }

    @Test
    void unknownRepositoryFailsInsteadOfHanging() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop"); Workspace ws = new Workspace()) {
            WebhookEvent other = new WebhookEvent(WebhookEvent.Kind.PUSH, "acme/missing", "main", null,
                    "a".repeat(40), null, null, "d");
            assertThrows(GitException.class, () -> new RepositoryManager(ws.dir, remote.baseUrl(), "").prepare(other));
        }
    }

    @Test
    void repositoryNamesCannotLeaveTheWorkspace() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop"); Workspace ws = new Workspace()) {
            RepositoryManager manager = new RepositoryManager(ws.dir, remote.baseUrl(), "");
            for (String bad : new String[] {"../evil", "a/..", "x/y/z"}) {
                WebhookEvent e = new WebhookEvent(WebhookEvent.Kind.PUSH, bad, "main", null, "a".repeat(40), null, null, "d");
                assertThrows(RuntimeException.class, () -> manager.prepare(e), bad);
            }
        }
    }

    @Test
    void mirrorHasNoWorkingTree() throws IOException {
        try (RemoteFixture remote = new RemoteFixture("acme", "shop"); Workspace ws = new Workspace()) {
            remote.write("A.java", "class A {}\n");
            String c1 = remote.commit("one");
            Path repo = new RepositoryManager(ws.dir, remote.baseUrl(), "").prepare(push(null, c1)).repo();
            assertEquals("true", Git.run(repo, List.of("rev-parse", "--is-bare-repository")).strip());
        }
    }

    private static final class Workspace implements AutoCloseable {
        final Path dir;

        Workspace() throws IOException {
            dir = Files.createTempDirectory("repoimpact-workspace-");
        }

        @Override
        public void close() throws IOException {
            try (Stream<Path> walk = Files.walk(dir)) {
                for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                    p.toFile().setWritable(true);
                    Files.deleteIfExists(p);
                }
            }
        }
    }
}
