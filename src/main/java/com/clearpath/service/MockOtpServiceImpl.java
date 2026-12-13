package com.clearpath.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * OTP service supporting both Email OTP (dispatched via Resend) and Phone OTP.
 * Uses a real random 6-digit OTP when Resend is active for email verification,
 * while retaining optional test-code compatibility via clearpath.otp.allow-mock-code.
 */
@Service
public class MockOtpServiceImpl implements OtpService {

    private static final Logger log = LoggerFactory.getLogger(MockOtpServiceImpl.class);
    public static final String FIXED_MOCK_OTP = "123456";
    private static final long OTP_TTL_SECONDS = 300; // 5 minutes
    private static final int MAX_ATTEMPTS = 5;
    private static final SecureRandom RANDOM = new SecureRandom();

    private record OtpEntry(String otp, Instant expiresAt, int attempts) {}

    private final Map<String, OtpEntry> store = new ConcurrentHashMap<>();
    private final EmailService emailService;
    private final boolean allowMockCode;

    public MockOtpServiceImpl(
            EmailService emailService,
            @Value("${clearpath.otp.allow-mock-code:true}") boolean allowMockCode
    ) {
        this.emailService = emailService;
        this.allowMockCode = allowMockCode;
    }

    @Override
    public String sendOtp(String identifier) {
        return sendOtpWithStatus(identifier, "LOGIN").otp();
    }

    @Override
    public OtpDispatchResult sendOtpWithStatus(String identifier, String purpose) {
        String normalised = normalise(identifier);
        boolean isEmail = normalised.contains("@");

        // Use cryptographic random OTP when dispatching real email via Resend;
        // otherwise keep deterministic test code for instant local/demo verification.
        String otp = (isEmail && (emailService.isConfigured() || !allowMockCode))
                ? String.format("%06d", RANDOM.nextInt(1_000_000))
                : FIXED_MOCK_OTP;

        OtpEntry entry = new OtpEntry(otp, Instant.now().plusSeconds(OTP_TTL_SECONDS), 0);
        store.put(normalised, entry);

        if (isEmail) {
            EmailService.EmailSendResult result = "RESET".equalsIgnoreCase(purpose)
                    ? emailService.sendPasswordResetEmail(normalised, otp)
                    : emailService.sendOtpEmail(normalised, otp);
            log.info("[OTP-EMAIL] Target {} (purpose={}) dispatched via {} (sent={})",
                    normalised, purpose, result.provider(), result.sent());
            return new OtpDispatchResult(otp, result.sent(), result.provider(), result.error());
        } else {
            log.info("[SMS-GATEWAY-MOCK] Dispatching OTP to {}: Code is {}", normalised, otp);
            return new OtpDispatchResult(otp, false, "MOCK_DEMO", null);
        }
    }

    @Override
    public boolean verifyOtp(String identifier, String submittedOtp) {
        if (submittedOtp == null || submittedOtp.isBlank()) {
            return false;
        }

        String trimmed = submittedOtp.trim();
        String normalised = normalise(identifier);
        OtpEntry entry = store.get(normalised);

        if (entry != null) {
            if (Instant.now().isAfter(entry.expiresAt())) {
                store.remove(normalised);
                log.warn("OTP expired for identifier: {}", normalised);
                return false;
            }
            if (entry.attempts() >= MAX_ATTEMPTS) {
                store.remove(normalised);
                log.warn("Max OTP attempts exceeded for identifier: {}", normalised);
                return false;
            }
            if (entry.otp().equals(trimmed)) {
                store.remove(normalised);
                log.info("OTP verified successfully for identifier: {}", normalised);
                return true;
            }
            if (!allowMockCode) {
                store.put(normalised, new OtpEntry(entry.otp(), entry.expiresAt(), entry.attempts() + 1));
                log.warn("Incorrect OTP for identifier: {} (attempt {}/{})", normalised, entry.attempts() + 1, MAX_ATTEMPTS);
                return false;
            }
        }

        if (allowMockCode && FIXED_MOCK_OTP.equals(trimmed)) {
            log.info("OTP verified via fallback demo code for identifier: {}", normalised);
            store.remove(normalised);
            return true;
        }

        if (entry != null) {
            store.put(normalised, new OtpEntry(entry.otp(), entry.expiresAt(), entry.attempts() + 1));
        }
        return false;
    }

    @Scheduled(fixedDelay = 600_000)
    public void purgeExpired() {
        Instant now = Instant.now();
        store.entrySet().removeIf(e -> now.isAfter(e.getValue().expiresAt()));
    }

    private String normalise(String identifier) {
        if (identifier == null) return "";
        String trimmed = identifier.trim();
        if (trimmed.contains("@")) {
            return trimmed.toLowerCase();
        }
        String digits = trimmed.replaceAll("[^+\\d]", "");
        return !digits.isBlank() ? digits : trimmed.toLowerCase();
    }
}
