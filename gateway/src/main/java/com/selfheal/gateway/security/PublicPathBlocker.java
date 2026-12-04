package com.selfheal.gateway.security;

import java.util.List;
import java.util.Locale;

/**
 * Refuses paths that must never be reachable from the internet (edge case EC-07,
 * security risk SEC-10): health URLs, Spring actuator URLs, internal endpoints and
 * the demo services' fault-injection URLs.
 *
 * <p>The check runs on the decoded, lower-case path, so tricks such as
 * {@code /API/../actuator} or {@code /%61ctuator} do not get through.
 */
public final class PublicPathBlocker {

    private static final List<String> BLOCKED_PREFIXES = List.of("/internal", "/actuator", "/fault");
    private static final List<String> BLOCKED_SEGMENTS = List.of("/actuator/", "/internal/", "/fault/");
    private static final List<String> BLOCKED_SUFFIXES = List.of("/health", "/health.php", "/actuator", "/fault");

    /**
     * @param decodedPath the request path after percent-decoding
     * @return true when the request must be refused
     */
    public boolean isBlocked(String decodedPath) {
        if (decodedPath == null || decodedPath.isEmpty()) {
            return false;
        }
        String path = decodedPath.toLowerCase(Locale.ROOT);
        if (path.contains("..") || path.contains("\\") || path.indexOf('\0') >= 0) {
            return true;
        }
        while (path.contains("//")) {
            path = path.replace("//", "/");
        }
        if (path.length() > 1 && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        for (String prefix : BLOCKED_PREFIXES) {
            if (path.equals(prefix) || path.startsWith(prefix + "/")) {
                return true;
            }
        }
        for (String segment : BLOCKED_SEGMENTS) {
            if (path.contains(segment)) {
                return true;
            }
        }
        for (String suffix : BLOCKED_SUFFIXES) {
            if (path.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }
}
