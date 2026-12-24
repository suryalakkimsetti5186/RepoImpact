package com.repoimpact.github;

import com.repoimpact.git.Git;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * A stand-in for GitHub: a folder holding {@code owner/name.git}, which {@link RepositoryManager} can
 * clone from by using the folder as its base url. Pull request refs are created by hand.
 */
final class RemoteFixture implements AutoCloseable {

    final Path root;
    final Path repo;

    RemoteFixture(String owner, String name) throws IOException {
        root = Files.createTempDirectory("repoimpact-remote-");
        repo = Files.createDirectories(root.resolve(owner).resolve(name + ".git"));
        git("init", "-q");
        git("symbolic-ref", "HEAD", "refs/heads/main");
        git("config", "user.email", "test@example.com");
        git("config", "user.name", "Test");
        git("config", "commit.gpgsign", "false");
    }

    String baseUrl() {
        return root.toString();
    }

    void write(String path, String content) throws IOException {
        Path file = repo.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    void delete(String path) throws IOException {
        Files.delete(repo.resolve(path));
    }

    /** Commits everything on the current branch and returns the new commit id. */
    String commit(String message) {
        git("add", "-A");
        git("commit", "-q", "-m", message);
        return git("rev-parse", "HEAD").strip();
    }

    void checkout(String branch) {
        git("checkout", "-q", branch);
    }

    void newBranch(String branch) {
        git("checkout", "-q", "-b", branch);
    }

    /** Makes {@code sha} reachable only through a pull request ref, as for a pull request from a fork. */
    void pullRef(int number, String sha) {
        git("update-ref", "refs/pull/" + number + "/head", sha);
    }

    void deleteBranch(String branch) {
        git("branch", "-q", "-D", branch);
    }

    String git(String... args) {
        return Git.run(repo, List.of(args));
    }

    @Override
    public void close() throws IOException {
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                p.toFile().setWritable(true);
                Files.deleteIfExists(p);
            }
        }
    }
}
