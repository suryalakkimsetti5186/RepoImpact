package com.repoimpact.exec;

import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

/**
 * One run in the sandbox.
 *
 * @param runId         analysis run id (label only)
 * @param containerName unique name, {@code ri-<runId>-<12 hex>}
 * @param tree          host directory holding the exported source of exactly the analysed commit
 * @param arguments     build arguments passed to the runner script (never through a shell)
 */
public record SandboxRequest(long runId, String containerName, Path tree, List<String> arguments) {

    private static final Pattern NAME = Pattern.compile("ri-[0-9]{1,18}-[0-9a-f]{12}");
    private static final Pattern ARGUMENT = Pattern.compile("[A-Za-z0-9_$.,#+*/=:@-]{1,20000}");

    public SandboxRequest {
        if (containerName == null || !NAME.matcher(containerName).matches()) {
            throw new IllegalArgumentException("container name must look like ri-<run>-<12 hex>");
        }
        arguments = List.copyOf(arguments);
        for (String a : arguments) {
            if (!ARGUMENT.matcher(a).matches()) {
                throw new IllegalArgumentException("build argument contains characters that are not allowed");
            }
        }
    }

    public static String newContainerName(long runId) {
        return String.format("ri-%d-%012x", runId, java.util.concurrent.ThreadLocalRandom.current().nextLong() & 0xffffffffffffL);
    }
}
