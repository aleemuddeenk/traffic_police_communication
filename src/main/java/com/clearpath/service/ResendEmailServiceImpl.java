package com.clearpath.service;

import com.clearpath.model.EmailNotificationLog;
import com.clearpath.repository.EmailNotificationLogRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Multi-provider transactional email service supporting:
 * 1) Free Google Apps Script Gmail Webhook over HTTPS (no custom domain or paid plan needed)
 * 2) Resend (https://api.resend.com) REST API
 * 3) Graceful mock audit mode when neither provider is configured.
 */
@Service
public class ResendEmailServiceImpl implements EmailService {

    private static final Logger log = LoggerFactory.getLogger(ResendEmailServiceImpl.class);
    private static final String RESEND_API_URL = "https://api.resend.com/emails";

    private final String apiKey;
    private final String fromEmail;
    private final String webhookUrl;
    private final String webhookSecret;
    private final EmailNotificationLogRepository logRepository;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public ResendEmailServiceImpl(
            String apiKey,
            String fromEmail,
            EmailNotificationLogRepository logRepository,
            ObjectMapper objectMapper
    ) {
        this(apiKey, fromEmail, "", "", logRepository, objectMapper);
    }

    @Autowired
    public ResendEmailServiceImpl(
            @Value("${clearpath.resend.api-key:}") String apiKey,
            @Value("${clearpath.resend.from-email:ClearPath Alerts <onboarding@resend.dev>}") String fromEmail,
            @Value("${clearpath.email.webhook-url:}") String webhookUrl,
            @Value("${clearpath.email.webhook-secret:}") String webhookSecret,
            EmailNotificationLogRepository logRepository,
            ObjectMapper objectMapper
    ) {
        this.apiKey = apiKey != null ? apiKey.trim() : "";
        this.fromEmail = fromEmail != null && !fromEmail.isBlank()
                ? fromEmail.trim()
                : "ClearPath Alerts <onboarding@resend.dev>";
        this.webhookUrl = webhookUrl != null ? webhookUrl.trim() : "";
        this.webhookSecret = webhookSecret != null ? webhookSecret.trim() : "";
        this.logRepository = logRepository;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(12))
                .build();
    }

    @Override
    public boolean isConfigured() {
        return !webhookUrl.isBlank() || !apiKey.isBlank();
    }

    @Override
    public EmailSendResult sendOtpEmail(String toEmail, String otpCode) {
        String subject = "Your ClearPath Verification Code: " + otpCode;
        String html = buildOtpHtml(otpCode);
        return sendEmail(toEmail, subject, html, "OTP_VERIFICATION");
    }

    @Override
    public EmailSendResult sendPasswordResetEmail(String toEmail, String otpCode) {
        String subject = "Reset Your ClearPath Password — Code: " + otpCode;
        String html = buildResetHtml(otpCode);
        return sendEmail(toEmail, subject, html, "PASSWORD_RESET");
    }

    @Override
    public EmailSendResult sendEmail(String toEmail, String subject, String htmlBody, String emailType) {
        if (toEmail == null || toEmail.isBlank()) {
            return new EmailSendResult(false, "EMAIL", null, "Recipient email is empty");
        }

        String normalizedEmail = toEmail.trim().toLowerCase();

        if (!isConfigured()) {
            log.info("[EMAIL-MOCK] No email provider configured. Email '{}' to {} skipped (Type: {})",
                    subject, normalizedEmail, emailType);
            saveLog(normalizedEmail, emailType, "MOCK_DEMO", "MOCKED", null, "No email provider configured");
            return new EmailSendResult(false, "MOCK_DEMO", null, "No email provider configured");
        }

        // 1. Prefer free Google Apps Script Gmail Webhook if configured (works over HTTPS port 443 with no domain)
        EmailSendResult webhookResult = null;
        if (!webhookUrl.isBlank()) {
            webhookResult = sendViaWebhook(normalizedEmail, subject, htmlBody, emailType);
            if (webhookResult.sent() || apiKey.isBlank()) {
                return webhookResult;
            }
            log.warn("[EMAIL] Gmail webhook failed ({}); trying Resend fallback...", webhookResult.error());
        }

        // 2. Resend REST API
        return sendViaResend(normalizedEmail, subject, htmlBody, emailType);
    }

    private EmailSendResult sendViaWebhook(String normalizedEmail, String subject, String htmlBody, String emailType) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            if (!webhookSecret.isBlank()) {
                payload.put("secret", webhookSecret);
            }
            payload.put("to", normalizedEmail);
            payload.put("email", normalizedEmail);
            payload.put("subject", subject);
            payload.put("htmlBody", htmlBody);
            payload.put("message", htmlBody.replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim());
            payload.put("type", emailType);

            String payloadJson = objectMapper.writeValueAsString(payload);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(webhookUrl))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payloadJson))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            String respBody = response.body() != null ? response.body() : "";

            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                try {
                    JsonNode root = objectMapper.readTree(respBody);
                    if ("error".equalsIgnoreCase(root.path("status").asText(""))) {
                        String errMsg = root.path("message").asText("Webhook returned error");
                        log.error("[GMAIL-WEBHOOK] Rejected for {}: {}", normalizedEmail, errMsg);
                        saveLog(normalizedEmail, emailType, "GMAIL_WEBHOOK", "FAILED", null, errMsg);
                        return new EmailSendResult(false, "GMAIL_WEBHOOK", null, errMsg);
                    }
                    String msgId = root.path("messageId").asText("apps-script");
                    log.info("[GMAIL-WEBHOOK] Email sent to {} (type={})", normalizedEmail, emailType);
                    saveLog(normalizedEmail, emailType, "GMAIL_WEBHOOK", "SENT", msgId, null);
                    return new EmailSendResult(true, "GMAIL_WEBHOOK", msgId, null);
                } catch (Exception jsonIgnored) {
                    // Apps Script may occasionally return non-JSON 200 OK
                    if (respBody.toLowerCase().contains("error") && !respBody.toLowerCase().contains("success")) {
                        String errMsg = truncate(respBody, 250);
                        saveLog(normalizedEmail, emailType, "GMAIL_WEBHOOK", "FAILED", null, errMsg);
                        return new EmailSendResult(false, "GMAIL_WEBHOOK", null, errMsg);
                    }
                    log.info("[GMAIL-WEBHOOK] Email sent to {} (type={})", normalizedEmail, emailType);
                    saveLog(normalizedEmail, emailType, "GMAIL_WEBHOOK", "SENT", "apps-script", null);
                    return new EmailSendResult(true, "GMAIL_WEBHOOK", "apps-script", null);
                }
            }

            String errMsg = "HTTP " + response.statusCode() + ": " + truncate(respBody, 300);
            log.error("[GMAIL-WEBHOOK] Failed for {}: {}", normalizedEmail, errMsg);
            saveLog(normalizedEmail, emailType, "GMAIL_WEBHOOK", "FAILED", null, errMsg);
            return new EmailSendResult(false, "GMAIL_WEBHOOK", null, errMsg);
        } catch (Exception ex) {
            String errMsg = truncate(ex.getMessage(), 300);
            log.error("[GMAIL-WEBHOOK] Exception for {}: {}", normalizedEmail, errMsg);
            saveLog(normalizedEmail, emailType, "GMAIL_WEBHOOK", "FAILED", null, errMsg);
            return new EmailSendResult(false, "GMAIL_WEBHOOK", null, errMsg);
        }
    }

    private EmailSendResult sendViaResend(String normalizedEmail, String subject, String htmlBody, String emailType) {
        try {
            String payloadJson = objectMapper.writeValueAsString(Map.of(
                    "from", fromEmail,
                    "to", List.of(normalizedEmail),
                    "subject", subject,
                    "html", htmlBody
            ));

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(RESEND_API_URL))
                    .timeout(Duration.ofSeconds(12))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payloadJson))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                JsonNode root = objectMapper.readTree(response.body());
                String messageId = root.has("id") ? root.get("id").asText() : null;
                log.info("[RESEND] Email sent to {} (type={}, id={})", normalizedEmail, emailType, messageId);
                saveLog(normalizedEmail, emailType, "RESEND", "SENT", messageId, null);
                return new EmailSendResult(true, "RESEND", messageId, null);
            } else {
                String errMsg = "HTTP " + response.statusCode() + ": " + truncate(response.body(), 350);
                log.error("[RESEND] Failed to send email to {}: {}", normalizedEmail, errMsg);
                saveLog(normalizedEmail, emailType, "RESEND", "FAILED", null, errMsg);
                return new EmailSendResult(false, "RESEND", null, errMsg);
            }
        } catch (Exception ex) {
            String errMsg = truncate(ex.getMessage(), 350);
            log.error("[RESEND] Exception sending email to {}: {}", normalizedEmail, errMsg);
            saveLog(normalizedEmail, emailType, "RESEND", "FAILED", null, errMsg);
            return new EmailSendResult(false, "RESEND", null, errMsg);
        }
    }

    private void saveLog(String recipient, String type, String provider, String status, String messageId, String error) {
        try {
            logRepository.save(new EmailNotificationLog(recipient, type, provider, status, messageId, error));
        } catch (Exception e) {
            log.debug("Could not persist EmailNotificationLog: {}", e.getMessage());
        }
    }

    private String buildOtpHtml(String otpCode) {
        return """
            <div style="font-family:'Public Sans',Arial,sans-serif;max-width:480px;margin:0 auto;background:#F8F9FF;padding:24px;border-radius:10px;border:1px solid #C3C6D6;">
              <div style="background:#0D1B2A;color:#FFFFFF;padding:16px 20px;border-radius:8px 8px 0 0;">
                <div style="font-size:18px;font-weight:800;letter-spacing:-0.01em;">ClearPath V2V</div>
                <div style="font-size:12px;color:#CBD5E1;margin-top:2px;">Ambulance Alert System — Identity Verification</div>
              </div>
              <div style="background:#FFFFFF;padding:24px 20px;border-radius:0 0 8px 8px;border:1px solid #E2E8F0;border-top:none;">
                <p style="margin:0 0 12px;color:#0F1C2C;font-size:15px;font-weight:600;">Your 6-digit verification code:</p>
                <div style="background:#EEF4FF;border:1px solid #DAE2FF;border-radius:6px;padding:14px;text-align:center;margin-bottom:16px;">
                  <span style="font-size:32px;font-weight:800;letter-spacing:8px;color:#1354C4;font-variant-numeric:tabular-nums;">%s</span>
                </div>
                <p style="margin:0 0 8px;color:#434653;font-size:13px;line-height:1.5;">
                  Enter this code on the ClearPath Civilian Login screen to start receiving real-time ambulance approach alerts. This code expires in <strong>5 minutes</strong>.
                </p>
                <p style="margin:16px 0 0;color:#737785;font-size:12px;">
                  If you did not request this code, you can safely ignore this email.
                </p>
              </div>
            </div>
            """.formatted(otpCode);
    }

    private String buildResetHtml(String otpCode) {
        return """
            <div style="font-family:'Public Sans',Arial,sans-serif;max-width:480px;margin:0 auto;background:#F8F9FF;padding:24px;border-radius:10px;border:1px solid #C3C6D6;">
              <div style="background:#0D1B2A;color:#FFFFFF;padding:16px 20px;border-radius:8px 8px 0 0;">
                <div style="font-size:18px;font-weight:800;letter-spacing:-0.01em;">ClearPath V2V</div>
                <div style="font-size:12px;color:#CBD5E1;margin-top:2px;">Password Reset Verification</div>
              </div>
              <div style="background:#FFFFFF;padding:24px 20px;border-radius:0 0 8px 8px;border:1px solid #E2E8F0;border-top:none;">
                <p style="margin:0 0 12px;color:#0F1C2C;font-size:15px;font-weight:600;">Your password reset code:</p>
                <div style="background:#FFF0F0;border:1px solid #FECACA;border-radius:6px;padding:14px;text-align:center;margin-bottom:16px;">
                  <span style="font-size:32px;font-weight:800;letter-spacing:8px;color:#B81217;font-variant-numeric:tabular-nums;">%s</span>
                </div>
                <p style="margin:0 0 8px;color:#434653;font-size:13px;line-height:1.5;">
                  Enter this 6-digit code along with your new password on ClearPath. This code expires in <strong>5 minutes</strong>.
                </p>
                <p style="margin:16px 0 0;color:#737785;font-size:12px;">
                  If you did not request a password reset, you can safely ignore this email.
                </p>
              </div>
            </div>
            """.formatted(otpCode);
    }

    private String truncate(String s, int maxLen) {
        if (s == null) return null;
        return s.length() <= maxLen ? s : s.substring(0, maxLen);
    }
}
