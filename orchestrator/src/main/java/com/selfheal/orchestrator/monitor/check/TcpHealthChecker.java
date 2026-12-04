package com.selfheal.orchestrator.monitor.check;

import com.selfheal.orchestrator.model.CheckType;
import com.selfheal.orchestrator.model.HealthReading;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;

/** Healthy when a connection to the port opens within the timeout. For databases and services without a health URL. */
public final class TcpHealthChecker implements HealthChecker {

    private final Duration timeout;
    private final Clock clock;

    public TcpHealthChecker(Duration timeout, Clock clock) {
        this.timeout = timeout;
        this.clock = clock;
    }

    @Override
    public CheckType type() {
        return CheckType.TCP;
    }

    @Override
    public HealthReading check(CheckTarget target) {
        long started = System.nanoTime();
        if (target.ip() == null || target.port() == null) {
            return HealthReading.failed(clock.instant(), false, 0, 0, "no address known for this replica");
        }
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(target.ip(), target.port()), (int) timeout.toMillis());
            return HealthReading.passed(clock.instant(), 0, (System.nanoTime() - started) / 1_000_000L, Map.of(), null);
        } catch (SocketTimeoutException e) {
            return HealthReading.failed(clock.instant(), false, 0, (System.nanoTime() - started) / 1_000_000L,
                    "port " + target.port() + " did not accept a connection within " + timeout.toMillis() + " ms");
        } catch (Exception e) {
            return HealthReading.failed(clock.instant(), false, 0, (System.nanoTime() - started) / 1_000_000L,
                    "port " + target.port() + " refused the connection");
        }
    }
}
