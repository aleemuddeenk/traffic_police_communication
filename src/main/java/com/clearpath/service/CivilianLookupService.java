package com.clearpath.service;

import com.clearpath.model.Civilian;
import com.clearpath.repository.CivilianRepository;
import com.clearpath.security.CustomUserDetailsService;
import com.clearpath.security.SupabaseAuthService;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Unified lookup and provisioning helper for Civilian accounts across Phone, Email,
 * and Supabase Auth UUID identifiers.
 */
@Service
public class CivilianLookupService {

    private final CivilianRepository civilianRepository;

    public CivilianLookupService(CivilianRepository civilianRepository) {
        this.civilianRepository = civilianRepository;
    }

    public Optional<Civilian> findByIdentifier(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            return Optional.empty();
        }
        String key = rawKey.startsWith(CustomUserDetailsService.CIVILIAN_PREFIX)
                ? rawKey.substring(CustomUserDetailsService.CIVILIAN_PREFIX.length())
                : rawKey;

        // 1. Check Supabase UUID
        try {
            UUID uid = UUID.fromString(key);
            Optional<Civilian> byUid = civilianRepository.findBySupabaseUserId(uid);
            if (byUid.isPresent()) return byUid;
        } catch (IllegalArgumentException ignored) {
            // Not a UUID
        }

        // 2. Check Email / Raw identifier (handles emails and custom identifiers like "." or "nn")
        String trimmedLower = key.trim().toLowerCase();
        Optional<Civilian> byEmail = civilianRepository.findByEmailIgnoreCase(trimmedLower);
        if (byEmail.isPresent()) return byEmail;

        // 3. Check synthetic "civ-<id>" principal key
        if (trimmedLower.startsWith("civ-")) {
            try {
                long civId = Long.parseLong(trimmedLower.substring(4));
                Optional<Civilian> byId = civilianRepository.findById(civId);
                if (byId.isPresent()) return byId;
            } catch (NumberFormatException ignored) {}
        }

        // 4. Check Phone
        String normPhone = normalisePhone(key);
        if (!normPhone.isBlank()) {
            return civilianRepository.findByPhoneNumber(normPhone);
        }
        return Optional.empty();
    }

    public Civilian findOrProvisionCivilian(String identifier, String email, String phoneNumber, UUID supabaseUserId) {
        Optional<Civilian> existing = Optional.empty();

        if (supabaseUserId != null) {
            existing = civilianRepository.findBySupabaseUserId(supabaseUserId);
        }
        if (existing.isEmpty() && email != null && !email.isBlank()) {
            existing = civilianRepository.findByEmailIgnoreCase(email.trim().toLowerCase());
        }
        String normPhone = normalisePhone(phoneNumber);
        if (existing.isEmpty() && !normPhone.isBlank()) {
            existing = civilianRepository.findByPhoneNumber(normPhone);
        }
        if (existing.isEmpty() && identifier != null && !identifier.isBlank()) {
            existing = findByIdentifier(identifier);
        }

        Civilian civilian = existing.orElseGet(() -> new Civilian(normPhone, email, supabaseUserId, "Civilian"));

        boolean dirty = existing.isEmpty();
        if (supabaseUserId != null && !supabaseUserId.equals(civilian.getSupabaseUserId())) {
            civilian.setSupabaseUserId(supabaseUserId);
            dirty = true;
        }
        if (email != null && !email.isBlank() && !email.trim().equalsIgnoreCase(civilian.getEmail())) {
            civilian.setEmail(email.trim().toLowerCase());
            dirty = true;
        }
        if (!normPhone.isBlank() && (civilian.getPhoneNumber() == null || civilian.getPhoneNumber().isBlank())) {
            civilian.setPhoneNumber(normPhone);
            dirty = true;
        }

        return dirty ? civilianRepository.save(civilian) : civilian;
    }

    public Civilian markLogin(Civilian civilian) {
        Instant now = Instant.now();
        civilian.setLastLoginAt(now);
        civilian.setLastSeenAt(now);
        return civilianRepository.save(civilian);
    }

    public Civilian save(Civilian civilian) {
        return civilianRepository.save(civilian);
    }

    public Civilian syncFromSupabaseClaims(SupabaseAuthService.SupabaseUserClaims claims) {
        return findOrProvisionCivilian(
                claims.userId().toString(),
                claims.email(),
                claims.phone(),
                claims.userId()
        );
    }

    public String normalisePhone(String phone) {
        return phone == null ? "" : phone.trim().replaceAll("[^+\\d]", "");
    }
}
