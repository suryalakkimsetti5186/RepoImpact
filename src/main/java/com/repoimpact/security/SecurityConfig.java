package com.repoimpact.security;

import com.repoimpact.store.AnalysisStore;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.savedrequest.NullRequestCache;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The only security configuration of the application.
 *
 * <ul>
 *   <li>HTTP Basic over BCrypt-hashed passwords, stateless (no session).</li>
 *   <li>{@code POST /api/webhooks/github} needs no login: GitHub cannot log in. Its authentication is the
 *       HMAC-SHA256 signature checked in {@code WebhookService} over the raw body, and CSRF does not apply to it
 *       (GitHub sends no CSRF token and the request is not made by a browser session).</li>
 *   <li>CSRF protection stays on for everything else: browsers re-send Basic credentials on their own, so a
 *       foreign page could otherwise trigger {@code POST .../recompute}. The token travels in the
 *       {@code XSRF-TOKEN} cookie and is echoed in the {@code X-XSRF-TOKEN} header.</li>
 *   <li>Anything not listed is denied (fail closed).</li>
 * </ul>
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);
    private static final Pattern BCRYPT = Pattern.compile("^(\\{bcrypt})?(\\$2[aby]\\$\\d{2}\\$[./A-Za-z0-9]{53})$");
    private static final Set<String> ROLES = Set.of("ADMIN", "USER");

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public AnalysisAccess analysisAccess(SecurityProperties properties, AnalysisStore store) {
        return new AnalysisAccess(properties, store);
    }

    @Bean
    public UserDetailsService userDetailsService(SecurityProperties properties) {
        List<UserDetails> users = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (SecurityProperties.Account a : properties.getUsers()) {
            if (a.getUsername() == null || a.getUsername().isBlank()) {
                continue;
            }
            String name = a.getUsername().strip();
            if (!seen.add(name.toLowerCase(Locale.ROOT))) {
                throw new IllegalStateException("Duplicate account '" + name + "' in repoimpact.security.users");
            }
            java.util.regex.Matcher m = a.getPasswordHash() == null ? null : BCRYPT.matcher(a.getPasswordHash().strip());
            if (m == null || !m.matches()) {
                // the value itself is never printed
                throw new IllegalStateException("Account '" + name + "' needs a BCrypt password hash"
                        + " (see docs/phase-6-security.md); plain-text passwords are not accepted");
            }
            List<String> roles = a.getRoles().stream().map(r -> r.strip().toUpperCase(Locale.ROOT))
                    .filter(r -> !r.isEmpty()).toList();
            if (roles.isEmpty() || !ROLES.containsAll(roles)) {
                throw new IllegalStateException("Account '" + name + "' needs roles from " + ROLES);
            }
            users.add(User.withUsername(name).password(m.group(2)).roles(roles.toArray(String[]::new)).build());
        }
        if (users.isEmpty()) {
            log.warn("No accounts are configured (repoimpact.security.users): every protected endpoint will answer 401."
                    + " Set REPOIMPACT_ADMIN_USERNAME and REPOIMPACT_ADMIN_PASSWORD_HASH.");
        }
        return new InMemoryUserDetailsManager(users);
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        AuthenticationEntryPoint unauthorized = (request, response, ex) -> {
            response.setHeader("WWW-Authenticate", "Basic realm=\"repoimpact\", charset=\"UTF-8\"");
            writeJson(response, 401, ApiErrors.messageFor(401));
        };
        AccessDeniedHandler forbidden = (request, response, ex) ->
                writeJson(response, 403, ex instanceof CsrfException
                        ? "Missing or invalid CSRF token." : ApiErrors.messageFor(403));

        http
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // explicit, so nothing can fall back to the HTTP session: the login lives only in the request,
                // and no "saved request" is kept for a redirect after login
                .securityContext(c -> c.securityContextRepository(new RequestAttributeSecurityContextRepository()))
                .requestCache(c -> c.requestCache(new NullRequestCache()))
                .httpBasic(b -> b.authenticationEntryPoint(unauthorized))
                .csrf(csrf -> csrf
                        .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                        .ignoringRequestMatchers("/api/webhooks/github"))
                .addFilterAfter(new CsrfCookieFilter(), BasicAuthenticationFilter.class)
                .exceptionHandling(e -> e.authenticationEntryPoint(unauthorized).accessDeniedHandler(forbidden))
                .authorizeHttpRequests(a -> a
                        .requestMatchers(HttpMethod.POST, "/api/webhooks/github").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/health").permitAll()
                        .requestMatchers("/error").permitAll()
<<<<<<< HEAD
                        .requestMatchers(HttpMethod.GET, "/api/ops/**").hasRole("ADMIN")
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
                        .requestMatchers(HttpMethod.GET, "/api/analyses", "/api/analyses/**").hasAnyRole("ADMIN", "USER")
                        .requestMatchers(HttpMethod.POST, "/api/analyses/**").hasRole("ADMIN")
                        .anyRequest().denyAll());
        return http.build();
    }

    static void writeJson(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(ApiErrors.json(status, message));
    }

    /** Makes sure the XSRF-TOKEN cookie is sent on responses (Spring Security 6 creates the token lazily). */
    static final class CsrfCookieFilter extends OncePerRequestFilter {
        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            CsrfToken token = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
            if (token != null) {
                token.getToken();
            }
            chain.doFilter(request, response);
        }
    }
}
