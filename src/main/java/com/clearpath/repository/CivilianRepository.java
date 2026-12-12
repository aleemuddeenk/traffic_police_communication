package com.clearpath.repository;

import com.clearpath.model.Civilian;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface CivilianRepository extends JpaRepository<Civilian, Long> {
    Optional<Civilian> findByPhoneNumber(String phoneNumber);
    Optional<Civilian> findByEmailIgnoreCase(String email);
    Optional<Civilian> findBySupabaseUserId(UUID supabaseUserId);
    boolean existsByPhoneNumber(String phoneNumber);
}
