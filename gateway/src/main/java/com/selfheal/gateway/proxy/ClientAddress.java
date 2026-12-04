package com.selfheal.gateway.proxy;

import com.sun.net.httpserver.HttpExchange;

import java.net.InetSocketAddress;

/** Works out the client's IP address for rate limiting and the X-Forwarded-For header. */
public final class ClientAddress {

    private ClientAddress() {
    }

    /**
     * @param trustForwardedFor true only when a trusted proxy (for example a load balancer
     *                          you run) sits in front of the gateway; otherwise any
     *                          customer could pretend to be another IP
     */
    public static String of(HttpExchange exchange, boolean trustForwardedFor) {
        if (trustForwardedFor) {
            String forwarded = exchange.getRequestHeaders().getFirst("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                return forwarded.split(",")[0].trim();
            }
        }
        InetSocketAddress remote = exchange.getRemoteAddress();
        if (remote == null || remote.getAddress() == null) {
            return "unknown";
        }
        return remote.getAddress().getHostAddress();
    }
}
