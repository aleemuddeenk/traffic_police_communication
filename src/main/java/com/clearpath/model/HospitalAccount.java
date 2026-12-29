package com.clearpath.model;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "hospital_accounts", indexes = {
    @Index(name = "idx_hospital_code", columnList = "hospitalCode", unique = true)
})
public class HospitalAccount {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "hospital_code", nullable = false, unique = true, length = 50)
    private String hospitalCode;

    @Column(name = "hospital_name", nullable = false, length = 255)
    private String hospitalName;

    @Column(length = 255)
    private String city;

    @Column(length = 40)
    private String erPhone;

    @Column(name = "view_all_hospitals", nullable = false)
    private boolean viewAllHospitals = false;

    @Column(name = "password_hash", nullable = false, length = 255)
    private String passwordHash;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    public HospitalAccount() {}

    public HospitalAccount(String hospitalCode, String hospitalName, String city, String erPhone,
                           boolean viewAllHospitals, String passwordHash) {
        this.hospitalCode = hospitalCode;
        this.hospitalName = hospitalName;
        this.city = city;
        this.erPhone = erPhone;
        this.viewAllHospitals = viewAllHospitals;
        this.passwordHash = passwordHash;
        this.createdAt = Instant.now();
    }

    public Long getId() { return id; }
    public String getHospitalCode() { return hospitalCode; }
    public void setHospitalCode(String hospitalCode) { this.hospitalCode = hospitalCode; }
    public String getHospitalName() { return hospitalName; }
    public void setHospitalName(String hospitalName) { this.hospitalName = hospitalName; }
    public String getCity() { return city; }
    public void setCity(String city) { this.city = city; }
    public String getErPhone() { return erPhone; }
    public void setErPhone(String erPhone) { this.erPhone = erPhone; }
    public boolean isViewAllHospitals() { return viewAllHospitals; }
    public void setViewAllHospitals(boolean viewAllHospitals) { this.viewAllHospitals = viewAllHospitals; }
    public String getPasswordHash() { return passwordHash; }
    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }
    public Instant getCreatedAt() { return createdAt; }
}
