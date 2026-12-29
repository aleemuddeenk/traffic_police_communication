package com.clearpath.controller;

import com.clearpath.model.HospitalAccount;
import com.clearpath.repository.HospitalAccountRepository;
import com.clearpath.security.CustomUserDetailsService;
import com.clearpath.service.TripService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/hospital")
@PreAuthorize("hasRole('HOSPITAL')")
public class HospitalController {

    private final TripService tripService;
    private final HospitalAccountRepository hospitalRepository;

    public HospitalController(TripService tripService, HospitalAccountRepository hospitalRepository) {
        this.tripService = tripService;
        this.hospitalRepository = hospitalRepository;
    }

    @GetMapping("/trips/active")
    public ResponseEntity<List<Map<String, Object>>> getActiveTrips(
            @AuthenticationPrincipal UserDetails userDetails,
            @RequestParam(value = "scope", defaultValue = "all") String scope
    ) {
        HospitalAccount account = resolveHospital(userDetails);
        if (account == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        String filterHospital = ("mine".equalsIgnoreCase(scope) && !account.isViewAllHospitals())
                ? account.getHospitalName()
                : null;
        return ResponseEntity.ok(tripService.listActiveTripsForHospital(filterHospital));
    }

    @GetMapping("/trips/recent")
    public ResponseEntity<List<Map<String, Object>>> getRecentTrips(
            @AuthenticationPrincipal UserDetails userDetails,
            @RequestParam(value = "scope", defaultValue = "all") String scope
    ) {
        HospitalAccount account = resolveHospital(userDetails);
        if (account == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        String filterHospital = ("mine".equalsIgnoreCase(scope) && !account.isViewAllHospitals())
                ? account.getHospitalName()
                : null;
        return ResponseEntity.ok(tripService.listRecentCompletedTripsForHospital(filterHospital));
    }

    @PostMapping("/trips/{id}/ack")
    public ResponseEntity<?> acknowledgeEmergencyRoom(
            @AuthenticationPrincipal UserDetails userDetails,
            @PathVariable("id") Long tripId,
            @RequestBody(required = false) Map<String, String> body
    ) {
        HospitalAccount account = resolveHospital(userDetails);
        if (account == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        String bayNote = body != null ? body.getOrDefault("bayNote", "").trim() : "";
        if (bayNote.isBlank()) {
            bayNote = "Trauma Bay & ER Team Ready";
        }
        try {
            return ResponseEntity.ok(tripService.acknowledgeHospitalEr(tripId, account.getHospitalName(), bayNote));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    private HospitalAccount resolveHospital(UserDetails userDetails) {
        if (userDetails == null || !userDetails.getUsername().startsWith(CustomUserDetailsService.HOSPITAL_PREFIX)) {
            return null;
        }
        String code = userDetails.getUsername().substring(CustomUserDetailsService.HOSPITAL_PREFIX.length());
        return hospitalRepository.findByHospitalCodeIgnoreCase(code).orElse(null);
    }
}
