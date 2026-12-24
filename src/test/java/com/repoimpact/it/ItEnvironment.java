package com.repoimpact.it;

import org.junit.jupiter.api.Assumptions;
import org.opentest4j.AssertionFailedError;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * What the integration tests (*IT) need from the machine they run on, and what happens when it is missing.
 *
 * <p>Two modes, chosen by {@code -Dit.strict} (or the environment variable {@code IT_STRICT}):
 * <ul>
 *   <li><b>strict</b> (the default under {@code -Pintegration}): missing infrastructure FAILS the test, so a green run proves
 *       that the tests really executed;</li>
 *   <li><b>lenient</b> (the default when the *IT classes are run by hand): the test is SKIPPED and the reason is printed as
 *       {@code [IT-SKIP] ...} and attached to the skipped test.</li>
 * </ul>
 * A skipped test is never counted as a pass anywhere in this project.
 */
public final class ItEnvironment {

    private static Boolean docker;
    private static String dockerReason = "";

    private ItEnvironment() {
    }

    public static boolean strict() {
        String v = System.getProperty("it.strict");
        if (v == null || v.isBlank() || v.startsWith("${")) {
            v = System.getenv("IT_STRICT");
        }
        return v != null && v.strip().equalsIgnoreCase("true");
    }

    /** Fails (strict) or skips (lenient) unless {@code available}. */
    public static void require(boolean available, String reason) {
        if (available) {
            return;
        }
        if (strict()) {
            throw new AssertionFailedError("Required infrastructure is unavailable and it.strict=true: " + reason);
        }
        System.err.println("[IT-SKIP] " + reason);
        Assumptions.assumeTrue(false, reason);
    }

    /** Skips (never fails, even in strict mode) for optional external systems such as a live GitHub test repository. */
    public static void optional(boolean available, String reason) {
        if (!available) {
            System.err.println("[IT-SKIP] " + reason);
            Assumptions.assumeTrue(false, reason);
        }
    }

    public static String dockerBinary() {
        String b = System.getenv("REPOIMPACT_IT_DOCKER");
        return b == null || b.isBlank() ? "docker" : b;
    }

    /** True when the docker CLI can reach a daemon. Checked once. */
    public static synchronized boolean dockerAvailable() {
        if (docker == null) {
            try {
                Result r = run(List.of(dockerBinary(), "info", "--format", "{{.ServerVersion}}"), 40);
                docker = r.exit == 0 && !r.out.isBlank();
                dockerReason = docker ? "" : "'docker info' failed (exit " + r.exit + "): " + abbreviate(r.err);
            } catch (IOException | InterruptedException e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                docker = false;
                dockerReason = "the docker client could not be started (" + e.getClass().getSimpleName() + ")";
            }
        }
        return docker;
    }

    public static void requireDocker() {
        require(dockerAvailable(), "Docker is not available: " + dockerReason
                + " (start Docker Desktop, or set REPOIMPACT_IT_DOCKER to the docker client)");
    }

    public record Result(int exit, String out, String err) {
    }

    /** Runs a command with a time limit; output is captured (bounded to 1 MB each). */
    public static Result run(List<String> command, int timeoutSeconds) throws IOException, InterruptedException {
        Process p = new ProcessBuilder(command).start();
        p.getOutputStream().close();
        StringBuilder out = new StringBuilder();
        StringBuilder err = new StringBuilder();
        Thread t1 = pump(p.getInputStream(), out);
        Thread t2 = pump(p.getErrorStream(), err);
        if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            t1.join(2000);
            t2.join(2000);
            return new Result(-1, out.toString(), err + "\n[timed out after " + timeoutSeconds + " s]");
        }
        t1.join(5000);
        t2.join(5000);
        return new Result(p.exitValue(), out.toString().strip(), err.toString().strip());
    }

    private static Thread pump(java.io.InputStream in, StringBuilder sink) {
        Thread t = new Thread(() -> {
            try {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    synchronized (sink) {
                        if (sink.length() < 1_000_000) {
                            sink.append(new String(buf, 0, n, StandardCharsets.UTF_8));
                        }
                    }
                }
            } catch (IOException ignored) {
                // the process ended
            }
        }, "it-pump");
        t.setDaemon(true);
        t.start();
        return t;
    }

    static String abbreviate(String s) {
        String one = s == null ? "" : s.replaceAll("\\s+", " ").strip();
        return one.length() > 300 ? one.substring(0, 300) + "..." : one;
    }

    public static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    /** Runs a command and ignores its outcome (clean-up). */
    public static void runQuietly(List<String> command) {
        try {
            run(command, 60);
        } catch (IOException e) {
            // best effort
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
