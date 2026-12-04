package com.selfheal.orchestrator.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** Refuses a login attempt while that login is locked, before the password is even checked. */
public final class LoginLockoutFilter extends OncePerRequestFilter {

    private final LoginAttemptService attempts;

    public LoginLockoutFilter(LoginAttemptService attempts) {
        this.attempts = attempts;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if ("POST".equals(request.getMethod()) && "/login".equals(request.getServletPath())
                && attempts.isLocked(request.getParameter("username"), request.getRemoteAddr())) {
            response.sendRedirect("/login.html?locked");
            return;
        }
        chain.doFilter(request, response);
    }
}
