package com.clearpath.dto;

public record VerifyOtpRequest(
        String email,
        String phoneNumber,
        String otp
) {}
