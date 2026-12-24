package com.repoimpact.exec;

/**
 * Where repository code is allowed to run. The only production implementation is {@link DockerSandbox}. There is intentionally
 * no implementation that runs repository code as a process of the RepoImpact application.
 */
public interface ExecutionSandbox {

    /** Runs the build in a fresh, isolated environment and always cleans it up. Never throws for run failures. */
    SandboxResult run(SandboxRequest request);

    /**
     * Startup recovery: removes containers left behind by an earlier crash. Only safe when this application is the
     * only user of the container host's {@code repoimpact} label. Best effort; never throws.
     *
     * @return how many containers were removed
     */
    default int removeLeftovers() {
        return 0;
    }
<<<<<<< HEAD

    /**
     * Removes the containers of one run only. Used when other instances may be running their own containers, where
     * removing every labelled container would kill their work.
     *
     * @return how many containers were removed
     */
    default int removeLeftovers(long runId) {
        return 0;
    }
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
}
