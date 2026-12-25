package com.clearpath.controller;

import com.clearpath.dto.CivilianProfileDto;
import com.clearpath.dto.LoginRequest;
import com.clearpath.dto.LoginResponse;
import com.clearpath.dto.OfficerProfileDto;
import com.clearpath.model.Civilian;
import com.clearpath.model.Officer;
import com.clearpath.repository.OfficerRepository;
import com.clearpath.security.JwtTokenProvider;
import com.clearpath.security.PoliceVerificationService;
import com.clearpath.security.SupabaseAuthService;
import com.clearpath.service.CivilianLookupService;
import com.clearpath.service.DutyService;
import com.clearpath.service.EmailService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

@RestController
@RequestMapping("/api")
public class AuthController {

    private final PoliceVerificationService policeVerificationService;
    private final OfficerRepository officerRepository;
    private final JwtTokenProvider jwtTokenProvider;
    private final DutyService dutyService;
    private final SupabaseAuthService supabaseAuthService;
    private final CivilianLookupService civilianLookupService;
    private final EmailService emailService;
    private final boolean allowMockOtp;

    public AuthController(
            PoliceVerificationService policeVerificationService,
            OfficerRepository officerRepository,
            JwtTokenProvider jwtTokenProvider,
            DutyService dutyService,
            SupabaseAuthService supabaseAuthService,
            CivilianLookupService civilianLookupService,
            EmailService emailService,
            @Value("${clearpath.otp.allow-mock-code:true}") boolean allowMockOtp
    ) {
        this.policeVerificationService = policeVerificationService;
        this.officerRepository = officerRepository;
        this.jwtTokenProvider = jwtTokenProvider;
        this.dutyService = dutyService;
        this.supabaseAuthService = supabaseAuthService;
        this.civilianLookupService = civilianLookupService;
        this.emailService = emailService;
        this.allowMockOtp = allowMockOtp;
    }

    /**
     * Lightweight public health check for Cloudflare Keep-Warm Cron & Render monitors.
     */
    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> health() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "UP");
        body.put("service", "clearpath");
        body.put("timestamp", java.time.Instant.now().toString());
        return ResponseEntity.ok(body);
    }

    /**
     * Public client configuration endpoint (publishable keys only, never secret keys).
     */
    @GetMapping("/auth/config")
    public ResponseEntity<Map<String, Object>> getAuthConfig() {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("supabaseUrl", supabaseAuthService.getSupabaseUrl());
        config.put("supabasePublishableKey", supabaseAuthService.getPublishableKey());
        config.put("supabaseEnabled", supabaseAuthService.isPublicConfigured());
        config.put("supabaseAuthManaged", supabaseAuthService.isAdminConfigured());
        config.put("resendConfigured", emailService.isConfigured());
        config.put("allowMockOtp", allowMockOtp);
        config.put("emailOtpRequired", !allowMockOtp);
        return ResponseEntity.ok(config);
    }

    /**
     * Exchanges a client-verified Supabase Auth session JWT for a synchronized ClearPath profile.
     * Authorization role is strictly read from Supabase app_metadata (never user_metadata).
     */
    @PostMapping("/auth/supabase/session")
    public ResponseEntity<?> exchangeSupabaseSession(@RequestBody Map<String, String> body) {
        String accessToken = body != null ? body.get("accessToken") : null;
        Optional<SupabaseAuthService.SupabaseUserClaims> claimsOpt = supabaseAuthService.verifySupabaseJwt(accessToken);
        if (claimsOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                    "error", "INVALID_SUPABASE_TOKEN",
                    "message", "Supabase session could not be verified."
            ));
        }

        SupabaseAuthService.SupabaseUserClaims claims = claimsOpt.get();
        Civilian civilian = civilianLookupService.syncFromSupabaseClaims(claims);

        CivilianProfileDto profile = new CivilianProfileDto(
                civilian.getId(),
                civilian.getPhoneNumber(),
                civilian.getEmail(),
                civilian.getSupabaseUserId(),
                civilian.getDisplayName(),
                "ROLE_CIVILIAN"
        );

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("token", accessToken);
        response.put("role", "CIVILIAN");
        response.put("authProvider", "SUPABASE_AUTH");
        response.put("profile", profile);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/auth/login")
    public ResponseEntity<?> login(@Valid @RequestBody LoginRequest request) {
        Optional<PoliceVerificationService.VerifiedProfile> verifiedOpt =
                policeVerificationService.verifyAndFetchRecord(request.officerId(), request.password());

        if (verifiedOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of(
                            "error", "Authentication Failed",
                            "message", "Invalid Officer ID or Password. Only verified police officers are authorized."
                    ));
        }

        PoliceVerificationService.VerifiedProfile profile = verifiedOpt.get();
        Officer officer = officerRepository.findByOfficerId(profile.officerId())
                .orElseThrow(() -> new IllegalStateException("Officer record synchronization error"));

        String token = jwtTokenProvider.generateToken(officer.getOfficerId());
        boolean onDuty = dutyService.isOnDuty(officer);

        OfficerProfileDto profileDto = new OfficerProfileDto(
                officer.getId(),
                officer.getOfficerId(),
                officer.getName(),
                officer.getRank(),
                officer.getBadgeNumber(),
                officer.getStation(),
                officer.getDistrict(),
                officer.getPhone(),
                officer.getPhotoUrl(),
                onDuty
        );

        return ResponseEntity.ok(new LoginResponse(token, profileDto));
    }

    @GetMapping("/me")
    public ResponseEntity<?> getMe(@AuthenticationPrincipal UserDetails userDetails) {
        if (userDetails == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        Officer officer = officerRepository.findByOfficerId(userDetails.getUsername())
                .orElseThrow(() -> new IllegalArgumentException("Officer not found: " + userDetails.getUsername()));

        boolean onDuty = dutyService.isOnDuty(officer);

        OfficerProfileDto profileDto = new OfficerProfileDto(
                officer.getId(),
                officer.getOfficerId(),
                officer.getName(),
                officer.getRank(),
                officer.getBadgeNumber(),
                officer.getStation(),
                officer.getDistrict(),
                officer.getPhone(),
                officer.getPhotoUrl(),
                onDuty
        );

        return ResponseEntity.ok(profileDto);
    }
}
