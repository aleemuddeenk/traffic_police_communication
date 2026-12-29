package com.clearpath.repository;

import com.clearpath.model.HospitalAccount;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface HospitalAccountRepository extends JpaRepository<HospitalAccount, Long> {
    Optional<HospitalAccount> findByHospitalCodeIgnoreCase(String hospitalCode);
}
