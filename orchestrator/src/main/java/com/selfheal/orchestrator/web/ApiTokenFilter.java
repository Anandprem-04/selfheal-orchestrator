package com.selfheal.orchestrator.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

/**
 * Lets machines in without a dashboard login, using tokens from .env:
 * <ul>
 *   <li>{@code X-Control-Token} on {@code /internal/**}: the gateway sending its figures.
 *       Gives the role SYSTEM, which can do nothing else.</li>
 *   <li>{@code X-Api-Token} on {@code /api/**}: monitoring tools reading the status API.
 *       Gives the role API, which can only read.</li>
 * </ul>
 * Tokens are compared in constant time. Nothing is stored in a session.
 */
public final class ApiTokenFilter extends OncePerRequestFilter {

    public static final String CONTROL_HEADER = "X-Control-Token";
    public static final String API_HEADER = "X-Api-Token";

    private final byte[] controlToken;
    private final byte[] apiToken;

    public ApiTokenFilter(String controlToken, String apiToken) {
        this.controlToken = bytes(controlToken);
        this.apiToken = bytes(apiToken);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getServletPath();
        if (path.startsWith("/internal/") && matches(controlToken, request.getHeader(CONTROL_HEADER))) {
            authenticate("gateway", "ROLE_SYSTEM");
        } else if (path.startsWith("/api/") && matches(apiToken, request.getHeader(API_HEADER))) {
            authenticate("api-token", "ROLE_API");
        }
        chain.doFilter(request, response);
    }

    private static void authenticate(String name, String role) {
        UsernamePasswordAuthenticationToken authentication = UsernamePasswordAuthenticationToken.authenticated(
                name, null, List.of(new SimpleGrantedAuthority(role)));
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
    }

    private static boolean matches(byte[] expected, String presented) {
        return expected.length > 0 && presented != null
                && MessageDigest.isEqual(expected, presented.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] bytes(String token) {
        return token == null ? new byte[0] : token.getBytes(StandardCharsets.UTF_8);
    }
}
