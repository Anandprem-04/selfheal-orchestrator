package com.selfheal.orchestrator.monitor.check;

import com.selfheal.orchestrator.model.CheckType;

/**
 * What one health check needs to know about one replica.
 *
 * @param slot    replica name, for example selfheal-payment-1
 * @param type    http, tcp or process
 * @param ip      address on the app network
 * @param port    port to check
 * @param path    health URL path (http only)
 * @param running whether Docker reports the container as running (process checks only)
 */
public record CheckTarget(String slot, CheckType type, String ip, Integer port, String path, boolean running) {
}
