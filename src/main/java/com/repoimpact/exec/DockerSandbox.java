package com.repoimpact.exec;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Runs a build in a fresh container through the {@code docker} command line client. The client runs on the RepoImpact host
 * but only ever executes the Docker CLI; repository code runs inside the container (see {@link DockerCommandBuilder} for the
 * isolation flags). Point the client at a dedicated executor with {@code DOCKER_HOST}; the application's own Docker socket is
 * never mounted into a container.
 *
 * <p>Timeouts kill the container by name, not just the client process, and the container is always removed afterwards.
 */
public final class DockerSandbox implements ExecutionSandbox {

    /** Starts a process; replaceable in tests so no Docker is needed to check the control flow. */
    public interface Launcher {
        Process start(List<String> command) throws IOException;
    }

    private static final Duration CLEANUP_WAIT = Duration.ofSeconds(30);

    private final ExecutionSettings settings;
    private final DockerCommandBuilder commands;
    private final Launcher launcher;

    public DockerSandbox(ExecutionSettings settings) {
        this(settings, command -> new ProcessBuilder(command).redirectErrorStream(false).start());
    }

    public DockerSandbox(ExecutionSettings settings, Launcher launcher) {
        this(settings.validate(), launcher, true);
    }

    private DockerSandbox(ExecutionSettings settings, Launcher launcher, boolean validated) {
        this.settings = settings;
        this.commands = new DockerCommandBuilder(settings, validated);
        this.launcher = launcher;
    }

    /**
     * Tests only: skips the production minimums (a 10-second timeout floor, for instance) so control flow can be
     * exercised quickly. Production code must use the public constructors, which validate.
     */
    static DockerSandbox unvalidatedForTests(ExecutionSettings settings, Launcher launcher) {
        return new DockerSandbox(settings, launcher, false);
    }

    @Override
    public SandboxResult run(SandboxRequest request) {
        long start = System.nanoTime();
        List<Path> files;
        try {
            files = TreeZipper.collect(request.tree(), settings.maxTreeFiles(), settings.maxTreeBytes());
        } catch (IOException e) {
            return SandboxResult.startFailed("source tree not accepted: " + e.getMessage(), millis(start));
        }
        BoundedSinks.Head result = new BoundedSinks.Head((int) Math.min(settings.maxResultBytes(), Integer.MAX_VALUE - 8));
        BoundedSinks.Tail log = new BoundedSinks.Tail((int) Math.min(settings.maxLogBytes(), Integer.MAX_VALUE - 8));
        Process process;
        try {
            process = launcher.start(commands.run(request));
        } catch (IOException e) {
            return SandboxResult.startFailed("could not start the docker client (" + e.getClass().getSimpleName() + ")",
                    millis(start));
        }
        boolean timedOut = false;
        boolean interrupted = false;
        try {
            Thread out = BoundedSinks.drain(process.getInputStream(), result, "sandbox-out-" + request.runId());
            Thread err = BoundedSinks.drain(process.getErrorStream(), log, "sandbox-err-" + request.runId());
            Thread in = feed(process.getOutputStream(), request.tree(), files, request.runId());
            try {
                if (!process.waitFor(settings.timeout().toMillis(), TimeUnit.MILLISECONDS)) {
                    timedOut = true;
                    stop(request.containerName(), process);
                }
            } catch (InterruptedException e) {
                interrupted = true;
                Thread.currentThread().interrupt();
                stop(request.containerName(), process);
            }
            join(in, out, err);
        } finally {
            cleanup(request.containerName());
            process.destroyForcibly();
        }
        Integer exit = timedOut || interrupted ? null : exitValue(process);
        SandboxResult.Kind kind = interrupted ? SandboxResult.Kind.INTERRUPTED
                : timedOut ? SandboxResult.Kind.TIMED_OUT : SandboxResult.Kind.EXITED;
        byte[] zip = result.bytes();
        return new SandboxResult(kind, exit, zip.length == 0 ? null : zip, result.overflowed(), log.text(),
                log.truncated(), millis(start), null);
    }

    @Override
    public int removeLeftovers() {
<<<<<<< HEAD
        return removeListed(commands.listLeftovers());
    }

    @Override
    public int removeLeftovers(long runId) {
        return removeListed(commands.listForRun(runId));
    }

    private int removeListed(List<String> listCommand) {
        try {
            Process p = launcher.start(listCommand);
=======
        try {
            Process p = launcher.start(commands.listLeftovers());
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
            p.getOutputStream().close();
            BoundedSinks.Head out = new BoundedSinks.Head(65_536);
            Thread reader = BoundedSinks.drain(p.getInputStream(), out, "docker-ps-out");
            BoundedSinks.drain(p.getErrorStream(), (b, n) -> { }, "docker-ps-err");
            if (!p.waitFor(CLEANUP_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
                p.destroyForcibly();
                return 0;
            }
            join(reader);
            List<String> ids = new java.util.ArrayList<>();
            for (String line : new String(out.bytes(), java.nio.charset.StandardCharsets.UTF_8).split("\\R")) {
                String id = line.strip();
                if (id.matches("[0-9a-f]{12,64}")) {
                    ids.add(id);
                }
            }
            if (ids.isEmpty()) {
                return 0;
            }
            quietly(commands.removeAll(ids));
            return ids.size();
        } catch (IOException e) {
            return 0;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 0;
        }
    }

    private Thread feed(OutputStream stdin, Path root, List<Path> files, long runId) {
        Thread t = new Thread(() -> {
            try (OutputStream out = stdin) {
                TreeZipper.write(root, files, out);
            } catch (IOException ignored) {
                // the container ended before reading everything: the exit status explains why
            }
        }, "sandbox-in-" + runId);
        t.setDaemon(true);
        t.start();
        return t;
    }

    private void stop(String name, Process process) {
        quietly(commands.kill(name));
        process.destroyForcibly();
    }

    private void cleanup(String name) {
        quietly(commands.remove(name));
    }

    private void quietly(List<String> command) {
<<<<<<< HEAD
        // an interrupted caller (application shutdown) must still get its container killed and removed: the
        // interrupt flag would make waitFor return at once and abandon the cleanup half-way
        boolean wasInterrupted = Thread.interrupted();
        try {
            quietlyUninterrupted(command);
        } finally {
            if (wasInterrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void quietlyUninterrupted(List<String> command) {
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
        try {
            Process p = launcher.start(command);
            p.getOutputStream().close();
            BoundedSinks.drain(p.getInputStream(), (b, n) -> { }, "docker-quiet-out");
            BoundedSinks.drain(p.getErrorStream(), (b, n) -> { }, "docker-quiet-err");
            if (!p.waitFor(CLEANUP_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
                p.destroyForcibly();
            }
        } catch (IOException e) {
            // best effort: the startup sweep removes leftovers by label
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void join(Thread... threads) {
        for (Thread t : threads) {
            try {
                t.join(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static Integer exitValue(Process p) {
        try {
            return p.exitValue();
        } catch (IllegalThreadStateException e) {
            return null;
        }
    }

    private static long millis(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }
}
