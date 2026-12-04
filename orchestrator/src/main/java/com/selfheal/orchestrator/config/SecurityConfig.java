package com.selfheal.orchestrator.config;

import com.selfheal.orchestrator.platform.PlatformAdapter;
import com.selfheal.orchestrator.store.RecordStore;
import com.selfheal.orchestrator.web.ApiTokenFilter;
import com.selfheal.orchestrator.web.AppNetworkGuard;
import com.selfheal.orchestrator.web.CsrfCookieFilter;
import com.selfheal.orchestrator.web.LoginAttemptService;
import com.selfheal.orchestrator.web.LoginLockoutFilter;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationFailureHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Who may do what (security risks SEC-04, SEC-05, SEC-07, SEC-08, SEC-09).
 *
 * <table>
 *   <tr><th>Path</th><th>Who</th></tr>
 *   <tr><td>/login.html, /login, /assets/**, /actuator/health</td><td>anyone</td></tr>
 *   <tr><td>/internal/**</td><td>the gateway, with X-Control-Token</td></tr>
 *   <tr><td>POST chaos, brake resume, retry; GET audit</td><td>admin only</td></tr>
 *   <tr><td>/api/**</td><td>admin, viewer, or a tool with X-Api-Token (read only)</td></tr>
 *   <tr><td>the dashboard</td><td>admin or viewer, logged in</td></tr>
 * </table>
 *
 * Passwords come from .env; there is no default password. Five wrong passwords lock that
 * login for 15 minutes. The dashboard sends a strict Content-Security-Policy, so even a
 * malicious string in a log line or alert cannot run as script.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    private static final String CSP = "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; "
            + "connect-src 'self'; font-src 'self'; object-src 'none'; frame-ancestors 'none'; base-uri 'self'; form-action 'self'";

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public UserDetailsService users(SelfHealProperties settings, PasswordEncoder encoder) {
        SelfHealProperties.Security s = settings.getSecurity();
        if (s.getAdminPassword() == null || s.getAdminPassword().length() < 10) {
            throw new IllegalStateException("DASHBOARD_ADMIN_PASSWORD must be set in .env and be at least 10 characters. "
                    + "Run scripts/setup.ps1 (Windows) or scripts/setup.sh to create one.");
        }
        List<UserDetails> users = new ArrayList<>();
        users.add(User.withUsername(s.getAdminUser()).password(encoder.encode(s.getAdminPassword())).roles("ADMIN").build());
        if (s.getViewerPassword() != null && !s.getViewerPassword().isEmpty()) {
            users.add(User.withUsername(s.getViewerUser()).password(encoder.encode(s.getViewerPassword())).roles("VIEWER").build());
        }
        return new InMemoryUserDetailsManager(users);
    }

    @Bean
    public LoginAttemptService loginAttempts(SelfHealProperties settings, Clock clock) {
        return new LoginAttemptService(settings.getSecurity().getLockoutFailures(),
                Duration.ofMinutes(settings.getSecurity().getLockoutMinutes()), clock);
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, SelfHealProperties settings,
                                                   LoginAttemptService attempts, RecordStore store,
                                                   PlatformAdapter platform, Clock clock) throws Exception {
        SelfHealProperties.Security s = settings.getSecurity();
        if (s.getControlToken() == null || s.getControlToken().length() < 16) {
            throw new IllegalStateException("CONTROL_TOKEN must be set in .env and be at least 16 characters.");
        }

        SavedRequestAwareAuthenticationSuccessHandler success = new SavedRequestAwareAuthenticationSuccessHandler() {
            @Override
            public void onAuthenticationSuccess(HttpServletRequest request, jakarta.servlet.http.HttpServletResponse response,
                                                org.springframework.security.core.Authentication authentication)
                    throws IOException, jakarta.servlet.ServletException {
                attempts.succeeded(authentication.getName(), request.getRemoteAddr());
                store.audit(authentication.getName(), "LOGIN", "", Map.of(), request.getRemoteAddr(), clock.instant());
                super.onAuthenticationSuccess(request, response, authentication);
            }
        };
        success.setDefaultTargetUrl("/");
        success.setAlwaysUseDefaultTargetUrl(true);

        SimpleUrlAuthenticationFailureHandler failure = new SimpleUrlAuthenticationFailureHandler("/login.html?error") {
            @Override
            public void onAuthenticationFailure(HttpServletRequest request, jakarta.servlet.http.HttpServletResponse response,
                                                org.springframework.security.core.AuthenticationException exception)
                    throws IOException, jakarta.servlet.ServletException {
                String user = request.getParameter("username");
                boolean locked = attempts.failed(user, request.getRemoteAddr());
                store.audit(user == null ? "" : user, locked ? "LOGIN_LOCKED" : "LOGIN_FAILED", "", Map.of(),
                        request.getRemoteAddr(), clock.instant());
                if (locked) {
                    getRedirectStrategy().sendRedirect(request, response, "/login.html?locked");
                    return;
                }
                super.onAuthenticationFailure(request, response, exception);
            }
        };

        http
            .csrf(csrf -> csrf
                .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                .ignoringRequestMatchers(request -> request.getServletPath().startsWith("/internal/")
                        || request.getHeader(ApiTokenFilter.API_HEADER) != null))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/login.html", "/login", "/assets/**", "/favicon.ico", "/error",
                        "/actuator/health", "/actuator/health/**").permitAll()
                .requestMatchers("/internal/**").hasRole("SYSTEM")
                .requestMatchers(HttpMethod.POST, "/api/v1/chaos/**", "/api/v1/brake/**",
                        "/api/v1/services/*/replicas/*/retry").hasRole("ADMIN")
                .requestMatchers("/api/v1/audit").hasRole("ADMIN")
                .requestMatchers("/api/**").hasAnyRole("ADMIN", "VIEWER", "API")
                .anyRequest().hasAnyRole("ADMIN", "VIEWER"))
            .formLogin(form -> form
                .loginPage("/login.html")
                .loginProcessingUrl("/login")
                .successHandler(success)
                .failureHandler(failure)
                .permitAll())
            .logout(logout -> logout
                .logoutUrl("/logout")
                .logoutSuccessUrl("/login.html?logout")
                .permitAll())
            .exceptionHandling(ex -> ex.defaultAuthenticationEntryPointFor(
                    new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED),
                    request -> request.getServletPath().startsWith("/api/") || request.getServletPath().startsWith("/internal/")))
            .headers(headers -> headers
                .contentSecurityPolicy(csp -> csp.policyDirectives(CSP))
                .frameOptions(frame -> frame.deny())
                .referrerPolicy(referrer -> referrer.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.SAME_ORIGIN)))
            .addFilterBefore(new ApiTokenFilter(s.getControlToken(), s.getApiToken()), UsernamePasswordAuthenticationFilter.class)
            .addFilterBefore(new LoginLockoutFilter(attempts), UsernamePasswordAuthenticationFilter.class)
            .addFilterAfter(new CsrfCookieFilter(), BasicAuthenticationFilter.class);

        if (s.isRejectAppNetwork()) {
            // First filter of all: requests through the app network never reach anything else
            http.addFilterBefore(new AppNetworkGuard(platform, settings.getProject(), settings.getAppNetwork()), SecurityContextHolderFilter.class);
        }
        return http.build();
    }
}
