package com.selfheal.orchestrator.notify;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hides personal data and secrets in captured log lines before they are saved
 * (architecture Part 5.4, security risk SEC-06).
 *
 * <ul>
 *   <li>Email addresses become {@code ***@***}.</li>
 *   <li>Numbers that look like card numbers (13 to 19 digits, with or without spaces or
 *       dashes) become {@code ****}.</li>
 *   <li>Phone-like numbers (10 or more digits, optional +) become {@code ***}.</li>
 *   <li>Anything after {@code token}, {@code password}, {@code secret},
 *       {@code authorization} or {@code api key} becomes {@code ***}, including
 *       {@code Bearer ...} values.</li>
 * </ul>
 */
public final class LogMasker {

    private static final Pattern SECRET = Pattern.compile(
            "(?i)(\\b(?:token|password|passwd|pwd|secret|authorization|api[_-]?key|x-api-token|x-control-token)\\b\\s*[\"']?\\s*[:=]\\s*)(?:bearer\\s+)?[\"']?[^\\s\"',;&]+");
    private static final Pattern BEARER = Pattern.compile("(?i)\\bbearer\\s+[A-Za-z0-9._~+/=-]+");
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern CARD = Pattern.compile("\\b(?:\\d[ -]?){12,18}\\d\\b");
    private static final Pattern PHONE = Pattern.compile("\\+?\\d[\\d -]{8,}\\d");

    private LogMasker() {
    }

    public static String mask(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String result = SECRET.matcher(text).replaceAll(m -> Matcher.quoteReplacement(m.group(1)) + "***");
        result = BEARER.matcher(result).replaceAll("Bearer ***");
        result = EMAIL.matcher(result).replaceAll("***@***");
        result = CARD.matcher(result).replaceAll("****");
        result = PHONE.matcher(result).replaceAll("***");
        return result;
    }
}
