package com.repoimpact.pr;

/**
 * A GitHub call that did not succeed. The message is already redacted (it never contains the token) and is safe to
 * store and to show to an administrator.
 */
public class GitHubApiException extends Exception {

    public enum Kind {
        /** No token is configured. Nothing was sent. */
        NOT_CONFIGURED(false),
        /** 401: the token is missing, expired or revoked. */
        UNAUTHORIZED(false),
        /** 403 that is not a rate limit: the token lacks the permission. */
        FORBIDDEN(false),
        /** 404: the repository, pull request or comment does not exist, or the token cannot see it. */
        NOT_FOUND(false),
        /** Rate limited and the wait would exceed what this call may spend. */
        RATE_LIMITED(true),
        /** 5xx, network error, timeout or the time budget ran out; may succeed later. */
        TEMPORARY_FAILURE(true),
        /** GitHub answered something this client cannot use. */
        INVALID_RESPONSE(false),
        /** The pull request has more comments than can be searched safely for an existing report. */
        TOO_MANY_COMMENTS(false),
        /** The request itself was refused as invalid (422 and similar 4xx). */
        REJECTED(false);

        private final boolean retryLater;

        Kind(boolean retryLater) {
            this.retryLater = retryLater;
        }

        /** True when trying again later may work without any change on the GitHub side. */
        public boolean retryLater() {
            return retryLater;
        }
    }

    private final Kind kind;
    private final int httpStatus;
    private final long retryAfterSeconds;

    public GitHubApiException(Kind kind, int httpStatus, long retryAfterSeconds, String message) {
        super(message);
        this.kind = kind;
        this.httpStatus = httpStatus;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public GitHubApiException(Kind kind, String message) {
        this(kind, 0, 0, message);
    }

    public Kind kind() {
        return kind;
    }

    /** 0 when no HTTP answer was received. */
    public int httpStatus() {
        return httpStatus;
    }

    /** Seconds until a retry makes sense, or 0 when unknown. */
    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
