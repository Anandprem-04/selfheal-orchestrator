package com.selfheal.orchestrator.monitor.check;

import com.selfheal.orchestrator.model.CheckType;
import com.selfheal.orchestrator.model.HealthReading;

/**
 * One way of checking a replica. Today: {@link HttpHealthChecker},
 * {@link TcpHealthChecker} and {@link ProcessHealthChecker}. A future
 * {@code GrpcHealthChecker} is a new class implementing this interface.
 *
 * <p>A checker must never throw and must never take longer than its timeout: every
 * problem is returned as a failed {@link HealthReading} with a reason.
 */
public interface HealthChecker {

    CheckType type();

    HealthReading check(CheckTarget target);
}
