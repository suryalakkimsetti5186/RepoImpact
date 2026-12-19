package com.repoimpact.github;

/**
 * What to answer GitHub.
 *
 * @param runId the analysis run created or already existing for this delivery; null when none
 */
public record WebhookResult(Outcome outcome, String message, Long runId) {

    public enum Outcome {
        /** A run was queued. */
        ACCEPTED(202),
        /** A valid event that needs no analysis (ping, closed pull request, deleted branch, ...). */
        IGNORED(200),
        /** The delivery id was already handled; nothing new was queued. */
        DUPLICATE(200),
        BAD_REQUEST(400),
        UNAUTHORIZED(401),
        /** No webhook secret is configured, so no request can be trusted. */
        NOT_CONFIGURED(503),
        /** Too many analyses are waiting; GitHub can redeliver later. */
        BUSY(503);

        private final int httpStatus;

        Outcome(int httpStatus) {
            this.httpStatus = httpStatus;
        }

        public int httpStatus() {
            return httpStatus;
        }
    }
}
