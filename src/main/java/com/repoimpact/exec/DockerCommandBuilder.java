package com.repoimpact.exec;

import java.util.ArrayList;
import java.util.List;

/**
 * Builds the {@code docker} command lines. This is the single place that decides the isolation flags, so one unit test can
 * pin all of them. Commands are argument lists, never shell strings.
 *
 * <p>Design notes:
 * <ul>
 *   <li>No bind mounts, no volumes except the read-only dependency cache, no Docker socket, no {@code --privileged},
 *       no host network, no {@code -e NAME} without a value (that would copy a host variable into the container).</li>
 *   <li>The source tree reaches the container on stdin (a zip) and the results leave on stdout (a zip), because
 *       {@code docker cp} cannot write into a read-only root file system and tmpfs content is not copyable afterwards.</li>
 *   <li>{@code --pull never}: the image must already be on the executor; nothing is fetched at run time.</li>
 * </ul>
 */
public final class DockerCommandBuilder {

    public static final String RUNNER = "/opt/repoimpact/run-tests.sh";
    public static final int UID = 10001;

    private final ExecutionSettings settings;

    public DockerCommandBuilder(ExecutionSettings settings) {
        this.settings = settings.validate();
    }

    /** Only for a caller that has already validated the settings (or a test that exercises limits on purpose). */
    DockerCommandBuilder(ExecutionSettings settings, boolean alreadyValidated) {
        this.settings = settings;
    }

    public List<String> run(SandboxRequest request) {
        List<String> c = new ArrayList<>();
        c.add(settings.dockerBinary());
        c.add("run");
        c.add("-i");
        c.add("--init");
        c.add("--name");
        c.add(request.containerName());
        c.add("--pull");
        c.add("never");
        c.add("--label");
        c.add("repoimpact=1");
        c.add("--label");
        c.add("repoimpact.run=" + request.runId());
        c.add("--user");
        c.add(UID + ":" + UID);
        c.add("--read-only");
        c.add("--cap-drop");
        c.add("ALL");
        c.add("--security-opt");
        c.add("no-new-privileges");
        c.add("--pids-limit");
        c.add(Integer.toString(settings.pidsLimit()));
        c.add("--memory");
        c.add(settings.memory());
        c.add("--memory-swap");
        c.add(settings.memory());
        c.add("--cpus");
        c.add(String.format(java.util.Locale.ROOT, "%.2f", settings.cpus()));
        c.add("--ulimit");
        c.add("nofile=4096:4096");
        c.add("--ulimit");
        c.add("core=0");
        c.add("--tmpfs");
        c.add("/tmp:rw,nosuid,nodev,size=" + settings.tmpSize() + ",mode=1777");
        c.add("--tmpfs");
        c.add("/work:rw,nosuid,nodev,size=" + settings.workSize() + ",uid=" + UID + ",gid=" + UID);
        c.add("--tmpfs");
        c.add("/home/runner:rw,nosuid,nodev,size=" + settings.homeSize() + ",uid=" + UID + ",gid=" + UID);
        if (settings.networkMode() == ExecutionSettings.NetworkMode.OFFLINE_CACHE) {
            c.add("--network");
            c.add("none");
            c.add("--mount");
            c.add("type=volume,source=" + settings.cacheVolume() + ",target=/m2-cache,readonly");
            c.add("-e");
            c.add("REPOIMPACT_MODE=offline");
        } else {
            c.add("--network");
            c.add(settings.mirrorNetwork());
            c.add("-e");
            c.add("REPOIMPACT_MODE=mirror");
            c.add("-e");
            c.add("REPOIMPACT_MIRROR_URL=" + settings.mirrorUrl());
        }
        if (settings.runtime() != null) {
            c.add("--runtime");
            c.add(settings.runtime());
        }
        c.add(settings.image());
        c.add(RUNNER);
        c.addAll(request.arguments());
        return List.copyOf(c);
    }

    public List<String> kill(String containerName) {
        return List.of(settings.dockerBinary(), "kill", containerName);
    }

    public List<String> remove(String containerName) {
        return List.of(settings.dockerBinary(), "rm", "-f", containerName);
    }

    /** Ids of every container this application created (and did not remove), running or not. */
    public List<String> listLeftovers() {
        return List.of(settings.dockerBinary(), "ps", "-aq", "--no-trunc", "--filter", "label=repoimpact=1");
    }

<<<<<<< HEAD
    /** Ids of the containers of one run (named ri-RUNID-...), so recovering one run never touches another instance's. */
    public List<String> listForRun(long runId) {
        if (runId < 0) {
            throw new IllegalArgumentException("runId");
        }
        return List.of(settings.dockerBinary(), "ps", "-aq", "--no-trunc", "--filter", "label=repoimpact=1",
                "--filter", "name=ri-" + runId + "-");
    }

=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
    /** Removes the given container ids; the caller has checked that each is a hexadecimal id. */
    public List<String> removeAll(List<String> ids) {
        List<String> c = new java.util.ArrayList<>(List.of(settings.dockerBinary(), "rm", "-f"));
        c.addAll(ids);
        return List.copyOf(c);
    }
}
