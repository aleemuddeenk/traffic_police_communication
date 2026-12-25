package com.clearpath;

import com.clearpath.dto.CreateAlertRequest;
import com.clearpath.dto.LocationPingDto;
import com.clearpath.model.AmbulanceAlert;
import com.clearpath.model.Civilian;
import com.clearpath.model.Officer;
import com.clearpath.model.enums.AlertStatus;
import com.clearpath.model.enums.DutyStatus;
import com.clearpath.repository.AmbulanceAlertRepository;
import com.clearpath.repository.OfficerRepository;
import com.clearpath.service.AlertService;
import com.clearpath.service.CivilianLookupService;
import com.clearpath.service.DutyService;
import com.clearpath.service.LocationService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class ClearPathApplicationTests {

    @Autowired
    private OfficerRepository officerRepository;

    @Autowired
    private DutyService dutyService;

    @Autowired
    private LocationService locationService;

    @Autowired
    private AlertService alertService;

    @Autowired
    private CivilianLookupService civilianLookupService;

    @Autowired
    private AmbulanceAlertRepository ambulanceAlertRepository;

    @Test
    @DisplayName("Context loads and verified sample officers are seeded")
    void testContextLoadsAndOfficersSeeded() {
        assertTrue(officerRepository.count() >= 3, "Sample officers should be seeded");
        assertTrue(officerRepository.existsByOfficerId("POLICE-101"));
        assertTrue(officerRepository.existsByOfficerId("POLICE-102"));
        assertTrue(officerRepository.existsByOfficerId("POLICE-103"));
    }

    @Test
    @DisplayName("Duty session start and end lifecycle updates state correctly")
    void testDutyLifecycle() {
        Officer officer = officerRepository.findByOfficerId("POLICE-101").orElseThrow();

        dutyService.startDuty(officer);
        assertTrue(dutyService.isOnDuty(officer));

        dutyService.endDuty(officer);
        assertFalse(dutyService.isOnDuty(officer));
    }

    @Test
    @DisplayName("Alert targeting: only ahead officers receive alert, backward officers are strictly excluded")
    void testAlertTargetingForwardOnly() {
        Officer sender = officerRepository.findByOfficerId("POLICE-101").orElseThrow();
        Officer aheadOfficer = officerRepository.findByOfficerId("POLICE-102").orElseThrow();
        Officer behindOfficer = officerRepository.findByOfficerId("POLICE-103").orElseThrow();

        // Put all three officers on duty
        dutyService.startDuty(sender);
        dutyService.startDuty(aheadOfficer);
        dutyService.startDuty(behindOfficer);

        // Position sender at Poonamallee origin (13.0489, 80.1084)
        locationService.recordLocation(sender, new LocationPingDto(13.0489, 80.1084, 0.0, 0.0));

        // Position aheadOfficer ~1 km North (13.0579, 80.1084)
        locationService.recordLocation(aheadOfficer, new LocationPingDto(13.0579, 80.1084, 0.0, 0.0));

        // Position behindOfficer ~1 km South (13.0399, 80.1084)
        locationService.recordLocation(behindOfficer, new LocationPingDto(13.0399, 80.1084, 0.0, 0.0));

        // Sender spots ambulance facing North (0 deg)
        CreateAlertRequest request = new CreateAlertRequest(
                13.0489,
                80.1084,
                0.0,
                "N",
                "Advanced Life Support (ALS)",
                "TN-12-EA-108"
        );

        var alertResponse = alertService.triggerAlert(sender, request);
        assertNotNull(alertResponse);
        assertEquals(1, alertResponse.notifiedCount(), "Only 1 officer (aheadOfficer) should be notified");

        // Verify active alerts query for aheadOfficer vs behindOfficer
        var aheadAlerts = alertService.getActiveAlertsForOfficer(aheadOfficer);
        assertFalse(aheadAlerts.isEmpty(), "Ahead officer must see active alert");

        var behindAlerts = alertService.getActiveAlertsForOfficer(behindOfficer);
        assertTrue(behindAlerts.isEmpty(), "Behind officer must NOT receive or see the alert");
    }

    @Test
    @DisplayName("Civilian ahead within 1 km receives count and active-alert REST fallback")
    void testCivilianReceivesActiveAlertFallbackWithin1Km() {
        Officer sender = officerRepository.findByOfficerId("POLICE-104").orElseThrow();
        dutyService.startDuty(sender);
        locationService.recordLocation(sender, new LocationPingDto(13.0896, 80.0058, 0.0, 0.0));

        Civilian civAhead = civilianLookupService.findOrProvisionCivilian(
                "civ-test@example.com", "civ-test@example.com", null, null);
        // 13.0870, 80.0110 is ~0.63 km ESE (inside SE +/- 60 deg forward cone and <= 1.0 km)
        locationService.recordCivilianLocation(civAhead, new LocationPingDto(13.0870, 80.0110, 0.0, 0.0));

        CreateAlertRequest request = new CreateAlertRequest(
                13.0896,
                80.0058,
                null,
                "SE",
                "Emergency Ambulance",
                null
        );

        var response = alertService.triggerAlert(sender, request);
        assertTrue(response.civilianNotifiedCount() >= 1, "At least 1 civilian ahead should be counted");

        var civAlerts = alertService.getActiveAlertsForCivilian(civAhead);
        assertFalse(civAlerts.isEmpty(), "Civilian active-alert fallback should return the approaching ambulance");
        assertEquals("SE", civAlerts.get(0).compassDirection());

        // Verify non-@ identifier lookup (e.g. ".") resolves cleanly
        Civilian dotCiv = civilianLookupService.findOrProvisionCivilian(".", ".", null, null);
        assertTrue(civilianLookupService.findByIdentifier(".").isPresent(),
                "Non-@ civilian identifier '.' must resolve via findByIdentifier");
        assertEquals(dotCiv.getId(), civilianLookupService.findByIdentifier("CIV:.").orElseThrow().getId());

        // Verify newly logged-in civilian does NOT receive alerts created before login
        civAhead.setLastLoginAt(java.time.Instant.now().plusSeconds(5));
        assertTrue(alertService.getActiveAlertsForCivilian(civAhead).isEmpty(),
                "Alerts created before civilian login must not notify upon fresh login");
    }

    @Test
    @DisplayName("Civilian limit is 1 km and alerts expire after 1 minute for everyone")
    void testCivilian1KmLimitAndOneMinuteExpiry() {
        Officer sender = officerRepository.findByOfficerId("POLICE-103").orElseThrow();
        dutyService.startDuty(sender);
        locationService.recordLocation(sender, new LocationPingDto(13.2000, 80.2000, 0.0, 0.0));

        // Civilian 1.3 km directly North (> 1.0 km limit) must NOT be alerted
        Civilian civFar = civilianLookupService.findOrProvisionCivilian(
                "civ-far@example.com", "civ-far@example.com", null, null);
        civFar.setLastLoginAt(java.time.Instant.now().minusSeconds(10));
        locationService.recordCivilianLocation(civFar, new LocationPingDto(13.2120, 80.2000, 0.0, 0.0));

        // Civilian 0.78 km directly North (<= 1.0 km limit) MUST be alerted
        Civilian civNear = civilianLookupService.findOrProvisionCivilian(
                "civ-near@example.com", "civ-near@example.com", null, null);
        civNear.setLastLoginAt(java.time.Instant.now().minusSeconds(10));
        locationService.recordCivilianLocation(civNear, new LocationPingDto(13.2070, 80.2000, 0.0, 0.0));

        var response = alertService.triggerAlert(sender, new CreateAlertRequest(
                13.2000, 80.2000, null, "N", "Emergency Ambulance", null
        ));

        // Alert expiresAt should be roughly 60 seconds after createdAt
        long ttlSeconds = java.time.Duration.between(response.createdAt(), response.expiresAt()).getSeconds();
        assertTrue(ttlSeconds >= 59 && ttlSeconds <= 61, "Expected 60s TTL, got: " + ttlSeconds);

        assertTrue(alertService.getActiveAlertsForCivilian(civFar).isEmpty(),
                "Civilian beyond 1 km must NOT see active alerts");
        assertTrue(alertService.getActiveAlertsForCivilian(civNear).stream()
                        .anyMatch(a -> a.alertId().equals(response.alertId())),
                "Civilian within 1 km must see the active alert");

        // Force alert past 1 minute expiry and verify it disappears for both civilians and police
        AmbulanceAlert saved = ambulanceAlertRepository.findById(response.alertId()).orElseThrow();
        saved.setExpiresAt(java.time.Instant.now().minusSeconds(1));
        ambulanceAlertRepository.save(saved);

        assertTrue(alertService.getActiveAlertsForCivilian(civNear).isEmpty(),
                "Expired alert (>1 min) must not reflect on civilians");
        assertTrue(alertService.getActiveAlertsForOfficer(sender).isEmpty(),
                "Expired alert (>1 min) must not reflect on police");

        alertService.expireOldAlerts();
        assertEquals(AlertStatus.EXPIRED,
                ambulanceAlertRepository.findById(response.alertId()).orElseThrow().getStatus());
    }

    @Test
    @DisplayName("Road route polyline, ETA, and police corridor handoff update ahead alerts")
    void testRoutePolylineEtaAndPoliceHandoff() {
        Officer originOfficer = officerRepository.findByOfficerId("POLICE-102").orElseThrow();
        Officer aheadOfficer  = officerRepository.findByOfficerId("POLICE-103").orElseThrow();
        dutyService.startDuty(originOfficer);
        dutyService.startDuty(aheadOfficer);

        locationService.recordLocation(originOfficer, new LocationPingDto(13.3000, 80.3000, 0.0, 0.0));
        // Ahead officer is ~1.67 km North (within 2 km police radius; later hands off ambulance at 13.3150)
        locationService.recordLocation(aheadOfficer, new LocationPingDto(13.3150, 80.3000, 0.0, 0.0));

        // Civilian ~2.22 km North (13.3200) is initially > 1 km from 13.3000, but ~550m from handoff post 13.3150
        Civilian civAhead = civilianLookupService.findOrProvisionCivilian(
                "civ-handoff@example.com", "civ-handoff@example.com", null, null);
        civAhead.setLastLoginAt(java.time.Instant.now().minusSeconds(10));
        locationService.recordCivilianLocation(civAhead, new LocationPingDto(13.3200, 80.3000, 0.0, 0.0));

        var created = alertService.triggerAlert(originOfficer, new CreateAlertRequest(
                13.3000, 80.3000, null, "N", "Emergency Ambulance", null
        ));
        assertNotNull(created.routeCoords());
        assertTrue(created.routeCoords().size() >= 2, "Route polyline should contain at least 2 points");
        assertTrue(alertService.getActiveAlertsForCivilian(civAhead).isEmpty(),
                "Before handoff, civilian at 2.22 km is outside 1 km radius");

        var handedOff = alertService.handoffAlert(aheadOfficer, created.alertId());
        assertEquals(13.3150, handedOff.latitude(), 0.0001);
        assertEquals(80.3000, handedOff.longitude(), 0.0001);

        var civAlertsAfter = alertService.getActiveAlertsForCivilian(civAhead);
        assertFalse(civAlertsAfter.isEmpty(), "After handoff to 13.3150, civilian at 13.3200 (~550m) must receive alert + ETA");
        assertNotNull(civAlertsAfter.get(0).etaSeconds());
        assertTrue(civAlertsAfter.get(0).etaSeconds() > 0);

        // Anonymized corridor stats check (no emails/phones exposed)
        var stats = alertService.getCorridorStats(originOfficer, 13.3000, 80.3000);
        assertEquals(1L, ((Number) stats.get("officersNearby")).longValue());
        assertEquals(0L, ((Number) stats.get("civiliansNearby")).longValue());
        @SuppressWarnings("unchecked")
        var peers = (java.util.List<java.util.Map<String, Object>>) stats.get("nearbyOfficers");
        assertNotNull(peers);
        assertEquals(1, peers.size());
        assertEquals("POLICE-103", peers.get(0).get("officerId"));
        assertFalse(peers.get(0).containsKey("phone"));
        var aheadStats = alertService.getCorridorStats(aheadOfficer, 13.3150, 80.3000);
        assertEquals(1L, ((Number) aheadStats.get("civiliansNearby")).longValue());
        assertFalse(aheadStats.containsKey("emails"));
        assertFalse(aheadStats.containsKey("phones"));
    }
}
