package com.repoimpact.github;

import com.repoimpact.github.WebhookPayloadParser.Parsed;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WebhookPayloadParserTest {

    static final String A = "a".repeat(40);
    static final String B = "b".repeat(40);
    static final String ZERO = "0".repeat(40);

    static String push(String ref, String before, String after, boolean deleted) {
        return """
                {"ref":"%s","before":"%s","after":"%s","deleted":%b,
                 "repository":{"full_name":"acme/shop"},
                 "commits":[{"id":"%s"}]}""".formatted(ref, before, after, deleted, after);
    }

    static String pullRequest(String action, int number, String baseSha, String headSha) {
        return """
                {"action":"%s","number":%d,
                 "pull_request":{"number":%d,
                   "base":{"ref":"main","sha":"%s"},
                   "head":{"ref":"feature","sha":"%s"}},
                 "repository":{"full_name":"acme/shop"}}""".formatted(action, number, number, baseSha, headSha);
    }

    private static Parsed parse(String event, String json) {
        return WebhookPayloadParser.parse(event, "delivery-1", json.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void pushUsesBeforeAndAfter() {
        WebhookEvent e = parse("push", push("refs/heads/main", A, B, false)).event();
        assertNotNull(e);
        assertEquals(WebhookEvent.Kind.PUSH, e.kind());
        assertEquals("acme/shop", e.repository());
        assertEquals("main", e.branch());
        assertEquals(A, e.baseSha());
        assertEquals(B, e.headSha());
        assertNull(e.prNumber());
        assertEquals("delivery-1", e.deliveryId());
    }

    @Test
    void pushThatCreatesABranchHasNoBase() {
        WebhookEvent e = parse("push", push("refs/heads/feature/x", ZERO, B, false)).event();
        assertNull(e.baseSha());
        assertEquals("feature/x", e.branch());
    }

    @Test
    void deletedBranchesAndTagsAreIgnored() {
        assertTrue(parse("push", push("refs/heads/old", A, ZERO, true)).ignoredReason().contains("deleted"));
        assertTrue(parse("push", push("refs/heads/old", A, ZERO, false)).ignoredReason().contains("deleted"));
        assertNotNull(parse("push", push("refs/tags/v1", A, B, false)).ignoredReason());
    }

    @Test
    void pullRequestActionsThatChangeCodeAreAnalysed() {
        for (String action : new String[] {"opened", "synchronize", "reopened"}) {
            WebhookEvent e = parse("pull_request", pullRequest(action, 42, A, B)).event();
            assertNotNull(e, action);
            assertEquals(WebhookEvent.Kind.PULL_REQUEST, e.kind());
            assertEquals(Integer.valueOf(42), e.prNumber());
            assertEquals(A, e.baseSha());
            assertEquals(B, e.headSha());
            assertEquals("feature", e.branch());
            assertEquals(action, e.action());
        }
    }

    @Test
    void otherPullRequestActionsAreIgnored() {
        for (String action : new String[] {"closed", "labeled", "edited", "assigned", "ready_for_review", "converted_to_draft"}) {
            Parsed p = parse("pull_request", pullRequest(action, 1, A, B));
            assertNull(p.event(), action);
            assertNotNull(p.ignoredReason(), action);
        }
    }

    @Test
    void otherEventsAreIgnored() {
        assertNotNull(parse("issues", "{}").ignoredReason());
    }

    @Test
    void malformedPayloadsAreRejected() {
        assertThrows(InvalidPayloadException.class, () -> parse("push", "not json"));
        assertThrows(InvalidPayloadException.class, () -> parse("push", "[1,2]"));
        assertThrows(InvalidPayloadException.class, () -> parse("push", "{}"));
        assertThrows(InvalidPayloadException.class, () -> parse("pull_request", "{\"action\":\"opened\"}"));
        assertThrows(InvalidPayloadException.class,
                () -> parse("pull_request", pullRequest("opened", 1, A, B).replace(B, "not-a-sha")));
    }

    @Test
    void commitIdsThatCouldBeOptionsAreRejected() {
        assertThrows(InvalidPayloadException.class,
                () -> parse("push", push("refs/heads/main", "--upload-pack=x", B, false)));
        assertThrows(InvalidPayloadException.class,
                () -> parse("push", push("refs/heads/main", A, "HEAD", false)));
    }

    @Test
    void repositoryNamesCannotEscapeTheWorkspace() {
        for (String bad : new String[] {"../x", "a/..", "a/b/c", "noslash", "a/ b", "./x", "a/", "/b", "a\\\\b/c"}) {
            String json = push("refs/heads/main", A, B, false).replace("acme/shop", bad);
            assertThrows(InvalidPayloadException.class, () -> parse("push", json), bad);
        }
        assertEquals("a.b/c-d_e", WebhookPayloadParser.validRepository("a.b/c-d_e"));
    }
}
