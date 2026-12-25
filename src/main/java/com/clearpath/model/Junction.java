package com.clearpath.model;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "junctions", indexes = {
    @Index(name = "idx_junction_code", columnList = "junctionCode", unique = true)
})
public class Junction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 30)
    private String junctionCode; // e.g. J1, J2, J3

    @Column(nullable = false, length = 150)
    private String name;

    @Column(name = "road_name", length = 200)
    private String roadName;

    @Column(nullable = false)
    private Double latitude;

    @Column(nullable = false)
    private Double longitude;

    @Column(name = "esp32_address", length = 120)
    private String esp32Address;

    @Column(name = "trigger_radius_meters", nullable = false)
    private Double triggerRadiusMeters = 1000.0;

    @Column(name = "triggered", nullable = false)
    private boolean triggered = false;

    @Column(name = "active_command", nullable = false, length = 60)
    private String activeCommand = "CLEAR";

    @Column(name = "active_trip_id")
    private Long activeTripId;

    @Column(name = "last_triggered_at")
    private Instant lastTriggeredAt;

    @Column(name = "last_updated_at", nullable = false)
    private Instant lastUpdatedAt = Instant.now();

    public Junction() {}

    public Junction(String junctionCode, String name, String roadName, Double latitude, Double longitude, String esp32Address) {
        this.junctionCode = junctionCode;
        this.name = name;
        this.roadName = roadName;
        this.latitude = latitude;
        this.longitude = longitude;
        this.esp32Address = esp32Address;
        this.activeCommand = "CLEAR";
        this.triggered = false;
        this.lastUpdatedAt = Instant.now();
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getJunctionCode() { return junctionCode; }
    public void setJunctionCode(String junctionCode) { this.junctionCode = junctionCode; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String getRoadName() { return roadName; }
    public void setRoadName(String roadName) { this.roadName = roadName; }

    public Double getLatitude() { return latitude; }
    public void setLatitude(Double latitude) { this.latitude = latitude; }

    public Double getLongitude() { return longitude; }
    public void setLongitude(Double longitude) { this.longitude = longitude; }

    public String getEsp32Address() { return esp32Address; }
    public void setEsp32Address(String esp32Address) { this.esp32Address = esp32Address; }

    public Double getTriggerRadiusMeters() { return triggerRadiusMeters; }
    public void setTriggerRadiusMeters(Double triggerRadiusMeters) { this.triggerRadiusMeters = triggerRadiusMeters; }

    public boolean isTriggered() { return triggered; }
    public void setTriggered(boolean triggered) { this.triggered = triggered; }

    public String getActiveCommand() { return activeCommand; }
    public void setActiveCommand(String activeCommand) { this.activeCommand = activeCommand; }

    public Long getActiveTripId() { return activeTripId; }
    public void setActiveTripId(Long activeTripId) { this.activeTripId = activeTripId; }

    public Instant getLastTriggeredAt() { return lastTriggeredAt; }
    public void setLastTriggeredAt(Instant lastTriggeredAt) { this.lastTriggeredAt = lastTriggeredAt; }

    public Instant getLastUpdatedAt() { return lastUpdatedAt; }
    public void setLastUpdatedAt(Instant lastUpdatedAt) { this.lastUpdatedAt = lastUpdatedAt; }
}
