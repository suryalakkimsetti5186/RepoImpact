package com.repoimpact.it;

import com.repoimpact.exec.DockerSandbox;
import com.repoimpact.exec.SandboxRequest;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/** Runs one sandbox build as its own process, so a test can kill the whole application while a container is running. */
public final class DockerRunProcess {

    private DockerRunProcess() {
    }

    public static void main(String[] args) {
        long runId = Long.parseLong(args[0]);
        Path tree = Path.of(args[1]);
        DockerSandbox sandbox = new DockerSandbox(DockerSupport.settings(Duration.ofMinutes(10)));
        System.out.println("STARTING");
        System.out.flush();
        System.out.println("KIND " + sandbox.run(new SandboxRequest(runId, SandboxRequest.newContainerName(runId), tree, List.of("test"))).kind());
    }
}
