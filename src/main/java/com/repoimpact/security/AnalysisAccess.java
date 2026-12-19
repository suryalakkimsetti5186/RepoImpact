package com.repoimpact.security;

import com.repoimpact.store.AnalysisStore;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Which repositories the current user may read. ADMIN may read everything; USER only the repositories listed
 * for that account. Used from {@code @PreAuthorize}/{@code @PostFilter} on the controllers, so the controllers
 * and their constructors stay as they were.
 */
public class AnalysisAccess {

    private final AnalysisStore store;
    private final Map<String, List<String>> repositoriesByUser = new HashMap<>();

    public AnalysisAccess(SecurityProperties properties, AnalysisStore store) {
        this.store = store;
        for (SecurityProperties.Account a : properties.getUsers()) {
            if (a.getUsername() != null && !a.getUsername().isBlank()) {
                repositoriesByUser.put(a.getUsername(), a.getRepositories().stream()
                        .map(r -> r.strip().toLowerCase(Locale.ROOT)).filter(r -> !r.isEmpty()).toList());
            }
        }
    }

    /** For {@code /api/analyses/{id}/**}. An id that does not exist passes, so the controller answers 404. */
    public boolean canRead(long runId) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (!authenticated(auth)) {
            return false;
        }
        if (isAdmin(auth)) {
            return true;
        }
        return store.find(runId).map(r -> allowed(auth.getName(), r.repository())).orElse(true);
    }

    /** For filtering lists of runs. */
    public boolean canReadRepository(String repository) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (!authenticated(auth)) {
            return false;
        }
        return isAdmin(auth) || allowed(auth.getName(), repository);
    }

    boolean allowed(String username, String repository) {
        if (repository == null) {
            return false;
        }
        String repo = repository.toLowerCase(Locale.ROOT);
        for (String pattern : repositoriesByUser.getOrDefault(username, List.of())) {
            if (pattern.equals("*") || pattern.equals(repo)
                    || (pattern.endsWith("/*") && repo.startsWith(pattern.substring(0, pattern.length() - 1)))) {
                return true;
            }
        }
        return false;
    }

    private static boolean authenticated(Authentication auth) {
        return auth != null && auth.isAuthenticated() && !"anonymousUser".equals(auth.getPrincipal());
    }

    private static boolean isAdmin(Authentication auth) {
        for (GrantedAuthority a : auth.getAuthorities()) {
            if ("ROLE_ADMIN".equals(a.getAuthority())) {
                return true;
            }
        }
        return false;
    }
}
