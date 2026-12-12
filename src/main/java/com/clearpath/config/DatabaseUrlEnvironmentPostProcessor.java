package com.clearpath.config;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Normalizes PostgreSQL connection URLs (including Supabase / Render libpq URIs like
 * postgres://... or postgresql://...) before DataSource and HibernateJpaConfiguration initialize.
 * Automatically configures PostgreSQL driver, Hibernate PostgreSQLDialect (supporting PostGIS),
 * SSL, and PgBouncer transaction pooler compatibility (prepareThreshold=0).
 */
public class DatabaseUrlEnvironmentPostProcessor implements EnvironmentPostProcessor {

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        String rawUrl = firstNonBlank(
                environment.getProperty("DATABASE_URL"),
                environment.getProperty("SPRING_DATASOURCE_URL"),
                environment.getProperty("spring.datasource.url")
        );

        if (rawUrl == null || rawUrl.isBlank()) {
            return;
        }

        String cleaned = stripQuotes(rawUrl.trim());
        String lower = cleaned.toLowerCase();

        if (!lower.startsWith("postgres://")
                && !lower.startsWith("postgresql://")
                && !lower.startsWith("jdbc:postgresql://")) {
            return;
        }

        Map<String, Object> overrides = new LinkedHashMap<>();

        try {
            String uriInput = lower.startsWith("jdbc:") ? cleaned.substring(5) : cleaned;
            if (uriInput.toLowerCase().startsWith("postgres://")) {
                uriInput = "postgresql://" + uriInput.substring("postgres://".length());
            }

            URI uri = new URI(uriInput);
            String host = uri.getHost();
            int port = uri.getPort();
            String path = (uri.getRawPath() == null || uri.getRawPath().isBlank()) ? "/postgres" : uri.getRawPath();
            String query = uri.getRawQuery();

            // Extract embedded username:password from URI if present and not overridden by env vars
            String userInfo = uri.getRawUserInfo();
            if (userInfo != null && !userInfo.isBlank()) {
                int colonIdx = userInfo.indexOf(':');
                String urlUser = colonIdx >= 0 ? userInfo.substring(0, colonIdx) : userInfo;
                String urlPass = colonIdx >= 0 ? userInfo.substring(colonIdx + 1) : "";

                if (isBlank(environment.getProperty("DATABASE_USERNAME")) && !urlUser.isBlank()) {
                    overrides.put("spring.datasource.username", URLDecoder.decode(urlUser, StandardCharsets.UTF_8));
                }
                if (isBlank(environment.getProperty("DATABASE_PASSWORD")) && !urlPass.isBlank()) {
                    overrides.put("spring.datasource.password", URLDecoder.decode(urlPass, StandardCharsets.UTF_8));
                }
            }

            if (host != null && !host.isBlank()) {
                StringBuilder jdbcUrl = new StringBuilder("jdbc:postgresql://").append(host);
                if (port > 0) {
                    jdbcUrl.append(":").append(port);
                }
                jdbcUrl.append(path);

                String finalQuery = ensureSupabaseParams(query, host, port);
                if (finalQuery != null && !finalQuery.isBlank()) {
                    jdbcUrl.append("?").append(finalQuery);
                }
                overrides.put("spring.datasource.url", jdbcUrl.toString());
            } else if (!lower.startsWith("jdbc:")) {
                overrides.put("spring.datasource.url", "jdbc:" + uriInput);
            }
        } catch (Exception ignored) {
            if (!lower.startsWith("jdbc:")) {
                String fixed = lower.startsWith("postgres://")
                        ? "jdbc:postgresql://" + cleaned.substring("postgres://".length())
                        : "jdbc:" + cleaned;
                overrides.put("spring.datasource.url", fixed);
            } else {
                overrides.put("spring.datasource.url", cleaned);
            }
        }

        overrides.put("spring.datasource.driver-class-name", "org.postgresql.Driver");
        overrides.put("spring.jpa.database-platform", "org.hibernate.dialect.PostgreSQLDialect");
        overrides.put("spring.jpa.properties.hibernate.dialect", "org.hibernate.dialect.PostgreSQLDialect");
        overrides.put("spring.datasource.hikari.connection-timeout", "15000");
        overrides.put("spring.h2.console.enabled", "false");

        environment.getPropertySources().addFirst(new MapPropertySource("clearpathDatabaseUrlOverrides", overrides));
    }

    private String ensureSupabaseParams(String query, String host, int port) {
        StringBuilder q = new StringBuilder(query == null ? "" : query);
        String lowerQ = q.toString().toLowerCase();

        boolean isSupabase = host.contains("supabase.co") || host.contains("supabase.com");
        if (isSupabase && !lowerQ.contains("sslmode=")) {
            appendParam(q, "sslmode=require");
        }
        // Supabase Transaction Pooler (port 6543) requires prepareThreshold=0 for pgjdbc
        if ((isSupabase || port == 6543) && !lowerQ.contains("preparethreshold=")) {
            appendParam(q, "prepareThreshold=0");
        }
        return q.toString();
    }

    private void appendParam(StringBuilder sb, String param) {
        if (sb.length() > 0) sb.append("&");
        sb.append(param);
    }

    private String stripQuotes(String s) {
        if ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'"))) {
            return s.substring(1, s.length() - 1).trim();
        }
        return s;
    }

    private String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) return v;
        }
        return null;
    }

    private boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
