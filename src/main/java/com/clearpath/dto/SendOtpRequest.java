package com.clearpath.dto;

public record SendOtpRequest(
        String email,
        String phoneNumber
) {}
