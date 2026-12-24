package com.repoimpact.workflow;

import com.repoimpact.pr.GitHubApiException;
import com.repoimpact.store.FailureCategory;

import java.io.EOFException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeoutException;

/**
 * The one place that decides what kind of failure an exception is. It looks at the exception types and, for the many
 * failures that only arrive as an {@code IOException} from a git or HTTP call, at fixed phrases in the message. It never
 * returns or stores the message itself: the result is a category plus a code from a fixed vocabulary, so nothing a failing
 * server wrote (a URL with a token, a path) can reach a log, a run or a PR comment through it.
 *
 * <p>Rules are tried in this order, and the first match wins: the GitHub client's own kinds; resource exhaustion; explicit
 * rate limiting; permanent causes (authentication, missing repository or commit, unsupported input); temporary network
 * causes; and finally unclassified, which is {@link FailureCategory#UNKNOWN}. Permanent comes before transient on purpose,
 * so a message that mentions both is never retried.
 */
public final class FailureClassifier {

    /** The result: a category, a fixed code naming the rule, and the simple class name of the exception it came from. */
    public record Classification(FailureCategory category, String code, String source) {
    }

    private static final int MAX_DEPTH = 8;

    private record Rule(FailureCategory category, String code, List<String> phrases) {
    }

    private static final List<Rule> MESSAGE_RULES = List.of(
            new Rule(FailureCategory.RESOURCE_FAILURE, "OUT_OF_RESOURCES",
                    List.of("no space left on device", "too many open files", "cannot allocate memory", "unable to create native thread",
                            "out of memory", "disk quota exceeded")),
            new Rule(FailureCategory.RATE_LIMITED, "RATE_LIMITED",
                    List.of("rate limit", "too many requests", "http 429", "error: 429", "secondary rate")),
            new Rule(FailureCategory.PERMANENT, "AUTHENTICATION",
                    List.of("authentication failed", "could not read username", "bad credentials", "invalid credentials",
                            "permission denied", "access denied", "http 401", "http 403", "error: 401", "error: 403")),
            new Rule(FailureCategory.PERMANENT, "NOT_FOUND",
                    List.of("repository not found", "unknown revision", "bad object", "not a valid object name", "couldn't find remote ref",
                            "does not exist", "http 404", "error: 404")),
            new Rule(FailureCategory.PERMANENT, "UNSUPPORTED", List.of("unsupported")),
            new Rule(FailureCategory.TRANSIENT, "NETWORK",
                    List.of("connection reset", "connection refused", "connection timed out", "timed out", "timeout", "early eof",
                            "could not resolve host", "temporary failure in name resolution", "remote end hung up", "unexpected disconnect",
                            "rpc failed", "http 500", "http 502", "http 503", "http 504", "service unavailable", "bad gateway",
                            "gateway timeout", "broken pipe", "network is unreachable")));

    /** Classifies a failure. Never throws and never returns null. */
    public Classification classify(Throwable failure) {
        if (failure == null) {
            return new Classification(FailureCategory.UNKNOWN, "NO_EXCEPTION", "none");
        }
        String source = failure.getClass().getSimpleName();
        Throwable t = failure;
        for (int depth = 0; t != null && depth < MAX_DEPTH; depth++, t = t.getCause()) {
            Classification byType = byType(t, source);
            if (byType != null) {
                return byType;
            }
        }
        t = failure;
        for (int depth = 0; t != null && depth < MAX_DEPTH; depth++, t = t.getCause()) {
            String message = t.getMessage();
            if (message != null) {
                String lower = message.toLowerCase(Locale.ROOT);
                for (Rule rule : MESSAGE_RULES) {
                    for (String phrase : rule.phrases()) {
                        if (lower.contains(phrase)) {
                            return new Classification(rule.category(), rule.code(), source);
                        }
                    }
                }
            }
        }
        return new Classification(FailureCategory.UNKNOWN, "UNCLASSIFIED", source);
    }

    /** A GitHub client failure, by the kind the client already worked out. */
    public Classification classify(GitHubApiException.Kind kind) {
        if (kind == GitHubApiException.Kind.RATE_LIMITED) {
            return new Classification(FailureCategory.RATE_LIMITED, "GITHUB_RATE_LIMITED", "GitHubApiException");
        }
        if (kind.retryLater()) {
            return new Classification(FailureCategory.TRANSIENT, "GITHUB_" + kind.name(), "GitHubApiException");
        }
        return new Classification(FailureCategory.PERMANENT, "GITHUB_" + kind.name(), "GitHubApiException");
    }

    private Classification byType(Throwable t, String source) {
        if (t instanceof GitHubApiException g) {
            Classification c = classify(g.kind());
            return new Classification(c.category(), c.code(), source);
        }
        if (t instanceof OutOfMemoryError) {
            return new Classification(FailureCategory.RESOURCE_FAILURE, "OUT_OF_MEMORY", source);
        }
        if (t instanceof RejectedExecutionException) {
            return new Classification(FailureCategory.RESOURCE_FAILURE, "QUEUE_FULL", source);
        }
        if (t instanceof StackOverflowError) {
            // the same input overflows the same way every time
            return new Classification(FailureCategory.PERMANENT, "STACK_OVERFLOW", source);
        }
        if (t instanceof IllegalArgumentException || t instanceof UnsupportedOperationException || t instanceof SecurityException) {
            return new Classification(FailureCategory.PERMANENT, "INVALID_INPUT", source);
        }
        if (t instanceof UnknownHostException || t instanceof ConnectException || t instanceof NoRouteToHostException
                || t instanceof SocketTimeoutException || t instanceof TimeoutException || t instanceof EOFException
                || t instanceof java.net.http.HttpTimeoutException) {
            return new Classification(FailureCategory.TRANSIENT, "NETWORK", source);
        }
        if (t instanceof InterruptedIOException || t instanceof SocketException) {
            return new Classification(FailureCategory.TRANSIENT, "NETWORK", source);
        }
        return null;
    }
}
