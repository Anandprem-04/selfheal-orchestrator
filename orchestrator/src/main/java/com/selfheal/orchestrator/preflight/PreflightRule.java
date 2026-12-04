package com.selfheal.orchestrator.preflight;

import java.util.List;

/**
 * One group of configuration checks. A new check is a new class implementing this
 * interface, added to the list in config/OrchestratorConfig (architecture Part 12.1).
 *
 * <p>Rules must be quick and must not call the network: everything they need is in the
 * {@link PreflightContext}.
 */
public interface PreflightRule {

    List<PreflightFinding> check(PreflightContext context);
}
