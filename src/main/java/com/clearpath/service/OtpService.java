package com.clearpath.service;

/**
 * Service interface for civilian phone number OTP generation and verification.
 * Enables pluggable SMS providers (e.g. Twilio, AWS SNS, MSG91) in production.
 */
public interface OtpService {

    /**
     * Generates and dispatches an OTP to the given phone number.
     * @param phoneNumber recipient mobile number
     * @return the generated or mock OTP code
     */
    String sendOtp(String phoneNumber);

    /**
     * Verifies the submitted OTP against the phone number.
     * @param phoneNumber recipient mobile number
     * @param submittedOtp OTP code entered by the user
     * @return true if valid and not expired, false otherwise
     */
    boolean verifyOtp(String phoneNumber, String submittedOtp);
}
