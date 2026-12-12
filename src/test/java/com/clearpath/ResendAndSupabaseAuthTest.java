package com.clearpath;

import com.clearpath.config.DatabaseUrlEnvironmentPostProcessor;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.MapPropertySource;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class ResendAndSupabaseAuthTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    @DisplayName("GET /api/auth/config exposes public Supabase project settings without secret keys")
    void testAuthConfigEndpoint() throws Exception {
        mockMvc.perform(get("/api/auth/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.supabaseUrl", containsString("supabase.co")))
                .andExpect(jsonPath("$.supabasePublishableKey", not(emptyOrNullString())));
    }

    @Test
    @DisplayName("Civilian can verify via Email OTP and receives 403 Forbidden on Police report endpoints")
    void testCivilianEmailOtpAndStrictRbac() throws Exception {
        // 1. Send OTP to email
        mockMvc.perform(post("/api/auth/civilian/send-otp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"citizen.driver@example.com\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.target").value("citizen.driver@example.com"));

        // 2. Verify OTP and receive token
        MvcResult verifyRes = mockMvc.perform(post("/api/auth/civilian/verify-otp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"citizen.driver@example.com\",\"otp\":\"123456\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token", not(emptyOrNullString())))
                .andExpect(jsonPath("$.role").value("CIVILIAN"))
                .andExpect(jsonPath("$.profile.email").value("citizen.driver@example.com"))
                .andReturn();

        JsonNode json = objectMapper.readTree(verifyRes.getResponse().getContentAsString());
        String civToken = json.get("token").asText();

        // 3. Civilian can update live location
        mockMvc.perform(post("/api/location/update")
                        .header("Authorization", "Bearer " + civToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"latitude\":13.0489,\"longitude\":80.1084}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("CIVILIAN"));

        // 4. Civilian attempting to report an ambulance must receive 403 Forbidden
        mockMvc.perform(post("/api/ambulance/report")
                        .header("Authorization", "Bearer " + civToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"latitude\":13.0489,\"longitude\":80.1084,\"compassDirection\":\"N\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Police login with Officer ID continues to work alongside Supabase auth")
    void testPoliceLoginWorks() throws Exception {
        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"officerId\":\"POLICE-101\",\"password\":\"password123\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token", not(emptyOrNullString())))
                .andExpect(jsonPath("$.profile.officerId").value("POLICE-101"));
    }

    @Test
    @DisplayName("DatabaseUrlEnvironmentPostProcessor normalizes Supabase postgresql:// URIs and sets PostgreSQLDialect")
    void testDatabaseUrlPostProcessorNormalizesSupabaseUri() {
        MockEnvironment env = new MockEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("testEnv", Map.of(
                "DATABASE_URL", "postgresql://postgres.voatwdmeggmgdmfzxlll:mySecret@aws-0-ap-south-1.pooler.supabase.com:6543/postgres"
        )));

        new DatabaseUrlEnvironmentPostProcessor().postProcessEnvironment(env, new SpringApplication());

        assertEquals(
                "jdbc:postgresql://aws-0-ap-south-1.pooler.supabase.com:6543/postgres?sslmode=require&prepareThreshold=0",
                env.getProperty("spring.datasource.url")
        );
        assertEquals("org.postgresql.Driver", env.getProperty("spring.datasource.driver-class-name"));
        assertEquals("postgres.voatwdmeggmgdmfzxlll", env.getProperty("spring.datasource.username"));
        assertEquals("mySecret", env.getProperty("spring.datasource.password"));
        assertEquals("org.hibernate.dialect.PostgreSQLDialect", env.getProperty("spring.jpa.database-platform"));
    }

    @Test
    @DisplayName("DatabaseUrlEnvironmentPostProcessor handles special password characters and auto-appends Supabase ref to pooler user")
    void testDatabaseUrlPostProcessorSpecialPasswordAndPoolerUser() {
        MockEnvironment env = new MockEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("testEnv", Map.of(
                "DATABASE_URL", "postgresql://postgres:p@ss#123@aws-0-ap-south-1.pooler.supabase.com:5432/postgres",
                "SUPABASE_URL", "https://voatwdmeggmgdmfzxlll.supabase.co"
        )));

        new DatabaseUrlEnvironmentPostProcessor().postProcessEnvironment(env, new SpringApplication());

        assertEquals(
                "jdbc:postgresql://aws-0-ap-south-1.pooler.supabase.com:5432/postgres?sslmode=require&prepareThreshold=0",
                env.getProperty("spring.datasource.url")
        );
        assertEquals("postgres.voatwdmeggmgdmfzxlll", env.getProperty("spring.datasource.username"));
        assertEquals("p@ss#123", env.getProperty("spring.datasource.password"));
    }
}
