package com.flashtix.service;

public interface EmailSender {

    void send(String toEmail, String subject, String htmlBody);
}
