package com.clearpath.service;

import com.clearpath.dto.AlertResponseDto;
import com.clearpath.geo.RoadNetworkService;
import com.clearpath.geo.SpatialMathService;
import com.clearpath.model.AmbulanceDriver;
import com.clearpath.model.Civilian;
import com.clearpath.model.CivilianLocationPing;
import com.clearpath.model.LocationPing;
import com.clearpath.model.Officer;
import com.clearpath.model.Trip;
import com.clearpath.model.enums.TripStatus;
import com.clearpath.repository.CivilianLocationPingRepository;
import com.clearpath.repository.LocationPingRepository;
import com.clearpath.repository.TripRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class TripService {

    private static final Logger log = LoggerFactory.getLogger(TripService.class);
    public static final long TRIP_SILENCE_TIMEOUT_SECONDS = 180L; // 3 minutes without GPS updates
    public static final double OFF_ROUTE_REROUTE_KM = 0.25;

    private final TripRepository tripRepository;
    private final LocationPingRepository locationPingRepository;
    private final CivilianLocationPingRepository civilianLocationPingRepository;
    private final RoadNetworkService roadNetworkService;
    private final SpatialMathService spatialMathService;
    private final JunctionService junctionService;
    private final SimpMessagingTemplate messagingTemplate;
    private final ObjectMapper objectMapper;

    // Tracks who currently holds an active alert for each trip so passed users receive ALERT_CLEARED automatically
    private final Map<Long, Set<String>> notifiedOfficersByTrip = new ConcurrentHashMap<>();
    private final Map<Long, Set<String>> notifiedCiviliansByTrip = new ConcurrentHashMap<>();

    public TripService(
            TripRepository tripRepository,
            LocationPingRepository locationPingRepository,
            CivilianLocationPingRepository civilianLocationPingRepository,
            RoadNetworkService roadNetworkService,
            SpatialMathService spatialMathService,
            JunctionService junctionService,
            SimpMessagingTemplate messagingTemplate,
            ObjectMapper objectMapper
    ) {
        this.tripRepository = tripRepository;
        this.locationPingRepository = locationPingRepository;
        this.civilianLocationPingRepository = civilianLocationPingRepository;
        this.roadNetworkService = roadNetworkService;
        this.spatialMathService = spatialMathService;
        this.junctionService = junctionService;
        this.messagingTemplate = messagingTemplate;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public Map<String, Object> startTrip(
            AmbulanceDriver driver,
            double originLat,
            double originLon,
            String hospitalName,
            String hospitalAddress,
            double hospitalLat,
            double hospitalLon,
            String ambulanceType,
            String ambulancePlate,
            String patientName,
            Integer patientAge,
            String patientCondition,
            String patientSeverity,
            String patientNotes
    ) {
        // End any stale active trip for the same driver
        tripRepository.findFirstByDriverAndStatusOrderByStartedAtDesc(driver, TripStatus.ACTIVE)
                .ifPresent(old -> completeOrCancelTrip(old, TripStatus.COMPLETED));

        String originRoad = roadNetworkService.resolveRoadName(originLat, originLon);
        List<List<Double>> routeCoords = roadNetworkService.resolveRouteBetweenPoints(
                originLat, originLon, hospitalLat, hospitalLon);
        double totalKm = spatialMathService.remainingRouteDistanceKm(routeCoords, 0, originLat, originLon);
        long etaSeconds = spatialMathService.estimateEtaSeconds(totalKm);
        double initialHeading = computeHeading(originLat, originLon, routeCoords, 0, hospitalLat, hospitalLon);

        Trip trip = new Trip();
        trip.setDriver(driver);
        trip.setAmbulanceType(ambulanceType != null && !ambulanceType.isBlank() ? ambulanceType : driver.getAmbulanceType());
        trip.setAmbulancePlate(ambulancePlate != null && !ambulancePlate.isBlank() ? ambulancePlate : driver.getVehiclePlate());
        trip.setOriginRoadName(originRoad);
        trip.setOriginLat(originLat);
        trip.setOriginLon(originLon);
        trip.setHospitalName(hospitalName);
        trip.setHospitalAddress(hospitalAddress);
        trip.setHospitalLat(hospitalLat);
        trip.setHospitalLon(hospitalLon);
        trip.setPatientName(trimOrNull(patientName));
        trip.setPatientAge(patientAge);
        trip.setPatientCondition(trimOrNull(patientCondition));
        trip.setPatientSeverity(patientSeverity != null && !patientSeverity.isBlank() ? patientSeverity.toUpperCase(Locale.ROOT) : "CRITICAL");
        trip.setPatientNotes(trimOrNull(patientNotes));
        trip.setCurrentLat(originLat);
        trip.setCurrentLon(originLon);
        trip.setHeadingDeg(initialHeading);
        trip.setCurrentRoadName(originRoad);
        trip.setCurrentRouteIndex(0);
        trip.setRouteCoordsJson(serializeRouteCoords(routeCoords));
        trip.setTotalDistanceKm(totalKm);
        trip.setRemainingDistanceKm(totalKm);
        trip.setEtaSeconds(etaSeconds);
        trip.setStatus(TripStatus.ACTIVE);
        Instant now = Instant.now();
        trip.setStartedAt(now);
        trip.setLastLocationAt(now);

        Trip saved = tripRepository.save(trip);
        DispatchSummary summary = dispatchRouteCorridorAlerts(saved, routeCoords);
        List<List<Double>> forwardSlice = spatialMathService.sliceForwardRoute(routeCoords, 0, originLat, originLon);
        List<Map<String, Object>> triggeredJunctions = junctionService.evaluateJunctionsForAmbulance(
                saved.getId(), forwardSlice, originLat, originLon);

        Map<String, Object> dto = toDriverTripDto(saved, routeCoords, summary, triggeredJunctions);
        messagingTemplate.convertAndSend("/topic/hospital/trips", dto);
        return dto;
    }

    @Transactional
    public Map<String, Object> updateLiveLocation(AmbulanceDriver driver, Long tripId, double lat, double lon, Double headingOverride) {
        Trip trip = tripRepository.findById(tripId)
                .orElseThrow(() -> new IllegalArgumentException("Trip not found: " + tripId));

        if (!trip.getDriver().getId().equals(driver.getId())) {
            throw new IllegalStateException("Only the assigned ambulance driver can update this trip's GPS.");
        }
        if (trip.getStatus() != TripStatus.ACTIVE) {
            throw new IllegalStateException("This trip is no longer active.");
        }

        List<List<Double>> routeCoords = parseRouteCoords(trip.getRouteCoordsJson());
        double distOffRouteKm = spatialMathService.distanceToPolylineKm(routeCoords, lat, lon);
        int routeIdx = trip.getCurrentRouteIndex() != null ? trip.getCurrentRouteIndex() : 0;

        // Only re-call OSRM if ambulance deviated significantly (>250 m off route)
        if (routeCoords.size() < 2 || distOffRouteKm > OFF_ROUTE_REROUTE_KM) {
            routeCoords = roadNetworkService.resolveRouteBetweenPoints(lat, lon, trip.getHospitalLat(), trip.getHospitalLon());
            routeIdx = 0;
            trip.setRouteCoordsJson(serializeRouteCoords(routeCoords));
        } else {
            int closestIdx = spatialMathService.findClosestSegmentIndex(routeCoords, lat, lon);
            routeIdx = Math.max(routeIdx, closestIdx);
        }

        double heading = (headingOverride != null && !Double.isNaN(headingOverride))
                ? headingOverride
                : computeHeading(lat, lon, routeCoords, routeIdx, trip.getHospitalLat(), trip.getHospitalLon());

        double remainingKm = spatialMathService.remainingRouteDistanceKm(routeCoords, routeIdx, lat, lon);
        long etaSec = spatialMathService.estimateEtaSeconds(remainingKm);
        String roadName = roadNetworkService.resolveRoadName(lat, lon);

        trip.setCurrentLat(lat);
        trip.setCurrentLon(lon);
        trip.setHeadingDeg(heading);
        trip.setCurrentRoadName(roadName);
        trip.setCurrentRouteIndex(routeIdx);
        trip.setRemainingDistanceKm(remainingKm);
        trip.setEtaSeconds(etaSec);
        trip.setLastLocationAt(Instant.now());

        Trip saved = tripRepository.save(trip);
        DispatchSummary summary = dispatchRouteCorridorAlerts(saved, routeCoords);
        List<List<Double>> forwardSlice = spatialMathService.sliceForwardRoute(routeCoords, routeIdx, lat, lon);
        List<Map<String, Object>> triggeredJunctions = junctionService.evaluateJunctionsForAmbulance(
                saved.getId(), forwardSlice, lat, lon);

        Map<String, Object> dto = toDriverTripDto(saved, routeCoords, summary, triggeredJunctions);
        messagingTemplate.convertAndSend("/topic/trips/" + saved.getId(), dto);
        messagingTemplate.convertAndSend("/topic/hospital/trips", dto);
        return dto;
    }

    @Transactional
    public Map<String, Object> endTrip(AmbulanceDriver driver, Long tripId, TripStatus targetStatus) {
        Trip trip = tripRepository.findById(tripId)
                .orElseThrow(() -> new IllegalArgumentException("Trip not found: " + tripId));
        if (!trip.getDriver().getId().equals(driver.getId())) {
            throw new IllegalStateException("Only the assigned ambulance driver can end this trip.");
        }
        Trip completed = completeOrCancelTrip(trip, targetStatus);
        List<List<Double>> routeCoords = parseRouteCoords(completed.getRouteCoordsJson());
        return toDriverTripDto(completed, routeCoords, new DispatchSummary(0, 0), Collections.emptyList());
    }

    public Optional<Map<String, Object>> getActiveTripForDriver(AmbulanceDriver driver) {
        return tripRepository.findFirstByDriverAndStatusOrderByStartedAtDesc(driver, TripStatus.ACTIVE)
                .map(t -> {
                    List<List<Double>> route = parseRouteCoords(t.getRouteCoordsJson());
                    return toDriverTripDto(t, route, new DispatchSummary(
                            notifiedOfficersByTrip.getOrDefault(t.getId(), Collections.emptySet()).size(),
                            notifiedCiviliansByTrip.getOrDefault(t.getId(), Collections.emptySet()).size()
                    ), Collections.emptyList());
                });
    }

    /**
     * Hospital / Police read view of all active ambulance trips (includes severity & route; hides full patient info from Civilians).
     */
    public List<Map<String, Object>> listActiveTrips() {
        return listActiveTripsForHospital(null);
    }

    public List<Map<String, Object>> listActiveTripsForHospital(String hospitalFilter) {
        String normFilter = hospitalFilter != null ? hospitalFilter.trim().toLowerCase(Locale.ROOT) : "";
        return tripRepository.findByStatusOrderByStartedAtDesc(TripStatus.ACTIVE).stream()
                .filter(t -> normFilter.isBlank() || matchesHospitalFilter(t.getHospitalName(), normFilter))
                .map(t -> toDriverTripDto(t, parseRouteCoords(t.getRouteCoordsJson()),
                        new DispatchSummary(
                                notifiedOfficersByTrip.getOrDefault(t.getId(), Collections.emptySet()).size(),
                                notifiedCiviliansByTrip.getOrDefault(t.getId(), Collections.emptySet()).size()
                        ), Collections.emptyList()))
                .toList();
    }

    public List<Map<String, Object>> listRecentCompletedTripsForHospital(String hospitalFilter) {
        String normFilter = hospitalFilter != null ? hospitalFilter.trim().toLowerCase(Locale.ROOT) : "";
        return tripRepository.findTop12ByStatusNotOrderByCompletedAtDesc(TripStatus.ACTIVE).stream()
                .filter(t -> normFilter.isBlank() || matchesHospitalFilter(t.getHospitalName(), normFilter))
                .map(t -> toDriverTripDto(t, Collections.emptyList(), new DispatchSummary(0, 0), Collections.emptyList()))
                .toList();
    }

    @Transactional
    public Map<String, Object> acknowledgeHospitalEr(Long tripId, String hospitalName, String bayNote) {
        Trip trip = tripRepository.findById(tripId)
                .orElseThrow(() -> new IllegalArgumentException("Trip not found: " + tripId));
        trip.setErAcknowledged(true);
        trip.setErAckBy(hospitalName);
        trip.setErAckAt(Instant.now());
        trip.setErBayNote(bayNote);
        Trip saved = tripRepository.save(trip);

        Map<String, Object> dto = toDriverTripDto(saved, parseRouteCoords(saved.getRouteCoordsJson()),
                new DispatchSummary(
                        notifiedOfficersByTrip.getOrDefault(saved.getId(), Collections.emptySet()).size(),
                        notifiedCiviliansByTrip.getOrDefault(saved.getId(), Collections.emptySet()).size()
                ), Collections.emptyList());
        messagingTemplate.convertAndSend("/topic/trips/" + saved.getId(), dto);
        messagingTemplate.convertAndSend("/topic/hospital/trips", dto);
        return dto;
    }

    private boolean matchesHospitalFilter(String tripHospital, String normFilter) {
        if (tripHospital == null) return false;
        String lower = tripHospital.trim().toLowerCase(Locale.ROOT);
        if (lower.contains(normFilter) || normFilter.contains(lower)) return true;
        // Match primary hospital keyword (e.g. "apollo", "kauvery", "srmc")
        String firstWord = normFilter.split("\\s+")[0];
        return firstWord.length() >= 4 && lower.contains(firstWord);
    }

    /**
     * Used by AlertController.getActiveAlerts polling fallback so Civilians automatically receive
     * privacy-safe active Trip alerts without any patient details.
     */
    public List<AlertResponseDto> getActiveTripAlertsForCivilian(Civilian civilian) {
        Optional<CivilianLocationPing> pingOpt = civilianLocationPingRepository.findByCivilian(civilian);
        if (pingOpt.isEmpty() || !pingOpt.get().isActive()) {
            return Collections.emptyList();
        }
        CivilianLocationPing civPing = pingOpt.get();
        Instant now = Instant.now();
        if (civPing.getUpdatedAt() != null && civPing.getUpdatedAt().isBefore(now.minusSeconds(90))) {
            return Collections.emptyList();
        }

        List<AlertResponseDto> results = new ArrayList<>();
        for (Trip trip : tripRepository.findByStatusOrderByStartedAtDesc(TripStatus.ACTIVE)) {
            if (civilian.getLastLoginAt() != null && trip.getStartedAt().isBefore(civilian.getLastLoginAt())) {
                continue;
            }
            List<List<Double>> routeCoords = parseRouteCoords(trip.getRouteCoordsJson());
            int idx = trip.getCurrentRouteIndex() != null ? trip.getCurrentRouteIndex() : 0;
            SpatialMathService.TargetCheckResult eval = spatialMathService.evaluateRouteCorridorTarget(
                    routeCoords, idx, trip.getCurrentLat(), trip.getCurrentLon(),
                    civPing.getLatitude(), civPing.getLongitude(),
                    SpatialMathService.CIVILIAN_TARGET_RADIUS_KM,
                    SpatialMathService.CORRIDOR_HALF_WIDTH_KM
            );
            if (eval.isEligible()) {
                List<List<Double>> forwardSlice = spatialMathService.sliceForwardRoute(
                        routeCoords, idx, trip.getCurrentLat(), trip.getCurrentLon());
                AmbulanceDriver d = trip.getDriver();
                AlertResponseDto.SenderInfo senderInfo = new AlertResponseDto.SenderInfo(
                        d.getId(),
                        d.getDriverId(),
                        "Ambulance " + (trip.getAmbulancePlate() != null ? trip.getAmbulancePlate() : d.getDriverId()),
                        "En route to " + trip.getHospitalName(),
                        trip.getAmbulancePlate(),
                        trip.getHospitalName(),
                        null,
                        "/images/badge-avatar.svg"
                );
                String originRoad = trip.getCurrentRoadName() != null ? trip.getCurrentRoadName() : trip.getOriginRoadName();
                results.add(new AlertResponseDto(
                        -trip.getId(),
                        senderInfo,
                        (originRoad != null ? originRoad : "Active Route") + " -> " + trip.getHospitalName(),
                        trip.getCurrentLat(),
                        trip.getCurrentLon(),
                        trip.getHeadingDeg(),
                        spatialMathService.degreesToCompass(trip.getHeadingDeg()),
                        trip.getAmbulanceType(),
                        trip.getAmbulancePlate(),
                        "ACTIVE",
                        eval.distanceKm(),
                        eval.bearingDeg(),
                        Collections.emptyList(), // Zero patient/clinical details exposed to Civilians
                        trip.getStartedAt(),
                        now.plusSeconds(90),
                        0,
                        0,
                        1,
                        forwardSlice,
                        spatialMathService.estimateEtaSeconds(eval.distanceKm())
                ));
            }
        }
        return results;
    }

    /**
     * Used by AlertController.getActiveAlerts polling fallback for Traffic Police ahead on the trip corridor.
     */
    public List<AlertResponseDto> getActiveTripAlertsForOfficer(Officer officer) {
        Optional<LocationPing> pingOpt = locationPingRepository.findByOfficer(officer);
        if (pingOpt.isEmpty()) {
            return Collections.emptyList();
        }
        LocationPing op = pingOpt.get();
        Instant now = Instant.now();
        if (op.getUpdatedAt() != null && op.getUpdatedAt().isBefore(now.minusSeconds(90))) {
            return Collections.emptyList();
        }

        List<AlertResponseDto> results = new ArrayList<>();
        for (Trip trip : tripRepository.findByStatusOrderByStartedAtDesc(TripStatus.ACTIVE)) {
            List<List<Double>> routeCoords = parseRouteCoords(trip.getRouteCoordsJson());
            int idx = trip.getCurrentRouteIndex() != null ? trip.getCurrentRouteIndex() : 0;
            SpatialMathService.TargetCheckResult eval = spatialMathService.evaluateRouteCorridorTarget(
                    routeCoords, idx, trip.getCurrentLat(), trip.getCurrentLon(),
                    op.getLatitude(), op.getLongitude(),
                    SpatialMathService.MAX_TARGET_RADIUS_KM,
                    SpatialMathService.CORRIDOR_HALF_WIDTH_KM
            );
            if (eval.isEligible()) {
                List<List<Double>> forwardSlice = spatialMathService.sliceForwardRoute(
                        routeCoords, idx, trip.getCurrentLat(), trip.getCurrentLon());
                AmbulanceDriver d = trip.getDriver();
                AlertResponseDto.SenderInfo senderInfo = new AlertResponseDto.SenderInfo(
                        d.getId(),
                        d.getDriverId(),
                        "Ambulance " + (trip.getAmbulancePlate() != null ? trip.getAmbulancePlate() : d.getDriverId()),
                        "Priority: " + trip.getPatientSeverity(),
                        trip.getAmbulancePlate(),
                        trip.getHospitalName(),
                        d.getPhone(),
                        "/images/badge-avatar.svg"
                );
                String originRoad = trip.getCurrentRoadName() != null ? trip.getCurrentRoadName() : trip.getOriginRoadName();
                results.add(new AlertResponseDto(
                        -trip.getId(),
                        senderInfo,
                        (originRoad != null ? originRoad : "Active Route") + " -> " + trip.getHospitalName(),
                        trip.getCurrentLat(),
                        trip.getCurrentLon(),
                        trip.getHeadingDeg(),
                        spatialMathService.degreesToCompass(trip.getHeadingDeg()),
                        trip.getAmbulanceType(),
                        trip.getAmbulancePlate(),
                        "ACTIVE",
                        eval.distanceKm(),
                        eval.bearingDeg(),
                        List.of("Hospital: " + trip.getHospitalName(), "Severity: " + trip.getPatientSeverity()),
                        trip.getStartedAt(),
                        now.plusSeconds(90),
                        notifiedOfficersByTrip.getOrDefault(trip.getId(), Collections.emptySet()).size(),
                        0,
                        notifiedCiviliansByTrip.getOrDefault(trip.getId(), Collections.emptySet()).size(),
                        forwardSlice,
                        spatialMathService.estimateEtaSeconds(eval.distanceKm())
                ));
            }
        }
        return results;
    }

    @Scheduled(fixedRate = 15000)
    @Transactional
    public void expireSilentTrips() {
        Instant cutoff = Instant.now().minusSeconds(TRIP_SILENCE_TIMEOUT_SECONDS);
        for (Trip trip : tripRepository.findByStatusOrderByStartedAtDesc(TripStatus.ACTIVE)) {
            if (trip.getLastLocationAt() != null && trip.getLastLocationAt().isBefore(cutoff)) {
                log.info("Auto-completing silent ambulance trip #{} after {}s without GPS update",
                        trip.getId(), TRIP_SILENCE_TIMEOUT_SECONDS);
                completeOrCancelTrip(trip, TripStatus.COMPLETED);
            }
        }
    }

    private Trip completeOrCancelTrip(Trip trip, TripStatus status) {
        trip.setStatus(status);
        trip.setCompletedAt(Instant.now());
        Trip saved = tripRepository.save(trip);
        junctionService.clearJunctionsForTrip(saved.getId());

        Map<String, Object> clearedPayload = Map.of(
                "type", "ALERT_CLEARED",
                "alertId", -saved.getId(),
                "tripId", saved.getId(),
                "status", status.name(),
                "message", "Ambulance trip completed. Route is clear."
        );

        Set<String> prevOfficers = notifiedOfficersByTrip.remove(saved.getId());
        if (prevOfficers != null) {
            prevOfficers.forEach(oid -> messagingTemplate.convertAndSendToUser(oid, "/queue/alerts", clearedPayload));
        }
        Set<String> prevCivs = notifiedCiviliansByTrip.remove(saved.getId());
        if (prevCivs != null) {
            prevCivs.forEach(ck -> messagingTemplate.convertAndSendToUser("CIV:" + ck, "/queue/alerts", clearedPayload));
        }
        messagingTemplate.convertAndSend("/topic/alerts/global", clearedPayload);
        messagingTemplate.convertAndSend("/topic/trips/" + saved.getId(), clearedPayload);
        messagingTemplate.convertAndSend("/topic/hospital/trips", clearedPayload);
        return saved;
    }

    private record DispatchSummary(int officersNotified, int civiliansNotified) {}

    private DispatchSummary dispatchRouteCorridorAlerts(Trip trip, List<List<Double>> routeCoords) {
        double ambLat = trip.getCurrentLat();
        double ambLon = trip.getCurrentLon();
        int routeIdx = trip.getCurrentRouteIndex() != null ? trip.getCurrentRouteIndex() : 0;
        List<List<Double>> forwardSlice = spatialMathService.sliceForwardRoute(routeCoords, routeIdx, ambLat, ambLon);
        Instant recentThreshold = Instant.now().minusSeconds(90);
        Instant expiresAt = Instant.now().plusSeconds(90);
        String originRoad = trip.getCurrentRoadName() != null ? trip.getCurrentRoadName() : trip.getOriginRoadName();

        // 1. Evaluate On-Duty Police Officers within 5 km forward route corridor
        SpatialMathService.BoundingBox policeBox = spatialMathService.calculateBoundingBox(
                ambLat, ambLon, SpatialMathService.MAX_TARGET_RADIUS_KM + 0.5);
        List<LocationPing> officerCandidates = locationPingRepository.findOnDutyCandidatesInBoundingBox(
                -1L, policeBox.minLat(), policeBox.maxLat(), policeBox.minLon(), policeBox.maxLon(), recentThreshold);

        Set<String> nextOfficers = new HashSet<>();
        for (LocationPing op : officerCandidates) {
            SpatialMathService.TargetCheckResult eval = spatialMathService.evaluateRouteCorridorTarget(
                    routeCoords, routeIdx, ambLat, ambLon, op.getLatitude(), op.getLongitude(),
                    SpatialMathService.MAX_TARGET_RADIUS_KM, SpatialMathService.CORRIDOR_HALF_WIDTH_KM);
            if (eval.isEligible()) {
                String officerId = op.getOfficer().getOfficerId();
                nextOfficers.add(officerId);
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("type", "AMBULANCE_APPROACHING");
                payload.put("source", "TRIP");
                payload.put("alertId", -trip.getId());
                payload.put("tripId", trip.getId());
                payload.put("roadName", (originRoad != null ? originRoad : "Active Corridor") + " -> " + trip.getHospitalName());
                payload.put("hospitalName", trip.getHospitalName());
                payload.put("latitude", ambLat);
                payload.put("longitude", ambLon);
                payload.put("headingDeg", trip.getHeadingDeg());
                payload.put("compassDirection", spatialMathService.degreesToCompass(trip.getHeadingDeg()));
                payload.put("ambulanceType", trip.getAmbulanceType());
                payload.put("ambulancePlate", trip.getAmbulancePlate());
                payload.put("status", "ACTIVE");
                payload.put("distanceKm", eval.distanceKm());
                payload.put("etaSeconds", spatialMathService.estimateEtaSeconds(eval.distanceKm()));
                payload.put("connectingRoads", List.of(
                        "Hospital: " + trip.getHospitalName(),
                        "Severity: " + trip.getPatientSeverity()
                ));
                payload.put("routeCoords", forwardSlice);
                payload.put("sender", Map.of(
                        "officerId", trip.getDriver().getDriverId(),
                        "name", "Ambulance " + (trip.getAmbulancePlate() != null ? trip.getAmbulancePlate() : trip.getDriver().getDriverId()),
                        "badgeNumber", trip.getAmbulancePlate() != null ? trip.getAmbulancePlate() : "108",
                        "station", trip.getHospitalName()
                ));
                payload.put("expiresAt", expiresAt.toString());
                messagingTemplate.convertAndSendToUser(officerId, "/queue/alerts", payload);
            }
        }

        // Automatically clear officers that the ambulance has already passed
        Set<String> prevOfficers = notifiedOfficersByTrip.put(trip.getId(), nextOfficers);
        if (prevOfficers != null) {
            Map<String, Object> cleared = Map.of(
                    "type", "ALERT_CLEARED",
                    "alertId", -trip.getId(),
                    "tripId", trip.getId(),
                    "status", "PASSED",
                    "message", "Ambulance has passed your post."
            );
            for (String oid : prevOfficers) {
                if (!nextOfficers.contains(oid)) {
                    messagingTemplate.convertAndSendToUser(oid, "/queue/alerts", cleared);
                }
            }
        }

        // 2. Evaluate Active Civilians within 1.5 km forward route corridor (STRICT PRIVACY: NO PATIENT DETAILS)
        SpatialMathService.BoundingBox civBox = spatialMathService.calculateBoundingBox(
                ambLat, ambLon, SpatialMathService.CIVILIAN_TARGET_RADIUS_KM + 0.3);
        List<CivilianLocationPing> civCandidates = civilianLocationPingRepository.findActiveCiviliansInBoundingBox(
                civBox.minLat(), civBox.maxLat(), civBox.minLon(), civBox.maxLon(), recentThreshold);

        Set<String> nextCivs = new HashSet<>();
        String approachingFrom = spatialMathService.degreesToCompass(
                (trip.getHeadingDeg() != null ? trip.getHeadingDeg() : 0.0) + 180.0);
        String compassDir = spatialMathService.degreesToCompass(
                trip.getHeadingDeg() != null ? trip.getHeadingDeg() : 0.0);

        for (CivilianLocationPing cp : civCandidates) {
            if (cp.getCivilian().getLastLoginAt() != null
                    && trip.getStartedAt().isBefore(cp.getCivilian().getLastLoginAt())) {
                continue;
            }
            SpatialMathService.TargetCheckResult eval = spatialMathService.evaluateRouteCorridorTarget(
                    routeCoords, routeIdx, ambLat, ambLon, cp.getLatitude(), cp.getLongitude(),
                    SpatialMathService.CIVILIAN_TARGET_RADIUS_KM, SpatialMathService.CORRIDOR_HALF_WIDTH_KM);
            if (eval.isEligible()) {
                String civKey = cp.getCivilian().getPrincipalKey();
                nextCivs.add(civKey);
                long distMeters = Math.round(eval.distanceKm() * 1000.0);
                long etaSeconds = spatialMathService.estimateEtaSeconds(eval.distanceKm());
                Map<String, Object> civPayload = new LinkedHashMap<>();
                civPayload.put("type", "AMBULANCE_APPROACHING");
                civPayload.put("source", "TRIP");
                civPayload.put("alertId", -trip.getId());
                civPayload.put("tripId", trip.getId());
                civPayload.put("message", String.format(Locale.ROOT,
                        "Ambulance from %s is going to %s (%d m away). You are on its path. Move aside safely.",
                        originRoad != null ? originRoad : "nearby road",
                        trip.getHospitalName(),
                        distMeters));
                civPayload.put("distance", distMeters);
                civPayload.put("distanceKm", eval.distanceKm());
                civPayload.put("etaSeconds", etaSeconds);
                civPayload.put("direction", compassDir);
                civPayload.put("approachingFrom", approachingFrom);
                civPayload.put("roadName", (originRoad != null ? originRoad : "Route") + " -> " + trip.getHospitalName());
                civPayload.put("hospitalName", trip.getHospitalName());
                civPayload.put("headingDeg", trip.getHeadingDeg());
                civPayload.put("ambulanceLat", ambLat);
                civPayload.put("ambulanceLon", ambLon);
                civPayload.put("status", "APPROACHING");
                civPayload.put("createdAt", trip.getStartedAt().toString());
                civPayload.put("expiresAt", expiresAt.toString());
                civPayload.put("routeCoords", forwardSlice);
                messagingTemplate.convertAndSendToUser("CIV:" + civKey, "/queue/alerts", civPayload);
            }
        }

        // Automatically clear civilians once ambulance passes them
        Set<String> prevCivs = notifiedCiviliansByTrip.put(trip.getId(), nextCivs);
        if (prevCivs != null) {
            Map<String, Object> cleared = Map.of(
                    "type", "ALERT_CLEARED",
                    "alertId", -trip.getId(),
                    "tripId", trip.getId(),
                    "status", "PASSED",
                    "message", "Ambulance has passed. Route clear."
            );
            for (String ck : prevCivs) {
                if (!nextCivs.contains(ck)) {
                    messagingTemplate.convertAndSendToUser("CIV:" + ck, "/queue/alerts", cleared);
                }
            }
        }

        return new DispatchSummary(nextOfficers.size(), nextCivs.size());
    }

    private Map<String, Object> toDriverTripDto(
            Trip trip,
            List<List<Double>> routeCoords,
            DispatchSummary summary,
            List<Map<String, Object>> triggeredJunctions
    ) {
        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("tripId", trip.getId());
        dto.put("status", trip.getStatus().name());
        dto.put("driverId", trip.getDriver().getDriverId());
        dto.put("driverName", trip.getDriver().getName());
        dto.put("driverPhone", trip.getDriver().getPhone());
        dto.put("ambulanceType", trip.getAmbulanceType());
        dto.put("ambulancePlate", trip.getAmbulancePlate());
        dto.put("originRoadName", trip.getOriginRoadName());
        dto.put("originLat", trip.getOriginLat());
        dto.put("originLon", trip.getOriginLon());
        dto.put("hospitalName", trip.getHospitalName());
        dto.put("hospitalAddress", trip.getHospitalAddress());
        dto.put("hospitalLat", trip.getHospitalLat());
        dto.put("hospitalLon", trip.getHospitalLon());
        dto.put("currentLat", trip.getCurrentLat());
        dto.put("currentLon", trip.getCurrentLon());
        dto.put("headingDeg", trip.getHeadingDeg());
        dto.put("currentRoadName", trip.getCurrentRoadName());
        dto.put("currentRouteIndex", trip.getCurrentRouteIndex());
        dto.put("totalDistanceKm", trip.getTotalDistanceKm());
        dto.put("remainingDistanceKm", trip.getRemainingDistanceKm());
        dto.put("etaSeconds", trip.getEtaSeconds());
        dto.put("routeCoords", routeCoords);
        dto.put("officersNotified", summary.officersNotified());
        dto.put("civiliansNotified", summary.civiliansNotified());
        dto.put("triggeredJunctions", triggeredJunctions);
        dto.put("startedAt", trip.getStartedAt());
        dto.put("lastLocationAt", trip.getLastLocationAt());
        dto.put("completedAt", trip.getCompletedAt());
        dto.put("erAcknowledged", trip.isErAcknowledged());
        dto.put("erAckBy", trip.getErAckBy());
        dto.put("erAckAt", trip.getErAckAt());
        dto.put("erBayNote", trip.getErBayNote());

        // Patient summary is returned ONLY to Driver/Hospital endpoints, never to Civilians
        Map<String, Object> patient = new LinkedHashMap<>();
        patient.put("name", trip.getPatientName());
        patient.put("age", trip.getPatientAge());
        patient.put("condition", trip.getPatientCondition());
        patient.put("severity", trip.getPatientSeverity());
        patient.put("notes", trip.getPatientNotes());
        dto.put("patient", patient);
        return dto;
    }

    private double computeHeading(double lat, double lon, List<List<Double>> routeCoords, int idx, double destLat, double destLon) {
        if (routeCoords != null && routeCoords.size() > idx + 1) {
            List<Double> next = routeCoords.get(idx + 1);
            if (spatialMathService.calculateDistanceKm(lat, lon, next.get(0), next.get(1)) > 0.005) {
                return spatialMathService.calculateBearing(lat, lon, next.get(0), next.get(1));
            }
        }
        return spatialMathService.calculateBearing(lat, lon, destLat, destLon);
    }

    private String trimOrNull(String v) {
        if (v == null) return null;
        String t = v.trim();
        return t.isBlank() ? null : t;
    }

    private String serializeRouteCoords(List<List<Double>> routeCoords) {
        if (routeCoords == null || routeCoords.isEmpty()) return null;
        try {
            return objectMapper.writeValueAsString(routeCoords);
        } catch (Exception e) {
            return null;
        }
    }

    private List<List<Double>> parseRouteCoords(String json) {
        if (json == null || json.isBlank()) return Collections.emptyList();
        try {
            return objectMapper.readValue(json, new TypeReference<List<List<Double>>>() {});
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }
}
