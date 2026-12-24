package com.repoimpact.exec;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Phase 7.5b: per-run container cleanup, so recovering one run never removes another instance's containers. */
class DockerRunCleanupTest {

    private static ExecutionSettings settings() {
        ExecutionSettings b = ExecutionSettings.offline("repoimpact/runner:1.0.0", "vol");
        return new ExecutionSettings(b.dockerBinary(), b.image(), Duration.ofSeconds(5), b.cpus(), b.memory(), b.pidsLimit(), 1000,
                1000, b.tmpSize(), b.workSize(), b.homeSize(), b.networkMode(), b.cacheVolume(), null, null, null,
                b.maxSelectedTests(), b.maxTreeBytes(), b.maxTreeFiles());
    }

    @Test
    void theListingOfOneRunFiltersByLabelAndByTheRunsContainerNamePrefix() {
        List<String> c = new DockerCommandBuilder(ExecutionSettings.offline("repoimpact/runner:1.0.0", "vol")).listForRun(42);
        assertTrue(c.containsAll(List.of("ps", "-aq", "--no-trunc", "label=repoimpact=1", "name=ri-42-")), c.toString());
    }

    @Test
    void aNegativeRunIdIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> new DockerCommandBuilder(ExecutionSettings.offline("repoimpact/runner:1.0.0", "vol")).listForRun(-1));
    }

    @Test
    void theNamePrefixMatchesTheContainerNamesOfThatRunOnly() {
        String name = SandboxRequest.newContainerName(42);
        assertTrue(name.startsWith("ri-42-"));
        assertTrue(!SandboxRequest.newContainerName(421).startsWith("ri-42-"), "ri-421-... must not match run 42");
    }

    @Test
    void onlyTheContainersOfThatRunAreRemoved() {
        List<List<String>> seen = Collections.synchronizedList(new ArrayList<>());
        String id = "d".repeat(12);
        DockerSandbox s = DockerSandbox.unvalidatedForTests(settings(), command -> {
            seen.add(command);
            byte[] out = command.contains("ps") ? (id + "\n").getBytes() : new byte[0];
            return new DockerSandboxTest.FakeProcess(out, new byte[0], 0, false);
        });
        assertEquals(1, s.removeLeftovers(42));
        assertTrue(seen.get(0).contains("name=ri-42-"));
        assertEquals(List.of("docker", "rm", "-f", id), seen.get(1));
    }

    @Test
    void aMissingDockerClientDuringPerRunCleanupIsNotAnError() {
        DockerSandbox s = DockerSandbox.unvalidatedForTests(settings(), command -> {
            throw new java.io.IOException("no docker");
        });
        assertEquals(0, s.removeLeftovers(42));
    }
}
