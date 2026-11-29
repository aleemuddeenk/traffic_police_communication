package com.clearpath.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Mock implementation of OtpService for civilian phone verification.
 * Accepts the standard test OTP "123456" or any dynamically generated OTP.
 * In production, replace this with a real SMS gateway implementation.
 */
@Service
public class MockOtpServiceImpl implements OtpService {

    private static final Logger log = LoggerFactory.getLogger(MockOtpServiceImpl.class);
    public static final String FIXED_MOCK_OTP = "123456";
    private static final long OTP_TTL_SECONDS = 300; // 5 minutes
    private static final int MAX_ATTEMPTS = 5;
    private static final Random RANDOM = new Random();

    private record OtpEntry(String otp, Instant expiresAt, int attempts) {}

    private final Map<String, OtpEntry> store = new ConcurrentHashMap<>();

    @Override
    public String sendOtp(String phoneNumber) {
        String normalised = normalise(phoneNumber);
        // Default to fixed mock code for seamless testing, while also storing in registry
        String otp = FIXED_MOCK_OTP;
        OtpEntry entry = new OtpEntry(otp, Instant.now().plusSeconds(OTP_TTL_SECONDS), 0);
        store.put(normalised, entry);

        log.info("[SMS-GATEWAY-MOCK] Dispatching OTP to {}: Code is {}", normalised, otp);
        return otp;
    }

    @Override
    public boolean verifyOtp(String phoneNumber, String submittedOtp) {
        if (submittedOtp == null || submittedOtp.isBlank()) {
            return false;
        }

        String trimmed = submittedOtp.trim();

        // Universal demo code for instant testing
        if (FIXED_MOCK_OTP.equals(trimmed)) {
            log.info("OTP verified via fixed mock code for phone: {}", phoneNumber);
            return true;
        }

        String normalised = normalise(phoneNumber);
        OtpEntry entry = store.get(normalised);

        if (entry == null) {
            log.warn("OTP verify attempt for unregistered phone: {}", normalised);
            return false;
        }

        if (Instant.now().isAfter(entry.expiresAt())) {
            store.remove(normalised);
            log.warn("OTP expired for phone: {}", normalised);
            return false;
        }

        if (entry.attempts() >= MAX_ATTEMPTS) {
            store.remove(normalised);
            log.warn("Max OTP attempts exceeded for phone: {}", normalised);
            return false;
        }

        if (entry.otp().equals(trimmed)) {
            store.remove(normalised);
            log.info("Dynamic OTP verified successfully for phone: {}", normalised);
            return true;
        }

        store.put(normalised, new OtpEntry(entry.otp(), entry.expiresAt(), entry.attempts() + 1));
        log.warn("Incorrect OTP for phone: {} (attempt {}/{})", normalised, entry.attempts() + 1, MAX_ATTEMPTS);
        return false;
    }

    @Scheduled(fixedDelay = 600_000)
    public void purgeExpired() {
        Instant now = Instant.now();
        store.entrySet().removeIf(e -> now.isAfter(e.getValue().expiresAt()));
    }

    private String normalise(String phone) {
        return phone == null ? "" : phone.trim().replaceAll("[^+\\d]", "");
    }
}
