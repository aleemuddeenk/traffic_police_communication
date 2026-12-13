package com.clearpath.service;

/**
 * Service interface for civilian phone number OTP generation and verification.
 * Enables pluggable SMS providers (e.g. Twilio, AWS SNS, MSG91) in production.
 */
public interface OtpService {

    record OtpDispatchResult(String otp, boolean emailSent, String provider, String error) {}

    /**
     * Generates and dispatches an OTP to the given identifier.
     * @param identifier recipient email or mobile number
     * @return the generated or mock OTP code
     */
    String sendOtp(String identifier);

    /**
     * Generates and dispatches an OTP for a specific purpose ("SIGNUP", "LOGIN", or "RESET"),
     * returning full delivery status.
     */
    OtpDispatchResult sendOtpWithStatus(String identifier, String purpose);

    /**
     * Verifies the submitted OTP against the identifier.
     */
    boolean verifyOtp(String identifier, String submittedOtp);
}
