package com.repoimpact.workflow;

import com.repoimpact.pr.GitHubApiException;
import com.repoimpact.store.FailureCategory;
import com.repoimpact.workflow.FailureClassifier.Classification;
import org.junit.jupiter.api.Test;

import java.io.EOFException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.concurrent.RejectedExecutionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class FailureClassifierTest {

    private final FailureClassifier classifier = new FailureClassifier();

    private FailureCategory of(Throwable t) {
        return classifier.classify(t).category();
    }

    @Test
    void networkExceptionTypesAreTransient() {
        assertEquals(FailureCategory.TRANSIENT, of(new SocketTimeoutException("x")));
        assertEquals(FailureCategory.TRANSIENT, of(new ConnectException("x")));
        assertEquals(FailureCategory.TRANSIENT, of(new UnknownHostException("x")));
        assertEquals(FailureCategory.TRANSIENT, of(new EOFException()));
        assertEquals(FailureCategory.TRANSIENT, of(new java.util.concurrent.TimeoutException("x")));
    }

    @Test
    void gitAndHttpMessagesAreRecognisedWhenTheyOnlyArriveAsAnIoException() {
        assertEquals(FailureCategory.TRANSIENT, of(new IOException("fatal: unable to access: Could not resolve host: github.com")));
        assertEquals(FailureCategory.TRANSIENT, of(new IOException("error: RPC failed; curl 56 Connection reset by peer")));
        assertEquals(FailureCategory.TRANSIENT, of(new IOException("The remote end hung up unexpectedly")));
        assertEquals(FailureCategory.TRANSIENT, of(new IOException("HTTP 503 Service Unavailable")));
        assertEquals(FailureCategory.RATE_LIMITED, of(new IOException("API rate limit exceeded")));
        assertEquals(FailureCategory.RATE_LIMITED, of(new IOException("HTTP 429 Too Many Requests")));
    }

    @Test
    void authenticationMissingRepositoryAndBadInputArePermanent() {
        assertEquals(FailureCategory.PERMANENT, of(new IOException("fatal: Authentication failed for 'https://github.com/x/y'")));
        assertEquals(FailureCategory.PERMANENT, of(new IOException("fatal: could not read Username for 'https://github.com'")));
        assertEquals(FailureCategory.PERMANENT, of(new IOException("remote: Repository not found.")));
        assertEquals(FailureCategory.PERMANENT, of(new IOException("fatal: bad object " + "a".repeat(40))));
        assertEquals(FailureCategory.PERMANENT, of(new IOException("unknown revision or path not in the working tree")));
        assertEquals(FailureCategory.PERMANENT, of(new IllegalArgumentException("bad")));
        assertEquals(FailureCategory.PERMANENT, of(new UnsupportedOperationException("bad")));
        assertEquals(FailureCategory.PERMANENT, of(new StackOverflowError()));
    }

    @Test
    void aMessageThatMentionsBothAPermanentAndATransientCauseIsNeverRetried() {
        assertEquals(FailureCategory.PERMANENT,
                of(new IOException("Authentication failed after the connection timed out")));
    }

    @Test
    void resourceExhaustionIsAResourceFailure() {
        assertEquals(FailureCategory.RESOURCE_FAILURE, of(new OutOfMemoryError()));
        assertEquals(FailureCategory.RESOURCE_FAILURE, of(new RejectedExecutionException("full")));
        assertEquals(FailureCategory.RESOURCE_FAILURE, of(new IOException("No space left on device")));
        assertEquals(FailureCategory.RESOURCE_FAILURE, of(new IOException("Too many open files")));
    }

    @Test
    void theCauseChainIsSearched() {
        assertEquals(FailureCategory.TRANSIENT, of(new RuntimeException("wrapper", new IOException("wrapper", new SocketTimeoutException()))));
        assertEquals(FailureCategory.PERMANENT, of(new RuntimeException("wrapper", new IOException("Authentication failed"))));
    }

    @Test
    void aCauseCycleDoesNotLoopForever() {
        RuntimeException a = new RuntimeException("a");
        RuntimeException b = new RuntimeException("b", a);
        a.initCause(b);
        assertEquals(FailureCategory.UNKNOWN, of(a));
    }

    @Test
    void anUnrecognisedFailureIsUnknownAndNullIsHandled() {
        assertEquals(FailureCategory.UNKNOWN, of(new IOException("something odd happened")));
        assertEquals(FailureCategory.UNKNOWN, of(new IllegalStateException("odd")));
        assertEquals(FailureCategory.UNKNOWN, of(null));
    }

    @Test
    void everyGitHubKindIsClassifiedByWhetherItMayPassLater() {
        for (GitHubApiException.Kind kind : GitHubApiException.Kind.values()) {
            FailureCategory expected = kind == GitHubApiException.Kind.RATE_LIMITED ? FailureCategory.RATE_LIMITED
                    : kind.retryLater() ? FailureCategory.TRANSIENT : FailureCategory.PERMANENT;
            assertEquals(expected, classifier.classify(kind).category(), kind.name());
            assertEquals(expected, of(new GitHubApiException(kind, "x")), kind.name());
        }
        assertEquals(FailureCategory.PERMANENT, classifier.classify(GitHubApiException.Kind.UNAUTHORIZED).category());
        assertEquals(FailureCategory.TRANSIENT, classifier.classify(GitHubApiException.Kind.TEMPORARY_FAILURE).category());
    }

    /** The code and source come from a fixed vocabulary and a class name: whatever the server wrote never comes back. */
    @Test
    void theResultNeverContainsTheMessage() {
        String secret = "ghp_SECRET1234567890";
        for (Throwable t : new Throwable[] {new IOException("Authentication failed for https://" + secret + "@github.com/x"),
                new SocketTimeoutException(secret), new IllegalStateException(secret), new GitHubApiException(GitHubApiException.Kind.FORBIDDEN, secret)}) {
            Classification c = classifier.classify(t);
            assertFalse((c.code() + c.source() + c).contains(secret), c.toString());
        }
    }
}
