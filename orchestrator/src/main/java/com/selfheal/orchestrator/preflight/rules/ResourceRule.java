package com.selfheal.orchestrator.preflight.rules;

import com.selfheal.orchestrator.model.ContainerInfo;
import com.selfheal.orchestrator.model.ServiceSpec;
import com.selfheal.orchestrator.preflight.PreflightContext;
import com.selfheal.orchestrator.preflight.PreflightFinding;
import com.selfheal.orchestrator.preflight.PreflightRule;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Checks resources and images:
 * <ul>
 *   <li>PF-NO-MEMORY-LIMIT (WARNING, EC-30): one leak could use all of the server's memory.</li>
 *   <li>PF-LATEST-TAG (WARNING, EC-37): {@code latest} can point to a different version tomorrow.</li>
 *   <li>PF-STATEFUL-IMAGE (WARNING, EC-19): the image looks like a database, cache or queue
 *       but the service is not marked {@code selfheal.stateful}.</li>
 *   <li>PF-SINGLE-REPLICA (WARNING, EC-26): an important service (weight 4 or 5) has one
 *       replica, so customers cannot be moved during a repair.</li>
 * </ul>
 */
public final class ResourceRule implements PreflightRule {

    private static final Pattern DATA_IMAGES = Pattern.compile(
            "(^|/)(postgres|postgis|mysql|mariadb|mongo|mongodb|redis|valkey|rabbitmq|kafka|elasticsearch|opensearch"
                    + "|memcached|cassandra|zookeeper|nats|minio|influxdb|clickhouse)([:@]|$)");

    @Override
    public List<PreflightFinding> check(PreflightContext context) {
        ContainerInfo c = context.container();
        ServiceSpec spec = context.service().spec();
        String service = context.service().name();
        List<PreflightFinding> findings = new ArrayList<>();
        if (c != null) {
            if (c.memoryLimitBytes() <= 0) {
                findings.add(PreflightFinding.warning(service, "PF-NO-MEMORY-LIMIT",
                        "No memory limit is set. Add mem_limit: (for example 256m) so one leak cannot use all memory."));
            }
            String image = c.imageRef().toLowerCase(Locale.ROOT);
            String lastPart = image.substring(image.lastIndexOf('/') + 1);
            if (!image.contains("@") && (!lastPart.contains(":") || image.endsWith(":latest"))) {
                findings.add(PreflightFinding.warning(service, "PF-LATEST-TAG",
                        "The image " + c.imageRef() + " has no exact version. Use a fixed tag such as :1.4.0."));
            }
            if (spec != null && !spec.stateful() && DATA_IMAGES.matcher(image).find()) {
                findings.add(PreflightFinding.warning(service, "PF-STATEFUL-IMAGE",
                        "The image " + c.imageRef() + " looks like a database, cache or queue. Add "
                                + "selfheal.stateful: \"true\" so it is only ever restarted, never replaced."));
            }
        }
        if (spec != null && spec.weight() >= 4 && context.service().replicas().size() == 1) {
            findings.add(PreflightFinding.warning(service, "PF-SINGLE-REPLICA",
                    "This service has weight " + spec.weight() + " but only one replica, so customers cannot be "
                            + "moved during a repair. Run at least 2 replicas."));
        }
        return findings;
    }
}
