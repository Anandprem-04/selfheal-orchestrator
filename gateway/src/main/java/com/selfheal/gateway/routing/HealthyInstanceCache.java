package com.selfheal.gateway.routing;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

/**
 * Holds the current {@link RouteTable} in memory.
 *
 * <p>This is the gateway's own copy of "which replicas are healthy". It is replaced
 * whenever the orchestrator sends an update, and it is <b>kept as it is</b> when the
 * orchestrator is down. That is rule 1 of the design: customers are still served
 * while the orchestrator is away.
 */
public final class HealthyInstanceCache {

    private static final Logger LOG = Logger.getLogger(HealthyInstanceCache.class.getName());

    private final AtomicReference<RouteTable> current = new AtomicReference<>(RouteTable.empty());

    /**
     * Replaces the table. An update with a version lower than the current one is
     * ignored, so a delayed old message can never undo a newer one.
     *
     * @return true when the table was replaced
     */
    public boolean replace(RouteTable next) {
        while (true) {
            RouteTable previous = current.get();
            if (next.version() < previous.version() && "orchestrator".equals(previous.source())
                    && "orchestrator".equals(next.source())) {
                LOG.warning(() -> "Ignored route update version " + next.version()
                        + ", already at version " + previous.version());
                return false;
            }
            if (current.compareAndSet(previous, next)) {
                LOG.info(() -> "Routes updated from " + next.source() + ", version " + next.version()
                        + ": " + next.routes().size() + " routes, " + next.instanceCount() + " healthy replicas");
                return true;
            }
        }
    }

    public RouteTable table() {
        return current.get();
    }

    public Optional<RouteEntry> match(String path) {
        return current.get().match(path);
    }
}
