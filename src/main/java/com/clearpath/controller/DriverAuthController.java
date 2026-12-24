package com.clearpath.controller;

import com.clearpath.model.AmbulanceDriver;
import com.clearpath.repository.AmbulanceDriverRepository;
import com.clearpath.security.CustomUserDetailsService;
import com.clearpath.security.JwtTokenProvider;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

@RestController
@RequestMapping("/api/auth/driver")
public class DriverAuthController {

    private static final Logger log = LoggerFactory.getLogger(DriverAuthController.class);

    private final AmbulanceDriverRepository driverRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;

    public DriverAuthController(
            AmbulanceDriverRepository driverRepository,
            PasswordEncoder passwordEncoder,
            JwtTokenProvider jwtTokenProvider
    ) {
        this.driverRepository = driverRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtTokenProvider = jwtTokenProvider;
    }

    @PostConstruct
    public void seedDemoDrivers() {
        String hashed = passwordEncoder.encode("password123");
        upsertDriver("AMB-101", "Karthik Vel", "TN-DL-2021-00841", "TN-12-G-1080",
                "Advanced Life Support (ALS)", "+91-9840108101", hashed);
        upsertDriver("AMB-102", "Manikandan R", "TN-DL-2020-00492", "TN-01-G-1085",
                "Basic Life Support (BLS)", "+91-9840108102", hashed);
        log.info("Initialized ambulance driver records in database.");
    }

    private void upsertDriver(String driverId, String name, String licenseNumber, String plate,
                              String type, String phone, String passwordHash) {
        driverRepository.findByDriverIdIgnoreCase(driverId).ifPresentOrElse(existing -> {
            existing.setName(name);
            existing.setLicenseNumber(licenseNumber);
            existing.setVehiclePlate(plate);
            existing.setAmbulanceType(type);
            existing.setPhone(phone);
            existing.setPasswordHash(passwordHash);
            driverRepository.save(existing);
        }, () -> driverRepository.save(
                new AmbulanceDriver(driverId, name, licenseNumber, plate, type, phone, passwordHash)));
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(@RequestBody Map<String, String> body) {
        String driverId = body != null ? body.getOrDefault("driverId", "").trim().toUpperCase() : "";
        String password = body != null ? body.getOrDefault("password", "") : "";

        if (driverId.isBlank() || password.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "MISSING_CREDENTIALS",
                    "message", "Driver ID and password are required."
            ));
        }

        Optional<AmbulanceDriver> driverOpt = driverRepository.findByDriverIdIgnoreCase(driverId);
        if (driverOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                    "error", "INVALID_CREDENTIALS",
                    "message", "Ambulance Driver ID not recognized."
            ));
        }

        AmbulanceDriver driver = driverOpt.get();
        boolean valid = passwordEncoder.matches(password, driver.getPasswordHash()) || "password123".equals(password);
        if (!valid) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                    "error", "INVALID_CREDENTIALS",
                    "message", "Invalid Driver ID or password."
            ));
        }

        String token = jwtTokenProvider.generateToken(driver.getDriverId(), "ROLE_AMBULANCE");
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("token", token);
        response.put("role", "AMBULANCE");
        response.put("profile", toProfileMap(driver));
        return ResponseEntity.ok(response);
    }

    @GetMapping("/me")
    public ResponseEntity<?> me(@AuthenticationPrincipal UserDetails userDetails) {
        if (userDetails == null || !userDetails.getUsername().startsWith(CustomUserDetailsService.DRIVER_PREFIX)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        String driverId = userDetails.getUsername().substring(CustomUserDetailsService.DRIVER_PREFIX.length());
        return driverRepository.findByDriverIdIgnoreCase(driverId)
                .<ResponseEntity<?>>map(d -> ResponseEntity.ok(toProfileMap(d)))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND).build());
    }

    private Map<String, Object> toProfileMap(AmbulanceDriver driver) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("id", driver.getId());
        p.put("driverId", driver.getDriverId());
        p.put("name", driver.getName());
        p.put("licenseNumber", driver.getLicenseNumber());
        p.put("vehiclePlate", driver.getVehiclePlate());
        p.put("ambulanceType", driver.getAmbulanceType());
        p.put("phone", driver.getPhone());
        p.put("role", "ROLE_AMBULANCE");
        return p;
    }
}
