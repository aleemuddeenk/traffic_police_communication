package com.clearpath.security;

import com.clearpath.model.Civilian;
import com.clearpath.model.Officer;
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
 * Loads user details for both officers (by officerId/email) and civilians (by UUID, email, or phone).
 */
@Service
public class CustomUserDetailsService implements UserDetailsService {

    public static final String CIVILIAN_PREFIX = "CIV:";

    private final OfficerRepository officerRepository;
    private final CivilianLookupService civilianLookupService;

    public CustomUserDetailsService(
            OfficerRepository officerRepository,
            CivilianLookupService civilianLookupService
    ) {
        this.officerRepository = officerRepository;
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
