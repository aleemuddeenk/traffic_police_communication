package com.clearpath.dto;

import java.util.UUID;

public record CivilianProfileDto(
        Long id,
        String phoneNumber,
        String email,
        UUID supabaseUserId,
        String displayName,
        String role
) {}
