package com.clearpath.service;

import com.clearpath.dto.LocationPingDto;
import com.clearpath.model.Civilian;
import com.clearpath.model.CivilianLocationPing;
import com.clearpath.model.LocationPing;
import com.clearpath.model.Officer;
import com.clearpath.repository.CivilianLocationPingRepository;
import com.clearpath.repository.CivilianRepository;
import com.clearpath.repository.LocationPingRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

@Service
public class LocationService {

    private final LocationPingRepository locationPingRepository;
    private final CivilianLocationPingRepository civilianLocationPingRepository;
    private final CivilianRepository civilianRepository;
    private final DutyService dutyService;

    public LocationService(
            LocationPingRepository locationPingRepository,
            CivilianLocationPingRepository civilianLocationPingRepository,
            CivilianRepository civilianRepository,
            DutyService dutyService
    ) {
        this.locationPingRepository = locationPingRepository;
        this.civilianLocationPingRepository = civilianLocationPingRepository;
        this.civilianRepository = civilianRepository;
        this.dutyService = dutyService;
    }

    /**
     * Confirms the officer's delivery-style pin location, starts duty if off-duty,
     * and persists the exact coordinates with a timestamp.
     */
    @Transactional
    public LocationPing confirmLocation(Officer officer, LocationPingDto dto) {
        if (!dutyService.isOnDuty(officer)) {
            dutyService.startDuty(officer);
        }

        Optional<LocationPing> existing = locationPingRepository.findByOfficer(officer);
        LocationPing ping;
        if (existing.isPresent()) {
            ping = existing.get();
            ping.update(dto.latitude(), dto.longitude(), dto.heading(), dto.speed());
        } else {
            ping = new LocationPing(officer, dto.latitude(), dto.longitude(), dto.heading(), dto.speed());
        }

        return locationPingRepository.save(ping);
    }

    /**
     * Records regular live location telemetry for on-duty officers.
     */
    @Transactional
    public LocationPing recordLocation(Officer officer, LocationPingDto dto) {
        if (!dutyService.isOnDuty(officer)) {
            // Auto-start duty if transmitting location
            dutyService.startDuty(officer);
        }

        Optional<LocationPing> existing = locationPingRepository.findByOfficer(officer);
        LocationPing ping;
        if (existing.isPresent()) {
            ping = existing.get();
            ping.update(dto.latitude(), dto.longitude(), dto.heading(), dto.speed());
        } else {
            ping = new LocationPing(officer, dto.latitude(), dto.longitude(), dto.heading(), dto.speed());
        }

        return locationPingRepository.save(ping);
    }

    /**
     * Records live location telemetry for civilians without requiring map or pin.
     */
    @Transactional
    public CivilianLocationPing recordCivilianLocation(Civilian civilian, LocationPingDto dto) {
        Optional<CivilianLocationPing> existing = civilianLocationPingRepository.findByCivilian(civilian);
        CivilianLocationPing ping;
        if (existing.isPresent()) {
            ping = existing.get();
            ping.update(dto.latitude(), dto.longitude(), dto.heading(), dto.speed());
        } else {
            ping = new CivilianLocationPing(civilian, dto.latitude(), dto.longitude(), dto.heading(), dto.speed());
        }

        civilian.setLastSeenAt(Instant.now());
        civilianRepository.save(civilian);
        return civilianLocationPingRepository.save(ping);
    }

    public Optional<LocationPing> getOfficerLocation(Officer officer) {
        return locationPingRepository.findByOfficer(officer);
    }

    public Optional<CivilianLocationPing> getCivilianLocation(Civilian civilian) {
        return civilianLocationPingRepository.findByCivilian(civilian);
    }
}
