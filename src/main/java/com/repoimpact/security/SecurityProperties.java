package com.repoimpact.security;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Accounts that may call the API, bound from {@code repoimpact.security.users[n].*}. Password hashes come from
 * the environment (see {@code .env.example}); they are never part of the source tree.
 */
@Component
@ConfigurationProperties(prefix = "repoimpact.security")
public class SecurityProperties {

    private List<Account> users = new ArrayList<>();

    public List<Account> getUsers() {
        return users;
    }

    public void setUsers(List<Account> users) {
        this.users = users;
    }

    /** One account. An entry without a username is ignored, so unset environment variables do no harm. */
    public static class Account {
        private String username;
        private String passwordHash;
        private List<String> roles = new ArrayList<>();
        private List<String> repositories = new ArrayList<>();

        public Account() {
        }

        public Account(String username, String passwordHash, List<String> roles, List<String> repositories) {
            this.username = username;
            this.passwordHash = passwordHash;
            this.roles = roles;
            this.repositories = repositories;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPasswordHash() {
            return passwordHash;
        }

        public void setPasswordHash(String passwordHash) {
            this.passwordHash = passwordHash;
        }

        public List<String> getRoles() {
            return roles;
        }

        public void setRoles(List<String> roles) {
            this.roles = roles;
        }

        /** Repositories a USER may read: {@code owner/name}, {@code owner/*} or {@code *}. ADMIN ignores this. */
        public List<String> getRepositories() {
            return repositories;
        }

        public void setRepositories(List<String> repositories) {
            this.repositories = repositories;
        }
    }
}
