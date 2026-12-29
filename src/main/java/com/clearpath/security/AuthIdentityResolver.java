package com.clearpath.security;

import com.clearpath.model.Civilian;
import com.clearpath.service.CivilianLookupService;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Optional;

/**
 * Unified token resolver shared by HTTP JwtAuthenticationFilter and STOMP WebSocketConfig.
 * Supports both ClearPath HS256 JWTs and Supabase Auth JWTs (verified via JWKS / app_metadata).
 */
@Component
public class AuthIdentityResolver {

    private final JwtTokenProvider jwtTokenProvider;
    private final SupabaseAuthService supabaseAuthService;
    private final CustomUserDetailsService userDetailsService;
    private final CivilianLookupService civilianLookupService;

    public AuthIdentityResolver(
            JwtTokenProvider jwtTokenProvider,
            SupabaseAuthService supabaseAuthService,
            CustomUserDetailsService userDetailsService,
            CivilianLookupService civilianLookupService
    ) {
        this.jwtTokenProvider = jwtTokenProvider;
        this.supabaseAuthService = supabaseAuthService;
        this.userDetailsService = userDetailsService;
        this.civilianLookupService = civilianLookupService;
    }

    public Optional<UsernamePasswordAuthenticationToken> authenticateToken(String jwt) {
        if (!StringUtils.hasText(jwt)) {
            return Optional.empty();
        }

        // 1. Try ClearPath-issued JWT first (Officers, Ambulance Drivers + Fallback Civilian tokens)
        if (jwtTokenProvider.validateToken(jwt)) {
            String subject = jwtTokenProvider.getSubjectFromToken(jwt);
            String role = jwtTokenProvider.getRoleFromToken(jwt);
            String usernameKey;
            if ("ROLE_CIVILIAN".equals(role)) {
                usernameKey = CustomUserDetailsService.CIVILIAN_PREFIX + subject;
            } else if ("ROLE_AMBULANCE".equals(role) || "ROLE_DRIVER".equals(role)) {
                usernameKey = CustomUserDetailsService.DRIVER_PREFIX + subject;
            } else if ("ROLE_HOSPITAL".equals(role) || "HOSPITAL".equals(role)) {
                usernameKey = CustomUserDetailsService.HOSPITAL_PREFIX + subject;
            } else {
                usernameKey = subject;
            }
            UserDetails userDetails = userDetailsService.loadUserByUsername(usernameKey);
            return Optional.of(new UsernamePasswordAuthenticationToken(
                    userDetails, null, userDetails.getAuthorities()));
        }

        // 2. Try Supabase-issued JWT (JWKS asymmetric public key / /auth/v1/user)
        Optional<SupabaseAuthService.SupabaseUserClaims> supaClaimsOpt = supabaseAuthService.verifySupabaseJwt(jwt);
        if (supaClaimsOpt.isPresent()) {
            SupabaseAuthService.SupabaseUserClaims claims = supaClaimsOpt.get();
            if ("ROLE_OFFICER".equals(claims.appRole()) && claims.email() != null) {
                UserDetails officerDetails = userDetailsService.loadOfficerByEmailOrId(claims.email());
                if (officerDetails != null) {
                    return Optional.of(new UsernamePasswordAuthenticationToken(
                            officerDetails, null, officerDetails.getAuthorities()));
                }
            }

            Civilian civilian = civilianLookupService.syncFromSupabaseClaims(claims);
            UserDetails userDetails = userDetailsService.loadUserByUsername(
                    CustomUserDetailsService.CIVILIAN_PREFIX + civilian.getPrincipalKey());
            return Optional.of(new UsernamePasswordAuthenticationToken(
                    userDetails, null, userDetails.getAuthorities()));
        }

        return Optional.empty();
    }
}
