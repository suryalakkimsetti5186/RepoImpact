package com.repoimpact.exec;

import java.time.Duration;
import java.util.regex.Pattern;

/**
 * Limits and options of the sandbox. Everything is validated before a container is created; there is deliberately no setting
 * that turns a protection off (no privileged mode, no host mounts, no host network).
 *
 * @param networkMode OFFLINE_CACHE: no network at all, dependencies come from a read-only cache volume.
 *                    INTERNAL_MIRROR: only an internal Docker network that reaches a Maven mirror.
 */
public record ExecutionSettings(
        String dockerBinary,
        String image,
        Duration timeout,
        double cpus,
        String memory,
        int pidsLimit,
        long maxLogBytes,
        long maxResultBytes,
        String tmpSize,
        String workSize,
        String homeSize,
        NetworkMode networkMode,
        String cacheVolume,
        String mirrorNetwork,
        String mirrorUrl,
        String runtime,
        int maxSelectedTests,
        long maxTreeBytes,
        int maxTreeFiles) {

    public enum NetworkMode { OFFLINE_CACHE, INTERNAL_MIRROR }

    private static final Pattern SIZE = Pattern.compile("[1-9][0-9]{0,5}[kmg]");
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]{0,62}");
    private static final Pattern IMAGE = Pattern.compile(
            "[a-z0-9][a-z0-9._/-]{0,200}(:[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}|@sha256:[0-9a-f]{64})");
    private static final Pattern URL = Pattern.compile("https?://[A-Za-z0-9._:/-]{1,200}");
    private static final Pattern BINARY = Pattern.compile("[A-Za-z0-9_./\\\\:-]{1,200}");

    /** Safe defaults for an offline-cache sandbox. */
    public static ExecutionSettings offline(String image, String cacheVolume) {
        return new ExecutionSettings("docker", image, Duration.ofMinutes(10), 2.0, "2g", 256, 1_048_576L,
                20_000_000L, "512m", "1g", "512m", NetworkMode.OFFLINE_CACHE, cacheVolume, null, null, null,
                300, 200_000_000L, 50_000);
    }

    /** Safe defaults for a sandbox that reaches only a Maven mirror on an internal network. */
    public static ExecutionSettings mirror(String image, String network, String mirrorUrl) {
        return new ExecutionSettings("docker", image, Duration.ofMinutes(10), 2.0, "2g", 256, 1_048_576L,
                20_000_000L, "512m", "1g", "512m", NetworkMode.INTERNAL_MIRROR, null, network, mirrorUrl, null,
                300, 200_000_000L, 50_000);
    }

    /** @throws IllegalArgumentException with a message naming the setting, never a value that could be a secret */
    public ExecutionSettings validate() {
        require(dockerBinary != null && BINARY.matcher(dockerBinary).matches(), "docker binary");
        require(image != null && IMAGE.matcher(image).matches(), "image must be name:tag or name@sha256:digest");
        require(!image.endsWith(":latest"), "image must be pinned: ':latest' is not allowed");
        require(timeout != null && timeout.compareTo(Duration.ofSeconds(10)) >= 0
                && timeout.compareTo(Duration.ofHours(2)) <= 0, "timeout must be between 10 seconds and 2 hours");
        require(cpus >= 0.1 && cpus <= 16, "cpus must be between 0.1 and 16");
        require(memory != null && SIZE.matcher(memory).matches(), "memory must look like 512m or 2g");
        require(pidsLimit >= 16 && pidsLimit <= 4096, "pids limit must be between 16 and 4096");
        require(maxLogBytes >= 1024 && maxLogBytes <= 50_000_000L, "max log bytes");
        require(maxResultBytes >= 1024 && maxResultBytes <= 200_000_000L, "max result bytes");
        require(tmpSize != null && SIZE.matcher(tmpSize).matches(), "tmp size");
        require(workSize != null && SIZE.matcher(workSize).matches(), "work size");
        require(homeSize != null && SIZE.matcher(homeSize).matches(), "home size");
        require(networkMode != null, "network mode");
        if (networkMode == NetworkMode.OFFLINE_CACHE) {
            require(cacheVolume != null && NAME.matcher(cacheVolume).matches(),
                    "offline mode needs the name of the dependency cache volume");
        } else {
            require(mirrorNetwork != null && NAME.matcher(mirrorNetwork).matches(), "mirror mode needs a network name");
            require(!mirrorNetwork.equals("host") && !mirrorNetwork.equals("bridge") && !mirrorNetwork.equals("none"),
                    "the mirror network must be a dedicated internal network, not host/bridge/none");
            require(mirrorUrl != null && URL.matcher(mirrorUrl).matches(), "mirror url");
        }
        require(runtime == null || NAME.matcher(runtime).matches(), "runtime");
        require(maxSelectedTests >= 1 && maxSelectedTests <= 5000, "max selected tests");
        require(maxTreeBytes >= 1024 && maxTreeBytes <= 2_000_000_000L, "max tree bytes");
        require(maxTreeFiles >= 1 && maxTreeFiles <= 500_000, "max tree files");
        return this;
    }

    private static void require(boolean ok, String what) {
        if (!ok) {
            throw new IllegalArgumentException("Invalid execution setting: " + what);
        }
    }
}
