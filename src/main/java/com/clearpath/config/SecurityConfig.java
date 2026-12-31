package com.clearpath.config;

import com.clearpath.security.JwtAuthenticationFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {
    private final JwtAuthenticationFilter jwtAuthenticationFilter;

    public SecurityConfig(JwtAuthenticationFilter jwtAuthenticationFilter) {
        this.jwtAuthenticationFilter = jwtAuthenticationFilter;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
            .csrf(AbstractHttpConfigurer::disable)
            .cors(cors -> cors.configurationSource(corsConfigurationSource()))
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                // Static resources & PWA files
                .requestMatchers(
                    "/",
                    "/index.html",
                    "/civilian.html",
                    "/privacy.html",
                    "/terms.html",
                    "/manifest.json",
                    "/sw.js",
                    "/css/**",
                    "/js/**",
                    "/audio/**",
                    "/icons/**",
                    "/images/**",
                    "/favicon.ico",
                    "/favicon.svg"
                ).permitAll()
                // Public auth, health & error endpoints (police + civilian OTP + driver + keep-warm ping)
                .requestMatchers("/api/auth/**", "/api/health", "/error").permitAll()
                // Public hospital directory search & ESP32 Junction polling endpoints
                .requestMatchers(org.springframework.http.HttpMethod.GET, "/api/junctions/**", "/api/trips/hospitals").permitAll()
                // WebSocket connection handshakes
                .requestMatchers("/ws/**", "/ws-direct/**").permitAll()
                // Ambulance Driver trip creation & live GPS streaming restricted strictly to Ambulance Drivers
                .requestMatchers("/api/trips/start", "/api/trips/*/location", "/api/trips/*/complete", "/api/trips/*/cancel").hasAnyRole("AMBULANCE", "DRIVER")
                // Hospital ER Console endpoints strictly restricted to authenticated Hospitals
                .requestMatchers("/api/hospital/**").hasAnyRole("HOSPITAL")
                // Ambulance reporting, editing, and alert dispatch strictly restricted to Police
                .requestMatchers(org.springframework.http.HttpMethod.POST, "/api/alerts/**", "/api/ambulance/**").hasAnyRole("OFFICER", "POLICE")
                .requestMatchers("/api/duty/**", "/api/location/confirm").hasAnyRole("OFFICER", "POLICE")
                // Junction management/testing allowed for Police & Ambulance Drivers (blocked for Civilians)
                .requestMatchers(org.springframework.http.HttpMethod.POST, "/api/junctions/**").hasAnyRole("OFFICER", "POLICE", "AMBULANCE", "DRIVER")
                // Location reporting (Civilian, Police, and Ambulance Driver roles)
                .requestMatchers("/api/location/**", "/api/civilian/location/**").authenticated()
                // All other business endpoints require authenticated session
                .anyRequest().authenticated()
            )
            .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOriginPatterns(List.of("*"));
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS", "PATCH"));
        configuration.setAllowedHeaders(List.of("*"));
        configuration.setAllowCredentials(true);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }
}
