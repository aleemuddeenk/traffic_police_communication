package com.clearpath.geo;

import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.Map;

@Service
public class SpatialMathService {

    public static final double EARTH_RADIUS_KM = 6371.0088;
    public static final double MAX_TARGET_RADIUS_KM = 5.0;
    public static final double CIVILIAN_TARGET_RADIUS_KM = 1.5;
    public static final double PROXIMITY_OVERRIDE_KM = 0.2; // 200 meters
    public static final double CORRIDOR_HALF_WIDTH_KM = 0.20; // 200 meters either side of road centerline
    public static final double MAX_FORWARD_ANGLE_DEG = 60.0; // +/- 60 degrees

    private static final Map<String, Double> COMPASS_TO_DEGREES = Map.of(
            "N", 0.0,
            "NE", 45.0,
            "E", 90.0,
            "SE", 135.0,
            "S", 180.0,
            "SW", 225.0,
            "W", 270.0,
            "NW", 315.0
    );

    /**
     * Calculates the great-circle distance between two points using the Haversine formula.
     *
     * @return distance in kilometers
     */
    public double calculateDistanceKm(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);

        double rLat1 = Math.toRadians(lat1);
        double rLat2 = Math.toRadians(lat2);

        double a = Math.sin(dLat / 2.0) * Math.sin(dLat / 2.0)
                + Math.cos(rLat1) * Math.cos(rLat2)
                * Math.sin(dLon / 2.0) * Math.sin(dLon / 2.0);

        double c = 2.0 * Math.atan2(Math.sqrt(a), Math.sqrt(1.0 - a));
        return EARTH_RADIUS_KM * c;
    }

    /**
     * Calculates the initial forward bearing (azimuth) from point 1 to point 2.
     *
     * @return bearing in degrees [0, 360)
     */
    public double calculateBearing(double lat1, double lon1, double lat2, double lon2) {
        double rLat1 = Math.toRadians(lat1);
        double rLat2 = Math.toRadians(lat2);
        double dLon = Math.toRadians(lon2 - lon1);

        double y = Math.sin(dLon) * Math.cos(rLat2);
        double x = Math.cos(rLat1) * Math.sin(rLat2)
                - Math.sin(rLat1) * Math.cos(rLat2) * Math.cos(dLon);

        double initialBearingRad = Math.atan2(y, x);
        double initialBearingDeg = Math.toDegrees(initialBearingRad);

        return (initialBearingDeg + 360.0) % 360.0;
    }

    /**
     * Computes the absolute minimum angular difference between two angles in degrees [0, 180].
     */
    public double calculateAngularDifference(double angle1, double angle2) {
        double diff = Math.abs(angle1 - angle2) % 360.0;
        return diff > 180.0 ? 360.0 - diff : diff;
    }

    /**
     * Checks if a target officer is "ahead" of the ambulance according to the targeting rules:
     * 1. Distance must be within max radius (5.0 km).
     * 2. If within 200 meters (0.2 km), always considered ahead (close-proximity intersection safety).
     * 3. Otherwise, the bearing from the ambulance to the officer must be within +/- 60 degrees
     *    of the ambulance's facing direction.
     *
     * @param ambulanceLat ambulance latitude
     * @param ambulanceLon ambulance longitude
     * @param ambulanceHeading ambulance heading in degrees (0 - 360)
     * @param officerLat officer latitude
     * @param officerLon officer longitude
     * @return TargetResult containing distanceKm, bearingDeg, angularDiffDeg, and whether eligible
     */
    public TargetCheckResult evaluateTarget(double ambulanceLat, double ambulanceLon, double ambulanceHeading,
                                            double officerLat, double officerLon) {
        return evaluateTarget(ambulanceLat, ambulanceLon, ambulanceHeading, officerLat, officerLon, MAX_TARGET_RADIUS_KM);
    }

    /**
     * Checks if a target recipient (police or civilian) is "ahead" of the ambulance within a specific radius limit.
     */
    public TargetCheckResult evaluateTarget(double ambulanceLat, double ambulanceLon, double ambulanceHeading,
                                            double targetLat, double targetLon, double maxRadiusKm) {
        double distanceKm = calculateDistanceKm(ambulanceLat, ambulanceLon, targetLat, targetLon);

        if (distanceKm > maxRadiusKm) {
            return new TargetCheckResult(false, distanceKm, 0.0, 0.0,
                    String.format(Locale.ROOT, "Out of %.1f km radius", maxRadiusKm));
        }

        // Close proximity safety: within 200 meters, always alert
        if (distanceKm <= PROXIMITY_OVERRIDE_KM) {
            double bearing = calculateBearing(ambulanceLat, ambulanceLon, targetLat, targetLon);
            double angleDiff = calculateAngularDifference(ambulanceHeading, bearing);
            return new TargetCheckResult(true, distanceKm, bearing, angleDiff, "Within 200m safety proximity zone");
        }

        double bearing = calculateBearing(ambulanceLat, ambulanceLon, targetLat, targetLon);
        double angleDiff = calculateAngularDifference(ambulanceHeading, bearing);

        boolean isAhead = angleDiff <= MAX_FORWARD_ANGLE_DEG;
        String reason = isAhead ? "Within +/- 60 deg forward cone" : "Target is behind ambulance trajectory";

        return new TargetCheckResult(isAhead, distanceKm, bearing, angleDiff, reason);
    }

    /**
     * Converts a compass direction code (e.g. "N", "NE", "E") to degrees.
     */
    public double compassToDegrees(String compassCode) {
        if (compassCode == null) {
            return 0.0;
        }
        return COMPASS_TO_DEGREES.getOrDefault(compassCode.trim().toUpperCase(Locale.ROOT), 0.0);
    }

    /**
     * Converts a heading in degrees [0, 360) to the nearest 8-point compass abbreviation.
     */
    public String degreesToCompass(double degrees) {
        String[] directions = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};
        double normalized = (degrees % 360.0 + 360.0) % 360.0;
        int index = (int) Math.round(normalized / 45.0) % 8;
        return directions[index];
    }

    /**
     * Calculates a bounding box in degrees for a given center point and radius in kilometers.
     */
    public BoundingBox calculateBoundingBox(double lat, double lon, double radiusKm) {
        double latDelta = radiusKm / 111.32;
        double cosLat = Math.cos(Math.toRadians(lat));
        if (Math.abs(cosLat) < 1e-6) {
            cosLat = 1e-6; // guard against division by zero at poles
        }
        double lonDelta = radiusKm / (111.32 * cosLat);

        return new BoundingBox(
                lat - latDelta,
                lat + latDelta,
                lon - lonDelta,
                lon + lonDelta
        );
    }

    /**
     * Projects a destination coordinate along a compass bearing for a given distance in kilometers.
     */
    public double[] projectDestination(double latDeg, double lonDeg, double bearingDeg, double distanceKm) {
        double angularDist = distanceKm / EARTH_RADIUS_KM;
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
     * Estimates ambulance arrival time in seconds assuming ~36 km/h (10 m/s) urban emergency speed.
     */
    public long estimateEtaSeconds(double distanceKm) {
        if (distanceKm <= 0.0) {
            return 0L;
        }
        return Math.max(10L, Math.round(distanceKm * 100.0));
    }

    /**
     * Finds the segment index [0 .. size-2] on routeCoords closest to (lat, lon).
     */
    public int findClosestSegmentIndex(java.util.List<java.util.List<Double>> routeCoords, double lat, double lon) {
        if (routeCoords == null || routeCoords.size() < 2) {
            return 0;
        }
        int bestIdx = 0;
        double bestDistKm = Double.MAX_VALUE;
        for (int i = 0; i < routeCoords.size() - 1; i++) {
            java.util.List<Double> a = routeCoords.get(i);
            java.util.List<Double> b = routeCoords.get(i + 1);
            if (a.size() < 2 || b.size() < 2) continue;
            SegmentProjection proj = projectPointOntoSegmentKm(lat, lon, a.get(0), a.get(1), b.get(0), b.get(1));
            if (proj.perpendicularKm() < bestDistKm) {
                bestDistKm = proj.perpendicularKm();
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    /**
     * Minimum perpendicular distance (km) from a point to any segment of routeCoords.
     */
    public double distanceToPolylineKm(java.util.List<java.util.List<Double>> routeCoords, double lat, double lon) {
        if (routeCoords == null || routeCoords.isEmpty()) {
            return Double.MAX_VALUE;
        }
        if (routeCoords.size() == 1) {
            return calculateDistanceKm(lat, lon, routeCoords.get(0).get(0), routeCoords.get(0).get(1));
        }
        double minKm = Double.MAX_VALUE;
        for (int i = 0; i < routeCoords.size() - 1; i++) {
            java.util.List<Double> a = routeCoords.get(i);
            java.util.List<Double> b = routeCoords.get(i + 1);
            if (a.size() < 2 || b.size() < 2) continue;
            SegmentProjection proj = projectPointOntoSegmentKm(lat, lon, a.get(0), a.get(1), b.get(0), b.get(1));
            if (proj.perpendicularKm() < minKm) {
                minKm = proj.perpendicularKm();
            }
        }
        return minKm;
    }

    /**
     * Computes remaining road distance (km) from the ambulance's current position along routeCoords.
     */
    public double remainingRouteDistanceKm(java.util.List<java.util.List<Double>> routeCoords, int currentRouteIdx,
                                           double ambLat, double ambLon) {
        if (routeCoords == null || routeCoords.size() < 2) {
            return 0.0;
        }
        int startIdx = Math.max(0, Math.min(currentRouteIdx, routeCoords.size() - 2));
        java.util.List<Double> firstA = routeCoords.get(startIdx);
        java.util.List<Double> firstB = routeCoords.get(startIdx + 1);
        SegmentProjection ambProj = projectPointOntoSegmentKm(
                ambLat, ambLon, firstA.get(0), firstA.get(1), firstB.get(0), firstB.get(1));

        double firstSegLen = calculateDistanceKm(firstA.get(0), firstA.get(1), firstB.get(0), firstB.get(1));
        double totalKm = Math.max(0.0, (1.0 - ambProj.ratioAlongSegment()) * firstSegLen);
        for (int i = startIdx + 1; i < routeCoords.size() - 1; i++) {
            java.util.List<Double> a = routeCoords.get(i);
            java.util.List<Double> b = routeCoords.get(i + 1);
            totalKm += calculateDistanceKm(a.get(0), a.get(1), b.get(0), b.get(1));
        }
        return totalKm;
    }

    /**
     * Evaluates whether a recipient (Police or Civilian) lies on the forward road corridor ahead of the ambulance.
     * Replaces the blind +/- 60 deg cone whenever a route polyline is active:
     * - Within 200 m of the ambulance: always eligible (immediate intersection safety).
     * - Otherwise walks strictly forward from currentRouteIdx along routeCoords up to maxAheadKm,
     *   accepting targets within corridorHalfWidthKm of the forward road centerline (even around curves > 60 deg),
     *   while excluding users behind the ambulance or on distant parallel roads.
     */
    public TargetCheckResult evaluateRouteCorridorTarget(
            java.util.List<java.util.List<Double>> routeCoords,
            int currentRouteIdx,
            double ambLat,
            double ambLon,
            double targetLat,
            double targetLon,
            double maxAheadKm,
            double corridorHalfWidthKm
    ) {
        double directDistKm = calculateDistanceKm(ambLat, ambLon, targetLat, targetLon);
        double bearing = calculateBearing(ambLat, ambLon, targetLat, targetLon);

        if (directDistKm <= PROXIMITY_OVERRIDE_KM) {
            return new TargetCheckResult(true, directDistKm, bearing, 0.0, "Within 200m safety proximity zone");
        }
        if (routeCoords == null || routeCoords.size() < 2) {
            return new TargetCheckResult(false, directDistKm, bearing, 0.0, "No active route available");
        }

        int startIdx = Math.max(0, Math.min(currentRouteIdx, routeCoords.size() - 2));
        java.util.List<Double> segA = routeCoords.get(startIdx);
        java.util.List<Double> segB = routeCoords.get(startIdx + 1);
        SegmentProjection ambProj = projectPointOntoSegmentKm(
                ambLat, ambLon, segA.get(0), segA.get(1), segB.get(0), segB.get(1));

        // Clamp starting point on first segment to ambulance's projected point so behind-ambulance points are excluded
        double startLat = segA.get(0) + ambProj.ratioAlongSegment() * (segB.get(0) - segA.get(0));
        double startLon = segA.get(1) + ambProj.ratioAlongSegment() * (segB.get(1) - segA.get(1));

        double cumRoadKm = 0.0;
        double bestPerpKm = Double.MAX_VALUE;
        double bestRoadDistKm = Double.MAX_VALUE;

        for (int i = startIdx; i < routeCoords.size() - 1; i++) {
            double aLat = (i == startIdx) ? startLat : routeCoords.get(i).get(0);
            double aLon = (i == startIdx) ? startLon : routeCoords.get(i).get(1);
            double bLat = routeCoords.get(i + 1).get(0);
            double bLon = routeCoords.get(i + 1).get(1);

            double segLenKm = calculateDistanceKm(aLat, aLon, bLat, bLon);
            SegmentProjection targetProj = projectPointOntoSegmentKm(targetLat, targetLon, aLat, aLon, bLat, bLon);
            double roadDistAtProj = cumRoadKm + targetProj.ratioAlongSegment() * segLenKm;

            if (roadDistAtProj <= maxAheadKm && targetProj.perpendicularKm() < bestPerpKm) {
                bestPerpKm = targetProj.perpendicularKm();
                bestRoadDistKm = roadDistAtProj;
            }

            cumRoadKm += segLenKm;
            if (cumRoadKm > maxAheadKm + corridorHalfWidthKm) {
                break;
            }
        }

        if (bestPerpKm <= corridorHalfWidthKm && bestRoadDistKm <= maxAheadKm) {
            return new TargetCheckResult(
                    true,
                    bestRoadDistKm,
                    bearing,
                    0.0,
                    String.format(Locale.ROOT, "On active road corridor (%.0fm off centerline)", bestPerpKm * 1000.0)
            );
        }

        return new TargetCheckResult(
                false,
                directDistKm,
                bearing,
                0.0,
                "Outside active forward route corridor"
        );
    }

    /**
     * Extracts the forward-only slice of routeCoords starting from the ambulance's live position.
     */
    public java.util.List<java.util.List<Double>> sliceForwardRoute(
            java.util.List<java.util.List<Double>> routeCoords, int currentRouteIdx, double ambLat, double ambLon) {
        java.util.List<java.util.List<Double>> slice = new java.util.ArrayList<>();
        slice.add(java.util.List.of(ambLat, ambLon));
        if (routeCoords == null || routeCoords.isEmpty()) {
            return slice;
        }
        int startNext = Math.max(0, Math.min(currentRouteIdx + 1, routeCoords.size()));
        for (int i = startNext; i < routeCoords.size(); i++) {
            slice.add(routeCoords.get(i));
        }
        return slice;
    }

    private record SegmentProjection(double perpendicularKm, double ratioAlongSegment) {}

    private SegmentProjection projectPointOntoSegmentKm(
            double pLat, double pLon, double aLat, double aLon, double bLat, double bLon) {
        double midLatRad = Math.toRadians((aLat + bLat) * 0.5);
        double kmPerDegLat = 111.32;
        double kmPerDegLon = Math.max(1e-6, 111.32 * Math.cos(midLatRad));

        double ax = 0.0;
        double ay = 0.0;
        double bx = (bLon - aLon) * kmPerDegLon;
        double by = (bLat - aLat) * kmPerDegLat;
        double px = (pLon - aLon) * kmPerDegLon;
        double py = (pLat - aLat) * kmPerDegLat;

        double dx = bx - ax;
        double dy = by - ay;
        double lenSq = dx * dx + dy * dy;
        double t = lenSq > 1e-12 ? ((px * dx + py * dy) / lenSq) : 0.0;
        double clampedT = Math.max(0.0, Math.min(1.0, t));

        double projX = ax + clampedT * dx;
        double projY = ay + clampedT * dy;
        double distKm = Math.hypot(px - projX, py - projY);
        return new SegmentProjection(distKm, clampedT);
    }

    public record BoundingBox(double minLat, double maxLat, double minLon, double maxLon) {}

    public record TargetCheckResult(
            boolean isEligible,
            double distanceKm,
            double bearingDeg,
            double angularDiffDeg,
            String reason
    ) {}
}
