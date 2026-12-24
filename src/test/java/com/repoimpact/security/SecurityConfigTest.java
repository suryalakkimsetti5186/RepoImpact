package com.repoimpact.security;

import com.repoimpact.security.SecurityProperties.Account;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** How accounts are read from configuration: only BCrypt hashes, known roles, no duplicates, no leaks. */
class SecurityConfigTest {

    private static final BCryptPasswordEncoder ENCODER = new BCryptPasswordEncoder();
    private static final String HASH = ENCODER.encode("pw");

    private static UserDetailsService build(Account... accounts) {
        SecurityProperties p = new SecurityProperties();
        p.setUsers(List.of(accounts));
        return new SecurityConfig().userDetailsService(p);
    }

    private static Account account(String name, String hash, String... roles) {
        return new Account(name, hash, List.of(roles), List.of());
    }

    @Test
    void validAccountLoadsWithItsRoleAndKeepsOnlyTheHash() {
        UserDetails u = build(account("admin", HASH, "ADMIN")).loadUserByUsername("admin");
        assertEquals(HASH, u.getPassword());
        assertTrue(u.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_ADMIN")));
        assertTrue(ENCODER.matches("pw", u.getPassword()));
    }

    @Test
    void bcryptPrefixIsAccepted() {
        assertEquals(HASH, build(account("a", "{bcrypt}" + HASH, "USER")).loadUserByUsername("a").getPassword());
    }

    @Test
    void plainTextPasswordIsRefusedAndNeverPrinted() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> build(account("admin", "hunter2-plain", "ADMIN")));
        assertFalse(e.getMessage().contains("hunter2-plain"));
        assertTrue(e.getMessage().contains("BCrypt"));
    }

    @Test
    void noopAndOtherSchemesAreRefused() {
        assertThrows(IllegalStateException.class, () -> build(account("a", "{noop}pw", "ADMIN")));
        assertThrows(IllegalStateException.class, () -> build(account("a", null, "ADMIN")));
        assertThrows(IllegalStateException.class, () -> build(account("a", "", "ADMIN")));
    }

    @Test
    void unknownRoleOrNoRoleIsRefused() {
        assertThrows(IllegalStateException.class, () -> build(account("a", HASH, "SUPERUSER")));
        assertThrows(IllegalStateException.class, () -> build(account("a", HASH)));
    }

    @Test
    void duplicateUsernamesAreRefusedEvenWithDifferentCase() {
        assertThrows(IllegalStateException.class,
                () -> build(account("Admin", HASH, "ADMIN"), account("admin", HASH, "USER")));
    }

    @Test
    void entriesWithoutUsernameAreIgnoredSoUnsetEnvironmentVariablesAreHarmless() {
        UserDetailsService s = build(account("admin", HASH, "ADMIN"), account("", "", "USER"), account(null, null, "USER"));
        assertEquals("admin", s.loadUserByUsername("admin").getUsername());
        assertThrows(UsernameNotFoundException.class, () -> s.loadUserByUsername(""));
    }

    @Test
    void noAccountsAtAllIsAllowedAndMeansNobodyCanLogIn() {
        UserDetailsService s = build();
        assertThrows(UsernameNotFoundException.class, () -> s.loadUserByUsername("admin"));
    }
}
