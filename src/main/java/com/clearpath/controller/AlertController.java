package com.clearpath.controller;

import com.clearpath.dto.AlertAckResponseDto;
import com.clearpath.dto.AlertResponseDto;
import com.clearpath.dto.CreateAlertRequest;
import com.clearpath.model.Officer;
import com.clearpath.repository.OfficerRepository;
import com.clearpath.security.CustomUserDetailsService;
import com.clearpath.service.AlertService;
import com.clearpath.service.CivilianLookupService;
import com.clearpath.service.TripService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping({"/api/alerts", "/api/ambulance"})
public class AlertController {

    private final AlertService alertService;
    private final OfficerRepository officerRepository;
    private final CivilianLookupService civilianLookupService;
    private final TripService tripService;

    public AlertController(
            AlertService alertService,
            OfficerRepository officerRepository,
            CivilianLookupService civilianLookupService,
            TripService tripService
    ) {
        this.alertService = alertService;
        this.officerRepository = officerRepository;
        this.civilianLookupService = civilianLookupService;
        this.tripService = tripService;
    }

    @PostMapping({"", "/report"})
    @PreAuthorize("hasAnyRole('OFFICER', 'POLICE')")
    public ResponseEntity<?> createAlert(
            @AuthenticationPrincipal UserDetails userDetails,
            @Valid @RequestBody CreateAlertRequest request
    ) {
        if (!isPolice(userDetails)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "error", "FORBIDDEN",
                    "message", "Only traffic police officers are authorized to report an ambulance or set its direction."
            ));
        }

        Officer sender = getOfficer(userDetails);
        try {
            AlertResponseDto alert = alertService.triggerAlert(sender, request);
            return ResponseEntity.ok(alert);
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "ALERT_TRIGGER_REJECTED",
                    "message", e.getMessage()
            ));
        }
    }

    @PostMapping("/{id}/ack")
    @PreAuthorize("hasAnyRole('OFFICER', 'POLICE')")
    public ResponseEntity<?> acknowledgeAlert(
            @AuthenticationPrincipal UserDetails userDetails,
            @PathVariable("id") Long alertId
    ) {
        if (!isPolice(userDetails)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "error", "FORBIDDEN",
                    "message", "Civilians are not authorized to acknowledge alerts."
            ));
        }

        Officer officer = getOfficer(userDetails);
        try {
            AlertAckResponseDto response = alertService.acknowledgeAlert(officer, alertId);
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/{id}/dismiss")
    @PreAuthorize("hasAnyRole('OFFICER', 'POLICE')")
    public ResponseEntity<?> dismissAlert(
            @AuthenticationPrincipal UserDetails userDetails,
            @PathVariable("id") Long alertId
    ) {
        if (!isPolice(userDetails)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "error", "FORBIDDEN",
                    "message", "Civilians are not authorized to dismiss alerts."
            ));
        }

        Officer officer = getOfficer(userDetails);
        try {
            AlertAckResponseDto response = alertService.dismissAlert(officer, alertId);
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping({"/{id}/complete", "/{id}/close"})
    @PreAuthorize("hasAnyRole('OFFICER', 'POLICE')")
    public ResponseEntity<?> completeAlert(
            @AuthenticationPrincipal UserDetails userDetails,
            @PathVariable("id") Long alertId
    ) {
        if (!isPolice(userDetails)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "error", "FORBIDDEN",
                    "message", "Only traffic police officers can mark an ambulance as passed."
            ));
        }

        Officer officer = getOfficer(userDetails);
        try {
            AlertAckResponseDto response = alertService.markAmbulancePassed(officer, alertId);
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/{id}/handoff")
    @PreAuthorize("hasAnyRole('OFFICER', 'POLICE')")
    public ResponseEntity<?> handoffAlert(
            @AuthenticationPrincipal UserDetails userDetails,
            @PathVariable("id") Long alertId
    ) {
        if (!isPolice(userDetails)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "error", "FORBIDDEN",
                    "message", "Only traffic police officers can update an ambulance's live position."
            ));
        }

        Officer officer = getOfficer(userDetails);
        try {
            AlertResponseDto updated = alertService.handoffAlert(officer, alertId);
            return ResponseEntity.ok(updated);
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @GetMapping({"", "/active"})
    public ResponseEntity<List<AlertResponseDto>> getActiveAlerts(@AuthenticationPrincipal UserDetails userDetails) {
        if (userDetails == null) {
            return ResponseEntity.ok(Collections.emptyList());
        }
        if (!isPolice(userDetails)) {
            String username = userDetails.getUsername();
            if (username != null && username.startsWith(CustomUserDetailsService.CIVILIAN_PREFIX)) {
                return civilianLookupService.findByIdentifier(username)
                        .map(c -> {
                            List<AlertResponseDto> merged = new ArrayList<>();
                            merged.addAll(tripService.getActiveTripAlertsForCivilian(c));
                            merged.addAll(alertService.getActiveAlertsForCivilian(c));
                            return ResponseEntity.ok(merged);
                        })
                        .orElseGet(() -> ResponseEntity.ok(Collections.emptyList()));
            }
            return ResponseEntity.ok(Collections.emptyList());
        }
        Officer officer = getOfficer(userDetails);
        List<AlertResponseDto> merged = new ArrayList<>();
        merged.addAll(tripService.getActiveTripAlertsForOfficer(officer));
        merged.addAll(alertService.getActiveAlertsForOfficer(officer));
        return ResponseEntity.ok(merged);
    }

    @GetMapping("/{id}")
    public ResponseEntity<?> getAlertById(@PathVariable("id") Long alertId) {
        return alertService.getAlertStatus(alertId)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/history")
    public ResponseEntity<List<AlertResponseDto>> getAlertHistory(@AuthenticationPrincipal UserDetails userDetails) {
        if (!isPolice(userDetails)) {
            return ResponseEntity.ok(Collections.emptyList());
        }
        Officer officer = getOfficer(userDetails);
        return ResponseEntity.ok(alertService.getOfficerAlertHistory(officer));
    }

    @GetMapping("/corridor-stats")
    @PreAuthorize("hasAnyRole('OFFICER', 'POLICE')")
    public ResponseEntity<?> getCorridorStats(
            @AuthenticationPrincipal UserDetails userDetails,
            @RequestParam(value = "lat", required = false) Double lat,
            @RequestParam(value = "lon", required = false) Double lon
    ) {
        if (!isPolice(userDetails)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "error", "FORBIDDEN",
                    "message", "Only traffic police officers can view area corridor counts."
            ));
        }
        Officer officer = getOfficer(userDetails);
        return ResponseEntity.ok(alertService.getCorridorStats(officer, lat, lon));
    }

    private boolean isPolice(UserDetails userDetails) {
        if (userDetails == null) return false;
        return userDetails.getAuthorities().stream().anyMatch(a ->
                a.getAuthority().equals("ROLE_OFFICER") ||
                a.getAuthority().equals("ROLE_POLICE") ||
                a.getAuthority().equals("POLICE"));
    }

    private Officer getOfficer(UserDetails userDetails) {
        return officerRepository.findByOfficerId(userDetails.getUsername())
                .orElseThrow(() -> new IllegalArgumentException("Officer not found: " + userDetails.getUsername()));
    }
}
