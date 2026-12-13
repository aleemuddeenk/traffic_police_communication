package com.clearpath.controller;

import com.clearpath.dto.CivilianProfileDto;
import com.clearpath.dto.SendOtpRequest;
import com.clearpath.dto.VerifyOtpRequest;
import com.clearpath.model.Civilian;
import com.clearpath.security.CustomUserDetailsService;
import com.clearpath.security.JwtTokenProvider;
import com.clearpath.security.SupabaseAuthService;
import com.clearpath.service.CivilianLookupService;
import com.clearpath.service.EmailService;
import com.clearpath.service.OtpService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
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
    private final PasswordEncoder passwordEncoder;
    private final boolean allowMockOtp;

    public CivilianAuthController(
            OtpService otpService,
            CivilianLookupService civilianLookupService,
            JwtTokenProvider jwtTokenProvider,
            SupabaseAuthService supabaseAuthService,
            EmailService emailService,
            PasswordEncoder passwordEncoder,
            @Value("${clearpath.otp.allow-mock-code:true}") boolean allowMockOtp
    ) {
        this.otpService = otpService;
        this.civilianLookupService = civilianLookupService;
        this.jwtTokenProvider = jwtTokenProvider;
        this.supabaseAuthService = supabaseAuthService;
        this.emailService = emailService;
        this.passwordEncoder = passwordEncoder;
        this.allowMockOtp = allowMockOtp;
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
        OtpService.OtpDispatchResult dispatch = otpService.sendOtpWithStatus(targetIdentifier, "LOGIN");
        return buildOtpResponse(targetIdentifier, dispatch, "Verification code");
    }

    /**
     * POST /api/auth/civilian/signup
     * Registers a new civilian account with email + password in the database after OTP verification,
     * syncs with Supabase Auth when configured, and logs the user in.
     */
    @PostMapping("/signup")
    public ResponseEntity<?> signUp(@RequestBody Map<String, String> body) {
        String fullName = body.getOrDefault("fullName", "").trim();
        String email = body.getOrDefault("email", "").trim().toLowerCase();
        String phone = civilianLookupService.normalisePhone(body.get("phoneNumber"));
        String password = body.getOrDefault("password", "");
        String otp = body.getOrDefault("otp", "").trim();

        if (!email.contains("@")) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "INVALID_EMAIL",
                    "message", "Please enter a valid email address."
            ));
        }
        if (password.length() < 6) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "WEAK_PASSWORD",
                    "message", "Password must be at least 6 characters."
            ));
        }
        if (otp.isBlank() || !otpService.verifyOtp(email, otp)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                    "error", "INVALID_OTP",
                    "message", "Verification code is invalid or expired."
            ));
        }

        Optional<Civilian> existingOpt = civilianLookupService.findByIdentifier(email);
        if (existingOpt.isPresent() && existingOpt.get().getPasswordHash() != null
                && !existingOpt.get().getPasswordHash().isBlank()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                    "error", "ACCOUNT_EXISTS",
                    "message", "An account with this email already exists. Please sign in or use Forgot Password."
            ));
        }

        String displayName = !fullName.isBlank() ? fullName : "Civilian";
        Optional<SupabaseAuthService.SupabaseSessionResult> supaSession =
                supabaseAuthService.createOrSyncCivilianSession(email, phone, displayName, password);
        UUID supabaseUid = supaSession.map(SupabaseAuthService.SupabaseSessionResult::userId).orElse(null);

        Civilian civilian = civilianLookupService.findOrProvisionCivilian(email, email, phone, supabaseUid);
        civilian.setDisplayName(displayName);
        civilian.setPasswordHash(passwordEncoder.encode(password));
        civilian = civilianLookupService.markLogin(civilian);

        return ResponseEntity.ok(buildAuthSuccessResponse(civilian, supaSession));
    }

    /**
     * POST /api/auth/civilian/login
     * Authenticates a registered civilian with email + password against the database.
     */
    @PostMapping("/login")
    public ResponseEntity<?> passwordLogin(@RequestBody Map<String, String> body) {
        String email = body.getOrDefault("email", "").trim().toLowerCase();
        String password = body.getOrDefault("password", "");

        if (email.isBlank() || password.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "MISSING_CREDENTIALS",
                    "message", "Email and password are required."
            ));
        }

        Optional<Civilian> civOpt = civilianLookupService.findByIdentifier(email);
        if (civOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                    "error", "INVALID_CREDENTIALS",
                    "message", "No civilian account found for this email. Please Sign Up first."
            ));
        }

        Civilian civilian = civOpt.get();
        if (civilian.getPasswordHash() == null || civilian.getPasswordHash().isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                    "error", "NO_PASSWORD_SET",
                    "message", "This email has no password set yet. Use Forgot Password or Sign Up."
            ));
        }

        if (!passwordEncoder.matches(password, civilian.getPasswordHash())) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                    "error", "INVALID_CREDENTIALS",
                    "message", "Incorrect email or password."
            ));
        }

        Optional<SupabaseAuthService.SupabaseSessionResult> supaSession = email.contains("@")
                ? supabaseAuthService.createOrSyncCivilianSession(
                        email, civilian.getPhoneNumber(), civilian.getDisplayName(), null)
                : Optional.empty();
        supaSession.ifPresent(s -> civilian.setSupabaseUserId(s.userId()));
        Civilian saved = civilianLookupService.markLogin(civilian);

        return ResponseEntity.ok(buildAuthSuccessResponse(saved, supaSession));
    }

    /**
     * POST /api/auth/civilian/forgot-password
     * Sends a 6-digit password reset code via Resend to a registered civilian email.
     */
    @PostMapping("/forgot-password")
    public ResponseEntity<?> forgotPassword(@RequestBody Map<String, String> body) {
        String email = body.getOrDefault("email", "").trim().toLowerCase();
        if (!email.contains("@")) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "INVALID_EMAIL",
                    "message", "Please enter your registered email address."
            ));
        }

        Optional<Civilian> civOpt = civilianLookupService.findByIdentifier(email);
        if (civOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                    "error", "ACCOUNT_NOT_FOUND",
                    "message", "No civilian account found with that email. Please Sign Up first."
            ));
        }

        OtpService.OtpDispatchResult dispatch = otpService.sendOtpWithStatus(email, "RESET");
        return buildOtpResponse(email, dispatch, "Password reset code");
    }

    /**
     * POST /api/auth/civilian/reset-password
     * Verifies reset OTP, updates BCrypt passwordHash in DB (+ Supabase Auth), and logs the user in.
     */
    @PostMapping("/reset-password")
    public ResponseEntity<?> resetPassword(@RequestBody Map<String, String> body) {
        String email = body.getOrDefault("email", "").trim().toLowerCase();
        String otp = body.getOrDefault("otp", "").trim();
        String newPassword = body.getOrDefault("newPassword", "");

        if (!email.contains("@") || otp.isBlank() || newPassword.length() < 6) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "INVALID_INPUT",
                    "message", "Valid email, 6-digit code, and new password (min 6 chars) are required."
            ));
        }

        if (!otpService.verifyOtp(email, otp)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                    "error", "INVALID_OTP",
                    "message", "Reset code is invalid or has expired."
            ));
        }

        Optional<Civilian> civOpt = civilianLookupService.findByIdentifier(email);
        if (civOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                    "error", "ACCOUNT_NOT_FOUND",
                    "message", "Civilian account not found."
            ));
        }

        Civilian civilian = civOpt.get();
        civilian.setPasswordHash(passwordEncoder.encode(newPassword));
        Optional<SupabaseAuthService.SupabaseSessionResult> supaSession =
                supabaseAuthService.createOrSyncCivilianSession(
                        email, civilian.getPhoneNumber(), civilian.getDisplayName(), newPassword);
        supaSession.ifPresent(s -> civilian.setSupabaseUserId(s.userId()));
        Civilian saved = civilianLookupService.markLogin(civilian);

        return ResponseEntity.ok(buildAuthSuccessResponse(saved, supaSession));
    }

    /**
     * GET /api/auth/civilian/me
     */
    @GetMapping("/me")
    public ResponseEntity<?> getCurrentCivilian(@AuthenticationPrincipal UserDetails userDetails) {
        if (userDetails == null || !userDetails.getUsername().startsWith(CustomUserDetailsService.CIVILIAN_PREFIX)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return civilianLookupService.findByIdentifier(userDetails.getUsername())
                .map(c -> ResponseEntity.ok(new CivilianProfileDto(
                        c.getId(), c.getPhoneNumber(), c.getEmail(),
                        c.getSupabaseUserId(), c.getDisplayName(), c.getRole())))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND).build());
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
        civilian = civilianLookupService.markLogin(civilian);

        return ResponseEntity.ok(buildAuthSuccessResponse(civilian, supaSession));
    }

    private ResponseEntity<Map<String, Object>> buildOtpResponse(
            String targetIdentifier,
            OtpService.OtpDispatchResult dispatch,
            String label
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("target", targetIdentifier);
        boolean sent = dispatch.emailSent();
        body.put("deliveryChannel", sent
                ? ("RESEND".equals(dispatch.provider()) ? "RESEND_EMAIL" : "EMAIL")
                : "MOCK_DEMO");
        if (sent) {
            String via = "RESEND".equals(dispatch.provider()) ? " via Resend" : " via email";
            body.put("message", label + " sent" + via + " to " + targetIdentifier + ". Check your inbox.");
            return ResponseEntity.ok(body);
        }

        if (!allowMockOtp) {
            String errMsg = dispatch.error() != null && !dispatch.error().isBlank()
                    ? "Could not send email via Resend: " + dispatch.error()
                    : "Email delivery is required because mock OTP is disabled.";
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of(
                    "error", "EMAIL_DELIVERY_FAILED",
                    "message", errMsg
            ));
        }

        body.put("message", dispatch.error() != null && !dispatch.error().isBlank()
                ? label + " fallback ready (Resend notice: " + dispatch.error() + ")"
                : label + " ready for " + targetIdentifier);
        body.put("demoOtp", dispatch.otp());
        if (dispatch.error() != null) {
            body.put("deliveryWarning", dispatch.error());
        }
        return ResponseEntity.ok(body);
    }

    private Map<String, Object> buildAuthSuccessResponse(
            Civilian civilian,
            Optional<SupabaseAuthService.SupabaseSessionResult> supaSession
    ) {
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
        return response;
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
