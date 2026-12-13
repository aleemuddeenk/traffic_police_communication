package com.clearpath.model;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "civilians", indexes = {
    @Index(name = "idx_civilian_phone", columnList = "phone_number", unique = true),
    @Index(name = "idx_civilian_supabase_uid", columnList = "supabase_user_id")
})
public class Civilian {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "phone_number", unique = true, length = 20)
    private String phoneNumber;

    @Column(name = "email", length = 255)
    private String email;

    @Column(name = "supabase_user_id")
    private UUID supabaseUserId;

    @Column(name = "display_name", length = 100)
    private String displayName;

    @Column(name = "password_hash", length = 255)
    private String passwordHash;

    @Column(name = "role", nullable = false, length = 50)
    private String role = "ROLE_CIVILIAN";

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "last_seen_at")
    private Instant lastSeenAt;

    @Column(name = "last_login_at")
    private Instant lastLoginAt;

    public Civilian() {}

    public Civilian(String phoneNumber, String displayName) {
        this.phoneNumber = phoneNumber;
        this.displayName = displayName != null ? displayName : "Civilian";
        this.createdAt = Instant.now();
    }

    public Civilian(String phoneNumber, String email, UUID supabaseUserId, String displayName) {
        this.phoneNumber = (phoneNumber != null && !phoneNumber.isBlank()) ? phoneNumber : null;
        this.email = (email != null && !email.isBlank()) ? email.trim().toLowerCase() : null;
        this.supabaseUserId = supabaseUserId;
        this.displayName = displayName != null ? displayName : "Civilian";
        this.createdAt = Instant.now();
    }

    /**
     * Canonical identifier suffix used after "CIV:" for Spring Security and STOMP WebSocket routing.
     */
    @Transient
    public String getPrincipalKey() {
        if (supabaseUserId != null) {
            return supabaseUserId.toString();
        }
        if (email != null && !email.isBlank()) {
            return email.trim().toLowerCase();
        }
        return phoneNumber != null ? phoneNumber : ("civ-" + id);
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getPhoneNumber() { return phoneNumber; }
    public void setPhoneNumber(String phoneNumber) { this.phoneNumber = phoneNumber; }

    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email != null ? email.trim().toLowerCase() : null; }

    public UUID getSupabaseUserId() { return supabaseUserId; }
    public void setSupabaseUserId(UUID supabaseUserId) { this.supabaseUserId = supabaseUserId; }

    public String getDisplayName() { return displayName; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }

    public String getPasswordHash() { return passwordHash; }
    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }

    public String getRole() { return role; }
    public void setRole(String role) { this.role = role; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getLastSeenAt() { return lastSeenAt; }
    public void setLastSeenAt(Instant lastSeenAt) { this.lastSeenAt = lastSeenAt; }

    public Instant getLastLoginAt() { return lastLoginAt; }
    public void setLastLoginAt(Instant lastLoginAt) { this.lastLoginAt = lastLoginAt; }
}
