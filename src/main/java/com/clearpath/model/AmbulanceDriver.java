package com.clearpath.model;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "ambulance_drivers", indexes = {
    @Index(name = "idx_driver_driver_id", columnList = "driverId", unique = true)
})
public class AmbulanceDriver {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 50)
    private String driverId;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(name = "license_number", length = 60)
    private String licenseNumber;

    @Column(name = "vehicle_plate", length = 40)
    private String vehiclePlate;

    @Column(name = "ambulance_type", length = 60)
    private String ambulanceType = "Advanced Life Support (ALS)";

    @Column(length = 20)
    private String phone;

    @Column(name = "password_hash", nullable = false, length = 255)
    private String passwordHash;

    @Column(name = "role", nullable = false, length = 50)
    private String role = "ROLE_AMBULANCE";

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    public AmbulanceDriver() {}

    public AmbulanceDriver(String driverId, String name, String licenseNumber, String vehiclePlate,
                           String ambulanceType, String phone, String passwordHash) {
        this.driverId = driverId;
        this.name = name;
        this.licenseNumber = licenseNumber;
        this.vehiclePlate = vehiclePlate;
        this.ambulanceType = ambulanceType;
        this.phone = phone;
        this.passwordHash = passwordHash;
        this.createdAt = Instant.now();
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getDriverId() { return driverId; }
    public void setDriverId(String driverId) { this.driverId = driverId; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String getLicenseNumber() { return licenseNumber; }
    public void setLicenseNumber(String licenseNumber) { this.licenseNumber = licenseNumber; }

    public String getVehiclePlate() { return vehiclePlate; }
    public void setVehiclePlate(String vehiclePlate) { this.vehiclePlate = vehiclePlate; }

    public String getAmbulanceType() { return ambulanceType; }
    public void setAmbulanceType(String ambulanceType) { this.ambulanceType = ambulanceType; }

    public String getPhone() { return phone; }
    public void setPhone(String phone) { this.phone = phone; }

    public String getPasswordHash() { return passwordHash; }
    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }

    public String getRole() { return role; }
    public void setRole(String role) { this.role = role; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
