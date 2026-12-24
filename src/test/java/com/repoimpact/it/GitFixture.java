package com.repoimpact.it;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * A local stand-in for GitHub for the process-level tests: {@code <root>/acme/shop.git} is a repository that the
 * application clones when {@code REPOIMPACT_GITHUB_BASE_URL} points at {@code <root>}. It holds two commits on main,
 * the second of which changes one method.
 */
public final class GitFixture implements AutoCloseable {

    public final Path root;
    public final Path repo;
    public final String base;
    public final String head;
    /** A third commit that changes Checkout, for a second pull request analysis with a different report. */
    public final String head2;

    public GitFixture() throws IOException {
        root = Files.createTempDirectory("repoimpact-it-git-");
        repo = Files.createDirectories(root.resolve("acme").resolve("shop.git"));
        git("init", "-q");
        git("symbolic-ref", "HEAD", "refs/heads/main");
        git("config", "user.email", "it@example.com");
        git("config", "user.name", "IT");
        git("config", "commit.gpgsign", "false");
        write("src/main/java/shop/Pricing.java", """
                package shop;

                public class Pricing {
                    public int net(int gross) {
                        return gross - tax(gross);
                    }

                    public int tax(int gross) {
                        return gross / 5;
                    }
                }
                """);
        write("src/main/java/shop/Checkout.java", """
                package shop;

                public class Checkout {
                    private final Pricing pricing = new Pricing();

                    public int total(int gross) {
                        return pricing.net(gross);
                    }
                }
                """);
        base = commit("first");
        write("src/main/java/shop/Pricing.java", """
                package shop;

                public class Pricing {
                    public int net(int gross) {
                        return gross - tax(gross);
                    }

                    public int tax(int gross) {
                        return gross / 4;
                    }
                }
                """);
        head = commit("change the tax rate");
        write("src/main/java/shop/Checkout.java", """
                package shop;

                public class Checkout {
                    private final Pricing pricing = new Pricing();

                    public int total(int gross) {
                        return pricing.net(gross) + 1;
                    }
                }
                """);
        head2 = commit("round up the total");
        git("update-ref", "refs/pull/3/head", head);
    }

    /** Points refs/pull/N/head at a commit, like GitHub does for every pull request. */
    public void pullRef(int number, String sha) {
        git("update-ref", "refs/pull/" + number + "/head", sha);
    }

    /** A pull_request webhook body for acme/shop (same-repository head) whose head commit is {@code headSha}. */
    public String pullRequestPayload(String action, int number, String headSha) {
        return pullRequestPayload(action, number, headSha, "{\"id\":100,\"full_name\":\"acme/shop\"}");
    }

    /** A pull request whose head lives in {@code headRepoJson} (for example a fork with another id). */
    public String pullRequestPayload(String action, int number, String headSha, String headRepoJson) {
        String baseRepo = "{\"id\":100,\"full_name\":\"acme/shop\"}";
        return """
                {"action":"%s","number":%d,
                 "pull_request":{"number":%d,
                   "base":{"ref":"main","sha":"%s","repo":%s},
                   "head":{"ref":"feature","sha":"%s","repo":%s}},
                 "repository":%s}""".formatted(action, number, number, base, baseRepo, headSha, headRepoJson, baseRepo);
    }

    /** The url to give REPOIMPACT_GITHUB_BASE_URL. */
    public String baseUrl() {
        return root.toUri().toString().replaceAll("/+$", "");
    }

    private void write(String path, String content) throws IOException {
        Path file = repo.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private String commit(String message) {
        git("add", "-A");
        git("commit", "-q", "-m", message);
        return git("rev-parse", "HEAD").strip();
    }

    private String git(String... args) {
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(repo.toFile()).redirectErrorStream(true);
        try {
            Process p = pb.start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (p.waitFor() != 0) {
                throw new IllegalStateException("git " + String.join(" ", args) + " failed: " + out);
            }
            return out;
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException("git is required for the integration tests", e);
        }
    }

    /** A push webhook body for main. */
    public String pushPayload() {
        return pushPayload("main");
    }

    /** A push of the second commit to {@code branch}; a different branch is a different logical event. */
    public String pushPayload(String branch) {
        return """
                {"ref":"refs/heads/%s","before":"%s","after":"%s","deleted":false,
                 "repository":{"full_name":"acme/shop"},
                 "commits":[{"id":"%s"}]}""".formatted(branch, base, head, head);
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
