package com.clearpath.model;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "email_notification_logs", indexes = {
    @Index(name = "idx_email_logs_recipient", columnList = "recipient_email"),
    @Index(name = "idx_email_logs_created", columnList = "created_at")
})
public class EmailNotificationLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "recipient_email", nullable = false, length = 255)
    private String recipientEmail;

    @Column(name = "email_type", nullable = false, length = 50)
    private String emailType;

    @Column(name = "provider", nullable = false, length = 30)
    private String provider = "RESEND";

    @Column(name = "status", nullable = false, length = 30)
    private String status;

    @Column(name = "external_message_id", length = 120)
    private String externalMessageId;

    @Column(name = "error_message", length = 500)
    private String errorMessage;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    public EmailNotificationLog() {}

    public EmailNotificationLog(String recipientEmail, String emailType, String provider, String status,
                                String externalMessageId, String errorMessage) {
        this.recipientEmail = recipientEmail;
        this.emailType = emailType;
        this.provider = provider;
        this.status = status;
        this.externalMessageId = externalMessageId;
        this.errorMessage = errorMessage;
        this.createdAt = Instant.now();
    }

    public Long getId() { return id; }
    public String getRecipientEmail() { return recipientEmail; }
    public String getEmailType() { return emailType; }
    public String getProvider() { return provider; }
    public String getStatus() { return status; }
    public String getExternalMessageId() { return externalMessageId; }
    public String getErrorMessage() { return errorMessage; }
    public Instant getCreatedAt() { return createdAt; }
}
