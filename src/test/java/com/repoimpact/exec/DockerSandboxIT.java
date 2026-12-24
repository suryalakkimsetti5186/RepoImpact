package com.repoimpact.exec;

import com.repoimpact.it.DockerSupport;
import com.repoimpact.it.ItEnvironment;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The real DockerSandbox against a real Docker engine and the real runner image, building fixture Maven projects.
 * The container has no network; dependencies come from the read-only cache volume warmed once from a trusted fixture.
 */
class DockerSandboxIT {

    private static long nextRun = 9_100;

    @BeforeAll
    static void prepare() throws Exception {
        DockerSupport.prepare();
        DockerSupport.containers().forEach(id -> ItEnvironment.runQuietly(List.of(ItEnvironment.dockerBinary(), "rm", "-f", id)));
    }

    private static SandboxResult build(String fixture, Duration timeout) throws Exception {
        Path tree = DockerSupport.copyOf(fixture);
        long id = nextRun++;
        return new DockerSandbox(DockerSupport.settings(timeout)).run(new SandboxRequest(id, SandboxRequest.newContainerName(id), tree, List.of("test")));
    }

    private static void assertNoContainersLeft() throws Exception {
        assertEquals(List.of(), DockerSupport.containers(), "a container was left behind");
    }

    @Test
    void aPassingBuildReturnsItsReportsAndExitCodeZero() throws Exception {
        SandboxResult r = build("ok", Duration.ofMinutes(8));
        assertEquals(SandboxResult.Kind.EXITED, r.kind(), r.logTail());
        assertNotNull(r.resultZip(), r.logTail());
        Map<String, String> files = DockerSupport.unzip(r.resultZip());
        assertEquals("0", files.get("exit-code").strip(), r.logTail());
        String reports = String.join("\n", files.entrySet().stream().filter(e -> e.getKey().startsWith("reports/")).map(Map.Entry::getValue).toList());
        assertTrue(reports.contains("tests=\"2\""), reports);
        assertTrue(reports.contains("failures=\"0\""), reports);
        assertNoContainersLeft();
    }

    @Test
    void aFailingTestIsReportedAsATestFailureAndTheContainerIsRemoved() throws Exception {
        SandboxResult r = build("failing", Duration.ofMinutes(8));
        assertEquals(SandboxResult.Kind.EXITED, r.kind(), r.logTail());
        Map<String, String> files = DockerSupport.unzip(r.resultZip());
        assertFalse("0".equals(files.get("exit-code").strip()), "Maven must report the failure");
        String reports = String.join("\n", files.entrySet().stream().filter(e -> e.getKey().startsWith("reports/")).map(Map.Entry::getValue).toList());
        assertTrue(reports.contains("failures=\"1\""), reports);
        assertNoContainersLeft();
    }

    @Test
    void aBuildThatRunsTooLongIsKilledAndItsContainerIsRemoved() throws Exception {
        long start = System.nanoTime();
        SandboxResult r = build("slow", Duration.ofSeconds(25));
        assertEquals(SandboxResult.Kind.TIMED_OUT, r.kind(), r.logTail());
        assertNull(r.exitCode());
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toSeconds() < 110, "the timeout was not enforced promptly");
        assertNoContainersLeft();
    }

    @Test
    void theSandboxPropertiesHoldFromInsideTheContainer() throws Exception {
        SandboxResult r = build("properties", Duration.ofMinutes(8));
        assertEquals(SandboxResult.Kind.EXITED, r.kind(), r.logTail());
        Map<String, String> files = DockerSupport.unzip(r.resultZip());
        String reports = String.join("\n", files.entrySet().stream().filter(e -> e.getKey().startsWith("reports/")).map(Map.Entry::getValue).toList());
        assertTrue(reports.contains("tests=\"7\""), reports);
        assertEquals("0", files.get("exit-code").strip(), "a sandbox property did not hold:\n" + reports + "\n" + r.logTail());
        assertNoContainersLeft();
    }

    @Test
    void dockerInspectShowsTheIsolationFlagsAndAnInterruptedRunIsCleanedUp() throws Exception {
        Path tree = DockerSupport.copyOf("slow");
        long id = nextRun++;
        String name = SandboxRequest.newContainerName(id);
        DockerSandbox sandbox = new DockerSandbox(DockerSupport.settings(Duration.ofMinutes(10)));
        AtomicReference<SandboxResult> result = new AtomicReference<>();
        Thread runner = new Thread(() -> result.set(sandbox.run(new SandboxRequest(id, name, tree, List.of("test")))), "sandbox-it");
        runner.start();
        try {
            String container = DockerSupport.awaitContainer(name, 120);
            assertNotNull(container, "the container never appeared");
            String docker = ItEnvironment.dockerBinary();
            String host = ItEnvironment.run(List.of(docker, "inspect", "--format", "{{json .HostConfig}}", container), 60).out();
            String mounts = ItEnvironment.run(List.of(docker, "inspect", "--format", "{{json .Mounts}}", container), 60).out();
            String labels = ItEnvironment.run(List.of(docker, "inspect", "--format", "{{json .Config.Labels}}", container), 60).out();
            String user = ItEnvironment.run(List.of(docker, "inspect", "--format", "{{.Config.User}}", container), 60).out().strip();

            assertTrue(host.contains("\"NetworkMode\":\"none\""), host);
            assertTrue(host.contains("\"ReadonlyRootfs\":true"), host);
            assertTrue(host.contains("\"Privileged\":false"), host);
            assertTrue(host.contains("\"CapDrop\":[") && host.contains("ALL"), host);
            assertTrue(host.contains("no-new-privileges"), host);
            assertTrue(host.contains("\"PidsLimit\":256"), host);
            assertTrue(host.contains("\"Memory\":2147483648"), host);
            assertTrue(host.contains("\"NanoCpus\":2000000000"), host);
            assertFalse(host.contains("docker.sock"), host);
            assertEquals("10001:10001", user);
            assertTrue(labels.contains("\"repoimpact\":\"1\""), labels);
            assertTrue(labels.contains("\"repoimpact.run\":\"" + id + "\""), labels);
            assertFalse(mounts.contains("docker.sock"), mounts);
            assertEquals(1, mounts.split("\"Destination\"", -1).length - 1, "only the cache volume may be mounted: " + mounts);
            assertTrue(mounts.contains("/m2-cache") && mounts.contains("\"RW\":false"), mounts);
        } finally {
            runner.interrupt(); // the application is shutting down while the build runs
            runner.join(120_000);
        }
        assertFalse(runner.isAlive());
        assertEquals(SandboxResult.Kind.INTERRUPTED, result.get().kind());
        assertNoContainersLeft();
    }

    @Test
    void everyRunStartsInAFreshWorkspaceAndNeverChangesTheHostCopy() throws Exception {
        Path tree = DockerSupport.copyOf("isolation");
        String before = DockerSupport.digest(tree);
        for (int i = 0; i < 2; i++) {
            long id = nextRun++;
            SandboxResult r = new DockerSandbox(DockerSupport.settings(Duration.ofMinutes(8)))
                    .run(new SandboxRequest(id, SandboxRequest.newContainerName(id), tree, List.of("test")));
            Map<String, String> files = DockerSupport.unzip(r.resultZip());
            assertEquals("0", files.get("exit-code").strip(), "run " + (i + 1) + " saw state of an earlier run or failed:\n" + r.logTail());
        }
        assertEquals(before, DockerSupport.digest(tree), "the container modified the host's source tree");
        assertNoContainersLeft();
    }

    @Test
    void leftoverContainersFromAnIncompleteCleanupAreFoundAndRemovedByRunId() throws Exception {
        String docker = ItEnvironment.dockerBinary();
        for (long run : new long[] {777, 778}) {
            ItEnvironment.Result r = ItEnvironment.run(List.of(docker, "run", "-d", "--pull", "never", "--network", "none", "--label", "repoimpact=1",
                    "--label", "repoimpact.run=" + run, "--name", "ri-" + run + "-" + String.format("%012x", run), "--entrypoint", "sleep",
                    DockerSupport.IMAGE, "300"), 120);
            assertEquals(0, r.exit(), r.err());
        }
        DockerSandbox sandbox = new DockerSandbox(DockerSupport.settings(Duration.ofMinutes(5)));
        assertEquals(1, sandbox.removeLeftovers(777));
        assertEquals(1, DockerSupport.containers().size(), "only run 777 was removed");
        assertEquals(1, sandbox.removeLeftovers());
        assertNoContainersLeft();
        assertEquals(0, sandbox.removeLeftovers());
    }

    @Test
    void aContainerKilledFromOutsideEndsTheRunWithoutResultsAndIsRemoved() throws Exception {
        Path tree = DockerSupport.copyOf("slow");
        long id = nextRun++;
        String name = SandboxRequest.newContainerName(id);
        DockerSandbox sandbox = new DockerSandbox(DockerSupport.settings(Duration.ofMinutes(10)));
        AtomicReference<SandboxResult> result = new AtomicReference<>();
        Thread runner = new Thread(() -> result.set(sandbox.run(new SandboxRequest(id, name, tree, List.of("test")))), "sandbox-kill-it");
        runner.start();
        String container = DockerSupport.awaitContainer(name, 120);
        assertNotNull(container, "the container never appeared");
        Thread.sleep(3000);
        assertEquals(0, ItEnvironment.run(List.of(ItEnvironment.dockerBinary(), "kill", container), 60).exit());
        runner.join(120_000);
        assertFalse(runner.isAlive(), "the sandbox did not notice that its container died");
        SandboxResult r = result.get();
        assertEquals(SandboxResult.Kind.EXITED, r.kind());
        assertNotNull(r.exitCode());
        assertFalse(r.exitCode() == 0, "a killed container must not look successful");
        assertNull(r.resultZip(), "a killed build has no result stream");
        assertNoContainersLeft();
    }

    @Test
    void killingTheApplicationDuringAnExecutionLeavesAnOrphanThatRecoveryRemoves() throws Exception {
        Path tree = DockerSupport.copyOf("slow");
        long id = nextRun++;
        String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Path java = Path.of(System.getProperty("java.home"), "bin", ItEnvironment.isWindows() ? "java.exe" : "java");
        Path log = Files.createTempFile("ri-dockerrun-", ".log");
        Process app = new ProcessBuilder(java.toString(), "-cp", cp, "com.repoimpact.it.DockerRunProcess", String.valueOf(id), tree.toString())
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertNotNull(DockerSupport.awaitContainer("ri-" + id + "-", 120), "the container never appeared\n" + Files.readString(log, StandardCharsets.UTF_8));
        } finally {
            app.destroyForcibly(); // kill -9 of the application: no finally block, no cleanup
            app.waitFor();
        }
        // Recovery as run at start-up by the next instance.
        DockerSandbox next = new DockerSandbox(DockerSupport.settings(Duration.ofMinutes(5)));
        int removed = next.removeLeftovers(id);
        assertTrue(removed >= 1 || DockerSupport.containersNamed("ri-" + id + "-").isEmpty(), "orphan neither removed nor gone");
        assertEquals(List.of(), DockerSupport.containersNamed("ri-" + id + "-"));
        assertNoContainersLeft();
    }
}
