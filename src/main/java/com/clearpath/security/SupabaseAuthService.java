package com.clearpath.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.*;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Integrates with Supabase Auth:
 * 1) Verifies Supabase-issued JWTs via JWKS asymmetric public keys (/.well-known/jwks.json),
 *    legacy HS256 secret (if provided), or /auth/v1/user fallback.
 * 2) Provisions/synchronizes verified Civilian users into Supabase Auth (storing authorization role
 *    strictly in app_metadata, never user_metadata) and issues genuine Supabase access tokens.
 */
@Service
public class SupabaseAuthService {

    private static final Logger log = LoggerFactory.getLogger(SupabaseAuthService.class);
    private static final Duration JWKS_CACHE_TTL = Duration.ofMinutes(10);

    public record SupabaseUserClaims(
            UUID userId,
            String email,
            String phone,
            String appRole
    ) {}

    public record SupabaseSessionResult(
            UUID userId,
            String accessToken,
            String refreshToken,
            String email
    ) {}

    private final String supabaseUrl;
    private final String publishableKey;
    private final String serviceRoleKey;
    private final SecretKey legacyJwtSecretKey;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    private final Map<String, PublicKey> jwksCache = new ConcurrentHashMap<>();
    private volatile Instant jwksLastFetched = Instant.EPOCH;

    public SupabaseAuthService(
            @Value("${clearpath.supabase.url:}") String supabaseUrl,
            @Value("${clearpath.supabase.publishable-key:}") String publishableKey,
            @Value("${clearpath.supabase.service-role-key:}") String serviceRoleKey,
            @Value("${clearpath.supabase.jwt-secret:}") String jwtSecret,
            ObjectMapper objectMapper
    ) {
        this.supabaseUrl = trimTrailingSlash(supabaseUrl);
        this.publishableKey = publishableKey != null ? publishableKey.trim() : "";
        this.serviceRoleKey = serviceRoleKey != null ? serviceRoleKey.trim() : "";
        this.legacyJwtSecretKey = (jwtSecret != null && jwtSecret.trim().length() >= 32)
                ? Keys.hmacShaKeyFor(jwtSecret.trim().getBytes(StandardCharsets.UTF_8))
                : null;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    public String getSupabaseUrl() {
        return supabaseUrl;
    }

    public String getPublishableKey() {
        return publishableKey;
    }

    public boolean isPublicConfigured() {
        return !supabaseUrl.isBlank() && !publishableKey.isBlank();
    }

    public boolean isAdminConfigured() {
        return isPublicConfigured() && !serviceRoleKey.isBlank();
    }

    /**
     * Verifies a Supabase-issued JWT and extracts identity + authoritative app_metadata role.
     * Never uses user_metadata for authorization.
     */
    public Optional<SupabaseUserClaims> verifySupabaseJwt(String token) {
        if (token == null || token.isBlank() || !isPublicConfigured()) {
            return Optional.empty();
        }

        try {
            String[] parts = token.split("\\.");
            if (parts.length != 3) {
                return Optional.empty();
            }

            JsonNode header = objectMapper.readTree(Base64.getUrlDecoder().decode(parts[0]));
            String alg = header.path("alg").asText("");
            String kid = header.path("kid").asText("");

            Claims claims = null;

            if (!alg.isBlank() && !"HS256".equalsIgnoreCase(alg)) {
                PublicKey pubKey = resolveJwksKey(kid);
                if (pubKey != null) {
                    claims = Jwts.parser()
                            .verifyWith(pubKey)
                            .build()
                            .parseSignedClaims(token)
                            .getPayload();
                }
            } else if ("HS256".equalsIgnoreCase(alg) && legacyJwtSecretKey != null) {
                claims = Jwts.parser()
                        .verifyWith(legacyJwtSecretKey)
                        .build()
                        .parseSignedClaims(token)
                        .getPayload();
            }

            if (claims != null) {
                String iss = claims.getIssuer();
                if (iss == null || !iss.startsWith(supabaseUrl + "/auth/v1")) {
                    return Optional.empty();
                }
                return Optional.of(extractClaims(claims));
            }

            // Fallback: validate directly against Supabase Auth /auth/v1/user
            return verifyViaAuthEndpoint(token);
        } catch (Exception ex) {
            log.debug("Supabase JWT verification failed: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    /**
     * Provisions/finds a Civilian user in Supabase Auth (with app_metadata.clearpath_role = ROLE_CIVILIAN)
     * and generates a real Supabase Auth session (access_token + refresh_token) without requiring
     * Supabase to re-send an email (since Resend already delivered ClearPath's OTP email).
     */
    public Optional<SupabaseSessionResult> createOrSyncCivilianSession(String email, String phoneNumber, String displayName) {
        return createOrSyncCivilianSession(email, phoneNumber, displayName, null);
    }

    public Optional<SupabaseSessionResult> createOrSyncCivilianSession(String email, String phoneNumber, String displayName, String password) {
        if (!isAdminConfigured() || email == null || email.isBlank()) {
            return Optional.empty();
        }

        String normalizedEmail = email.trim().toLowerCase();

        try {
            // 1. Ensure user exists in Supabase Auth with immutable app_metadata role
            Map<String, Object> userMeta = new LinkedHashMap<>();
            userMeta.put("display_name", displayName != null ? displayName : "Civilian");
            if (phoneNumber != null && !phoneNumber.isBlank()) {
                userMeta.put("phone_number", phoneNumber);
            }

            Map<String, Object> createPayload = new LinkedHashMap<>();
            createPayload.put("email", normalizedEmail);
            createPayload.put("email_confirm", true);
            if (password != null && !password.isBlank()) {
                createPayload.put("password", password);
            }
            createPayload.put("app_metadata", Map.of(
                    "role", "CIVILIAN",
                    "clearpath_role", "ROLE_CIVILIAN"
            ));
            createPayload.put("user_metadata", userMeta);

            HttpResponse<String> createRes = sendSupabaseAdminRequest("POST", "/auth/v1/admin/users", createPayload);
            if (createRes.statusCode() >= 200 && createRes.statusCode() < 300) {
                log.info("[SUPABASE-AUTH] Created civilian user in Supabase Auth: {}", normalizedEmail);
            } else if (createRes.statusCode() != 422) {
                log.warn("[SUPABASE-AUTH] Admin create user returned HTTP {}: {}", createRes.statusCode(), createRes.body());
            }

            // 2. Generate a magiclink token_hash via Admin API
            Map<String, Object> linkPayload = Map.of(
                    "type", "magiclink",
                    "email", normalizedEmail
            );
            HttpResponse<String> linkRes = sendSupabaseAdminRequest("POST", "/auth/v1/admin/generate_link", linkPayload);
            if (linkRes.statusCode() < 200 || linkRes.statusCode() >= 300) {
                log.warn("[SUPABASE-AUTH] generate_link failed (HTTP {}): {}", linkRes.statusCode(), linkRes.body());
                return Optional.empty();
            }

            JsonNode linkJson = objectMapper.readTree(linkRes.body());
            String hashedToken = linkJson.path("properties").path("hashed_token").asText("");
            if (hashedToken.isBlank()) {
                hashedToken = linkJson.path("hashed_token").asText("");
            }
            String userIdStr = linkJson.path("id").asText("");
            if (userIdStr.isBlank()) {
                userIdStr = linkJson.path("user").path("id").asText("");
            }

            // Ensure app_metadata (and password if supplied) is synced on existing accounts too
            if (!userIdStr.isBlank()) {
                Map<String, Object> updatePayload = new LinkedHashMap<>();
                updatePayload.put("app_metadata", Map.of("role", "CIVILIAN", "clearpath_role", "ROLE_CIVILIAN"));
                if (password != null && !password.isBlank()) {
                    updatePayload.put("password", password);
                }
                sendSupabaseAdminRequest("PUT", "/auth/v1/admin/users/" + userIdStr, updatePayload);
            }

            if (hashedToken.isBlank()) {
                log.warn("[SUPABASE-AUTH] Missing hashed_token from generate_link response");
                return Optional.empty();
            }

            // 3. Exchange hashed_token for a genuine Supabase access_token + refresh_token
            String verifyBody = objectMapper.writeValueAsString(Map.of(
                    "type", "magiclink",
                    "token_hash", hashedToken
            ));
            HttpRequest verifyReq = HttpRequest.newBuilder()
                    .uri(URI.create(supabaseUrl + "/auth/v1/verify"))
                    .timeout(Duration.ofSeconds(10))
                    .header("apikey", publishableKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(verifyBody))
                    .build();

            HttpResponse<String> verifyRes = httpClient.send(verifyReq, HttpResponse.BodyHandlers.ofString());
            if (verifyRes.statusCode() < 200 || verifyRes.statusCode() >= 300) {
                log.warn("[SUPABASE-AUTH] /auth/v1/verify failed (HTTP {}): {}", verifyRes.statusCode(), verifyRes.body());
                return Optional.empty();
            }

            JsonNode sessionJson = objectMapper.readTree(verifyRes.body());
            String accessToken = sessionJson.path("access_token").asText("");
            String refreshToken = sessionJson.path("refresh_token").asText("");
            String uid = sessionJson.path("user").path("id").asText(userIdStr);

            if (accessToken.isBlank() || uid.isBlank()) {
                return Optional.empty();
            }

            return Optional.of(new SupabaseSessionResult(
                    UUID.fromString(uid),
                    accessToken,
                    refreshToken,
                    normalizedEmail
            ));
        } catch (Exception ex) {
            log.warn("[SUPABASE-AUTH] Unable to issue Supabase session for {}: {}", normalizedEmail, ex.getMessage());
            return Optional.empty();
        }
    }

    /**
     * Exchanges a Supabase refresh_token for a new access_token + refresh_token pair.
     */
    public Optional<SupabaseSessionResult> refreshCivilianSession(String refreshToken) {
        if (!isPublicConfigured() || refreshToken == null || refreshToken.isBlank()) {
            return Optional.empty();
        }
        try {
            String body = objectMapper.writeValueAsString(Map.of("refresh_token", refreshToken.trim()));
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(supabaseUrl + "/auth/v1/token?grant_type=refresh_token"))
                    .timeout(Duration.ofSeconds(10))
                    .header("apikey", publishableKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();

            HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() < 200 || res.statusCode() >= 300) {
                log.warn("[SUPABASE-AUTH] Refresh token failed (HTTP {}): {}", res.statusCode(), res.body());
                return Optional.empty();
            }

            JsonNode json = objectMapper.readTree(res.body());
            String accessToken = json.path("access_token").asText("");
            String newRefresh = json.path("refresh_token").asText("");
            String uid = json.path("user").path("id").asText("");
            String email = json.path("user").path("email").asText("");

            if (accessToken.isBlank() || uid.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(new SupabaseSessionResult(
                    UUID.fromString(uid),
                    accessToken,
                    newRefresh.isBlank() ? refreshToken : newRefresh,
                    email
            ));
        } catch (Exception ex) {
            log.warn("[SUPABASE-AUTH] Refresh token error: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    private HttpResponse<String> sendSupabaseAdminRequest(String method, String path, Object payload) throws Exception {
        String body = objectMapper.writeValueAsString(payload);
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(supabaseUrl + path))
                .timeout(Duration.ofSeconds(10))
                .header("apikey", serviceRoleKey)
                .header("Authorization", "Bearer " + serviceRoleKey)
                .header("Content-Type", "application/json");

        if ("PUT".equalsIgnoreCase(method)) {
            builder.PUT(HttpRequest.BodyPublishers.ofString(body));
        } else {
            builder.POST(HttpRequest.BodyPublishers.ofString(body));
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private Optional<SupabaseUserClaims> verifyViaAuthEndpoint(String token) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(supabaseUrl + "/auth/v1/user"))
                    .timeout(Duration.ofSeconds(8))
                    .header("apikey", publishableKey)
                    .header("Authorization", "Bearer " + token)
                    .GET()
                    .build();

            HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) {
                return Optional.empty();
            }

            JsonNode user = objectMapper.readTree(res.body());
            UUID uid = UUID.fromString(user.path("id").asText());
            String email = user.path("email").asText(null);
            String phone = user.path("phone").asText(null);
            JsonNode appMeta = user.path("app_metadata");
            String appRole = resolveAppRole(
                    appMeta.path("clearpath_role").asText(appMeta.path("role").asText("ROLE_CIVILIAN"))
            );
            return Optional.of(new SupabaseUserClaims(uid, email, phone, appRole));
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    @SuppressWarnings("unchecked")
    private SupabaseUserClaims extractClaims(Claims claims) {
        UUID uid = UUID.fromString(claims.getSubject());
        String email = claims.get("email", String.class);
        String phone = claims.get("phone", String.class);

        String rawRole = "ROLE_CIVILIAN";
        Object appMetaObj = claims.get("app_metadata");
        if (appMetaObj instanceof Map<?, ?> appMeta) {
            Object cpRole = appMeta.get("clearpath_role");
            Object genericRole = appMeta.get("role");
            if (cpRole != null) rawRole = cpRole.toString();
            else if (genericRole != null) rawRole = genericRole.toString();
        }

        return new SupabaseUserClaims(uid, email, phone, resolveAppRole(rawRole));
    }

    private String resolveAppRole(String raw) {
        if ("ROLE_OFFICER".equalsIgnoreCase(raw) || "OFFICER".equalsIgnoreCase(raw) || "POLICE".equalsIgnoreCase(raw)) {
            return "ROLE_OFFICER";
        }
        return "ROLE_CIVILIAN";
    }

    private PublicKey resolveJwksKey(String kid) {
        Instant now = Instant.now();
        if (jwksCache.isEmpty() || Duration.between(jwksLastFetched, now).compareTo(JWKS_CACHE_TTL) > 0
                || (!kid.isBlank() && !jwksCache.containsKey(kid))) {
            refreshJwks();
        }
        if (!kid.isBlank() && jwksCache.containsKey(kid)) {
            return jwksCache.get(kid);
        }
        return jwksCache.values().stream().findFirst().orElse(null);
    }

    private synchronized void refreshJwks() {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(supabaseUrl + "/auth/v1/.well-known/jwks.json"))
                    .timeout(Duration.ofSeconds(8))
                    .GET()
                    .build();

            HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) {
                return;
            }

            JsonNode root = objectMapper.readTree(res.body());
            JsonNode keys = root.path("keys");
            if (!keys.isArray()) return;

            Map<String, PublicKey> parsed = new HashMap<>();
            for (JsonNode jwk : keys) {
                String kid = jwk.path("kid").asText("default");
                PublicKey key = parseJwkPublicKey(jwk);
                if (key != null) {
                    parsed.put(kid, key);
                }
            }
            if (!parsed.isEmpty()) {
                jwksCache.clear();
                jwksCache.putAll(parsed);
                jwksLastFetched = Instant.now();
            }
        } catch (Exception ex) {
            log.debug("Failed to refresh Supabase JWKS: {}", ex.getMessage());
        }
    }

    private PublicKey parseJwkPublicKey(JsonNode jwk) {
        try {
            String kty = jwk.path("kty").asText("");
            if ("EC".equalsIgnoreCase(kty)) {
                String crv = jwk.path("crv").asText("P-256");
                String stdName = switch (crv) {
                    case "P-256" -> "secp256r1";
                    case "P-384" -> "secp384r1";
                    case "P-521" -> "secp521r1";
                    default -> "secp256r1";
                };
                BigInteger x = new BigInteger(1, Base64.getUrlDecoder().decode(jwk.path("x").asText()));
                BigInteger y = new BigInteger(1, Base64.getUrlDecoder().decode(jwk.path("y").asText()));
                AlgorithmParameters params = AlgorithmParameters.getInstance("EC");
                params.init(new ECGenParameterSpec(stdName));
                ECParameterSpec ecSpec = params.getParameterSpec(ECParameterSpec.class);
                ECPublicKeySpec pubSpec = new ECPublicKeySpec(new ECPoint(x, y), ecSpec);
                return KeyFactory.getInstance("EC").generatePublic(pubSpec);
            } else if ("RSA".equalsIgnoreCase(kty)) {
                BigInteger n = new BigInteger(1, Base64.getUrlDecoder().decode(jwk.path("n").asText()));
                BigInteger e = new BigInteger(1, Base64.getUrlDecoder().decode(jwk.path("e").asText()));
                return KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(n, e));
            }
        } catch (Exception ex) {
            log.debug("Skipping unsupported JWK entry: {}", ex.getMessage());
        }
        return null;
    }

    private String trimTrailingSlash(String url) {
        if (url == null) return "";
        String t = url.trim();
        return t.endsWith("/") ? t.substring(0, t.length() - 1) : t;
    }
}
