package com.selfheal.demo.payment.fault;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/**
 * DEMO ONLY: lets the orchestrator's chaos tests make this replica misbehave, so
 * healing can be shown and measured. Never copy this into a real service.
 *
 * <p>{@code POST /fault/{mode}} with header {@code X-Fault-Token}, and only when
 * FAULT_INJECTION=true. Modes:
 * <ul>
 *   <li>error: business requests answer 500 (the health URL still answers): degraded</li>
 *   <li>slow: business requests wait 2.5 s: degraded</li>
 *   <li>hang: every request, health included, waits for 5 minutes: failed</li>
 *   <li>leak: keeps 20 MB more memory every second until killed for memory</li>
 *   <li>reset: back to normal</li>
 * </ul>
 * The gateway blocks /fault from the internet; only the orchestrator reaches it.
 */
@Component
public class FaultInjection extends OncePerRequestFilter {

    private final boolean enabled;
    private final byte[] token;
    private volatile String mode = "none";
    private final List<byte[]> leaked = new ArrayList<>();

    public FaultInjection(@Value("${fault.injection:false}") boolean enabled, @Value("${fault.token:}") String token) {
        this.enabled = enabled;
        this.token = token.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        if (path.startsWith("/fault/")) {
            handleFault(request, response, path.substring("/fault/".length()));
            return;
        }
        boolean health = path.equals("/health") || path.startsWith("/actuator");
        switch (mode) {
            case "hang":
                pause(300_000);
                break;
            case "error":
                if (!health) {
                    response.sendError(500, "fault injection: error mode");
                    return;
                }
                break;
            case "slow":
                if (!health) {
                    pause(2_500);
                }
                break;
            default:
                break;
        }
        chain.doFilter(request, response);
    }

    private void handleFault(HttpServletRequest request, HttpServletResponse response, String requested) throws IOException {
        String presented = request.getHeader("X-Fault-Token");
        if (!enabled || token.length == 0 || presented == null
                || !MessageDigest.isEqual(token, presented.getBytes(StandardCharsets.UTF_8))) {
            response.sendError(403, "fault injection is disabled or the token is wrong");
            return;
        }
        if (!"POST".equals(request.getMethod())) {
            response.sendError(405);
            return;
        }
        switch (requested) {
            case "error", "slow", "hang" -> mode = requested;
            case "reset" -> {
                mode = "none";
                synchronized (leaked) {
                    leaked.clear();
                }
            }
            case "leak" -> startLeak();
            default -> {
                response.sendError(400, "unknown mode");
                return;
            }
        }
        response.setContentType("application/json");
        response.getWriter().write("{\"fault\":\"" + requested + "\"}");
    }

    private void startLeak() {
        Thread leak = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                synchronized (leaked) {
                    leaked.add(new byte[20 * 1024 * 1024]);
                }
                pause(1000);
            }
        }, "fault-leak");
        leak.setDaemon(true);
        leak.start();
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
