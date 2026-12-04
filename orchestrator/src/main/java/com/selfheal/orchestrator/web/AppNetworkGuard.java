package com.selfheal.orchestrator.web;

import com.selfheal.orchestrator.model.ContainerInfo;
import com.selfheal.orchestrator.platform.PlatformAdapter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.InetAddress;
import java.util.HashSet;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Refuses every web request sent by another container on the app network
 * (security risk SEC-04).
 *
 * <p>The orchestrator joins the app network only to send health checks. If a service is
 * broken into, the attacker is on the app network; this filter makes sure they still
 * cannot reach the API, the dashboard or the metrics endpoint.
 *
 * <p>The decision is made on the sender's address, not on the address the request arrived
 * at. Docker may deliver the published dashboard port through either network (Docker
 * Desktop uses the app network), and such requests come from the network's gateway or
 * from outside, never from a container's address. So: a request is refused when it
 * arrives on the orchestrator's own app-network address and its sender is a container
 * of the compose project on the app network. The list of those addresses is refreshed
 * every 10 seconds; the orchestrator's own address is found once, by asking Docker about
 * its own container (the container's host name is its ID).
 */
public final class AppNetworkGuard extends OncePerRequestFilter {

    private static final Logger LOG = Logger.getLogger(AppNetworkGuard.class.getName());
    private static final long REFRESH_MS = 10_000;

    private final PlatformAdapter platform;
    private final String project;
    private final String appNetwork;
    private volatile String appAddress;
    private volatile long lastOwnLookup;
    private volatile Set<String> appSenders = Set.of();
    private volatile long sendersLoadedAt;
    private volatile long lastWarning;

    public AppNetworkGuard(PlatformAdapter platform, String project, String appNetwork) {
        this.platform = platform;
        this.project = project;
        this.appNetwork = appNetwork;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String own = appAddress();
        if (own != null && own.equals(request.getLocalAddr()) && fromAppContainer(request.getRemoteAddr())) {
            long now = System.currentTimeMillis();
            if (now - lastWarning > 60_000) {
                lastWarning = now;
                LOG.warning("Refused a web request from " + request.getRemoteAddr()
                        + ", a container on the app network (" + appNetwork + ")");
            }
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        chain.doFilter(request, response);
    }

    /** True when the address belongs to another container of the project on the app network. */
    boolean fromAppContainer(String remote) {
        if (remote == null || remote.isEmpty()) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (now - sendersLoadedAt > REFRESH_MS) {
            sendersLoadedAt = now;
            try {
                Set<String> addresses = new HashSet<>();
                for (ContainerInfo c : platform.listProjectContainers(project)) {
                    String ip = c.ipByNetwork().get(appNetwork);
                    if (ip != null && !ip.isEmpty() && !ip.equals(appAddress)) {
                        addresses.add(ip);
                    }
                }
                appSenders = Set.copyOf(addresses);
            } catch (Exception e) {
                // Docker not reachable: keep the last known list
                LOG.fine(() -> "App-network addresses not refreshed: " + e.getMessage());
            }
        }
        return appSenders.contains(remote);
    }

    private String appAddress() {
        if (appAddress != null) {
            return appAddress;
        }
        long now = System.currentTimeMillis();
        if (now - lastOwnLookup < 30_000) {
            return null;
        }
        lastOwnLookup = now;
        try {
            String hostname = InetAddress.getLocalHost().getHostName();
            platform.inspect(hostname).ifPresent(self -> {
                String ip = self.ipByNetwork().get(appNetwork);
                if (ip != null && !ip.isEmpty()) {
                    appAddress = ip;
                    LOG.info("Web requests from containers on the app network (" + ip + ") will be refused");
                }
            });
        } catch (Exception e) {
            LOG.fine(() -> "Own app-network address not known yet: " + e.getMessage());
        }
        return appAddress;
    }
}
