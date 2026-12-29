package com.clearpath.security;

import com.clearpath.model.AmbulanceDriver;
import com.clearpath.model.Civilian;
import com.clearpath.model.HospitalAccount;
import com.clearpath.model.Officer;
import com.clearpath.repository.AmbulanceDriverRepository;
import com.clearpath.repository.HospitalAccountRepository;
import com.clearpath.repository.OfficerRepository;
import com.clearpath.service.CivilianLookupService;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Loads user details for officers, ambulance drivers, and civilians.
 */
@Service
public class CustomUserDetailsService implements UserDetailsService {

    public static final String CIVILIAN_PREFIX = "CIV:";
    public static final String DRIVER_PREFIX = "DRV:";
    public static final String HOSPITAL_PREFIX = "HOSP:";

    private final OfficerRepository officerRepository;
    private final AmbulanceDriverRepository driverRepository;
    private final HospitalAccountRepository hospitalRepository;
    private final CivilianLookupService civilianLookupService;

    public CustomUserDetailsService(
            OfficerRepository officerRepository,
            AmbulanceDriverRepository driverRepository,
            HospitalAccountRepository hospitalRepository,
            CivilianLookupService civilianLookupService
    ) {
        this.officerRepository = officerRepository;
        this.driverRepository = driverRepository;
        this.hospitalRepository = hospitalRepository;
        this.civilianLookupService = civilianLookupService;
    }

    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        if (username.startsWith(CIVILIAN_PREFIX)) {
            String key = username.substring(CIVILIAN_PREFIX.length());
            Civilian civilian = civilianLookupService.findByIdentifier(key)
                    .orElseThrow(() -> new UsernameNotFoundException("Civilian not found: " + key));
            return new User(
                    CIVILIAN_PREFIX + civilian.getPrincipalKey(),
                    "{noop}OTP_AUTHENTICATED",
                    List.of(
                            new SimpleGrantedAuthority("ROLE_CIVILIAN"),
                            new SimpleGrantedAuthority("CIVILIAN")
                    )
            );
        } else if (username.startsWith(DRIVER_PREFIX)) {
            String key = username.substring(DRIVER_PREFIX.length());
            AmbulanceDriver driver = driverRepository.findByDriverIdIgnoreCase(key)
                    .orElseThrow(() -> new UsernameNotFoundException("Ambulance driver not found: " + key));
            return new User(
                    DRIVER_PREFIX + driver.getDriverId(),
                    driver.getPasswordHash(),
                    List.of(
                            new SimpleGrantedAuthority("ROLE_AMBULANCE"),
                            new SimpleGrantedAuthority("AMBULANCE"),
                            new SimpleGrantedAuthority("ROLE_DRIVER"),
                            new SimpleGrantedAuthority("DRIVER")
                    )
            );
        } else if (username.startsWith(HOSPITAL_PREFIX)) {
            String key = username.substring(HOSPITAL_PREFIX.length());
            HospitalAccount hospital = hospitalRepository.findByHospitalCodeIgnoreCase(key)
                    .orElseThrow(() -> new UsernameNotFoundException("Hospital account not found: " + key));
            return new User(
                    HOSPITAL_PREFIX + hospital.getHospitalCode(),
                    hospital.getPasswordHash(),
                    List.of(
                            new SimpleGrantedAuthority("ROLE_HOSPITAL"),
                            new SimpleGrantedAuthority("HOSPITAL")
                    )
            );
        } else {
            Officer officer = officerRepository.findByOfficerId(username)
                    .orElseThrow(() -> new UsernameNotFoundException("Officer not found: " + username));
            return buildOfficerUserDetails(officer);
        }
    }

    public UserDetails loadOfficerByEmailOrId(String identifier) {
        if (identifier == null || identifier.isBlank()) return null;
        return officerRepository.findByOfficerId(identifier)
                .or(() -> officerRepository.findByEmailIgnoreCase(identifier.trim()))
                .map(this::buildOfficerUserDetails)
                .orElse(null);
    }

    private UserDetails buildOfficerUserDetails(Officer officer) {
        return new User(
                officer.getOfficerId(),
                officer.getPasswordHash(),
                List.of(
                        new SimpleGrantedAuthority("ROLE_OFFICER"),
                        new SimpleGrantedAuthority("ROLE_POLICE"),
                        new SimpleGrantedAuthority("POLICE")
                )
        );
    }
}
