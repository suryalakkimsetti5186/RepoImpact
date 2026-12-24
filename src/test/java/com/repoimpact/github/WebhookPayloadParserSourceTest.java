package com.repoimpact.github;

import com.repoimpact.github.WebhookPayloadParser.Parsed;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static com.repoimpact.github.SourcePayloads.forkPr;
import static com.repoimpact.github.SourcePayloads.pr;
import static com.repoimpact.github.SourcePayloads.repo;
import static com.repoimpact.github.SourcePayloads.sameRepoPr;
import static com.repoimpact.github.WebhookPayloadParserTest.A;
import static com.repoimpact.github.WebhookPayloadParserTest.B;
import static com.repoimpact.github.WebhookPayloadParserTest.push;
import static com.repoimpact.github.WebhookPayloadParserTest.pullRequest;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the parser reads about the head repository of a pull request, and that it never changes the event itself. */
class WebhookPayloadParserSourceTest {

    private static Parsed parse(String event, String json) {
        return WebhookPayloadParser.parse(event, "delivery-1", json.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void aSameRepositoryPullRequestIsRecognised() {
        PullRequestSource s = parse("pull_request", sameRepoPr("opened", 3)).source();
        assertNotNull(s);
        assertTrue(s.sameRepository());
        assertEquals("acme/shop", s.headRepository());
        assertEquals(100L, s.headRepositoryId().longValue());
        assertEquals(100L, s.baseRepositoryId().longValue());
    }

    @Test
    void aForkPullRequestIsRecognised() {
        PullRequestSource s = parse("pull_request", forkPr("synchronize", 3)).source();
        assertTrue(s.known());
        assertFalse(s.sameRepository());
        assertEquals("mallory/shop", s.headRepository());
        assertEquals(200L, s.headRepositoryId().longValue());
        assertEquals(100L, s.baseRepositoryId().longValue());
    }

    @Test
    void aForkWithTheSameNameAsTheBaseIsStillAFork() {
        String json = pr("opened", 3, repo(200, "acme/shop"), repo(100, "acme/shop"), repo(100, "acme/shop"));
        PullRequestSource s = parse("pull_request", json).source();
        assertFalse(s.sameRepository());
    }

    @Test
    void aRenamedRepositoryWithTheSameIdIsTheSameRepository() {
        String json = pr("opened", 3, repo(100, "acme/shop-renamed"), repo(100, "acme/shop"), repo(100, "acme/shop"));
        assertTrue(parse("pull_request", json).source().sameRepository());
    }

    @Test
    void aDeletedForkHasNoHeadRepositoryAndIsUnknown() {
        String json = pr("opened", 3, "null", repo(100, "acme/shop"), repo(100, "acme/shop"));
        Parsed p = parse("pull_request", json);
        assertNotNull(p.event(), "the pull request is still analysed");
        assertFalse(p.source().known());
        assertFalse(p.source().sameRepository());
    }

    @Test
    void missingOrOddIdsMakeTheSourceUnknown() {
        for (Object badId : new Object[] {"\"200\"", "0", "-5", "1.5", "null", "true"}) {
            String json = pr("opened", 3, repo(badId, "mallory/shop"), repo(100, "acme/shop"), repo(100, "acme/shop"));
            assertFalse(parse("pull_request", json).source().known(), "head id " + badId);
        }
        String noBase = pr("opened", 3, repo(100, "acme/shop"), null, "{\"full_name\":\"acme/shop\"}");
        assertFalse(parse("pull_request", noBase).source().known(), "no base id anywhere");
    }

    @Test
    void theBaseIdFallsBackToTheRepositoryOfTheEvent() {
        String json = pr("opened", 3, repo(100, "acme/shop"), null, repo(100, "acme/shop"));
        assertTrue(parse("pull_request", json).source().sameRepository());
    }

    @Test
    void anInvalidHeadRepositoryNameIsNotTrustedAtAll() {
        for (String bad : new String[] {"../x/y", "a/b/c", "owner/na me", "owner/.."}) {
            String json = pr("opened", 3, repo(100, bad), repo(100, "acme/shop"), repo(100, "acme/shop"));
            PullRequestSource s = parse("pull_request", json).source();
            assertFalse(s.known(), bad);
            assertNull(s.headRepository(), bad);
        }
    }

    @Test
    void payloadsWithoutRepositoryInformationStayUnknownAndTheEventIsUnchanged() {
        Parsed p = parse("pull_request", pullRequest("opened", 3, A, B));
        assertFalse(p.source().known());
        WebhookEvent e = p.event();
        assertEquals(WebhookEvent.Kind.PULL_REQUEST, e.kind());
        assertEquals("acme/shop", e.repository());
        assertEquals(A, e.baseSha());
        assertEquals(B, e.headSha());
        assertEquals(Integer.valueOf(3), e.prNumber());
        assertEquals("opened", e.action());
    }

    @Test
    void theEventIsTheSameWhateverTheSourceSays() {
        WebhookEvent same = parse("pull_request", sameRepoPr("opened", 3)).event();
        WebhookEvent fork = parse("pull_request", forkPr("opened", 3)).event();
        assertEquals(same, fork, "repository, branch, shas and number never depend on the head repository");
        assertEquals("acme/shop", fork.repository(), "the event always belongs to the base repository");
    }

    @Test
    void pushesAndIgnoredEventsCarryNoSource() {
        assertNull(parse("push", push("refs/heads/main", A, B, false)).source());
        assertNull(parse("push", push("refs/heads/main", A, B, true)).source());
        assertNull(parse("pull_request", sameRepoPr("closed", 3)).source());
        assertNull(parse("issues", "{}").source());
    }
}
