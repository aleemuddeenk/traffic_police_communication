package com.clearpath.service;

import com.clearpath.dto.AlertAckResponseDto;
import com.clearpath.dto.AlertResponseDto;
import com.clearpath.dto.CreateAlertRequest;
import com.clearpath.geo.RoadNetworkService;
import com.clearpath.geo.SpatialMathService;
import com.clearpath.model.AlertRecipient;
import com.clearpath.model.AmbulanceAlert;
import com.clearpath.model.Civilian;
import com.clearpath.model.CivilianLocationPing;
import com.clearpath.model.LocationPing;
import com.clearpath.model.Officer;
import com.clearpath.model.enums.AlertStatus;
import com.clearpath.model.enums.RecipientStatus;
import com.clearpath.repository.AlertRecipientRepository;
import com.clearpath.repository.AmbulanceAlertRepository;
import com.clearpath.repository.CivilianLocationPingRepository;
import com.clearpath.repository.LocationPingRepository;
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
import java.util.stream.Collectors;

@Service
public class AlertService {

    private static final Logger log = LoggerFactory.getLogger(AlertService.class);
    public static final long ALERT_LIFETIME_SECONDS = 60L;

    private final AmbulanceAlertRepository alertRepository;
    private final AlertRecipientRepository recipientRepository;
    private final LocationPingRepository locationPingRepository;
    private final CivilianLocationPingRepository civilianLocationPingRepository;
    private final SpatialMathService spatialMathService;
    private final RoadNetworkService roadNetworkService;
    private final DutyService dutyService;
    private final RateLimitingService rateLimitingService;
    private final AuditService auditService;
    private final FcmNotificationService fcmNotificationService;
    private final SimpMessagingTemplate messagingTemplate;
    private final ObjectMapper objectMapper;

    public AlertService(
            AmbulanceAlertRepository alertRepository,
            AlertRecipientRepository recipientRepository,
            LocationPingRepository locationPingRepository,
            CivilianLocationPingRepository civilianLocationPingRepository,
            SpatialMathService spatialMathService,
            RoadNetworkService roadNetworkService,
            DutyService dutyService,
            RateLimitingService rateLimitingService,
            AuditService auditService,
            FcmNotificationService fcmNotificationService,
            SimpMessagingTemplate messagingTemplate,
            ObjectMapper objectMapper
    ) {
        this.alertRepository = alertRepository;
        this.recipientRepository = recipientRepository;
        this.locationPingRepository = locationPingRepository;
        this.civilianLocationPingRepository = civilianLocationPingRepository;
        this.spatialMathService = spatialMathService;
        this.roadNetworkService = roadNetworkService;
        this.dutyService = dutyService;
        this.rateLimitingService = rateLimitingService;
        this.auditService = auditService;
        this.fcmNotificationService = fcmNotificationService;
        this.messagingTemplate = messagingTemplate;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public AlertResponseDto triggerAlert(Officer sender, CreateAlertRequest request) {
        if (!dutyService.isOnDuty(sender)) {
            throw new IllegalStateException("Only ON-DUTY officers can spot and trigger ambulance alerts.");
        }

        if (!rateLimitingService.checkAndAcquireAlertTrigger(sender.getOfficerId())) {
            throw new IllegalStateException("Please wait a few seconds before triggering another alert.");
        }

        // Determine heading degrees
        double headingDeg = 0.0;
        if (request.headingDeg() != null) {
            headingDeg = (request.headingDeg() % 360.0 + 360.0) % 360.0;
        } else if (request.compassDirection() != null && !request.compassDirection().isBlank()) {
            headingDeg = spatialMathService.compassToDegrees(request.compassDirection());
        }

        String compassDirection = spatialMathService.degreesToCompass(headingDeg);

        // Reverse-geocode road name and connecting junctions ahead
        String roadName = roadNetworkService.resolveRoadName(request.latitude(), request.longitude());
        List<String> connectingRoads = roadNetworkService.resolveConnectingRoads(
                request.latitude(), request.longitude(), headingDeg, roadName);

        String connectingRoadsJson = null;
        try {
            connectingRoadsJson = objectMapper.writeValueAsString(connectingRoads);
        } catch (Exception e) {
            log.error("Failed to serialize connecting roads", e);
        }

        List<List<Double>> routeCoords = roadNetworkService.resolveForwardRoadRoute(
                request.latitude(), request.longitude(), headingDeg, SpatialMathService.MAX_TARGET_RADIUS_KM);
        String routeCoordsJson = serializeRouteCoords(routeCoords);

        // Create alert entity (active strictly for 1 minute / 60 seconds)
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(ALERT_LIFETIME_SECONDS);
        AmbulanceAlert alert = new AmbulanceAlert(
                sender,
                request.latitude(),
                request.longitude(),
                headingDeg,
                roadName,
                request.ambulanceType() != null && !request.ambulanceType().isBlank() ? request.ambulanceType() : "Emergency Ambulance",
                request.ambulancePlate(),
                expiresAt
        );
        alert.setConnectingRoadsJson(connectingRoadsJson);
        alert.setRouteCoordsJson(routeCoordsJson);
        AmbulanceAlert savedAlert = alertRepository.save(alert);

        DispatchOutcome outcome = dispatchToNearbyRecipientsAndCivilians(
                savedAlert, sender, headingDeg, compassDirection, roadName, connectingRoads, routeCoords, false);

        // Audit log the alert trigger
        Map<String, Object> auditDetails = Map.of(
                "roadName", roadName,
                "headingDeg", headingDeg,
                "compass", compassDirection,
                "notifiedCount", outcome.notifiedOfficerIds().size(),
                "civiliansNotified", outcome.civNotifiedCount(),
                "notifiedOfficers", outcome.notifiedOfficerIds(),
                "connectingRoads", connectingRoads
        );
        auditService.logAction(savedAlert.getId(), "ALERT_TRIGGERED", sender.getOfficerId(), auditDetails);

        return toSenderResponseDto(savedAlert, connectingRoads, outcome.notifiedOfficerIds().size(), 0, outcome.civNotifiedCount(), routeCoords);
    }

    /**
     * Corridor Handoff: when an on-duty police officer ahead spots the moving ambulance passing them,
     * updates the alert's live coordinates, road route, ETA, and notifies remaining drivers ahead.
     */
    @Transactional
    public AlertResponseDto handoffAlert(Officer officer, Long alertId) {
        if (!dutyService.isOnDuty(officer)) {
            throw new IllegalStateException("Only ON-DUTY officers can update an ambulance's live position.");
        }

        AmbulanceAlert alert = alertRepository.findById(alertId)
                .orElseThrow(() -> new IllegalArgumentException("Alert not found: " + alertId));

        Instant now = Instant.now();
        if (alert.getStatus() != AlertStatus.ACTIVE || isAlertExpired(alert, now)) {
            throw new IllegalStateException("This alert has already passed or expired.");
        }

        LocationPing officerPing = locationPingRepository.findByOfficer(officer)
                .orElseThrow(() -> new IllegalStateException("Please confirm your patrol location before updating ambulance position."));

        double newLat = officerPing.getLatitude();
        double newLon = officerPing.getLongitude();
        double headingDeg = alert.getHeadingDeg() != null ? alert.getHeadingDeg() : 0.0;
        String compassDirection = spatialMathService.degreesToCompass(headingDeg);
        String newRoadName = roadNetworkService.resolveRoadName(newLat, newLon);
        List<String> connectingRoads = roadNetworkService.resolveConnectingRoads(newLat, newLon, headingDeg, newRoadName);
        List<List<Double>> routeCoords = roadNetworkService.resolveForwardRoadRoute(
                newLat, newLon, headingDeg, SpatialMathService.MAX_TARGET_RADIUS_KM);

        alert.setLatitude(newLat);
        alert.setLongitude(newLon);
        alert.setRoadName(newRoadName);
        try {
            alert.setConnectingRoadsJson(objectMapper.writeValueAsString(connectingRoads));
        } catch (Exception e) {
            log.debug("Failed to serialize handoff connecting roads", e);
        }
        alert.setRouteCoordsJson(serializeRouteCoords(routeCoords));
        // Refresh 1-minute window since an officer just visually confirmed the ambulance passing this spot
        alert.setExpiresAt(now.plusSeconds(ALERT_LIFETIME_SECONDS));
        AmbulanceAlert updatedAlert = alertRepository.save(alert);

        // Mark this officer's recipient row acknowledged if targeted
        recipientRepository.findByAlertAndOfficer(updatedAlert, officer).ifPresent(recip -> {
            recip.setStatus(RecipientStatus.ACKNOWLEDGED);
            recip.setAcknowledgedAt(now);
            recipientRepository.save(recip);
        });

        DispatchOutcome outcome = dispatchToNearbyRecipientsAndCivilians(
                updatedAlert, officer, headingDeg, compassDirection, newRoadName, connectingRoads, routeCoords, true);

        long totalNotified = recipientRepository.countByAlert(updatedAlert);
        long ackCount = recipientRepository.countByAlertAndStatus(updatedAlert, RecipientStatus.ACKNOWLEDGED);

        Map<String, Object> movedPayload = new LinkedHashMap<>();
        movedPayload.put("type", "AMBULANCE_MOVED");
        movedPayload.put("alertId", updatedAlert.getId());
        movedPayload.put("status", updatedAlert.getStatus().name());
        movedPayload.put("latitude", newLat);
        movedPayload.put("longitude", newLon);
        movedPayload.put("roadName", newRoadName);
        movedPayload.put("compassDirection", compassDirection);
        movedPayload.put("routeCoords", routeCoords);
        movedPayload.put("acknowledgedCount", ackCount);
        movedPayload.put("notifiedCount", totalNotified);
        movedPayload.put("expiresAt", updatedAlert.getExpiresAt().toString());
        movedPayload.put("updatedByOfficer", officer.getName());
        messagingTemplate.convertAndSend("/topic/alerts/" + updatedAlert.getId(), movedPayload);

        auditService.logAction(updatedAlert.getId(), "AMBULANCE_HANDOFF", officer.getOfficerId(),
                Map.of("roadName", newRoadName, "lat", newLat, "lon", newLon, "civiliansNotified", outcome.civNotifiedCount()));

        return toSenderResponseDto(updatedAlert, connectingRoads, totalNotified, ackCount, outcome.civNotifiedCount(), routeCoords);
    }

    private record DispatchOutcome(List<String> notifiedOfficerIds, int civNotifiedCount) {}

    private DispatchOutcome dispatchToNearbyRecipientsAndCivilians(
            AmbulanceAlert savedAlert,
            Officer actingOfficer,
            double headingDeg,
            String compassDirection,
            String roadName,
            List<String> connectingRoads,
            List<List<Double>> routeCoords,
            boolean isHandoff
    ) {
        double ambLat = savedAlert.getLatitude();
        double ambLon = savedAlert.getLongitude();

        SpatialMathService.BoundingBox bbox = spatialMathService.calculateBoundingBox(ambLat, ambLon, 5.5);
        Instant recentThreshold = Instant.now().minusSeconds(90);
        List<LocationPing> candidates = locationPingRepository.findOnDutyCandidatesInBoundingBox(
                actingOfficer.getId(), bbox.minLat(), bbox.maxLat(), bbox.minLon(), bbox.maxLon(), recentThreshold);

        List<AlertRecipient> qualifiedRecipients = new ArrayList<>();
        List<String> notifiedOfficerIds = new ArrayList<>();

        for (LocationPing ping : candidates) {
            if (savedAlert.getSenderOfficer() != null && ping.getOfficer().getId().equals(savedAlert.getSenderOfficer().getId())) {
                continue;
            }
            SpatialMathService.TargetCheckResult eval = spatialMathService.evaluateTarget(
                    ambLat, ambLon, headingDeg, ping.getLatitude(), ping.getLongitude()
            );

            if (eval.isEligible()) {
                AlertRecipient recipient = recipientRepository.findByAlertAndOfficer(savedAlert, ping.getOfficer())
                        .orElseGet(() -> new AlertRecipient(savedAlert, ping.getOfficer(), eval.distanceKm(), eval.bearingDeg(), true));
                recipient.setDistanceKm(eval.distanceKm());
                recipient.setBearingDeg(eval.bearingDeg());
                qualifiedRecipients.add(recipient);
                notifiedOfficerIds.add(ping.getOfficer().getOfficerId());
            } else {
                log.info("Officer {} excluded from alert #{}: {} (dist: {:.2f} km, bearing: {:.1f} deg, diff: {:.1f} deg)",
                        ping.getOfficer().getOfficerId(), savedAlert.getId(), eval.reason(),
                        eval.distanceKm(), eval.bearingDeg(), eval.angularDiffDeg());
            }
        }

        recipientRepository.saveAll(qualifiedRecipients);

        for (AlertRecipient recip : qualifiedRecipients) {
            if (isHandoff && recip.getStatus() == RecipientStatus.DISMISSED) {
                continue;
            }
            AlertResponseDto recipientPayload = toRecipientResponseDto(savedAlert, recip, connectingRoads, routeCoords);
            messagingTemplate.convertAndSendToUser(
                    recip.getOfficer().getOfficerId(),
                    "/queue/alerts",
                    recipientPayload
            );
            if (!isHandoff) {
                fcmNotificationService.sendEmergencyPushNotification(recip, savedAlert);
            }
        }

        SpatialMathService.BoundingBox civBbox = spatialMathService.calculateBoundingBox(
                ambLat, ambLon, SpatialMathService.CIVILIAN_TARGET_RADIUS_KM + 0.3);
        Instant civilianThreshold = Instant.now().minusSeconds(90);
        List<CivilianLocationPing> civilianCandidates = civilianLocationPingRepository
                .findActiveCiviliansInBoundingBox(
                        civBbox.minLat(), civBbox.maxLat(), civBbox.minLon(), civBbox.maxLon(), civilianThreshold);

        int civNotifiedCount = 0;
        for (CivilianLocationPing civPing : civilianCandidates) {
            SpatialMathService.TargetCheckResult eval = spatialMathService.evaluateTarget(
                    ambLat, ambLon, headingDeg,
                    civPing.getLatitude(), civPing.getLongitude(),
                    SpatialMathService.CIVILIAN_TARGET_RADIUS_KM
            );
            if (eval.isEligible()) {
                civNotifiedCount++;
                String approachingFrom = spatialMathService.degreesToCompass(headingDeg + 180);
                long distMetres = Math.round(eval.distanceKm() * 1000);
                long etaSeconds = spatialMathService.estimateEtaSeconds(eval.distanceKm());
                Map<String, Object> civPayload = new LinkedHashMap<>();
                civPayload.put("type", "AMBULANCE_APPROACHING");
                civPayload.put("alertId", savedAlert.getId());
                civPayload.put("message", "Ambulance approaching from the " + approachingFrom + ", " + distMetres + " m");
                civPayload.put("distance", distMetres);
                civPayload.put("distanceKm", eval.distanceKm());
                civPayload.put("etaSeconds", etaSeconds);
                civPayload.put("direction", compassDirection);
                civPayload.put("approachingFrom", approachingFrom);
                civPayload.put("reportingOfficerId", actingOfficer.getOfficerId());
                civPayload.put("reportingOfficerName", actingOfficer.getName());
                civPayload.put("roadName", roadName != null ? roadName : "nearby road");
                civPayload.put("headingDeg", headingDeg);
                civPayload.put("ambulanceLat", ambLat);
                civPayload.put("ambulanceLon", ambLon);
                civPayload.put("status", "APPROACHING");
                civPayload.put("createdAt", savedAlert.getCreatedAt() != null ? savedAlert.getCreatedAt().toString() : Instant.now().toString());
                civPayload.put("expiresAt", savedAlert.getExpiresAt().toString());
                civPayload.put("connectingRoads", connectingRoads);
                civPayload.put("routeCoords", routeCoords);

                String civKey = civPing.getCivilian().getPrincipalKey();
                String civDestinationUser = "CIV:" + civKey;
                messagingTemplate.convertAndSendToUser(civDestinationUser, "/queue/alerts", civPayload);
                log.info("Civilian {} notified for alert #{}: {} approaching from {}, {} m",
                        civKey, savedAlert.getId(), actingOfficer.getOfficerId(), approachingFrom, distMetres);
            } else {
                log.info("Civilian {} excluded from alert #{}: {} (dist: {:.2f} km, bearing: {:.1f} deg, diff: {:.1f} deg)",
                        civPing.getCivilian().getPrincipalKey(), savedAlert.getId(), eval.reason(),
                        eval.distanceKm(), eval.bearingDeg(), eval.angularDiffDeg());
            }
        }

        return new DispatchOutcome(notifiedOfficerIds, civNotifiedCount);
    }

    @Transactional
    public AlertAckResponseDto acknowledgeAlert(Officer officer, Long alertId) {
        AmbulanceAlert alert = alertRepository.findById(alertId)
                .orElseThrow(() -> new IllegalArgumentException("Alert not found: " + alertId));

        AlertRecipient recipient = recipientRepository.findByAlertAndOfficer(alert, officer)
                .orElseThrow(() -> new IllegalStateException("Officer was not targeted for this alert"));

        if (recipient.getStatus() != RecipientStatus.ACKNOWLEDGED) {
            recipient.setStatus(RecipientStatus.ACKNOWLEDGED);
            recipient.setAcknowledgedAt(Instant.now());
            recipientRepository.save(recipient);
        }

        long notifiedCount = recipientRepository.countByAlert(alert);
        long ackCount = recipientRepository.countByAlertAndStatus(alert, RecipientStatus.ACKNOWLEDGED);

        // Broadcast real-time acknowledgment update to sender and listeners
        AlertAckResponseDto updateDto = new AlertAckResponseDto(
                alert.getId(),
                alert.getStatus().name(),
                ackCount,
                notifiedCount,
                officer.getName() + " is clearing the road!"
        );

        messagingTemplate.convertAndSend("/topic/alerts/" + alert.getId(), updateDto);
        auditService.logAction(alert.getId(), "ALERT_ACKNOWLEDGED", officer.getOfficerId(),
                Map.of("officerName", officer.getName(), "ackCount", ackCount, "total", notifiedCount));

        return updateDto;
    }

    @Transactional
    public AlertAckResponseDto dismissAlert(Officer officer, Long alertId) {
        AmbulanceAlert alert = alertRepository.findById(alertId)
                .orElseThrow(() -> new IllegalArgumentException("Alert not found: " + alertId));

        AlertRecipient recipient = recipientRepository.findByAlertAndOfficer(alert, officer)
                .orElseThrow(() -> new IllegalStateException("Officer was not targeted for this alert"));

        recipient.setStatus(RecipientStatus.DISMISSED);
        recipientRepository.save(recipient);

        long notifiedCount = recipientRepository.countByAlert(alert);
        long ackCount = recipientRepository.countByAlertAndStatus(alert, RecipientStatus.ACKNOWLEDGED);

        return new AlertAckResponseDto(alert.getId(), alert.getStatus().name(), ackCount, notifiedCount, "Alert dismissed");
    }

    @Transactional
    public AlertAckResponseDto markAmbulancePassed(Officer sender, Long alertId) {
        AmbulanceAlert alert = alertRepository.findById(alertId)
                .orElseThrow(() -> new IllegalArgumentException("Alert not found: " + alertId));

        if (!alert.getSenderOfficer().getId().equals(sender.getId())) {
            throw new IllegalStateException("Only the officer who spotted the ambulance can mark it as passed.");
        }

        alert.setStatus(AlertStatus.PASSED);
        alertRepository.save(alert);

        long notifiedCount = recipientRepository.countByAlert(alert);
        long ackCount = recipientRepository.countByAlertAndStatus(alert, RecipientStatus.ACKNOWLEDGED);

        AlertAckResponseDto updateDto = new AlertAckResponseDto(
                alert.getId(),
                AlertStatus.PASSED.name(),
                ackCount,
                notifiedCount,
                "Ambulance has passed. Route is clear."
        );

        // Broadcast to all participating officers and civilians
        messagingTemplate.convertAndSend("/topic/alerts/" + alert.getId(), updateDto);
        messagingTemplate.convertAndSend("/topic/alerts/global", Map.of(
                "type", "ALERT_CLEARED",
                "alertId", alert.getId(),
                "status", AlertStatus.PASSED.name(),
                "message", "Ambulance has passed. No ambulance nearby."
        ));
        auditService.logAction(alert.getId(), "AMBULANCE_PASSED", sender.getOfficerId(), "Sender marked ambulance passed");

        return updateDto;
    }

    @Scheduled(fixedRate = 5000) // check every 5 seconds so 1-minute expiry clears promptly
    @Transactional
    public void expireOldAlerts() {
        Instant now = Instant.now();
        List<AmbulanceAlert> active = alertRepository.findByStatusOrderByCreatedAtDesc(AlertStatus.ACTIVE);
        for (AmbulanceAlert alert : active) {
            if (!isAlertExpired(alert, now)) {
                continue;
            }
            alert.setStatus(AlertStatus.EXPIRED);
            alertRepository.save(alert);
            long notifiedCount = recipientRepository.countByAlert(alert);
            long ackCount = recipientRepository.countByAlertAndStatus(alert, RecipientStatus.ACKNOWLEDGED);
            AlertAckResponseDto updateDto = new AlertAckResponseDto(
                    alert.getId(),
                    AlertStatus.EXPIRED.name(),
                    ackCount,
                    notifiedCount,
                    "Alert has expired."
            );
            messagingTemplate.convertAndSend("/topic/alerts/" + alert.getId(), updateDto);
            messagingTemplate.convertAndSend("/topic/alerts/global", Map.of(
                    "type", "ALERT_CLEARED",
                    "alertId", alert.getId(),
                    "status", AlertStatus.EXPIRED.name(),
                    "message", "Alert has expired. No ambulance nearby."
            ));
            log.info("Expired active alert #{} after {}s TTL", alert.getId(), ALERT_LIFETIME_SECONDS);
        }
    }

    private boolean isAlertExpired(AmbulanceAlert alert, Instant now) {
        if (alert.getExpiresAt() != null && !alert.getExpiresAt().isAfter(now)) {
            return true;
        }
        return alert.getCreatedAt() != null
                && alert.getCreatedAt().isBefore(now.minusSeconds(ALERT_LIFETIME_SECONDS));
    }

    public List<AlertResponseDto> getActiveAlertsForOfficer(Officer officer) {
        Instant now = Instant.now();
        List<AmbulanceAlert> activeAlerts = alertRepository.findByStatusOrderByCreatedAtDesc(AlertStatus.ACTIVE);
        List<AlertResponseDto> result = new ArrayList<>();

        for (AmbulanceAlert alert : activeAlerts) {
            if (isAlertExpired(alert, now)) {
                continue;
            }
            // Check if sender
            if (alert.getSenderOfficer().getId().equals(officer.getId())) {
                long notifiedCount = recipientRepository.countByAlert(alert);
                long ackCount = recipientRepository.countByAlertAndStatus(alert, RecipientStatus.ACKNOWLEDGED);
                result.add(toSenderResponseDto(alert, parseConnectingRoads(alert.getConnectingRoadsJson()),
                        notifiedCount, ackCount, 0, parseRouteCoords(alert.getRouteCoordsJson())));
            } else {
                // Check if recipient
                Optional<AlertRecipient> recipOpt = recipientRepository.findByAlertAndOfficer(alert, officer);
                recipOpt.ifPresent(r -> result.add(toRecipientResponseDto(
                        alert, r, parseConnectingRoads(alert.getConnectingRoadsJson()), parseRouteCoords(alert.getRouteCoordsJson()))));
            }
        }
        return result;
    }

    public List<AlertResponseDto> getActiveAlertsForCivilian(Civilian civilian) {
        Optional<CivilianLocationPing> pingOpt = civilianLocationPingRepository.findByCivilian(civilian);
        if (pingOpt.isEmpty() || !pingOpt.get().isActive()) {
            return Collections.emptyList();
        }
        CivilianLocationPing civPing = pingOpt.get();
        Instant now = Instant.now();
        // Ignore stale location pings older than 90 seconds
        if (civPing.getUpdatedAt() != null && civPing.getUpdatedAt().isBefore(now.minusSeconds(90))) {
            return Collections.emptyList();
        }

        Instant loginCutoff = civilian.getLastLoginAt();
        List<AmbulanceAlert> activeAlerts = alertRepository.findByStatusOrderByCreatedAtDesc(AlertStatus.ACTIVE);
        List<AlertResponseDto> result = new ArrayList<>();

        for (AmbulanceAlert alert : activeAlerts) {
            if (isAlertExpired(alert, now)) {
                continue;
            }
            // Never notify a newly logged-in civilian about alerts triggered BEFORE they logged in
            if (loginCutoff != null && alert.getCreatedAt() != null && alert.getCreatedAt().isBefore(loginCutoff)) {
                continue;
            }
            SpatialMathService.TargetCheckResult eval = spatialMathService.evaluateTarget(
                    alert.getLatitude(), alert.getLongitude(), alert.getHeadingDeg(),
                    civPing.getLatitude(), civPing.getLongitude(),
                    SpatialMathService.CIVILIAN_TARGET_RADIUS_KM
            );
            if (eval.isEligible()) {
                Officer sender = alert.getSenderOfficer();
                AlertResponseDto.SenderInfo senderInfo = new AlertResponseDto.SenderInfo(
                        sender.getId(),
                        sender.getOfficerId(),
                        sender.getName(),
                        sender.getRank(),
                        sender.getBadgeNumber(),
                        sender.getStation(),
                        sender.getPhone(),
                        sender.getPhotoUrl()
                );
                result.add(new AlertResponseDto(
                        alert.getId(),
                        senderInfo,
                        alert.getRoadName(),
                        alert.getLatitude(),
                        alert.getLongitude(),
                        alert.getHeadingDeg(),
                        spatialMathService.degreesToCompass(alert.getHeadingDeg()),
                        alert.getAmbulanceType(),
                        alert.getAmbulancePlate(),
                        alert.getStatus().name(),
                        eval.distanceKm(),
                        eval.bearingDeg(),
                        parseConnectingRoads(alert.getConnectingRoadsJson()),
                        alert.getCreatedAt(),
                        alert.getExpiresAt(),
                        0,
                        0,
                        1,
                        parseRouteCoords(alert.getRouteCoordsJson()),
                        spatialMathService.estimateEtaSeconds(eval.distanceKm())
                ));
            }
        }
        return result;
    }

    public List<AlertResponseDto> getOfficerAlertHistory(Officer officer) {
        List<AlertRecipient> received = recipientRepository.findByOfficerOrderByNotifiedAtDesc(officer);
        return received.stream()
                .map(r -> toRecipientResponseDto(r.getAlert(), r, parseConnectingRoads(r.getAlert().getConnectingRoadsJson()), parseRouteCoords(r.getAlert().getRouteCoordsJson())))
                .collect(Collectors.toList());
    }

    public Optional<AlertResponseDto> getAlertStatus(Long alertId) {
        return alertRepository.findById(alertId).map(alert -> {
            long notified = recipientRepository.countByAlert(alert);
            long ack = recipientRepository.countByAlertAndStatus(alert, RecipientStatus.ACKNOWLEDGED);
            return toSenderResponseDto(alert, parseConnectingRoads(alert.getConnectingRoadsJson()), notified, ack, 0, parseRouteCoords(alert.getRouteCoordsJson()));
        });
    }

    /**
     * Returns anonymized active counts in the officer's area (never exposes emails, phones, or coordinates).
     */
    public Map<String, Object> getCorridorStats(Officer officer, Double latOverride, Double lonOverride) {
        double lat;
        double lon;
        if (latOverride != null && lonOverride != null) {
            lat = latOverride;
            lon = lonOverride;
        } else {
            Optional<LocationPing> pingOpt = locationPingRepository.findByOfficer(officer);
            if (pingOpt.isEmpty()) {
                return Map.of(
                        "officersNearby", 0L,
                        "civiliansNearby", 0L,
                        "policeRadiusKm", SpatialMathService.MAX_TARGET_RADIUS_KM,
                        "civilianRadiusKm", SpatialMathService.CIVILIAN_TARGET_RADIUS_KM,
                        "nearbyOfficers", Collections.emptyList()
                );
            }
            lat = pingOpt.get().getLatitude();
            lon = pingOpt.get().getLongitude();
        }

        Instant recentThreshold = Instant.now().minusSeconds(90);
        SpatialMathService.BoundingBox policeBox = spatialMathService.calculateBoundingBox(
                lat, lon, SpatialMathService.MAX_TARGET_RADIUS_KM + 0.5);
        List<Map<String, Object>> nearbyOfficers = new ArrayList<>();
        for (LocationPing p : locationPingRepository.findOnDutyCandidatesInBoundingBox(
                officer.getId(), policeBox.minLat(), policeBox.maxLat(), policeBox.minLon(), policeBox.maxLon(), recentThreshold
        )) {
            double distKm = spatialMathService.calculateDistanceKm(lat, lon, p.getLatitude(), p.getLongitude());
            if (distKm <= SpatialMathService.MAX_TARGET_RADIUS_KM) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("officerId", p.getOfficer().getOfficerId());
                item.put("name", p.getOfficer().getName());
                item.put("rank", p.getOfficer().getRank());
                item.put("station", p.getOfficer().getStation());
                item.put("latitude", p.getLatitude());
                item.put("longitude", p.getLongitude());
                item.put("distanceKm", Math.round(distKm * 100.0) / 100.0);
                nearbyOfficers.add(item);
            }
        }
        long officersNearby = nearbyOfficers.size();

        SpatialMathService.BoundingBox civBox = spatialMathService.calculateBoundingBox(
                lat, lon, SpatialMathService.CIVILIAN_TARGET_RADIUS_KM + 0.3);
        long civiliansNearby = civilianLocationPingRepository.findActiveCiviliansInBoundingBox(
                civBox.minLat(), civBox.maxLat(), civBox.minLon(), civBox.maxLon(), recentThreshold
        ).stream()
                .filter(c -> spatialMathService.calculateDistanceKm(lat, lon, c.getLatitude(), c.getLongitude()) <= SpatialMathService.CIVILIAN_TARGET_RADIUS_KM)
                .count();

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("officersNearby", officersNearby);
        response.put("civiliansNearby", civiliansNearby);
        response.put("policeRadiusKm", SpatialMathService.MAX_TARGET_RADIUS_KM);
        response.put("civilianRadiusKm", SpatialMathService.CIVILIAN_TARGET_RADIUS_KM);
        response.put("nearbyOfficers", nearbyOfficers);
        return response;
    }

    private AlertResponseDto toSenderResponseDto(AmbulanceAlert alert, List<String> connectingRoads, long notified, long ack, long civiliansNotified, List<List<Double>> routeCoords) {
        Officer sender = alert.getSenderOfficer();
        AlertResponseDto.SenderInfo senderInfo = new AlertResponseDto.SenderInfo(
                sender.getId(),
                sender.getOfficerId(),
                sender.getName(),
                sender.getRank(),
                sender.getBadgeNumber(),
                sender.getStation(),
                sender.getPhone(),
                sender.getPhotoUrl()
        );

        return new AlertResponseDto(
                alert.getId(),
                senderInfo,
                alert.getRoadName(),
                alert.getLatitude(),
                alert.getLongitude(),
                alert.getHeadingDeg(),
                spatialMathService.degreesToCompass(alert.getHeadingDeg()),
                alert.getAmbulanceType(),
                alert.getAmbulancePlate(),
                alert.getStatus().name(),
                0.0,
                alert.getHeadingDeg(),
                connectingRoads,
                alert.getCreatedAt(),
                alert.getExpiresAt(),
                notified,
                ack,
                civiliansNotified,
                routeCoords,
                0L
        );
    }

    private AlertResponseDto toRecipientResponseDto(AmbulanceAlert alert, AlertRecipient recipient, List<String> connectingRoads, List<List<Double>> routeCoords) {
        Officer sender = alert.getSenderOfficer();
        AlertResponseDto.SenderInfo senderInfo = new AlertResponseDto.SenderInfo(
                sender.getId(),
                sender.getOfficerId(),
                sender.getName(),
                sender.getRank(),
                sender.getBadgeNumber(),
                sender.getStation(),
                sender.getPhone(),
                sender.getPhotoUrl()
        );

        long notified = recipientRepository.countByAlert(alert);
        long ack = recipientRepository.countByAlertAndStatus(alert, RecipientStatus.ACKNOWLEDGED);

        return new AlertResponseDto(
                alert.getId(),
                senderInfo,
                alert.getRoadName(),
                alert.getLatitude(),
                alert.getLongitude(),
                alert.getHeadingDeg(),
                spatialMathService.degreesToCompass(alert.getHeadingDeg()),
                alert.getAmbulanceType(),
                alert.getAmbulancePlate(),
                alert.getStatus().name(),
                recipient.getDistanceKm(),
                recipient.getBearingDeg(),
                connectingRoads,
                alert.getCreatedAt(),
                alert.getExpiresAt(),
                notified,
                ack,
                0,
                routeCoords,
                spatialMathService.estimateEtaSeconds(recipient.getDistanceKm() != null ? recipient.getDistanceKm() : 0.0)
        );
    }

    private String serializeRouteCoords(List<List<Double>> routeCoords) {
        if (routeCoords == null || routeCoords.isEmpty()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(routeCoords);
        } catch (Exception e) {
            log.debug("Failed to serialize route coords", e);
            return null;
        }
    }

    private List<List<Double>> parseRouteCoords(String json) {
        if (json == null || json.isBlank()) {
            return Collections.emptyList();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<List<Double>>>() {});
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    private List<String> parseConnectingRoads(String json) {
        if (json == null || json.isBlank()) {
            return Collections.emptyList();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }
}
