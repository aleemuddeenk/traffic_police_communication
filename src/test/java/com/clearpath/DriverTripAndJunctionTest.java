package com.clearpath;

import com.clearpath.dto.LocationPingDto;
import com.clearpath.model.Civilian;
import com.clearpath.security.JwtTokenProvider;
import com.clearpath.service.CivilianLookupService;
import com.clearpath.service.LocationService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class DriverTripAndJunctionTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private CivilianLookupService civilianLookupService;

    @Autowired
    private LocationService locationService;

    @Test
    @DisplayName("Civilian gets 403 Forbidden on Driver Trip and Junction test endpoints")
    void testCivilianBlockedFromDriverAndJunctionEndpoints() throws Exception {
        Civilian civ = civilianLookupService.findOrProvisionCivilian(
                "civ-rbac@example.com", "civ-rbac@example.com", null, null);
        String civJwt = jwtTokenProvider.generateToken(civ.getPrincipalKey(), "ROLE_CIVILIAN");

        mockMvc.perform(post("/api/trips/start")
                        .header("Authorization", "Bearer " + civJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"originLat\":13.0489,\"originLon\":80.1084,\"hospitalName\":\"SRMC\",\"hospitalLat\":13.0389,\"hospitalLon\":80.1419}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/junctions/J1/test?trigger=true")
                        .header("Authorization", "Bearer " + civJwt))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Driver trip triggers J1->J2 ESP32 commands at 150m, hides patient info from civilians, and clears on complete")
    void testDriverTripLifecycleJunctionTriggerAndPrivacy() throws Exception {
        // 1. Driver login
        MvcResult loginRes = mockMvc.perform(post("/api/auth/driver/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"driverId\":\"AMB-101\",\"password\":\"password123\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("AMBULANCE"))
                .andReturn();
        String driverJwt = objectMapper.readTree(loginRes.getResponse().getContentAsString()).path("token").asText();
        assertFalse(driverJwt.isBlank());

        // 2. Provision an off-corridor/behind civilian (~1.26 km West-Southwest behind start) who must NOT be alerted
        Civilian civOffRoute = civilianLookupService.findOrProvisionCivilian(
                "civ-offroute@example.com", "civ-offroute@example.com", null, null);
        civOffRoute.setLastLoginAt(Instant.now().minusSeconds(10));
        locationService.recordCivilianLocation(civOffRoute, new LocationPingDto(13.0410, 80.1000, 0.0, 0.0));
        String civOffJwt = jwtTokenProvider.generateToken(civOffRoute.getPrincipalKey(), "ROLE_CIVILIAN");

        // 3. Start trip at J1 (13.0489, 80.1084) heading along Poonamallee High Rd through J2 to Apollo Vanagaram (13.0586, 80.1510)
        String tripReq = objectMapper.writeValueAsString(Map.of(
                "originLat", 13.0489,
                "originLon", 80.1084,
                "hospitalName", "Apollo Speciality Hospital",
                "hospitalAddress", "Vanagaram, Poonamallee High Rd, Chennai",
                "hospitalLat", 13.0586,
                "hospitalLon", 80.1510,
                "patientName", "Secret Patient Name",
                "patientAge", 52,
                "patientCondition", "Cardiac Emergency",
                "patientSeverity", "CRITICAL"
        ));

        MvcResult startRes = mockMvc.perform(post("/api/trips/start")
                        .header("Authorization", "Bearer " + driverJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(tripReq))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.patient.name").value("Secret Patient Name"))
                .andReturn();

        JsonNode startJson = objectMapper.readTree(startRes.getResponse().getContentAsString());
        long tripId = startJson.path("tripId").asLong();
        assertTrue(tripId > 0);

        // Pick a real point ~300m-850m ahead along routeCoords (strictly within 1.0 km civilian limit)
        JsonNode routeArr = startJson.path("routeCoords");
        assertTrue(routeArr.isArray() && routeArr.size() >= 2);
        double onPathLat = 13.0489 + (routeArr.get(1).get(0).asDouble() - 13.0489) * 0.5;
        double onPathLon = 80.1084 + (routeArr.get(1).get(1).asDouble() - 80.1084) * 0.5;
        for (int i = 1; i < routeArr.size(); i++) {
            double plat = routeArr.get(i).get(0).asDouble();
            double plon = routeArr.get(i).get(1).asDouble();
            double dKm = Math.hypot((plat - 13.0489) * 111.32, (plon - 80.1084) * 108.4);
            if (dKm >= 0.25 && dKm <= 0.85) {
                onPathLat = plat;
                onPathLon = plon;
                break;
            }
        }
        Civilian civOnPath = civilianLookupService.findOrProvisionCivilian(
                "civ-corridor@example.com", "civ-corridor@example.com", null, null);
        civOnPath.setLastLoginAt(Instant.now().minusSeconds(10));
        locationService.recordCivilianLocation(civOnPath, new LocationPingDto(onPathLat, onPathLon, 0.0, 0.0));
        String civJwt = jwtTokenProvider.generateToken(civOnPath.getPrincipalKey(), "ROLE_CIVILIAN");

        // J1 should immediately return TRIGGER:J1 for ESP32 polling (both JSON and ?format=text)
        mockMvc.perform(get("/api/junctions/J1/command?format=text"))
                .andExpect(status().isOk())
                .andExpect(content().string("TRIGGER:J1"));

        mockMvc.perform(get("/api/junctions/J2/command?format=text"))
                .andExpect(status().isOk())
                .andExpect(content().string("CLEAR"));

        // 4. Civilian on corridor gets route alert WITHOUT any patient details; off-corridor gets nothing
        MvcResult civAlertsRes = mockMvc.perform(get("/api/alerts/active")
                        .header("Authorization", "Bearer " + civJwt))
                .andExpect(status().isOk())
                .andReturn();
        String civBody = civAlertsRes.getResponse().getContentAsString();
        assertFalse(civBody.contains("Secret Patient Name"), "Patient name must NEVER leak to civilians");
        assertFalse(civBody.contains("Cardiac Emergency"), "Patient condition must NEVER leak to civilians");
        JsonNode civArr = objectMapper.readTree(civBody);
        assertTrue(civArr.isArray() && civArr.size() >= 1, "Civilian on corridor ahead must see active trip alert");

        MvcResult offAlertsRes = mockMvc.perform(get("/api/alerts/active")
                        .header("Authorization", "Bearer " + civOffJwt))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode offArr = objectMapper.readTree(offAlertsRes.getResponse().getContentAsString());
        assertEquals(0, offArr.size(), "Civilian ~700m off route corridor must NOT receive alert");

        // 5. Move ambulance ~800m ahead of J1 (so J2 at 13.0496, 80.1180 is ~250m ahead <= 1km) -> J1 clears (>50m behind), J2 triggers (<=1km ahead)!
        mockMvc.perform(post("/api/trips/" + tripId + "/location")
                        .header("Authorization", "Bearer " + driverJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"latitude\":13.0494,\"longitude\":80.1155}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/junctions/J1/command?format=text"))
                .andExpect(status().isOk())
                .andExpect(content().string("CLEAR"));

        mockMvc.perform(get("/api/junctions/J2/command?format=text"))
                .andExpect(status().isOk())
                .andExpect(content().string("TRIGGER:J2"));

        // 5b. Move past J2 on the road (~660m beyond J2, still within 1 km raw distance!) -> J2 must clear because ambulance passed > 50m beyond J2!
        mockMvc.perform(post("/api/trips/" + tripId + "/location")
                        .header("Authorization", "Bearer " + driverJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"latitude\":13.0525,\"longitude\":80.1233}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/junctions/J2/command?format=text"))
                .andExpect(status().isOk())
                .andExpect(content().string("CLEAR"));

        // 6. Complete trip -> all junctions remain CLEAR
        mockMvc.perform(post("/api/trips/" + tripId + "/complete")
                        .header("Authorization", "Bearer " + driverJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));

        mockMvc.perform(get("/api/junctions/J2/command?format=text"))
                .andExpect(status().isOk())
                .andExpect(content().string("CLEAR"));
    }

    @Test
    @DisplayName("Nearby hospital endpoint returns Trichy hospitals when ambulance GPS is in Trichy")
    void testNearbyHospitalsTrichy() throws Exception {
        MvcResult res = mockMvc.perform(get("/api/trips/hospitals?lat=10.8150&lon=78.6850"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode arr = objectMapper.readTree(res.getResponse().getContentAsString());
        assertTrue(arr.isArray() && !arr.isEmpty(), "Should return nearby hospitals for Trichy coordinates");
        double firstLat = arr.get(0).path("latitude").asDouble();
        assertTrue(firstLat > 10.5 && firstLat < 11.2,
                "Nearest hospital for Trichy GPS must be in Trichy region, got lat=" + firstLat);
    }
}
