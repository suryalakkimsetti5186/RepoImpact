package com.repoimpact.github;

import com.repoimpact.git.Git;
import com.repoimpact.git.GitException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Keeps one bare mirror per repository under the workspace and makes sure the
 * commits of an event
 * are present in it. No working tree is checked out: the analysis exports the
 * exact base and head
 * commits with {@code git archive}, so a push that arrives mid-analysis cannot
 * change what is read.
 *
 * <p>
 * Clone urls are built here from the validated {@code owner/name}, never taken
 * from the payload.
 */
public class RepositoryManager {

    /**
     * Git's well-known empty tree, used as the base when a root commit has no
     * parent.
     */
    public static final String EMPTY_TREE = "4b825dc642cb6eb9a060e54bf8d69288fbee4904";

    private final Path workspace;
    private final String baseUrl;
    private final String token;
    private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();

    /**
     * @param workspace folder that holds the mirrors
     * @param baseUrl   where repositories live, for example
     *                  {@code https://github.com}; the clone url is
     *                  {@code baseUrl/owner/name.git}
     * @param token     optional access token for private repositories (sent as an
     *                  HTTP header through the
     *                  environment, so it never appears in a command line or log)
     */
    public RepositoryManager(Path workspace, String baseUrl, String token) {
        this.workspace = workspace.toAbsolutePath().normalize();
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.token = token == null ? "" : token;
        System.out.println("REPO_MANAGER_GITHUB_TOKEN_PRESENT=" + !this.token.isBlank());
    }

    /**
     * The revisions to analyse.
     *
     * @param repo           the local mirror
     * @param baseSha        the base commit named by the event (null for a new
     *                       branch)
     * @param compareBaseSha what the head is compared against
     * @param headSha        the new tip
     */
    public record Prepared(Path repo, String baseSha, String compareBaseSha, String headSha) {
    }

    /**
     * Clones or fetches the repository and works out which two commits to compare.
     */
    public Prepared prepare(WebhookEvent event) {
        String repository = WebhookPayloadParser.validRepository(event.repository());
        Path dir = mirrorDir(repository);
        ReentrantLock lock = locks.computeIfAbsent(dir.toString(), k -> new ReentrantLock());
        lock.lock();
        try {
            sync(repository, dir, event);
            String head = event.headSha();
            requireCommit(dir, head, "head");
            if (event.baseSha() != null) {
                requireCommit(dir, event.baseSha(), "base");
            }
            return new Prepared(dir, event.baseSha(), compareBase(dir, event), head);
        } finally {
            lock.unlock();
        }
    }

    Path mirrorDir(String repository) {
        Path dir = workspace.resolve(repository.toLowerCase(Locale.ROOT) + ".git").normalize();
        if (!dir.startsWith(workspace)) {
            throw new GitException("Invalid repository name");
        }
        return dir;
    }

    private void sync(String repository, Path dir, WebhookEvent event) {
        Map<String, String> env = authEnv();
        if (!Files.isDirectory(dir.resolve("objects"))) {
            Git.cloneBare(baseUrl + "/" + repository + ".git", dir, env);
        }
        // A bare clone has no fetch refspec of its own, so say exactly what to bring
        // in.
        List<String> fetch = new java.util.ArrayList<>(List.of("fetch", "--quiet", "--no-tags", "--prune",
                "origin", "+refs/heads/*:refs/heads/*"));
        if (event.kind() == WebhookEvent.Kind.PULL_REQUEST) {
            // Pull request heads live in the base repository, which also covers pull
            // requests from forks.
            fetch.add("+refs/pull/" + event.prNumber() + "/head:refs/pull/" + event.prNumber() + "/head");
        }
        try {
            Git.run(dir, fetch, env);
        } catch (GitException e) {
            if (event.kind() != WebhookEvent.Kind.PULL_REQUEST) {
                throw e;
            }
            // The pull request ref may be missing (for example a remote that is not
            // GitHub): carry on
            // and let the commit check below decide whether the commits arrived.
            Git.run(dir, List.of("fetch", "--quiet", "--no-tags", "origin", "+refs/heads/*:refs/heads/*"), env);
        }
        for (String sha : new String[] { event.baseSha(), event.headSha() }) {
            if (sha != null && !hasCommit(dir, sha)) {
                // Commits that no branch holds any more (force pushes) can still be fetched by
                // id.
                try {
                    Git.run(dir, List.of("fetch", "--quiet", "--no-tags", "origin", sha), env);
                } catch (GitException ignored) {
                    // reported by requireCommit
                }
            }
        }
    }

    private Map<String, String> authEnv() {
        if (token.isBlank() || !baseUrl.startsWith("https://")) {
            return Map.of();
        }
        String credentials = Base64.getEncoder().encodeToString(
                ("suryalakkimsetti5186:" + token).getBytes(StandardCharsets.UTF_8));
        return Map.of(
                "GIT_CONFIG_COUNT", "1",
                "GIT_CONFIG_KEY_0", "http." + baseUrl + "/.extraheader",
                "GIT_CONFIG_VALUE_0", "AUTHORIZATION: basic " + credentials);
    }

    private static boolean hasCommit(Path repo, String sha) {
        try {
            Git.run(repo, List.of("cat-file", "-e", Git.checkRev(sha) + "^{commit}"));
            return true;
        } catch (GitException e) {
            return false;
        }
    }

    private static void requireCommit(Path repo, String sha, String role) {
        if (!hasCommit(repo, sha)) {
            throw new GitException("The " + role + " commit " + sha + " is not available in the repository"
                    + " (it may have been removed by a force push)");
        }
    }

    /**
     * Pull requests are compared from the merge base, the same view GitHub's "Files
     * changed" tab shows:
     * changes that landed on the base branch after the pull request was opened are
     * not the author's.
     * A push is compared from the commit it replaced. A new branch has no such
     * commit, so it is compared
     * from where it left the default branch, or from its parent, or from nothing
     * for a root commit.
     */
    private static String compareBase(Path repo, WebhookEvent event) {
        String head = event.headSha();
        if (event.kind() == WebhookEvent.Kind.PULL_REQUEST) {
            String mergeBase = mergeBase(repo, event.baseSha(), head);
            return mergeBase != null ? mergeBase : event.baseSha();
        }
        if (event.baseSha() != null) {
            return event.baseSha();
        }
        String defaultBranch = defaultBranchRef(repo);
        if (defaultBranch != null) {
            String mergeBase = mergeBase(repo, defaultBranch, head);
            if (mergeBase != null && !mergeBase.equals(head)) {
                return mergeBase;
            }
        }
        String parent = revParse(repo, head + "^");
        return parent != null ? parent : EMPTY_TREE;
    }

    private static String mergeBase(Path repo, String a, String b) {
        try {
            String out = Git.run(repo, List.of("merge-base", Git.checkRev(a), Git.checkRev(b))).strip();
            return out.isEmpty() ? null : out;
        } catch (GitException e) {
            return null;
        }
    }

    private static String defaultBranchRef(Path repo) {
        try {
            String ref = Git.run(repo, List.of("symbolic-ref", "-q", "HEAD")).strip();
            return ref.isEmpty() ? null : ref;
        } catch (GitException e) {
            return null;
        }
    }

    private static String revParse(Path repo, String rev) {
        try {
            String out = Git.run(repo, List.of("rev-parse", "--verify", "-q", Git.checkRev(rev))).strip();
            return out.isEmpty() ? null : out;
        } catch (GitException e) {
            return null;
        }
    }
}
