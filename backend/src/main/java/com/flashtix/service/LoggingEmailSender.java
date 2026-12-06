package com.flashtix.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "flashtix.mail.enabled", havingValue = "false", matchIfMissing = true)
public class LoggingEmailSender implements EmailSender {

    private static final Logger log = LoggerFactory.getLogger(LoggingEmailSender.class);

    @Override
    public void send(String toEmail, String subject, String htmlBody) {
        log.info("[FlashTix Mail Dev] Simulated email delivery -> to={}, subject=\"{}\" (bodyLength={} chars)",
                toEmail, subject, htmlBody == null ? 0 : htmlBody.length());
    }
}
