package com.selfheal.orchestrator.preflight.rules;

import com.selfheal.orchestrator.model.ContainerInfo;
import com.selfheal.orchestrator.preflight.PreflightContext;
import com.selfheal.orchestrator.preflight.PreflightFinding;
import com.selfheal.orchestrator.preflight.PreflightRule;

import java.util.List;

/**
 * PF-SHELL-FORM (WARNING, EC-16): the start command runs through a shell
 * ({@code CMD java -jar app.jar}). The shell does not pass Docker's stop signal on, so
 * requests in progress are cut off on every restart. Use the exec form:
 * {@code CMD ["java", "-jar", "app.jar"]}.
 */
public final class StartCommandRule implements PreflightRule {

    @Override
    public List<PreflightFinding> check(PreflightContext context) {
        ContainerInfo c = context.container();
        if (c == null || !c.shellFormCommand()) {
            return List.of();
        }
        return List.of(PreflightFinding.warning(context.service().name(), "PF-SHELL-FORM",
                "The start command runs through a shell, which does not pass on the stop signal. "
                        + "Write it in exec form, for example CMD [\"java\", \"-jar\", \"app.jar\"]."));
    }
}
