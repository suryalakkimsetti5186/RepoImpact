package com.repoimpact.security;

import com.repoimpact.github.WebhookEvent;
import com.repoimpact.security.SecurityProperties.Account;
import com.repoimpact.store.InMemoryAnalysisStore;
import com.repoimpact.store.RunRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnalysisAccessTest {

    private final InMemoryAnalysisStore store = new InMemoryAnalysisStore();
    private final AnalysisAccess access = access();

    private AnalysisAccess access() {
        SecurityProperties p = new SecurityProperties();
        p.setUsers(List.of(
                new Account("exact", "x", List.of("USER"), List.of("Acme/Shop")),
                new Account("org", "x", List.of("USER"), List.of("acme/*")),
                new Account("all", "x", List.of("USER"), List.of("*")),
                new Account("none", "x", List.of("USER"), List.of())));
        return new AnalysisAccess(p, store);
    }

    private static void login(String user, String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                user, "n/a", AuthorityUtils.createAuthorityList("ROLE_" + role)));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private long run(String repo) {
        return store.accept(RunRequest.from(new WebhookEvent(WebhookEvent.Kind.PUSH, repo, "main", null,
                "b".repeat(40), null, null, "d-" + store.recent(null, 100).size()))).runId();
    }

    @Test
    void exactNamesMatchIgnoringCase() {
        login("exact", "USER");
        assertTrue(access.canReadRepository("acme/shop"));
        assertFalse(access.canReadRepository("acme/shop2"));
        assertFalse(access.canReadRepository("acme/other"));
    }

    @Test
    void ownerWildcardCoversOnlyThatOwner() {
        login("org", "USER");
        assertTrue(access.canReadRepository("acme/anything"));
        assertFalse(access.canReadRepository("acmecorp/anything"));
        assertFalse(access.canReadRepository("other/acme"));
    }

    @Test
    void starCoversEverythingAndEmptyCoversNothing() {
        login("all", "USER");
        assertTrue(access.canReadRepository("x/y"));
        login("none", "USER");
        assertFalse(access.canReadRepository("acme/shop"));
    }

    @Test
    void adminReadsEverythingEvenWithoutAGrant() {
        login("root", "ADMIN");
        assertTrue(access.canReadRepository("any/repo"));
        assertTrue(access.canRead(run("secret/repo")));
    }

    @Test
    void userIsRefusedOtherRepositoriesByRunId() {
        long mine = run("acme/shop");
        long theirs = run("secret/repo");
        login("exact", "USER");
        assertTrue(access.canRead(mine));
        assertFalse(access.canRead(theirs));
    }

    @Test
    void unknownRunIdPassesSoTheControllerAnswersNotFound() {
        login("none", "USER");
        assertTrue(access.canRead(999));
    }

    @Test
    void nobodyLoggedInAndAnonymousAreRefused() {
        assertFalse(access.canRead(1));
        assertFalse(access.canReadRepository("acme/shop"));
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken(
                "k", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));
        assertFalse(access.canReadRepository("acme/shop"));
    }

    @Test
    void nullRepositoryIsNeverReadableByAUser() {
        login("all", "USER");
        assertFalse(access.canReadRepository(null));
    }
}
