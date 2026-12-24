package com.clearpath.repository;

import com.clearpath.model.AmbulanceDriver;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface AmbulanceDriverRepository extends JpaRepository<AmbulanceDriver, Long> {
    Optional<AmbulanceDriver> findByDriverId(String driverId);
    Optional<AmbulanceDriver> findByDriverIdIgnoreCase(String driverId);
    boolean existsByDriverId(String driverId);
}
