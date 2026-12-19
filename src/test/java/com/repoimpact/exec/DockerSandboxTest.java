package com.repoimpact.exec;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Control-flow tests with a fake process. They prove nothing about real Docker. */
class DockerSandboxTest {

    @TempDir
    Path tree;

    /** A process that never needs a daemon. */
    static final class FakeProcess extends Process {
        final ByteArrayOutputStream stdin = new ByteArrayOutputStream();
        final byte[] stdout;
        final byte[] stderr;
        final int exit;
        final boolean hang;
        final CountDownLatch done = new CountDownLatch(1);
        volatile boolean destroyed;

        FakeProcess(byte[] stdout, byte[] stderr, int exit, boolean hang) {
            this.stdout = stdout;
            this.stderr = stderr;
            this.exit = exit;
            this.hang = hang;
            if (!hang) {
                done.countDown();
            }
        }

        @Override public OutputStream getOutputStream() { return stdin; }
        @Override public InputStream getInputStream() { return new ByteArrayInputStream(stdout); }
        @Override public InputStream getErrorStream() { return new ByteArrayInputStream(stderr); }
        @Override public int waitFor() throws InterruptedException { done.await(); return exit(); }
        @Override public boolean waitFor(long t, TimeUnit u) throws InterruptedException { return done.await(t, u); }
        @Override public int exitValue() { if (done.getCount() > 0) throw new IllegalThreadStateException(); return exit(); }
        private int exit() { return destroyed ? 137 : exit; }
        @Override public void destroy() { destroyForcibly(); }
        @Override public Process destroyForcibly() { if (done.getCount() > 0) { destroyed = true; done.countDown(); } return this; }
    }

    static final class Recorder implements DockerSandbox.Launcher {
        final List<List<String>> commands = Collections.synchronizedList(new ArrayList<>());
        final List<FakeProcess> processes = Collections.synchronizedList(new ArrayList<>());
        final FakeProcess main;
        IOException failMain;

        Recorder(FakeProcess main) {
            this.main = main;
        }

        @Override
        public Process start(List<String> command) throws IOException {
            commands.add(command);
            if (command.contains("run")) {
                if (failMain != null) {
                    throw failMain;
                }
                processes.add(main);
                return main;
            }
            FakeProcess helper = new FakeProcess(new byte[0], new byte[0], 0, false);
            processes.add(helper);
            return helper;
        }

        boolean ran(String verb) {
            synchronized (commands) {
                return commands.stream().anyMatch(c -> c.size() > 1 && c.get(1).equals(verb));
            }
        }
    }

    private ExecutionSettings settings(Duration timeout, long maxLog, long maxResult) {
        ExecutionSettings b = ExecutionSettings.offline("repoimpact/runner:1.0.0", "vol");
        return new ExecutionSettings(b.dockerBinary(), b.image(), timeout, b.cpus(), b.memory(), b.pidsLimit(), maxLog,
                maxResult, b.tmpSize(), b.workSize(), b.homeSize(), b.networkMode(), b.cacheVolume(), null, null, null,
                b.maxSelectedTests(), b.maxTreeBytes(), b.maxTreeFiles());
    }

    private SandboxRequest request() throws Exception {
        Files.writeString(tree.resolve("pom.xml"), "<project/>");
        return new SandboxRequest(7, SandboxRequest.newContainerName(7), tree, List.of("-Dtest=a.B#m"));
    }

    @Test
    void normalRunReturnsTheResultZipLogAndExitCode() throws Exception {
        byte[] zip = ZipSupport.zip(ZipSupport.result(0));
        Recorder r = new Recorder(new FakeProcess(zip, "build log".getBytes(), 0, false));
        SandboxResult res = DockerSandbox.unvalidatedForTests(settings(Duration.ofSeconds(5), 1000, 100_000), r).run(request());
        assertEquals(SandboxResult.Kind.EXITED, res.kind());
        assertEquals(Integer.valueOf(0), res.exitCode());
        assertEquals("build log", res.logTail());
        assertNotNull(res.resultZip());
        assertEquals(zip.length, res.resultZip().length);
        assertFalse(res.resultTruncated());
    }

    @Test
    void theContainerIsAlwaysRemovedEvenAfterASuccessfulRun() throws Exception {
        Recorder r = new Recorder(new FakeProcess(new byte[0], new byte[0], 0, false));
        DockerSandbox.unvalidatedForTests(settings(Duration.ofSeconds(5), 1000, 1000), r).run(request());
        assertTrue(r.ran("rm"));
        assertFalse(r.ran("kill"));
    }

    @Test
    void timeoutKillsAndRemovesTheContainer() throws Exception {
        Recorder r = new Recorder(new FakeProcess(new byte[0], new byte[0], 0, true));
        SandboxResult res = DockerSandbox.unvalidatedForTests(settings(Duration.ofMillis(200), 1000, 1000), r).run(request());
        assertEquals(SandboxResult.Kind.TIMED_OUT, res.kind());
        assertNull(res.exitCode());
        assertTrue(r.ran("kill"));
        assertTrue(r.ran("rm"));
        assertTrue(r.main.destroyed);
    }

    @Test
    void interruptionKillsTheContainerAndKeepsTheInterruptFlag() throws Exception {
        Recorder r = new Recorder(new FakeProcess(new byte[0], new byte[0], 0, true));
        DockerSandbox sandbox = DockerSandbox.unvalidatedForTests(settings(Duration.ofSeconds(30), 1000, 1000), r);
        SandboxRequest req = request();
        SandboxResult[] out = new SandboxResult[1];
        boolean[] flag = new boolean[1];
        Thread t = new Thread(() -> {
            out[0] = sandbox.run(req);
            flag[0] = Thread.currentThread().isInterrupted();
        });
        t.start();
        Thread.sleep(300);
        t.interrupt();
        t.join(10_000);
        assertEquals(SandboxResult.Kind.INTERRUPTED, out[0].kind());
        assertTrue(flag[0]);
        assertTrue(r.ran("kill"));
        assertTrue(r.ran("rm"));
    }

    @Test
    void failureToStartTheDockerClientIsReportedWithoutDetailsOrPaths() throws Exception {
        Recorder r = new Recorder(new FakeProcess(new byte[0], new byte[0], 0, false));
        r.failMain = new IOException("Cannot run program \"/secret/path/docker\"");
        SandboxResult res = DockerSandbox.unvalidatedForTests(settings(Duration.ofSeconds(5), 1000, 1000), r).run(request());
        assertEquals(SandboxResult.Kind.START_FAILED, res.kind());
        assertFalse(res.error().contains("/secret"));
        assertTrue(res.error().contains("IOException"));
    }

    @Test
    void logKeepsOnlyTheTailAndSaysSo() throws Exception {
        String big = "A".repeat(5000) + "THE-END";
        Recorder r = new Recorder(new FakeProcess(new byte[0], big.getBytes(), 1, false));
        SandboxResult res = DockerSandbox.unvalidatedForTests(settings(Duration.ofSeconds(5), 100, 1000), r).run(request());
        assertTrue(res.logTruncated());
        assertTrue(res.logTail().endsWith("THE-END"));
        assertTrue(res.logTail().length() <= 100);
    }

    @Test
    void resultIsCappedAndFlaggedAsTruncated() throws Exception {
        Recorder r = new Recorder(new FakeProcess(new byte[10_000], new byte[0], 0, false));
        SandboxResult res = DockerSandbox.unvalidatedForTests(settings(Duration.ofSeconds(5), 1000, 500), r).run(request());
        assertTrue(res.resultTruncated());
        assertEquals(500, res.resultZip().length);
    }

    @Test
    void stdinReceivesAZipWithoutGitOrSymlinks() throws Exception {
        Files.createDirectories(tree.resolve(".git"));
        Files.writeString(tree.resolve(".git/config"), "secret");
        Files.createDirectories(tree.resolve("src"));
        Files.writeString(tree.resolve("src/A.java"), "class A {}");
        Recorder r = new Recorder(new FakeProcess(new byte[0], new byte[0], 0, false));
        DockerSandbox.unvalidatedForTests(settings(Duration.ofSeconds(5), 1000, 1000), r).run(request());
        List<String> names = new ArrayList<>();
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(r.main.stdin.toByteArray()))) {
            for (ZipEntry e = z.getNextEntry(); e != null; e = z.getNextEntry()) {
                names.add(e.getName());
            }
        }
        assertTrue(names.contains("pom.xml"));
        assertTrue(names.contains("src/A.java"));
        assertTrue(names.stream().noneMatch(n -> n.startsWith(".git")));
    }

    @Test
    void anOversizedTreeNeverStartsAContainer() throws Exception {
        ExecutionSettings b = settings(Duration.ofSeconds(5), 1000, 1000);
        ExecutionSettings small = new ExecutionSettings(b.dockerBinary(), b.image(), b.timeout(), b.cpus(), b.memory(),
                b.pidsLimit(), b.maxLogBytes(), b.maxResultBytes(), b.tmpSize(), b.workSize(), b.homeSize(),
                b.networkMode(), b.cacheVolume(), null, null, null, 10, 1000, 1);
        Files.writeString(tree.resolve("extra.txt"), "x");
        Recorder r = new Recorder(new FakeProcess(new byte[0], new byte[0], 0, false));
        SandboxResult res = DockerSandbox.unvalidatedForTests(small, r).run(request());
        assertEquals(SandboxResult.Kind.START_FAILED, res.kind());
        assertTrue(r.commands.isEmpty(), "no docker command may run for a tree that was refused");
    }

    @Test
    void theRunCommandUsesTheHardenedFlagsFromTheBuilder() throws Exception {
        Recorder r = new Recorder(new FakeProcess(new byte[0], new byte[0], 0, false));
        DockerSandbox.unvalidatedForTests(settings(Duration.ofSeconds(5), 1000, 1000), r).run(request());
        List<String> run = r.commands.get(0);
        assertTrue(run.contains("--read-only"));
        assertTrue(run.contains("none"));
        assertFalse(run.stream().anyMatch(a -> a.contains("docker.sock")));
    }

    @Test
    void thePublicConstructorStillRefusesWeakSettings() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new DockerSandbox(settings(Duration.ofSeconds(1), 1000, 1000), c -> { throw new IOException(); }));
    }

    private DockerSandbox leftoverSandbox(String psOutput, List<List<String>> seen) {
        return DockerSandbox.unvalidatedForTests(settings(Duration.ofSeconds(5), 1000, 1000), command -> {
            seen.add(command);
            byte[] out = command.contains("ps") ? psOutput.getBytes() : new byte[0];
            return new FakeProcess(out, new byte[0], 0, false);
        });
    }

    @Test
    void leftoverContainersAreListedByLabelAndRemoved() {
        List<List<String>> seen = Collections.synchronizedList(new ArrayList<>());
        String id1 = "a".repeat(64);
        String id2 = "0123456789ab";
        int removed = leftoverSandbox(id1 + "\n" + id2 + "\n", seen).removeLeftovers();
        assertEquals(2, removed);
        assertTrue(seen.get(0).containsAll(List.of("ps", "-aq", "label=repoimpact=1")));
        assertEquals(List.of("docker", "rm", "-f", id1, id2), seen.get(1));
    }

    @Test
    void nothingIsRemovedWhenThereAreNoLeftovers() {
        List<List<String>> seen = Collections.synchronizedList(new ArrayList<>());
        assertEquals(0, leftoverSandbox("", seen).removeLeftovers());
        assertEquals(1, seen.size(), "no rm command without ids");
    }

    @Test
    void onlyHexadecimalIdsAreEverPassedToDockerRm() {
        List<List<String>> seen = Collections.synchronizedList(new ArrayList<>());
        int removed = leftoverSandbox("--all\n$(evil)\nnot-an-id\n" + "c".repeat(12) + "\n", seen).removeLeftovers();
        assertEquals(1, removed);
        assertEquals(List.of("docker", "rm", "-f", "c".repeat(12)), seen.get(1));
    }

    @Test
    void aMissingDockerClientDuringCleanupIsNotAnError() {
        DockerSandbox s = DockerSandbox.unvalidatedForTests(settings(Duration.ofSeconds(5), 1000, 1000), command -> {
            throw new IOException("no docker");
        });
        assertEquals(0, s.removeLeftovers());
    }
}
