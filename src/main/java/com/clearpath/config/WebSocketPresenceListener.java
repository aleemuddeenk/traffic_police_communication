package com.clearpath.config;

import com.clearpath.repository.CivilianLocationPingRepository;
import com.clearpath.repository.OfficerRepository;
import com.clearpath.security.CustomUserDetailsService;
import com.clearpath.service.CivilianLookupService;
import com.clearpath.service.DutyService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.user.SimpUser;
import org.springframework.messaging.simp.user.SimpUserRegistry;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.security.Principal;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Automatically marks users offline on the server when they close the browser/app
 * (WebSocket disconnects without reconnecting within a short 4-second page-refresh grace window).
 */
@Component
public class WebSocketPresenceListener {

    private static final Logger log = LoggerFactory.getLogger(WebSocketPresenceListener.class);

    private final SimpUserRegistry userRegistry;
    private final CivilianLookupService civilianLookupService;
    private final CivilianLocationPingRepository civilianLocationPingRepository;
    private final OfficerRepository officerRepository;
    private final DutyService dutyService;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();

    public WebSocketPresenceListener(
            SimpUserRegistry userRegistry,
            CivilianLookupService civilianLookupService,
            CivilianLocationPingRepository civilianLocationPingRepository,
            OfficerRepository officerRepository,
            DutyService dutyService
    ) {
        this.userRegistry = userRegistry;
        this.civilianLookupService = civilianLookupService;
        this.civilianLocationPingRepository = civilianLocationPingRepository;
        this.officerRepository = officerRepository;
        this.dutyService = dutyService;
    }

    @EventListener
    public void handleSessionDisconnect(SessionDisconnectEvent event) {
        Principal user = event.getUser();
        if (user == null || user.getName() == null || user.getName().isBlank()) {
            return;
        }
        String principalName = user.getName();

        // Wait 4 seconds so accidental page refreshes (which reconnect within ~1s) stay active,
        // while closing the app/tab marks the user offline immediately afterward.
        scheduler.schedule(() -> checkAndMarkOffline(principalName), 4, TimeUnit.SECONDS);
    }

    private void checkAndMarkOffline(String principalName) {
        try {
            SimpUser activeUser = userRegistry.getUser(principalName);
            if (activeUser != null && !activeUser.getSessions().isEmpty()) {
                return; // User refreshed or has another open session — keep active
            }

            if (principalName.startsWith(CustomUserDetailsService.CIVILIAN_PREFIX)) {
                civilianLookupService.findByIdentifier(principalName).ifPresent(civ ->
                        civilianLocationPingRepository.findByCivilian(civ).ifPresent(ping -> {
                            if (ping.isActive()) {
                                ping.setActive(false);
                                civilianLocationPingRepository.save(ping);
                                log.info("[PRESENCE] Marked civilian offline after app close: {}", principalName);
                            }
                        })
                );
            } else {
                officerRepository.findByOfficerId(principalName).ifPresent(officer -> {
                    if (dutyService.isOnDuty(officer)) {
                        dutyService.endDuty(officer);
                        log.info("[PRESENCE] Ended police duty after app close: {}", principalName);
                    }
                });
            }
        } catch (Exception ex) {
            log.debug("Presence cleanup skipped for {}: {}", principalName, ex.getMessage());
        }
    }
}
