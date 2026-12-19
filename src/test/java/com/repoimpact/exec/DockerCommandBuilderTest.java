package com.repoimpact.exec;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pins every isolation flag: if one of these changes, a reviewer has to notice. */
class DockerCommandBuilderTest {

    private static final String IMAGE = "repoimpact/runner:1.0.0";
    private final SandboxRequest request = new SandboxRequest(42, "ri-42-0123456789ab", Path.of("tree"),
            List.of("-Dtest=a.B#m", "-fae"));

    private static List<String> offline() {
        return new DockerCommandBuilder(ExecutionSettings.offline(IMAGE, "repoimpact-m2"))
                .run(new SandboxRequest(42, "ri-42-0123456789ab", Path.of("tree"), List.of("-Dtest=a.B#m", "-fae")));
    }

    private static boolean hasPair(List<String> c, String flag, String value) {
        for (int i = 0; i < c.size() - 1; i++) {
            if (c.get(i).equals(flag) && c.get(i + 1).equals(value)) {
                return true;
            }
        }
        return false;
    }

    @Test
    void containerRunsUnprivilegedWithAReadOnlyRootAndNoCapabilities() {
        List<String> c = offline();
        assertEquals("docker", c.get(0));
        assertEquals("run", c.get(1));
        assertTrue(c.contains("--read-only"));
        assertTrue(hasPair(c, "--cap-drop", "ALL"));
        assertTrue(hasPair(c, "--security-opt", "no-new-privileges"));
        assertTrue(hasPair(c, "--user", "10001:10001"));
        assertTrue(c.contains("--init"));
    }

    @Test
    void offlineModeHasNoNetworkAndMountsOnlyTheReadOnlyCache() {
        List<String> c = offline();
        assertTrue(hasPair(c, "--network", "none"));
        assertTrue(hasPair(c, "--mount", "type=volume,source=repoimpact-m2,target=/m2-cache,readonly"));
        assertEquals(1, c.stream().filter(a -> a.equals("--mount")).count());
        assertTrue(hasPair(c, "-e", "REPOIMPACT_MODE=offline"));
    }

    @Test
    void mirrorModeUsesOnlyTheNamedInternalNetwork() {
        List<String> c = new DockerCommandBuilder(ExecutionSettings.mirror(IMAGE, "sandbox-net", "http://nexus:8081/repo/"))
                .run(request);
        assertTrue(hasPair(c, "--network", "sandbox-net"));
        assertFalse(c.contains("--mount"));
        assertTrue(hasPair(c, "-e", "REPOIMPACT_MODE=mirror"));
        assertTrue(hasPair(c, "-e", "REPOIMPACT_MIRROR_URL=http://nexus:8081/repo/"));
    }

    @Test
    void resourceLimitsAreSet() {
        List<String> c = offline();
        assertTrue(hasPair(c, "--pids-limit", "256"));
        assertTrue(hasPair(c, "--memory", "2g"));
        assertTrue(hasPair(c, "--memory-swap", "2g"));
        assertTrue(hasPair(c, "--cpus", "2.00"));
        assertTrue(hasPair(c, "--ulimit", "core=0"));
        assertTrue(c.stream().anyMatch(a -> a.startsWith("/work:rw,nosuid,nodev,size=1g")));
        assertTrue(c.stream().anyMatch(a -> a.startsWith("/tmp:rw,nosuid,nodev,size=512m")));
    }

    @Test
    void nothingFromTheHostIsMountedOrShared() {
        List<String> c = offline();
        for (String forbidden : new String[]{"--privileged", "-v", "--volume", "--device", "--pid", "--ipc", "--userns",
                "--cap-add", "--env-file", "--volumes-from", "--net=host", "--network=host"}) {
            assertFalse(c.contains(forbidden), forbidden);
        }
        assertTrue(c.stream().noneMatch(a -> a.contains("docker.sock")));
        assertTrue(c.stream().noneMatch(a -> a.contains("tree")), "the host tree path must not appear in the command");
        // -e must always carry a value: a bare "-e NAME" copies a host variable into the container
        for (int i = 0; i < c.size(); i++) {
            if (c.get(i).equals("-e")) {
                assertTrue(c.get(i + 1).contains("="), c.get(i + 1));
            }
        }
    }

    @Test
    void imageIsNeverPulledAtRunTimeAndIsPinned() {
        List<String> c = offline();
        assertTrue(hasPair(c, "--pull", "never"));
        assertTrue(c.contains(IMAGE));
    }

    @Test
    void containerIsNamedAndLabelledForTheCleanupSweep() {
        List<String> c = offline();
        assertTrue(hasPair(c, "--name", "ri-42-0123456789ab"));
        assertTrue(hasPair(c, "--label", "repoimpact=1"));
        assertTrue(hasPair(c, "--label", "repoimpact.run=42"));
    }

    @Test
    void runnerAndArgumentsComeLastAndAreSeparateArguments() {
        List<String> c = offline();
        int at = c.indexOf(IMAGE);
        assertEquals(List.of(IMAGE, "/opt/repoimpact/run-tests.sh", "-Dtest=a.B#m", "-fae"), c.subList(at, c.size()));
    }

    @Test
    void optionalRuntimeIsPassedThrough() {
        ExecutionSettings s = ExecutionSettings.offline(IMAGE, "v");
        ExecutionSettings withRuntime = new ExecutionSettings(s.dockerBinary(), s.image(), s.timeout(), s.cpus(), s.memory(),
                s.pidsLimit(), s.maxLogBytes(), s.maxResultBytes(), s.tmpSize(), s.workSize(), s.homeSize(), s.networkMode(),
                s.cacheVolume(), null, null, "runsc", s.maxSelectedTests(), s.maxTreeBytes(), s.maxTreeFiles());
        assertTrue(hasPair(new DockerCommandBuilder(withRuntime).run(request), "--runtime", "runsc"));
    }

    @Test
    void killAndRemoveTargetOnlyTheNamedContainer() {
        DockerCommandBuilder b = new DockerCommandBuilder(ExecutionSettings.offline(IMAGE, "v"));
        assertEquals(List.of("docker", "kill", "ri-42-0123456789ab"), b.kill("ri-42-0123456789ab"));
        assertEquals(List.of("docker", "rm", "-f", "ri-42-0123456789ab"), b.remove("ri-42-0123456789ab"));
    }

    @Test
    void requestRejectsBadNamesAndArgumentsThatCouldBeInjected() {
        assertThrows(IllegalArgumentException.class, () -> new SandboxRequest(1, "x; rm -rf /", Path.of("t"), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new SandboxRequest(1, "ri-1-0123456789ab", Path.of("t"), List.of("a b")));
        assertThrows(IllegalArgumentException.class, () -> new SandboxRequest(1, "ri-1-0123456789ab", Path.of("t"), List.of("$(id)")));
        assertThrows(IllegalArgumentException.class, () -> new SandboxRequest(1, "ri-1-0123456789ab", Path.of("t"), List.of("a;b")));
        assertThrows(IllegalArgumentException.class, () -> new SandboxRequest(1, "ri-1-0123456789ab", Path.of("t"), List.of("a`b")));
    }

    @Test
    void generatedContainerNamesAreValidAndDifferent() {
        String a = SandboxRequest.newContainerName(7);
        String b = SandboxRequest.newContainerName(7);
        assertTrue(a.matches("ri-7-[0-9a-f]{12}"), a);
        assertTrue(!a.equals(b));
    }
}
