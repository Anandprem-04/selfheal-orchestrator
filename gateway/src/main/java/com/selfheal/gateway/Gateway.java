package com.selfheal.gateway;

import com.selfheal.gateway.control.ControlHandler;
import com.selfheal.gateway.metrics.MetricsReporter;
import com.selfheal.gateway.metrics.RequestMetrics;
import com.selfheal.gateway.proxy.ProxyHandler;
import com.selfheal.gateway.resilience.CircuitBreakers;
import com.selfheal.gateway.routing.HealthyInstanceCache;
import com.selfheal.gateway.routing.InstanceSelector;
import com.selfheal.gateway.routing.StaticRoutes;
import com.selfheal.gateway.security.ControlToken;
import com.selfheal.gateway.security.PublicPathBlocker;
import com.selfheal.gateway.security.RateLimiter;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.logging.Logger;

/**
 * Builds every part of the gateway, starts the two web servers and the timers, and
 * stops them again. Kept apart from {@link GatewayApplication#main} so tests can start
 * a real gateway on free ports.
 */
public final class Gateway {

    private static final Logger LOG = Logger.getLogger(Gateway.class.getName());

    private final GatewayConfig config;
    private final HealthyInstanceCache cache = new HealthyInstanceCache();
    private final RequestMetrics metrics = new RequestMetrics();
    private final CircuitBreakers breakers;
    private final RateLimiter rateLimiter;
    private final LongSupplier clock = System::currentTimeMillis;

    private HttpServer publicServer;
    private HttpServer controlServer;
    private ExecutorService publicWorkers;
    private ExecutorService controlWorkers;
    private ScheduledExecutorService timers;

    public Gateway(GatewayConfig config) {
        this.config = config;
        this.breakers = new CircuitBreakers(config.breakerFailures(), config.breakerOpenSeconds() * 1000L, clock);
        this.rateLimiter = new RateLimiter(config.rateLimitPerSecond(), config.rateLimitBurst(), clock);
    }

    public synchronized void start() throws IOException, GeneralSecurityException {
        if (!config.staticRoutes().isEmpty()) {
            cache.replace(StaticRoutes.parse(config.staticRoutes()));
        }
        ControlToken token = new ControlToken(config.controlToken());

        publicServer = createPublicServer();
        publicWorkers = Executors.newFixedThreadPool(config.workerThreads(), named("gateway-request"));
        publicServer.setExecutor(publicWorkers);
        publicServer.createContext("/", new ProxyHandler(config, cache, new InstanceSelector(breakers),
                breakers, metrics, new PublicPathBlocker(), rateLimiter, clock));

        controlServer = HttpServer.create(new InetSocketAddress(config.controlPort()), 0);
        controlWorkers = Executors.newFixedThreadPool(4, named("gateway-control"));
        controlServer.setExecutor(controlWorkers);
        controlServer.createContext("/", new ControlHandler(cache, breakers, token));

        timers = Executors.newScheduledThreadPool(1, named("gateway-timer"));
        if (!config.metricsUrl().isEmpty()) {
            timers.scheduleWithFixedDelay(
                    new MetricsReporter(metrics, config.metricsUrl(), token, config.metricsIntervalMs()),
                    config.metricsIntervalMs(), config.metricsIntervalMs(), TimeUnit.MILLISECONDS);
        }
        timers.scheduleWithFixedDelay(rateLimiter::removeIdleBuckets, 1, 1, TimeUnit.MINUTES);

        publicServer.start();
        controlServer.start();
        LOG.info(() -> "Gateway listening: public port " + publicPort() + (config.tlsEnabled() ? " (HTTPS)" : " (HTTP)")
                + ", control port " + controlPort()
                + (config.metricsUrl().isEmpty() ? ", metrics reporting off" : ", metrics to " + config.metricsUrl()));
    }

    /** Stops accepting requests, lets running ones finish for up to {@code graceSeconds}, then stops. */
    public synchronized void stop(int graceSeconds) {
        if (publicServer != null) {
            publicServer.stop(graceSeconds);
        }
        if (controlServer != null) {
            controlServer.stop(0);
        }
        if (timers != null) {
            timers.shutdownNow();
        }
        if (publicWorkers != null) {
            publicWorkers.shutdownNow();
        }
        if (controlWorkers != null) {
            controlWorkers.shutdownNow();
        }
    }

    public int publicPort() {
        return publicServer.getAddress().getPort();
    }

    public int controlPort() {
        return controlServer.getAddress().getPort();
    }

    public HealthyInstanceCache cache() {
        return cache;
    }

    public RequestMetrics metrics() {
        return metrics;
    }

    private HttpServer createPublicServer() throws IOException, GeneralSecurityException {
        InetSocketAddress address = new InetSocketAddress(config.publicPort());
        if (!config.tlsEnabled()) {
            return HttpServer.create(address, 0);
        }
        char[] password = config.tlsKeystorePassword().toCharArray();
        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(Path.of(config.tlsKeystorePath()))) {
            keyStore.load(in, password);
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keyStore, password);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(kmf.getKeyManagers(), null, null);
        HttpsServer server = HttpsServer.create(address, 0);
        server.setHttpsConfigurator(new HttpsConfigurator(context));
        return server;
    }

    private static java.util.concurrent.ThreadFactory named(String prefix) {
        return new java.util.concurrent.ThreadFactory() {
            private final java.util.concurrent.atomic.AtomicInteger counter = new java.util.concurrent.atomic.AtomicInteger();

            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, prefix + "-" + counter.incrementAndGet());
                t.setDaemon(true);
                return t;
            }
        };
    }
}
