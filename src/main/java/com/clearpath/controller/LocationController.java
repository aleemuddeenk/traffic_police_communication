package com.clearpath.controller;

import com.clearpath.dto.LocationPingDto;
import com.clearpath.geo.RoadNetworkService;
import com.clearpath.model.Civilian;
import com.clearpath.model.CivilianLocationPing;
import com.clearpath.model.LocationPing;
import com.clearpath.model.Officer;
import com.clearpath.repository.OfficerRepository;
import com.clearpath.security.CustomUserDetailsService;
import com.clearpath.service.CivilianLookupService;
import com.clearpath.service.LocationService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.Optional;

@RestController
@RequestMapping("/api/location")
public class LocationController {

    private final LocationService locationService;
    private final OfficerRepository officerRepository;
    private final CivilianLookupService civilianLookupService;
    private final RoadNetworkService roadNetworkService;

    public LocationController(
            LocationService locationService,
            OfficerRepository officerRepository,
            CivilianLookupService civilianLookupService,
            RoadNetworkService roadNetworkService
    ) {
        this.locationService = locationService;
        this.officerRepository = officerRepository;
        this.civilianLookupService = civilianLookupService;
        this.roadNetworkService = roadNetworkService;
    }

    /**
     * Police pin confirmation endpoint:
     * Officer adjusts map so center pin sits on their exact spot, then confirms.
     * Persists confirmed position to database with timestamp.
     */
    @PostMapping("/confirm")
    public ResponseEntity<?> confirmLocation(
            @AuthenticationPrincipal UserDetails userDetails,
            @Valid @RequestBody LocationPingDto dto
    ) {
        if (!isPolice(userDetails)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "error", "FORBIDDEN",
                    "message", "Only traffic police officers can confirm post locations."
            ));
        }

        Officer officer = officerRepository.findByOfficerId(userDetails.getUsername())
                .orElseThrow(() -> new IllegalArgumentException("Officer not found: " + userDetails.getUsername()));

        LocationPing ping = locationService.confirmLocation(officer, dto);
        String roadName = roadNetworkService.resolveRoadName(ping.getLatitude(), ping.getLongitude());
        return ResponseEntity.ok(Map.of(
                "status", "CONFIRMED",
                "latitude", ping.getLatitude(),
                "longitude", ping.getLongitude(),
                "roadName", roadName,
                "updatedAt", ping.getUpdatedAt()
        ));
    }

    /**
     * Live location telemetry endpoint for both Police and Civilian roles.
     * Updates and persists the user's latest GPS coordinates with timestamp.
     */
    @PostMapping({"/update", ""})
    public ResponseEntity<?> updateLocation(
            @AuthenticationPrincipal UserDetails userDetails,
            @Valid @RequestBody LocationPingDto dto
    ) {
        if (userDetails == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        String username = userDetails.getUsername();

        // 1. Civilian handling
        if (username.startsWith(CustomUserDetailsService.CIVILIAN_PREFIX)) {
            String key = username.substring(CustomUserDetailsService.CIVILIAN_PREFIX.length());
            Civilian civilian = civilianLookupService.findByIdentifier(key)
                    .orElseGet(() -> civilianLookupService.findOrProvisionCivilian(
                            key, key.contains("@") ? key : null, null, null));

            CivilianLocationPing ping = locationService.recordCivilianLocation(civilian, dto);
            return ResponseEntity.ok(Map.of(
                    "status", "RECORDED",
                    "role", "CIVILIAN",
                    "latitude", ping.getLatitude(),
                    "longitude", ping.getLongitude(),
                    "updatedAt", ping.getUpdatedAt()
            ));
        }

        // 2. Police handling
        Optional<Officer> officerOpt = officerRepository.findByOfficerId(username);
        if (officerOpt.isPresent()) {
            LocationPing ping = locationService.recordLocation(officerOpt.get(), dto);
            return ResponseEntity.ok(Map.of(
                    "status", "RECORDED",
                    "role", "POLICE",
                    "latitude", ping.getLatitude(),
                    "longitude", ping.getLongitude(),
                    "updatedAt", ping.getUpdatedAt()
            ));
        }

        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                "error", "USER_NOT_FOUND",
                "message", "User identity could not be resolved."
        ));
    }

    /**
     * Retrieves the latest active location of the current user.
     */
    @GetMapping("/current")
    public ResponseEntity<?> getCurrentLocation(@AuthenticationPrincipal UserDetails userDetails) {
        if (userDetails == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        String username = userDetails.getUsername();

        if (username.startsWith(CustomUserDetailsService.CIVILIAN_PREFIX)) {
            String key = username.substring(CustomUserDetailsService.CIVILIAN_PREFIX.length());
            return civilianLookupService.findByIdentifier(key)
                    .flatMap(locationService::getCivilianLocation)
                    .map(ping -> ResponseEntity.ok(Map.of(
                            "latitude", ping.getLatitude(),
                            "longitude", ping.getLongitude(),
                            "updatedAt", ping.getUpdatedAt(),
                            "active", ping.isActive()
                    )))
                    .orElseGet(() -> ResponseEntity.notFound().build());
        }

        return officerRepository.findByOfficerId(username)
                .flatMap(locationService::getOfficerLocation)
                .map(ping -> ResponseEntity.ok(Map.of(
                        "latitude", ping.getLatitude(),
                        "longitude", ping.getLongitude(),
                        "updatedAt", ping.getUpdatedAt()
                )))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * Resolves a readable street or area name for the selected coordinates.
     */
    @GetMapping("/reverse")
    public ResponseEntity<?> reverseGeocode(
            @AuthenticationPrincipal UserDetails userDetails,
            @RequestParam("lat") double lat,
            @RequestParam("lon") double lon
    ) {
        if (userDetails == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        String roadName = roadNetworkService.resolveRoadName(lat, lon);
        return ResponseEntity.ok(Map.of(
                "roadName", roadName,
                "latitude", lat,
                "longitude", lon
        ));
    }

    /**
     * Searches places/roads by name so officers can jump the map pin directly.
     */
    @GetMapping("/search")
    public ResponseEntity<?> searchLocation(
            @AuthenticationPrincipal UserDetails userDetails,
            @RequestParam("q") String query
    ) {
        if (userDetails == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(roadNetworkService.searchPlaces(query));
    }

    private boolean isPolice(UserDetails userDetails) {
        if (userDetails == null) return false;
        return userDetails.getAuthorities().stream().anyMatch(a ->
                a.getAuthority().equals("ROLE_OFFICER") ||
                a.getAuthority().equals("ROLE_POLICE") ||
                a.getAuthority().equals("POLICE"));
    }
}
