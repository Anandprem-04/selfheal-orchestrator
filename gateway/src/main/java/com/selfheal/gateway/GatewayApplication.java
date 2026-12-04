package com.selfheal.gateway;

import java.util.concurrent.CountDownLatch;
import java.util.logging.Logger;

/**
 * Starts the gateway: {@code java -jar gateway.jar}.
 *
 * <p>Reads settings from environment variables ({@link GatewayConfig}), starts the
 * public and control ports ({@link Gateway}), and on a stop signal from Docker lets
 * requests in progress finish for up to 5 seconds before exiting.
 */
public final class GatewayApplication {

    static {
        // One line per log entry: time, level, class, message. Must run before any logger is created.
        System.setProperty("java.util.logging.SimpleFormatter.format",
                "%1$tY-%1$tm-%1$tdT%1$tH:%1$tM:%1$tS.%1$tL %4$-7s [%3$s] %5$s%6$s%n");
    }

    private static final Logger LOG = Logger.getLogger(GatewayApplication.class.getName());

    private GatewayApplication() {
    }

    public static void main(String[] args) throws Exception {
        GatewayConfig config;
        try {
            config = GatewayConfig.fromEnvironment();
        } catch (IllegalArgumentException e) {
            System.err.println("Gateway cannot start: " + e.getMessage());
            System.exit(2);
            return;
        }
        Gateway gateway = new Gateway(config);
        gateway.start();

        CountDownLatch stopped = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            LOG.info("Stop signal received, finishing requests in progress");
            gateway.stop(5);
            stopped.countDown();
        }, "gateway-shutdown"));
        stopped.await();
    }
}
