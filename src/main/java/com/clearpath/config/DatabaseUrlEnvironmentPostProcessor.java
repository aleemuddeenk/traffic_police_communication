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
 * Automatically configures PostgreSQL driver, Hibernate PostgreSQLDialect, SSL,
 * PgBouncer transaction pooler compatibility (prepareThreshold=0), and Supabase Supavisor
 * tenant usernames (postgres.<project-ref>).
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
        String extractedHost = null;
        String extractedUser = null;

        try {
            String withoutJdbc = lower.startsWith("jdbc:") ? cleaned.substring(5) : cleaned;
            String normalizedScheme = withoutJdbc.toLowerCase().startsWith("postgres://")
                    ? "postgresql://" + withoutJdbc.substring("postgres://".length())
                    : withoutJdbc;

            // Safely split userinfo at the LAST '@' before host/path so unencoded '@' or '#' in passwords work
            String schemePrefix = "postgresql://";
            String afterScheme = normalizedScheme.substring(schemePrefix.length());
            int slashIdx = afterScheme.indexOf('/');
            String authorityPart = slashIdx >= 0 ? afterScheme.substring(0, slashIdx) : afterScheme;
            String restPart = slashIdx >= 0 ? afterScheme.substring(slashIdx) : "/postgres";

            int lastAt = authorityPart.lastIndexOf('@');
            String userInfo = null;
            String hostPortPart = authorityPart;
            if (lastAt >= 0) {
                userInfo = authorityPart.substring(0, lastAt);
                hostPortPart = authorityPart.substring(lastAt + 1);
            }

            URI hostUri = new URI(schemePrefix + hostPortPart + restPart);
            String host = hostUri.getHost();
            int port = hostUri.getPort();
            String path = (hostUri.getRawPath() == null || hostUri.getRawPath().isBlank()) ? "/postgres" : hostUri.getRawPath();
            String query = hostUri.getRawQuery();
            extractedHost = host;

            if (userInfo != null && !userInfo.isBlank()) {
                int colonIdx = userInfo.indexOf(':');
                String urlUser = colonIdx >= 0 ? userInfo.substring(0, colonIdx) : userInfo;
                String urlPass = colonIdx >= 0 ? userInfo.substring(colonIdx + 1) : "";
                extractedUser = decodeSafe(urlUser);

                String envUser = environment.getProperty("DATABASE_USERNAME");
                boolean isPooler = host != null && host.contains("pooler.supabase.com");
                if ((isBlank(envUser) || (isPooler && "postgres".equalsIgnoreCase(envUser.trim()) && extractedUser.contains(".")))
                        && !extractedUser.isBlank()) {
                    overrides.put("spring.datasource.username", extractedUser);
                }
                if (isBlank(environment.getProperty("DATABASE_PASSWORD")) && !urlPass.isBlank()) {
                    overrides.put("spring.datasource.password", decodeSafe(urlPass));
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
            } else {
                overrides.put("spring.datasource.url", "jdbc:" + normalizedScheme);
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

        // If connecting to Supabase Shared Pooler with plain "postgres" username, append .<project-ref>
        if (extractedHost != null && extractedHost.contains("pooler.supabase.com")) {
            String effectiveUser = overrides.containsKey("spring.datasource.username")
                    ? String.valueOf(overrides.get("spring.datasource.username"))
                    : firstNonBlank(environment.getProperty("DATABASE_USERNAME"), extractedUser);

            if ("postgres".equalsIgnoreCase(effectiveUser != null ? effectiveUser.trim() : "")) {
                String supaRef = extractSupabaseRef(firstNonBlank(
                        environment.getProperty("SUPABASE_URL"),
                        environment.getProperty("clearpath.supabase.url")
                ));
                if (supaRef != null && !supaRef.isBlank()) {
                    overrides.put("spring.datasource.username", "postgres." + supaRef);
                }
            }
        }

        overrides.put("spring.datasource.driver-class-name", "org.postgresql.Driver");
        overrides.put("spring.jpa.database-platform", "org.hibernate.dialect.PostgreSQLDialect");
        overrides.put("spring.jpa.properties.hibernate.dialect", "org.hibernate.dialect.PostgreSQLDialect");
        overrides.put("spring.datasource.hikari.connection-timeout", "15000");
        overrides.put("spring.h2.console.enabled", "false");

        environment.getPropertySources().addFirst(new MapPropertySource("clearpathDatabaseUrlOverrides", overrides));
    }

    private String extractSupabaseRef(String supabaseUrl) {
        if (supabaseUrl == null || supabaseUrl.isBlank()) return null;
        try {
            URI u = new URI(supabaseUrl.trim());
            String h = u.getHost();
            if (h != null && h.endsWith(".supabase.co")) {
                return h.substring(0, h.indexOf(".supabase.co"));
            }
        } catch (Exception ignored) {}
        return null;
    }

    private String decodeSafe(String s) {
        try {
            return URLDecoder.decode(s, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return s;
        }
    }

    private String ensureSupabaseParams(String query, String host, int port) {
        StringBuilder q = new StringBuilder(query == null ? "" : query);
        String lowerQ = q.toString().toLowerCase();

        boolean isSupabase = host.contains("supabase.co") || host.contains("supabase.com");
        if (isSupabase && !lowerQ.contains("sslmode=")) {
            appendParam(q, "sslmode=require");
        }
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
