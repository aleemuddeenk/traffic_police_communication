package com.clearpath.controller;

import com.clearpath.geo.RoadNetworkService;
import com.clearpath.model.AmbulanceDriver;
import com.clearpath.model.enums.TripStatus;
import com.clearpath.repository.AmbulanceDriverRepository;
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
@RequestMapping("/api/trips")
public class TripController {

    private final TripService tripService;
    private final AmbulanceDriverRepository driverRepository;
    private final RoadNetworkService roadNetworkService;

    public TripController(
            TripService tripService,
            AmbulanceDriverRepository driverRepository,
            RoadNetworkService roadNetworkService
    ) {
        this.tripService = tripService;
        this.driverRepository = driverRepository;
        this.roadNetworkService = roadNetworkService;
    }

    @GetMapping("/hospitals")
    public ResponseEntity<List<Map<String, Object>>> searchHospitals(
            @RequestParam(value = "q", defaultValue = "") String query,
            @RequestParam(value = "lat", required = false) Double lat,
            @RequestParam(value = "lon", required = false) Double lon
    ) {
        return ResponseEntity.ok(roadNetworkService.searchHospitals(query, lat, lon));
    }

    @PostMapping("/start")
    @PreAuthorize("hasAnyRole('AMBULANCE', 'DRIVER')")
    public ResponseEntity<?> startTrip(
            @AuthenticationPrincipal UserDetails userDetails,
            @RequestBody Map<String, Object> body
    ) {
        AmbulanceDriver driver = resolveDriver(userDetails);
        if (driver == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "error", "FORBIDDEN",
                    "message", "Only verified ambulance drivers can start an emergency trip."
            ));
        }

        double originLat = toDouble(body.get("originLat"));
        double originLon = toDouble(body.get("originLon"));
        double hospitalLat = toDouble(body.get("hospitalLat"));
        double hospitalLon = toDouble(body.get("hospitalLon"));
        String hospitalName = stringVal(body.get("hospitalName"));
        String hospitalAddress = stringVal(body.get("hospitalAddress"));

        if (Double.isNaN(originLat) || Double.isNaN(originLon)
                || Double.isNaN(hospitalLat) || Double.isNaN(hospitalLon)
                || hospitalName.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "MISSING_ROUTE_POINTS",
                    "message", "Current GPS position and destination hospital are required."
            ));
        }

        Integer patientAge = null;
        if (body.get("patientAge") instanceof Number n) {
            patientAge = n.intValue();
        } else if (body.get("patientAge") instanceof String s && !s.isBlank()) {
            try { patientAge = Integer.parseInt(s.trim()); } catch (NumberFormatException ignored) {}
        }

        Map<String, Object> trip = tripService.startTrip(
                driver,
                originLat, originLon,
                hospitalName, hospitalAddress,
                hospitalLat, hospitalLon,
                stringVal(body.get("ambulanceType")),
                stringVal(body.get("ambulancePlate")),
                stringVal(body.get("patientName")),
                patientAge,
                stringVal(body.get("patientCondition")),
                stringVal(body.get("patientSeverity")),
                stringVal(body.get("patientNotes"))
        );
        return ResponseEntity.ok(trip);
    }

    @PostMapping("/{id}/location")
    @PreAuthorize("hasAnyRole('AMBULANCE', 'DRIVER')")
    public ResponseEntity<?> updateTripLocation(
            @AuthenticationPrincipal UserDetails userDetails,
            @PathVariable("id") Long tripId,
            @RequestBody Map<String, Object> body
    ) {
        AmbulanceDriver driver = resolveDriver(userDetails);
        if (driver == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "error", "FORBIDDEN",
                    "message", "Only ambulance drivers can stream live trip coordinates."
            ));
        }

        double lat = toDouble(body.get("latitude"));
        double lon = toDouble(body.get("longitude"));
        Double heading = body.get("heading") instanceof Number n ? n.doubleValue() : null;
        if (Double.isNaN(lat) || Double.isNaN(lon)) {
            return ResponseEntity.badRequest().body(Map.of("error", "INVALID_COORDS"));
        }

        try {
            return ResponseEntity.ok(tripService.updateLiveLocation(driver, tripId, lat, lon, heading));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/{id}/complete")
    @PreAuthorize("hasAnyRole('AMBULANCE', 'DRIVER')")
    public ResponseEntity<?> completeTrip(
            @AuthenticationPrincipal UserDetails userDetails,
            @PathVariable("id") Long tripId
    ) {
        return finishTrip(userDetails, tripId, TripStatus.COMPLETED);
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAnyRole('AMBULANCE', 'DRIVER')")
    public ResponseEntity<?> cancelTrip(
            @AuthenticationPrincipal UserDetails userDetails,
            @PathVariable("id") Long tripId
    ) {
        return finishTrip(userDetails, tripId, TripStatus.CANCELLED);
    }

    @GetMapping("/current")
    @PreAuthorize("hasAnyRole('AMBULANCE', 'DRIVER')")
    public ResponseEntity<?> currentDriverTrip(@AuthenticationPrincipal UserDetails userDetails) {
        AmbulanceDriver driver = resolveDriver(userDetails);
        if (driver == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        return tripService.getActiveTripForDriver(driver)
                .<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @GetMapping("/active")
    @PreAuthorize("hasAnyRole('OFFICER', 'POLICE', 'AMBULANCE', 'DRIVER')")
    public ResponseEntity<List<Map<String, Object>>> listActiveTrips() {
        return ResponseEntity.ok(tripService.listActiveTrips());
    }

    private ResponseEntity<?> finishTrip(UserDetails userDetails, Long tripId, TripStatus status) {
        AmbulanceDriver driver = resolveDriver(userDetails);
        if (driver == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "error", "FORBIDDEN",
                    "message", "Only ambulance drivers can complete trips."
            ));
        }
        try {
            return ResponseEntity.ok(tripService.endTrip(driver, tripId, status));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    private AmbulanceDriver resolveDriver(UserDetails userDetails) {
        if (userDetails == null || !userDetails.getUsername().startsWith(CustomUserDetailsService.DRIVER_PREFIX)) {
            return null;
        }
        String driverId = userDetails.getUsername().substring(CustomUserDetailsService.DRIVER_PREFIX.length());
        return driverRepository.findByDriverIdIgnoreCase(driverId).orElse(null);
    }

    private double toDouble(Object v) {
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof String s && !s.isBlank()) {
            try { return Double.parseDouble(s.trim()); } catch (NumberFormatException ignored) {}
        }
        return Double.NaN;
    }

    private String stringVal(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }
}
