package com.repoimpact.store;

import com.repoimpact.github.WebhookEvent;

/** What is stored when a delivery is accepted, before any analysis has happened. */
public record RunRequest(
        String deliveryId,
        WebhookEvent.Kind kind,
        String repository,
        String branch,
        Integer prNumber,
        String baseSha,
        String headSha) {

    public static RunRequest from(WebhookEvent e) {
        return new RunRequest(e.deliveryId(), e.kind(), e.repository(), e.branch(), e.prNumber(), e.baseSha(), e.headSha());
    }
}
