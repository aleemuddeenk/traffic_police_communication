package com.clearpath.model;

import com.clearpath.model.enums.TripStatus;
import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "trips", indexes = {
    @Index(name = "idx_trip_status", columnList = "status"),
    @Index(name = "idx_trip_driver", columnList = "driver_id"),
    @Index(name = "idx_trip_started_at", columnList = "started_at")
})
public class Trip {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "driver_id", nullable = false)
    private AmbulanceDriver driver;

    @Column(name = "ambulance_type", length = 60)
    private String ambulanceType;

    @Column(name = "ambulance_plate", length = 40)
    private String ambulancePlate;

    @Column(name = "origin_road_name", length = 255)
    private String originRoadName;

    @Column(name = "origin_lat", nullable = false)
    private Double originLat;

    @Column(name = "origin_lon", nullable = false)
    private Double originLon;

    @Column(name = "hospital_name", nullable = false, length = 255)
    private String hospitalName;

    @Column(name = "hospital_address", length = 500)
    private String hospitalAddress;

    @Column(name = "hospital_lat", nullable = false)
    private Double hospitalLat;

    @Column(name = "hospital_lon", nullable = false)
    private Double hospitalLon;

    // Patient details (restricted to Hospital / Driver view; never sent to Civilians)
    @Column(name = "patient_name", length = 120)
    private String patientName;

    @Column(name = "patient_age")
    private Integer patientAge;

    @Column(name = "patient_condition", length = 120)
    private String patientCondition;

    @Column(name = "patient_severity", length = 30)
    private String patientSeverity = "CRITICAL";

    @Column(name = "patient_notes", length = 500)
    private String patientNotes;

    @Column(name = "current_lat", nullable = false)
    private Double currentLat;

    @Column(name = "current_lon", nullable = false)
    private Double currentLon;

    @Column(name = "heading_deg")
    private Double headingDeg = 0.0;

    @Column(name = "current_road_name", length = 255)
    private String currentRoadName;

    @Column(name = "current_route_index", nullable = false)
    private Integer currentRouteIndex = 0;

    @Column(name = "route_coords_json", columnDefinition = "TEXT")
    private String routeCoordsJson;

    @Column(name = "total_distance_km")
    private Double totalDistanceKm = 0.0;

    @Column(name = "remaining_distance_km")
    private Double remainingDistanceKm = 0.0;

    @Column(name = "eta_seconds")
    private Long etaSeconds = 0L;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private TripStatus status = TripStatus.ACTIVE;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt = Instant.now();

    @Column(name = "last_location_at", nullable = false)
    private Instant lastLocationAt = Instant.now();

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "er_acknowledged")
    private Boolean erAcknowledged = false;

    @Column(name = "er_ack_by", length = 255)
    private String erAckBy;

    @Column(name = "er_ack_at")
    private Instant erAckAt;

    @Column(name = "er_bay_note", length = 255)
    private String erBayNote;

    public Trip() {}

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public AmbulanceDriver getDriver() { return driver; }
    public void setDriver(AmbulanceDriver driver) { this.driver = driver; }

    public String getAmbulanceType() { return ambulanceType; }
    public void setAmbulanceType(String ambulanceType) { this.ambulanceType = ambulanceType; }

    public String getAmbulancePlate() { return ambulancePlate; }
    public void setAmbulancePlate(String ambulancePlate) { this.ambulancePlate = ambulancePlate; }

    public String getOriginRoadName() { return originRoadName; }
    public void setOriginRoadName(String originRoadName) { this.originRoadName = originRoadName; }

    public Double getOriginLat() { return originLat; }
    public void setOriginLat(Double originLat) { this.originLat = originLat; }

    public Double getOriginLon() { return originLon; }
    public void setOriginLon(Double originLon) { this.originLon = originLon; }

    public String getHospitalName() { return hospitalName; }
    public void setHospitalName(String hospitalName) { this.hospitalName = hospitalName; }

    public String getHospitalAddress() { return hospitalAddress; }
    public void setHospitalAddress(String hospitalAddress) { this.hospitalAddress = hospitalAddress; }

    public Double getHospitalLat() { return hospitalLat; }
    public void setHospitalLat(Double hospitalLat) { this.hospitalLat = hospitalLat; }

    public Double getHospitalLon() { return hospitalLon; }
    public void setHospitalLon(Double hospitalLon) { this.hospitalLon = hospitalLon; }

    public String getPatientName() { return patientName; }
    public void setPatientName(String patientName) { this.patientName = patientName; }

    public Integer getPatientAge() { return patientAge; }
    public void setPatientAge(Integer patientAge) { this.patientAge = patientAge; }

    public String getPatientCondition() { return patientCondition; }
    public void setPatientCondition(String patientCondition) { this.patientCondition = patientCondition; }

    public String getPatientSeverity() { return patientSeverity; }
    public void setPatientSeverity(String patientSeverity) { this.patientSeverity = patientSeverity; }

    public String getPatientNotes() { return patientNotes; }
    public void setPatientNotes(String patientNotes) { this.patientNotes = patientNotes; }

    public Double getCurrentLat() { return currentLat; }
    public void setCurrentLat(Double currentLat) { this.currentLat = currentLat; }

    public Double getCurrentLon() { return currentLon; }
    public void setCurrentLon(Double currentLon) { this.currentLon = currentLon; }

    public Double getHeadingDeg() { return headingDeg; }
    public void setHeadingDeg(Double headingDeg) { this.headingDeg = headingDeg; }

    public String getCurrentRoadName() { return currentRoadName; }
    public void setCurrentRoadName(String currentRoadName) { this.currentRoadName = currentRoadName; }

    public Integer getCurrentRouteIndex() { return currentRouteIndex; }
    public void setCurrentRouteIndex(Integer currentRouteIndex) { this.currentRouteIndex = currentRouteIndex; }

    public String getRouteCoordsJson() { return routeCoordsJson; }
    public void setRouteCoordsJson(String routeCoordsJson) { this.routeCoordsJson = routeCoordsJson; }

    public Double getTotalDistanceKm() { return totalDistanceKm; }
    public void setTotalDistanceKm(Double totalDistanceKm) { this.totalDistanceKm = totalDistanceKm; }

    public Double getRemainingDistanceKm() { return remainingDistanceKm; }
    public void setRemainingDistanceKm(Double remainingDistanceKm) { this.remainingDistanceKm = remainingDistanceKm; }

    public Long getEtaSeconds() { return etaSeconds; }
    public void setEtaSeconds(Long etaSeconds) { this.etaSeconds = etaSeconds; }

    public TripStatus getStatus() { return status; }
    public void setStatus(TripStatus status) { this.status = status; }

    public Instant getStartedAt() { return startedAt; }
    public void setStartedAt(Instant startedAt) { this.startedAt = startedAt; }

    public Instant getLastLocationAt() { return lastLocationAt; }
    public void setLastLocationAt(Instant lastLocationAt) { this.lastLocationAt = lastLocationAt; }

    public Instant getCompletedAt() { return completedAt; }
    public void setCompletedAt(Instant completedAt) { this.completedAt = completedAt; }

    public boolean isErAcknowledged() { return Boolean.TRUE.equals(erAcknowledged); }
    public void setErAcknowledged(boolean erAcknowledged) { this.erAcknowledged = erAcknowledged; }

    public String getErAckBy() { return erAckBy; }
    public void setErAckBy(String erAckBy) { this.erAckBy = erAckBy; }

    public Instant getErAckAt() { return erAckAt; }
    public void setErAckAt(Instant erAckAt) { this.erAckAt = erAckAt; }

    public String getErBayNote() { return erBayNote; }
    public void setErBayNote(String erBayNote) { this.erBayNote = erBayNote; }
}
