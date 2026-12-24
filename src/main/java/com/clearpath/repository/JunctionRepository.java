package com.clearpath.repository;

import com.clearpath.model.Junction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface JunctionRepository extends JpaRepository<Junction, Long> {
    Optional<Junction> findByJunctionCodeIgnoreCase(String junctionCode);
    List<Junction> findAllByOrderByJunctionCodeAsc();
    List<Junction> findByActiveTripId(Long activeTripId);
}
