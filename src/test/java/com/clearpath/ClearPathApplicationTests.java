package com.clearpath;

import com.clearpath.dto.CreateAlertRequest;
import com.clearpath.dto.LocationPingDto;
import com.clearpath.model.Civilian;
import com.clearpath.model.Officer;
import com.clearpath.model.enums.DutyStatus;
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
    @DisplayName("Civilian ahead within 5 km receives count and active-alert REST fallback")
    void testCivilianReceivesActiveAlertFallbackWithin5Km() {
        Officer sender = officerRepository.findByOfficerId("POLICE-101").orElseThrow();
        dutyService.startDuty(sender);
        locationService.recordLocation(sender, new LocationPingDto(13.0896, 80.0058, 0.0, 0.0));

        Civilian civAhead = civilianLookupService.findOrProvisionCivilian(
                "civ-test@example.com", "civ-test@example.com", null, null);
        // 13.0850, 80.0180 is ~1.42 km ESE (inside SE +/- 60 deg forward cone)
        locationService.recordCivilianLocation(civAhead, new LocationPingDto(13.0850, 80.0180, 0.0, 0.0));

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
}
