package com.repoimpact.github;

import static com.repoimpact.github.WebhookPayloadParserTest.A;
import static com.repoimpact.github.WebhookPayloadParserTest.B;

/** Pull request payloads that carry head and base repositories, for the 7.4a tests. */
public final class SourcePayloads {

    private SourcePayloads() {
    }

    /** {@code headRepo} and {@code baseRepo} are complete JSON values (an object, or {@code null}), or null to leave the key out. */
    public static String pr(String action, int number, String headRepo, String baseRepo, String topRepo) {
        return """
                {"action":"%s","number":%d,
                 "pull_request":{"number":%d,
                   "base":{"ref":"main","sha":"%s"%s},
                   "head":{"ref":"feature","sha":"%s"%s}},
                 "repository":%s}""".formatted(action, number, number, A, baseRepo == null ? "" : ",\"repo\":" + baseRepo, B,
                headRepo == null ? "" : ",\"repo\":" + headRepo, topRepo);
    }

    public static String repo(Object id, String fullName) {
        return "{\"id\":" + id + ",\"full_name\":" + (fullName == null ? "null" : "\"" + fullName + "\"") + "}";
    }

    public static String sameRepoPr(String action, int number) {
        return pr(action, number, repo(100, "acme/shop"), repo(100, "acme/shop"), repo(100, "acme/shop"));
    }

    public static String forkPr(String action, int number) {
        return pr(action, number, repo(200, "mallory/shop"), repo(100, "acme/shop"), repo(100, "acme/shop"));
    }
}
