package com.repoimpact.store;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Identifies the logical event behind a delivery: the same repository, the same pull request (or branch, for a push) and
 * the same head commit. GitHub can send that event under more than one delivery id (a manual redelivery, "reopened", a
 * retry after a timeout), and it must produce one analysis. The base commit is not part of the key.
 */
final class EventKey {

    private EventKey() {
    }

    static String of(RunRequest r) {
        String target = r.prNumber() != null ? "pr:" + r.prNumber() : "branch:" + r.branch();
        String raw = r.kind().name() + "|" + r.repository().toLowerCase(Locale.ROOT) + "|" + target + "|"
                + r.headSha().toLowerCase(Locale.ROOT);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
