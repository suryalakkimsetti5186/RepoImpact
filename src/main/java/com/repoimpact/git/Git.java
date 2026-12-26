
package com.repoimpact.git;

import java.io.IOException;
import java.util.Base64;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Thin wrapper around the {@code git} command line. Revisions come from outside
 * (webhooks, users),
 * so they are validated before they reach a command: no option-looking values,
 * no shell involved.
 */
public final class Git {

    private static final Pattern SAFE_REV = Pattern.compile("[A-Za-z0-9_./^~@{}-]+");
    private static final long TIMEOUT_SECONDS = 120;

    private Git() {
    }

    public static String checkRev(String rev) {
        if (rev == null || rev.startsWith("-") || !SAFE_REV.matcher(rev).matches()) {
            throw new GitException("Invalid revision: " + rev);
        }
        return rev;
    }

    /** Runs {@code git -C repo <args>} and returns stdout as UTF-8 text. */
    public static String run(Path repo, List<String> args) {
        return run(repo, args, Map.of());
    }

    /**
     * Like {@link #run(Path, List)} with extra environment variables (for example
     * credentials).
     */
    public static String run(Path repo, List<String> args, Map<String, String> env) {
        List<String> cmd = new ArrayList<>(List.of("git", "-C", repo.toString(), "-c", "core.quotepath=false"));
        cmd.addAll(args);
        return exec(cmd, args, env, null);
    }

    /**
     * Clones {@code url} as a bare repository into {@code dest}. The url is built
     * by the caller from
     * validated parts; {@code ext::} transports are disabled so a url can never run
     * a command.
     */
    public static void cloneBare(String url, Path dest, Map<String, String> env) {
        if (url == null || url.startsWith("-")) {
            throw new GitException("Invalid repository url");
        }
        Path parent = dest.toAbsolutePath().getParent();
        try {
            Files.createDirectories(parent);
        } catch (IOException e) {
            throw new GitException("Could not create " + parent + ": " + e.getMessage(), e);
        }
        List<String> args = List.of("-c", "protocol.ext.allow=never", "clone", "--bare", "--quiet", "--", url,
                dest.toAbsolutePath().toString());
        List<String> cmd = new ArrayList<>(List.of("git"));
        cmd.addAll(args);
        exec(cmd, List.of("clone", "--bare", "<url>"), env, parent);
    }

    private static String exec(List<String> cmd, List<String> shown, Map<String, String> env, Path workDir) {
        Path errFile = null;
        try {
            errFile = Files.createTempFile("repoimpact-git", ".err");
            ProcessBuilder pb = new ProcessBuilder(cmd).redirectError(errFile.toFile());
            pb.environment().put("GIT_TERMINAL_PROMPT", "0");
            pb.environment().putAll(env);

            System.out.println("GIT_CHILD_AUTH_CONFIG_PRESENT="
                    + (pb.environment().containsKey("GIT_CONFIG_COUNT")
                            && pb.environment().containsKey("GIT_CONFIG_KEY_0")
                            && pb.environment().containsKey("GIT_CONFIG_VALUE_0")));

            String authValue = pb.environment().get("GIT_CONFIG_VALUE_0");
            boolean headerValid = authValue != null
                    && authValue.startsWith("AUTHORIZATION: basic ");

            boolean usernameValid = false;
            if (headerValid) {
                try {
                    String decoded = new String(
                            Base64.getDecoder().decode(authValue.substring(
                                    "AUTHORIZATION: basic ".length())),
                            StandardCharsets.UTF_8);
                    usernameValid = decoded.startsWith("suryalakkimsetti5186:")
                            && decoded.length() > "suryalakkimsetti5186:".length();
                } catch (IllegalArgumentException ignored) {
                    usernameValid = false;
                }
            }

            System.out.println("GIT_CHILD_AUTH_HEADER_VALID=" + headerValid);
            System.out.println("GIT_CHILD_AUTH_USERNAME_VALID=" + usernameValid);

            if (workDir != null) {
                pb.directory(workDir.toFile());
            }
            Process p = pb.start();
            byte[] out = p.getInputStream().readAllBytes();
            if (!p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new GitException("git timed out: " + String.join(" ", shown));
            }
            if (p.exitValue() != 0) {
                String err = Files.readString(errFile, StandardCharsets.UTF_8).strip();
                throw new GitException("git " + String.join(" ", shown) + " failed: " + err);
            }
            return new String(out, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new GitException("Could not run git: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GitException("Interrupted while running git", e);
        } finally {
            if (errFile != null) {
                try {
                    Files.deleteIfExists(errFile);
                } catch (IOException ignored) {
                    // best effort
                }
            }
        }
    }

    /** Contents of {@code path} as it was at {@code rev}. */
    public static String fileAt(Path repo, String rev, String path) {
        return run(repo, List.of("show", checkRev(rev) + ":" + path));
    }

    /** Writes the files of {@code rev} (no .git folder) into {@code dest}. */
    public static void exportTree(Path repo, String rev, Path dest) {
        ProcessBuilder archive = new ProcessBuilder("git", "-C", repo.toString(), "archive", "--format=tar",
                checkRev(rev))
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        ProcessBuilder tar = new ProcessBuilder("tar", "-x", "-C", dest.toString())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        try {
            List<Process> pipeline = ProcessBuilder.startPipeline(List.of(archive, tar));
            for (Process p : pipeline) {
                if (!p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    pipeline.forEach(Process::destroyForcibly);
                    throw new GitException("git archive timed out for " + rev);
                }
                if (p.exitValue() != 0) {
                    throw new GitException("Could not export " + rev);
                }
            }
        } catch (IOException e) {
            throw new GitException("Could not export " + rev + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GitException("Interrupted while exporting " + rev, e);
        }
    }
}
