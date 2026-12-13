package com.clearpath.service;

/**
 * Email delivery abstraction for verification OTPs and emergency notifications.
 */
public interface EmailService {

    record EmailSendResult(boolean sent, String provider, String messageId, String error) {}

    boolean isConfigured();

    EmailSendResult sendOtpEmail(String toEmail, String otpCode);

    EmailSendResult sendPasswordResetEmail(String toEmail, String otpCode);

    EmailSendResult sendEmail(String toEmail, String subject, String htmlBody, String emailType);
}
