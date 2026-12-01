package ssatr.tracker.geo;

import ssatr.tracker.model.GeoPoint;

public final class GeoUtils {

    public static final double EARTH_RADIUS_M = 6_371_000.0;
    public static final double METERS_PER_DEGREE = Math.toRadians(1) * EARTH_RADIUS_M;

    private GeoUtils() {
    }

    public static double haversine(GeoPoint a, GeoPoint b) {
        double dLat = Math.toRadians(b.lat() - a.lat());
        double dLon = Math.toRadians(b.lon() - a.lon());
        double h = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(a.lat())) * Math.cos(Math.toRadians(b.lat()))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1.0, Math.sqrt(h)));
    }
}
