package com.repoimpact.exec;

/**
 * What the sandbox gave back. {@code resultZip} is untrusted data written by the code under test.
 *
 * @param kind            how the run ended as seen from outside
 * @param exitCode        exit code of the container process, null when it never ran or was killed on timeout
 * @param resultZip       the runner's result stream (reports and the build exit code), null when absent
 * @param resultTruncated the result stream exceeded the size limit and was cut
 * @param logTail         last bytes of the build output (may contain anything the code printed)
 */
public record SandboxResult(Kind kind, Integer exitCode, byte[] resultZip, boolean resultTruncated, String logTail,
                            boolean logTruncated, long durationMillis, String error) {

    public enum Kind { EXITED, TIMED_OUT, START_FAILED, INTERRUPTED }

    public static SandboxResult startFailed(String error, long durationMillis) {
        return new SandboxResult(Kind.START_FAILED, null, null, false, "", false, durationMillis, error);
    }
}
