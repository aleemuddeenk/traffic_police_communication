package com.clearpath.repository;

import com.clearpath.model.AmbulanceDriver;
import com.clearpath.model.Trip;
import com.clearpath.model.enums.TripStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface TripRepository extends JpaRepository<Trip, Long> {
    List<Trip> findByStatusOrderByStartedAtDesc(TripStatus status);
    List<Trip> findTop12ByStatusNotOrderByCompletedAtDesc(TripStatus status);
    Optional<Trip> findFirstByDriverAndStatusOrderByStartedAtDesc(AmbulanceDriver driver, TripStatus status);
    List<Trip> findByDriverOrderByStartedAtDesc(AmbulanceDriver driver);
}
