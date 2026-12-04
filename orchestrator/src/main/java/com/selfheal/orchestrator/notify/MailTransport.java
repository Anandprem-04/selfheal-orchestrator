package com.selfheal.orchestrator.notify;

import java.util.List;

/**
 * Sends one plain-text email. The Spring implementation is {@link SpringMailTransport};
 * tests use a fake that only records messages.
 */
public interface MailTransport {

    void send(String from, List<String> to, String subject, String body) throws Exception;
}
