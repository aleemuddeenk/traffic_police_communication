package com.clearpath;

import com.clearpath.model.Civilian;
import com.clearpath.security.JwtTokenProvider;
import com.clearpath.service.CivilianLookupService;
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

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class HospitalErPortalTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private CivilianLookupService civilianLookupService;

    @Test
    @DisplayName("Civilian gets 403 Forbidden on Hospital ER endpoints while HOSP-101 sees full patient details & confirms bay")
    void testHospitalErAuthPrivacyAndBayAck() throws Exception {
        // 1. Civilian must be blocked from Hospital ER endpoints
        Civilian civ = civilianLookupService.findOrProvisionCivilian(
                "civ-hosp-block@example.com", "civ-hosp-block@example.com", null, null);
        String civJwt = jwtTokenProvider.generateToken(civ.getPrincipalKey(), "ROLE_CIVILIAN");

        mockMvc.perform(get("/api/hospital/trips/active")
                        .header("Authorization", "Bearer " + civJwt))
                .andExpect(status().isForbidden());

        // 2. Driver logs in & starts trip with confidential patient details
        MvcResult drvLogin = mockMvc.perform(post("/api/auth/driver/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"driverId\":\"AMB-101\",\"password\":\"password123\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String driverJwt = objectMapper.readTree(drvLogin.getResponse().getContentAsString()).path("token").asText();

        String tripReq = objectMapper.writeValueAsString(Map.ofEntries(
                Map.entry("originLat", 10.8150),
                Map.entry("originLon", 78.6850),
                Map.entry("hospitalName", "Apollo Speciality Hospitals Trichy"),
                Map.entry("hospitalAddress", "Thillai Nagar, Trichy"),
                Map.entry("hospitalLat", 10.8220),
                Map.entry("hospitalLon", 78.6880),
                Map.entry("patientName", "ER Confidential Patient"),
                Map.entry("patientAge", 61),
                Map.entry("patientCondition", "Cardiac Arrest"),
                Map.entry("patientSeverity", "CRITICAL"),
                Map.entry("patientNotes", "Defibrillator & Cath Lab needed")
        ));
        MvcResult tripRes = mockMvc.perform(post("/api/trips/start")
                        .header("Authorization", "Bearer " + driverJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(tripReq))
                .andExpect(status().isOk())
                .andReturn();
        long tripId = objectMapper.readTree(tripRes.getResponse().getContentAsString()).path("tripId").asLong();

        // 3. Hospital HOSP-101 logs in via /api/auth/hospital/login (used by Vercel app)
        MvcResult hospLogin = mockMvc.perform(post("/api/auth/hospital/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"hospitalCode\":\"HOSP-101\",\"password\":\"password123\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("HOSPITAL"))
                .andExpect(jsonPath("$.profile.hospitalCode").value("HOSP-101"))
                .andReturn();
        String hospJwt = objectMapper.readTree(hospLogin.getResponse().getContentAsString()).path("token").asText();

        // 4. Hospital sees full private patient record
        MvcResult hospTrips = mockMvc.perform(get("/api/hospital/trips/active?scope=mine")
                        .header("Authorization", "Bearer " + hospJwt))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode tripsArr = objectMapper.readTree(hospTrips.getResponse().getContentAsString());
        assertTrue(tripsArr.isArray() && tripsArr.size() >= 1);
        JsonNode first = tripsArr.get(0);
        assertEquals("ER Confidential Patient", first.path("patient").path("name").asText());
        assertEquals("Defibrillator & Cath Lab needed", first.path("patient").path("notes").asText());

        // 5. Hospital confirms Trauma Bay Ready -> Driver trip sees erAcknowledged=true
        mockMvc.perform(post("/api/hospital/trips/" + tripId + "/ack")
                        .header("Authorization", "Bearer " + hospJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bayNote\":\"Trauma Bay 2 Ready\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.erAcknowledged").value(true))
                .andExpect(jsonPath("$.erBayNote").value("Trauma Bay 2 Ready"));

        mockMvc.perform(get("/api/trips/current")
                        .header("Authorization", "Bearer " + driverJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.erAcknowledged").value(true))
                .andExpect(jsonPath("$.erBayNote").value("Trauma Bay 2 Ready"));

        // Clean up active trip
        mockMvc.perform(post("/api/trips/" + tripId + "/complete")
                        .header("Authorization", "Bearer " + driverJwt))
                .andExpect(status().isOk());
    }
}
