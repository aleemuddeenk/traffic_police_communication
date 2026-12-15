package com.clearpath.geo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class RoadNetworkService {

    private static final Logger log = LoggerFactory.getLogger(RoadNetworkService.class);

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final Map<String, String> roadCache = new ConcurrentHashMap<>();
    private final Map<String, List<List<Double>>> routeCache = new ConcurrentHashMap<>();
    private final Map<String, List<Map<String, Object>>> searchCache = new ConcurrentHashMap<>();

    public RoadNetworkService(RestTemplateBuilder restTemplateBuilder, ObjectMapper objectMapper) {
        this.restTemplate = restTemplateBuilder
                .setConnectTimeout(Duration.ofSeconds(2))
                .setReadTimeout(Duration.ofSeconds(3))
                .build();
        this.objectMapper = objectMapper;
    }

    /**
     * Reverse-geocodes coordinates to obtain the current road or street name via OSM Nominatim.
     * Includes in-memory caching and graceful fallback.
     */
    public String resolveRoadName(double latitude, double longitude) {
        String cacheKey = String.format(Locale.ROOT, "%.4f,%.4f", latitude, longitude);
        if (roadCache.containsKey(cacheKey)) {
            return roadCache.get(cacheKey);
        }

        try {
            String url = String.format(Locale.ROOT,
                    "https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat=%.6f&lon=%.6f&zoom=18&addressdetails=1",
                    latitude, longitude);

            HttpHeaders headers = new HttpHeaders();
            headers.set("User-Agent", "ClearPath-Police-App/1.0 (Emergency Traffic Dispatch)");
            HttpEntity<Void> requestEntity = new HttpEntity<>(headers);

            ResponseEntity<String> response = restTemplate.exchange(url, HttpMethod.GET, requestEntity, String.class);
            if (response.getStatusCode().is2xxSuccessful() && response.getBody() != null) {
                JsonNode root = objectMapper.readTree(response.getBody());
                JsonNode address = root.path("address");
                String road = address.path("road").asText(null);
                if (road == null || road.isBlank()) {
                    road = address.path("pedestrian").asText(null);
                }
                if (road == null || road.isBlank()) {
                    road = address.path("suburb").asText(null);
                }
                if (road == null || road.isBlank()) {
                    road = root.path("name").asText(null);
                }

                if (road != null && !road.isBlank()) {
                    roadCache.put(cacheKey, road);
                    return road;
                }
            }
        } catch (Exception ex) {
            log.warn("Nominatim reverse geocoding request bypassed or timed out: {}", ex.getMessage());
        }

        String fallback = "Corridor " + String.format(Locale.ROOT, "[%.3f, %.3f]", latitude, longitude);
        roadCache.put(cacheKey, fallback);
        return fallback;
    }

    /**
     * Resolves intersecting and forward connecting roads using OSM Overpass API or local heuristics.
     */
    public List<String> resolveConnectingRoads(double lat, double lon, double headingDeg, String currentRoad) {
        List<String> connectedRoads = new ArrayList<>();
        try {
            // 600m bounding box for immediate forward junctions
            double delta = 0.005; // ~550m
            double south = lat - delta;
            double north = lat + delta;
            double west = lon - delta;
            double east = lon + delta;

            String query = String.format(Locale.ROOT,
                    "[out:json][timeout:3];" +
                    "way[\"highway\"](%f,%f,%f,%f);" +
                    "out tags;", south, west, north, east);

            String overpassUrl = "https://overpass-api.de/api/interpreter?data=" + java.net.URLEncoder.encode(query, "UTF-8");

            HttpHeaders headers = new HttpHeaders();
            headers.set("User-Agent", "ClearPath-Police-App/1.0");
            HttpEntity<Void> requestEntity = new HttpEntity<>(headers);

            ResponseEntity<String> response = restTemplate.exchange(overpassUrl, HttpMethod.GET, requestEntity, String.class);
            if (response.getStatusCode().is2xxSuccessful() && response.getBody() != null) {
                JsonNode root = objectMapper.readTree(response.getBody());
                JsonNode elements = root.path("elements");
                Set<String> uniqueNames = new LinkedHashSet<>();

                for (JsonNode elem : elements) {
                    JsonNode tags = elem.path("tags");
                    String name = tags.path("name").asText("");
                    if (!name.isBlank() && (currentRoad == null || !name.equalsIgnoreCase(currentRoad))) {
                        uniqueNames.add(name);
                    }
                    if (uniqueNames.size() >= 4) {
                        break;
                    }
                }
                if (!uniqueNames.isEmpty()) {
                    return new ArrayList<>(uniqueNames);
                }
            }
        } catch (Exception ex) {
            log.debug("Overpass API connecting road query completed with fallback: {}", ex.getMessage());
        }

        // Reliable fallback connecting roads for dispatch situational awareness
        if (currentRoad != null && !currentRoad.isBlank()) {
            connectedRoads.add(currentRoad + " / Forward Flyover");
            connectedRoads.add(currentRoad + " Intersecting Ring");
        } else {
            connectedRoads.add("Forward Arterial Junction");
            connectedRoads.add("Crossroad Intersection Ahead");
        }

        return connectedRoads;
    }

    /**
     * Resolves a forward driving route (~5 km ahead along headingDeg) via free OSRM routing.
     * Falls back cleanly to a projected directional corridor polyline when offline/rate-limited.
     */
    public List<List<Double>> resolveForwardRoadRoute(double startLat, double startLon, double headingDeg, double distanceKm) {
        String cacheKey = String.format(Locale.ROOT, "%.4f,%.4f,%.0f,%.1f", startLat, startLon, headingDeg, distanceKm);
        if (routeCache.containsKey(cacheKey)) {
            return routeCache.get(cacheKey);
        }

        double[] mid = projectLatLon(startLat, startLon, headingDeg, distanceKm * 0.5);
        double[] end = projectLatLon(startLat, startLon, headingDeg, distanceKm);

        try {
            String osrmUrl = String.format(Locale.ROOT,
                    "https://router.project-osrm.org/route/v1/driving/%.6f,%.6f;%.6f,%.6f?overview=full&geometries=geojson",
                    startLon, startLat, end[1], end[0]);

            HttpHeaders headers = new HttpHeaders();
            headers.set("User-Agent", "ClearPath-Police-App/1.0 (Emergency Routing)");
            ResponseEntity<String> response = restTemplate.exchange(osrmUrl, HttpMethod.GET, new HttpEntity<>(headers), String.class);

            if (response.getStatusCode().is2xxSuccessful() && response.getBody() != null) {
                JsonNode coords = objectMapper.readTree(response.getBody())
                        .path("routes").path(0).path("geometry").path("coordinates");
                if (coords.isArray() && coords.size() >= 2) {
                    List<List<Double>> pts = new ArrayList<>();
                    int step = Math.max(1, coords.size() / 45);
                    for (int i = 0; i < coords.size(); i += step) {
                        JsonNode pt = coords.get(i);
                        pts.add(List.of(pt.get(1).asDouble(), pt.get(0).asDouble()));
                    }
                    JsonNode last = coords.get(coords.size() - 1);
                    List<Double> lastLatLon = List.of(last.get(1).asDouble(), last.get(0).asDouble());
                    if (!pts.get(pts.size() - 1).equals(lastLatLon)) {
                        pts.add(lastLatLon);
                    }
                    routeCache.put(cacheKey, pts);
                    return pts;
                }
            }
        } catch (Exception ex) {
            log.debug("OSRM route lookup used directional fallback: {}", ex.getMessage());
        }

        List<List<Double>> fallback = List.of(
                List.of(startLat, startLon),
                List.of(mid[0], mid[1]),
                List.of(end[0], end[1])
        );
        routeCache.put(cacheKey, fallback);
        return fallback;
    }

    private double[] projectLatLon(double latDeg, double lonDeg, double bearingDeg, double distanceKm) {
        double angularDist = distanceKm / 6371.0088;
        double lat1 = Math.toRadians(latDeg);
        double lon1 = Math.toRadians(lonDeg);
        double brng = Math.toRadians(bearingDeg);
        double lat2 = Math.asin(Math.sin(lat1) * Math.cos(angularDist)
                + Math.cos(lat1) * Math.sin(angularDist) * Math.cos(brng));
        double lon2 = lon1 + Math.atan2(
                Math.sin(brng) * Math.sin(angularDist) * Math.cos(lat1),
                Math.cos(angularDist) - Math.sin(lat1) * Math.sin(lat2));
        return new double[]{Math.toDegrees(lat2), Math.toDegrees(lon2)};
    }

    /**
     * Searches places/roads via OpenStreetMap Nominatim (India-biased) with local Chennai junction fallback.
     */
    public List<Map<String, Object>> searchPlaces(String rawQuery) {
        if (rawQuery == null || rawQuery.trim().length() < 2) {
            return Collections.emptyList();
        }
        String query = rawQuery.trim();
        String cacheKey = query.toLowerCase(Locale.ROOT);
        if (searchCache.containsKey(cacheKey)) {
            return searchCache.get(cacheKey);
        }

        List<Map<String, Object>> localMatches = matchKnownJunctions(cacheKey);

        try {
            String encoded = java.net.URLEncoder.encode(query, "UTF-8");
            String url = "https://nominatim.openstreetmap.org/search?format=jsonv2&limit=5&countrycodes=in&q=" + encoded;
            HttpHeaders headers = new HttpHeaders();
            headers.set("User-Agent", "ClearPath-Police-App/1.0 (Emergency Traffic Dispatch)");
            ResponseEntity<String> response = restTemplate.exchange(url, HttpMethod.GET, new HttpEntity<>(headers), String.class);

            if (response.getStatusCode().is2xxSuccessful() && response.getBody() != null) {
                JsonNode arr = objectMapper.readTree(response.getBody());
                if (arr.isArray() && !arr.isEmpty()) {
                    List<Map<String, Object>> results = new ArrayList<>();
                    for (JsonNode item : arr) {
                        double lat = item.path("lat").asDouble(Double.NaN);
                        double lon = item.path("lon").asDouble(Double.NaN);
                        String display = item.path("display_name").asText("");
                        String name = item.path("name").asText("");
                        if (Double.isNaN(lat) || Double.isNaN(lon) || display.isBlank()) continue;
                        String shortName = !name.isBlank() ? name : display.split(",")[0].trim();
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("shortName", shortName);
                        row.put("displayName", display);
                        row.put("latitude", lat);
                        row.put("longitude", lon);
                        results.add(row);
                    }
                    if (!results.isEmpty()) {
                        searchCache.put(cacheKey, results);
                        return results;
                    }
                }
            }
        } catch (Exception ex) {
            log.debug("Nominatim search used local junction fallback: {}", ex.getMessage());
        }

        searchCache.put(cacheKey, localMatches);
        return localMatches;
    }

    private List<Map<String, Object>> matchKnownJunctions(String qLower) {
        record Spot(String name, String full, double lat, double lon) {}
        List<Spot> spots = List.of(
                new Spot("Poonamallee Bypass", "Poonamallee High Road / SH-50, Chennai", 13.0489, 80.1084),
                new Spot("OMR / Sholinganallur", "Old Mahabalipuram Road (OMR), Sholinganallur, Chennai", 12.9010, 80.2279),
                new Spot("OMR / Thoraipakkam", "Old Mahabalipuram Road (OMR), Thoraipakkam, Chennai", 12.9416, 80.2362),
                new Spot("Guindy / Kathipara", "Kathipara Junction, Guindy, Chennai", 13.0067, 80.2030),
                new Spot("Porur Junction", "Mount Poonamallee Road, Porur, Chennai", 13.0382, 80.1565),
                new Spot("Koyambedu Roundabout", "Koyambedu CMBT Junction, Chennai", 13.0694, 80.1948),
                new Spot("Vadapalani", "Arcot Road, Vadapalani, Chennai", 13.0500, 80.2121),
                new Spot("T. Nagar", "Panagal Park, T. Nagar, Chennai", 13.0405, 80.2337),
                new Spot("Anna Nagar", "Anna Nagar Roundtana, Chennai", 13.0850, 80.2101),
                new Spot("Velachery", "Velachery Bypass Road, Chennai", 12.9756, 80.2207),
                new Spot("Tambaram", "GST Road, Tambaram, Chennai", 12.9249, 80.1000),
                new Spot("Adyar", "Sardar Patel Road, Adyar, Chennai", 13.0012, 80.2565),
                new Spot("Chennai Central", "EVR Periyar Salai, Central Station, Chennai", 13.0827, 80.2707)
        );
        List<Map<String, Object>> matches = new ArrayList<>();
        for (Spot s : spots) {
            if (s.name().toLowerCase(Locale.ROOT).contains(qLower)
                    || s.full().toLowerCase(Locale.ROOT).contains(qLower)) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("shortName", s.name());
                row.put("displayName", s.full());
                row.put("latitude", s.lat());
                row.put("longitude", s.lon());
                matches.add(row);
            }
        }
        return matches;
    }
}
