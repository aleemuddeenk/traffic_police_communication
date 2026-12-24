package com.clearpath.service;

import com.clearpath.geo.SpatialMathService;
import com.clearpath.model.Junction;
import com.clearpath.repository.JunctionRepository;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

@Service
public class JunctionService {

    private static final Logger log = LoggerFactory.getLogger(JunctionService.class);
    public static final double DEFAULT_TRIGGER_RADIUS_M = 150.0;

    private final JunctionRepository junctionRepository;
    private final SpatialMathService spatialMathService;
    private final SimpMessagingTemplate messagingTemplate;

    public JunctionService(
            JunctionRepository junctionRepository,
            SpatialMathService spatialMathService,
            SimpMessagingTemplate messagingTemplate
    ) {
        this.junctionRepository = junctionRepository;
        this.spatialMathService = spatialMathService;
        this.messagingTemplate = messagingTemplate;
    }

    @PostConstruct
    public void seedDefaultJunctions() {
        upsertDefault("J1", "Poonamallee Bypass Junction", "Poonamallee High Road / SH-50",
                13.0489, 80.1084, "esp32-j1.local");
        upsertDefault("J2", "Kumananchavadi Signal", "Poonamallee High Road",
                13.0496, 80.1180, "esp32-j2.local");
        upsertDefault("J3", "Porur Toll & Bypass Junction", "Mount Poonamallee Road",
                13.0382, 80.1565, "esp32-j3.local");
        upsertDefault("J4", "Vanagaram / Maduravoyal Signal", "EVR Periyar Salai / Bypass",
                13.0580, 80.1560, "esp32-j4.local");
        upsertDefault("J5", "Guindy Kathipara Cloverleaf", "Anna Salai / GST Road",
                13.0067, 80.2030, "esp32-j5.local");
        log.info("Initialized {} smart traffic light junctions (J1..J5) for Module 1 ESP32 triggers.",
                junctionRepository.count());
    }

    private void upsertDefault(String code, String name, String roadName, double lat, double lon, String esp32Address) {
        junctionRepository.findByJunctionCodeIgnoreCase(code).ifPresentOrElse(existing -> {
            existing.setName(name);
            existing.setRoadName(roadName);
            existing.setLatitude(lat);
            existing.setLongitude(lon);
            if (existing.getEsp32Address() == null || existing.getEsp32Address().isBlank()) {
                existing.setEsp32Address(esp32Address);
            }
            junctionRepository.save(existing);
        }, () -> junctionRepository.save(new Junction(code, name, roadName, lat, lon, esp32Address)));
    }

    public List<Junction> listAll() {
        return junctionRepository.findAllByOrderByJunctionCodeAsc();
    }

    public Optional<Junction> findByCode(String code) {
        if (code == null || code.isBlank()) return Optional.empty();
        return junctionRepository.findByJunctionCodeIgnoreCase(code.trim());
    }

    /**
     * Checks all registered junctions against the live ambulance position and active route.
     * Triggers TRIGGER:<CODE> when within 150 m (or junction radius) and on route; clears once passed.
     */
    @Transactional
    public List<Map<String, Object>> evaluateJunctionsForAmbulance(
            Long tripId,
            List<List<Double>> fullRouteCoords,
            double ambLat,
            double ambLon
    ) {
        List<Junction> all = junctionRepository.findAllByOrderByJunctionCodeAsc();
        List<Map<String, Object>> triggeredList = new ArrayList<>();
        Instant now = Instant.now();

        for (Junction j : all) {
            double distMeters = spatialMathService.calculateDistanceKm(
                    ambLat, ambLon, j.getLatitude(), j.getLongitude()) * 1000.0;
            double radiusM = j.getTriggerRadiusMeters() != null ? j.getTriggerRadiusMeters() : DEFAULT_TRIGGER_RADIUS_M;

            boolean shouldTrigger = distMeters <= radiusM;

            if (shouldTrigger) {
                boolean stateChanged = !j.isTriggered() || !Objects.equals(j.getActiveTripId(), tripId);
                j.setTriggered(true);
                j.setActiveCommand("TRIGGER:" + j.getJunctionCode());
                j.setActiveTripId(tripId);
                j.setLastTriggeredAt(now);
                j.setLastUpdatedAt(now);
                junctionRepository.save(j);

                Map<String, Object> payload = toJunctionPayload(j, Math.round(distMeters));
                triggeredList.add(payload);

                if (stateChanged) {
                    log.info("[MODULE-1 ESP32] Sending {} (distance={}m, tripId={})",
                            j.getActiveCommand(), Math.round(distMeters), tripId);
                    broadcastJunctionState(j, payload);
                }
            } else if (j.isTriggered() && Objects.equals(j.getActiveTripId(), tripId)) {
                j.setTriggered(false);
                j.setActiveCommand("CLEAR");
                j.setActiveTripId(null);
                j.setLastUpdatedAt(now);
                junctionRepository.save(j);

                Map<String, Object> payload = toJunctionPayload(j, Math.round(distMeters));
                log.info("[MODULE-1 ESP32] Clearing {} -> CLEAR (distance={}m)", j.getJunctionCode(), Math.round(distMeters));
                broadcastJunctionState(j, payload);
            }
        }
        return triggeredList;
    }

    @Transactional
    public void clearJunctionsForTrip(Long tripId) {
        if (tripId == null) return;
        Instant now = Instant.now();
        for (Junction j : junctionRepository.findByActiveTripId(tripId)) {
            j.setTriggered(false);
            j.setActiveCommand("CLEAR");
            j.setActiveTripId(null);
            j.setLastUpdatedAt(now);
            junctionRepository.save(j);
            broadcastJunctionState(j, toJunctionPayload(j, null));
        }
    }

    @Transactional
    public Junction manualTestTrigger(String code, boolean trigger) {
        Junction j = junctionRepository.findByJunctionCodeIgnoreCase(code.trim())
                .orElseThrow(() -> new IllegalArgumentException("Unknown junction code: " + code));
        Instant now = Instant.now();
        j.setTriggered(trigger);
        j.setActiveCommand(trigger ? "TRIGGER:" + j.getJunctionCode() : "CLEAR");
        j.setActiveTripId(trigger ? -999L : null);
        j.setLastUpdatedAt(now);
        if (trigger) j.setLastTriggeredAt(now);
        Junction saved = junctionRepository.save(j);
        broadcastJunctionState(saved, toJunctionPayload(saved, trigger ? 0L : null));
        return saved;
    }

    @Transactional
    public Junction createOrUpdateJunction(String code, String name, String roadName,
                                           double lat, double lon, String esp32Address, Double radiusMeters) {
        String cleanCode = code.trim().toUpperCase(Locale.ROOT);
        Junction j = junctionRepository.findByJunctionCodeIgnoreCase(cleanCode)
                .orElseGet(() -> new Junction(cleanCode, name, roadName, lat, lon, esp32Address));
        j.setName(name);
        j.setRoadName(roadName);
        j.setLatitude(lat);
        j.setLongitude(lon);
        j.setEsp32Address(esp32Address);
        if (radiusMeters != null && radiusMeters > 20) {
            j.setTriggerRadiusMeters(radiusMeters);
        }
        j.setLastUpdatedAt(Instant.now());
        Junction saved = junctionRepository.save(j);
        broadcastJunctionState(saved, toJunctionPayload(saved, null));
        return saved;
    }

    public Map<String, Object> toJunctionPayload(Junction j, Long distanceMeters) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", j.getId());
        map.put("junctionCode", j.getJunctionCode());
        map.put("name", j.getName());
        map.put("roadName", j.getRoadName());
        map.put("latitude", j.getLatitude());
        map.put("longitude", j.getLongitude());
        map.put("esp32Address", j.getEsp32Address());
        map.put("triggerRadiusMeters", j.getTriggerRadiusMeters());
        map.put("triggered", j.isTriggered());
        map.put("command", j.getActiveCommand());
        map.put("activeTripId", j.getActiveTripId());
        if (distanceMeters != null) {
            map.put("distanceMeters", distanceMeters);
        }
        map.put("lastTriggeredAt", j.getLastTriggeredAt());
        map.put("lastUpdatedAt", j.getLastUpdatedAt());
        return map;
    }

    private void broadcastJunctionState(Junction j, Map<String, Object> payload) {
        messagingTemplate.convertAndSend("/topic/junctions/" + j.getJunctionCode(), payload);
        messagingTemplate.convertAndSend("/topic/junctions/all", payload);
    }
}
