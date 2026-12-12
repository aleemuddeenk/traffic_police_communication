package com.clearpath.controller;

import com.clearpath.dto.CivilianProfileDto;
import com.clearpath.dto.SendOtpRequest;
import com.clearpath.dto.VerifyOtpRequest;
import com.clearpath.model.Civilian;
import com.clearpath.security.JwtTokenProvider;
import com.clearpath.security.SupabaseAuthService;
import com.clearpath.service.CivilianLookupService;
import com.clearpath.service.EmailService;
import com.clearpath.service.OtpService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@RestController
@RequestMapping("/api/auth/civilian")
public class CivilianAuthController {

    private final OtpService otpService;
    private final CivilianLookupService civilianLookupService;
    private final JwtTokenProvider jwtTokenProvider;
    private final SupabaseAuthService supabaseAuthService;
    private final EmailService emailService;

    public CivilianAuthController(
            OtpService otpService,
            CivilianLookupService civilianLookupService,
            JwtTokenProvider jwtTokenProvider,
            SupabaseAuthService supabaseAuthService,
            EmailService emailService
    ) {
        this.otpService = otpService;
        this.civilianLookupService = civilianLookupService;
        this.jwtTokenProvider = jwtTokenProvider;
        this.supabaseAuthService = supabaseAuthService;
        this.emailService = emailService;
    }

    /**
     * POST /api/auth/civilian/send-otp
     * Sends a 6-digit verification OTP via Resend email (when email provided and RESEND_API_KEY configured)
     * or falls back cleanly to demo/phone OTP mode.
     */
    @PostMapping("/send-otp")
    public ResponseEntity<?> sendOtp(@RequestBody SendOtpRequest request) {
        String email = request.email() != null ? request.email().trim().toLowerCase() : "";
        String phone = civilianLookupService.normalisePhone(request.phoneNumber());

        if (email.isBlank() && phone.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "MISSING_IDENTIFIER",
                    "message", "Email address or mobile number is required."
            ));
        }

        String targetIdentifier = !email.isBlank() ? email : phone;
        String otp = otpService.sendOtp(targetIdentifier);
        boolean sentViaResend = email.contains("@") && emailService.isConfigured();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("target", targetIdentifier);
        body.put("deliveryChannel", sentViaResend ? "RESEND_EMAIL" : "MOCK_DEMO");
        body.put("message", sentViaResend
                ? "Verification code sent via Resend to " + email + ". Check your inbox."
                : "OTP ready for " + targetIdentifier);

        // Expose demoOtp only when Resend live email delivery is not configured
        if (!sentViaResend) {
            body.put("demoOtp", otp);
        }

        return ResponseEntity.ok(body);
    }

    /**
     * POST /api/auth/civilian/verify-otp
     * Verifies OTP, provisions/syncs Civilian user in Supabase Auth (with app_metadata ROLE_CIVILIAN)
     * when SUPABASE_SERVICE_ROLE_KEY is configured, and returns JWT + profile.
     */
    @PostMapping("/verify-otp")
    public ResponseEntity<?> verifyOtp(@RequestBody VerifyOtpRequest request) {
        String email = request.email() != null ? request.email().trim().toLowerCase() : "";
        String phone = civilianLookupService.normalisePhone(request.phoneNumber());
        String targetIdentifier = !email.isBlank() ? email : phone;

        if (targetIdentifier.isBlank() || request.otp() == null || request.otp().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "MISSING_FIELDS",
                    "message", "Email/mobile number and OTP are required."
            ));
        }

        boolean valid = otpService.verifyOtp(targetIdentifier, request.otp());
        if (!valid) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                    "error", "INVALID_OTP",
                    "message", "OTP is invalid or has expired. Please request a new one."
            ));
        }

        // Attempt Supabase Auth user provisioning + session token generation
        Optional<SupabaseAuthService.SupabaseSessionResult> supaSession = !email.isBlank()
                ? supabaseAuthService.createOrSyncCivilianSession(email, phone, "Civilian")
                : Optional.empty();

        UUID supabaseUid = supaSession.map(SupabaseAuthService.SupabaseSessionResult::userId).orElse(null);

        Civilian civilian = civilianLookupService.findOrProvisionCivilian(
                targetIdentifier,
                email,
                phone,
                supabaseUid
        );

        String authProvider = supaSession.isPresent() ? "SUPABASE_AUTH" : "CLEARPATH_JWT";
        String token = supaSession
                .map(SupabaseAuthService.SupabaseSessionResult::accessToken)
                .orElseGet(() -> jwtTokenProvider.generateToken(civilian.getPrincipalKey(), "ROLE_CIVILIAN"));

        CivilianProfileDto profile = new CivilianProfileDto(
                civilian.getId(),
                civilian.getPhoneNumber(),
                civilian.getEmail(),
                civilian.getSupabaseUserId(),
                civilian.getDisplayName(),
                civilian.getRole()
        );

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("token", token);
        response.put("role", "CIVILIAN");
        response.put("authProvider", authProvider);
        response.put("profile", profile);
        supaSession.ifPresent(s -> {
            if (s.refreshToken() != null && !s.refreshToken().isBlank()) {
                response.put("refreshToken", s.refreshToken());
            }
        });

        return ResponseEntity.ok(response);
    }

    /**
     * POST /api/auth/civilian/refresh
     * Refreshes an expired Supabase Civilian access token using a refreshToken.
     */
    @PostMapping("/refresh")
    public ResponseEntity<?> refreshSession(@RequestBody Map<String, String> body) {
        String refreshToken = body != null ? body.get("refreshToken") : null;
        if (refreshToken == null || refreshToken.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "MISSING_REFRESH_TOKEN"));
        }
        Optional<SupabaseAuthService.SupabaseSessionResult> refreshed = supabaseAuthService.refreshCivilianSession(refreshToken);
        if (refreshed.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                    "error", "REFRESH_FAILED",
                    "message", "Session expired. Please sign in again."
            ));
        }
        SupabaseAuthService.SupabaseSessionResult s = refreshed.get();
        return ResponseEntity.ok(Map.of(
                "token", s.accessToken(),
                "refreshToken", s.refreshToken(),
                "role", "CIVILIAN"
        ));
    }
}
