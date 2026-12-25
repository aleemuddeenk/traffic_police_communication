package com.clearpath;

import com.clearpath.config.DatabaseUrlEnvironmentPostProcessor;
import com.clearpath.repository.EmailNotificationLogRepository;
import com.clearpath.service.ResendEmailServiceImpl;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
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

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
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

    @Autowired
    private EmailNotificationLogRepository emailNotificationLogRepository;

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

    @Test
    @DisplayName("Civilian Sign Up, Password Sign In, and Forgot/Reset Password work end-to-end")
    void testCivilianSignupLoginAndPasswordReset() throws Exception {
        String email = "signup.user@example.com";

        // 1. Send OTP for Sign Up
        mockMvc.perform(post("/api/auth/civilian/send-otp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\"}"))
                .andExpect(status().isOk());

        // 2. Sign up with name + email + password + mock OTP
        mockMvc.perform(post("/api/auth/civilian/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"Karthik Raja\",\"email\":\"" + email + "\",\"phoneNumber\":\"9876543210\",\"password\":\"pass1234\",\"otp\":\"123456\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token", not(emptyOrNullString())))
                .andExpect(jsonPath("$.profile.displayName").value("Karthik Raja"));

        // 3. Log in again using just email + password
        mockMvc.perform(post("/api/auth/civilian/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"pass1234\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token", not(emptyOrNullString())))
                .andExpect(jsonPath("$.profile.email").value(email));

        // 4. Wrong password is rejected with 401
        mockMvc.perform(post("/api/auth/civilian/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"wrongpass\"}"))
                .andExpect(status().isUnauthorized());

        // 5. Forgot password + Reset password
        mockMvc.perform(post("/api/auth/civilian/forgot-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.target").value(email));

        mockMvc.perform(post("/api/auth/civilian/reset-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"otp\":\"123456\",\"newPassword\":\"newpass99\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token", not(emptyOrNullString())));

        // 6. Log in with new password succeeds
        mockMvc.perform(post("/api/auth/civilian/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"newpass99\"}"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("Free Gmail Apps Script webhook sends OTP email over HTTPS without a custom domain")
    void testGmailAppsScriptWebhookDelivery() throws Exception {
        AtomicReference<String> receivedBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/exec", exchange -> {
            byte[] bytes = exchange.getRequestBody().readAllBytes();
            receivedBody.set(new String(bytes, StandardCharsets.UTF_8));
            byte[] resp = "{\"status\":\"success\",\"messageId\":\"test-1\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/exec";
            ResendEmailServiceImpl emailService = new ResendEmailServiceImpl(
                    "", "", url, "my-secret", emailNotificationLogRepository, objectMapper);

            assertTrue(emailService.isConfigured());
            var result = emailService.sendOtpEmail("friend@gmail.com", "482910");
            assertTrue(result.sent(), "Webhook delivery should succeed");
            assertEquals("GMAIL_WEBHOOK", result.provider());

            JsonNode sentJson = objectMapper.readTree(receivedBody.get());
            assertEquals("my-secret", sentJson.get("secret").asText());
            assertEquals("friend@gmail.com", sentJson.get("to").asText());
            assertTrue(sentJson.get("subject").asText().contains("482910"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("Public /api/health returns UP without authentication for keep-warm pings")
    void testPublicHealthEndpoint() throws Exception {
        mockMvc.perform(get("/api/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.service").value("clearpath"));
    }

    @Test
    @DisplayName("Authenticated police user can reverse-geocode and search locations by name")
    void testLocationReverseAndPlaceSearch() throws Exception {
        MvcResult loginRes = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"officerId\":\"POLICE-101\",\"password\":\"password123\"}"))
                .andExpect(status().isOk())
                .andReturn();

        String jwt = objectMapper.readTree(loginRes.getResponse().getContentAsString()).get("token").asText();

        mockMvc.perform(get("/api/location/reverse")
                        .param("lat", "13.0489")
                        .param("lon", "80.1084")
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roadName").isNotEmpty());

        mockMvc.perform(get("/api/location/search")
                        .param("q", "Poonamallee")
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].shortName").isNotEmpty())
                .andExpect(jsonPath("$[0].latitude").isNumber())
                .andExpect(jsonPath("$[0].longitude").isNumber());
    }

    @Test
    @DisplayName("Public /api/auth/config exposes allowMockOtp and emailOtpRequired flags")
    void testAuthConfigExposesEmailOtpRequirement() throws Exception {
        mockMvc.perform(get("/api/auth/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.allowMockOtp").isBoolean())
                .andExpect(jsonPath("$.emailOtpRequired").isBoolean());
    }
}
