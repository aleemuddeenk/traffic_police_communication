package com.clearpath.controller;

import com.clearpath.model.Junction;
import com.clearpath.service.JunctionService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/junctions")
public class JunctionController {

    private final JunctionService junctionService;

    public JunctionController(JunctionService junctionService) {
        this.junctionService = junctionService;
    }

    @GetMapping
    public ResponseEntity<List<Map<String, Object>>> listJunctions() {
        List<Map<String, Object>> result = junctionService.listAll().stream()
                .map(j -> junctionService.toJunctionPayload(j, null))
                .toList();
        return ResponseEntity.ok(result);
    }

    /**
     * ESP32 Polling Endpoint (Method A):
     * Returns JSON by default or plain text ("TRIGGER:J2" / "CLEAR") when ?format=text is passed.
     */
    @GetMapping("/{code}/command")
    public ResponseEntity<?> getJunctionCommand(
            @PathVariable("code") String code,
            @RequestParam(value = "format", defaultValue = "json") String format
    ) {
        return junctionService.findByCode(code)
                .<ResponseEntity<?>>map(j -> {
                    if ("text".equalsIgnoreCase(format)) {
                        return ResponseEntity.ok()
                                .contentType(MediaType.TEXT_PLAIN)
                                .body(j.getActiveCommand());
                    }
                    return ResponseEntity.ok(junctionService.toJunctionPayload(j, null));
                })
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * Manual test toggle for a junction (Police or Ambulance Driver only).
     */
    @PostMapping("/{code}/test")
    @PreAuthorize("hasAnyRole('OFFICER', 'POLICE', 'AMBULANCE', 'DRIVER')")
    public ResponseEntity<?> testJunctionTrigger(
            @PathVariable("code") String code,
            @RequestParam(value = "trigger", defaultValue = "true") boolean trigger
    ) {
        try {
            Junction updated = junctionService.manualTestTrigger(code, trigger);
            return ResponseEntity.ok(junctionService.toJunctionPayload(updated, trigger ? 0L : null));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('OFFICER', 'POLICE', 'AMBULANCE', 'DRIVER')")
    public ResponseEntity<?> upsertJunction(@RequestBody Map<String, Object> body) {
        String code = String.valueOf(body.getOrDefault("junctionCode", "")).trim();
        String name = String.valueOf(body.getOrDefault("name", "")).trim();
        String roadName = String.valueOf(body.getOrDefault("roadName", "")).trim();
        String esp32Address = String.valueOf(body.getOrDefault("esp32Address", "")).trim();
        double lat = body.get("latitude") != null ? ((Number) body.get("latitude")).doubleValue() : Double.NaN;
        double lon = body.get("longitude") != null ? ((Number) body.get("longitude")).doubleValue() : Double.NaN;
        Double radius = body.get("triggerRadiusMeters") != null
                ? ((Number) body.get("triggerRadiusMeters")).doubleValue()
                : 1000.0;

        if (code.isBlank() || name.isBlank() || Double.isNaN(lat) || Double.isNaN(lon)) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "INVALID_JUNCTION",
                    "message", "junctionCode, name, latitude, and longitude are required."
            ));
        }

        Junction saved = junctionService.createOrUpdateJunction(code, name, roadName, lat, lon, esp32Address, radius);
        return ResponseEntity.ok(junctionService.toJunctionPayload(saved, null));
    }
}
