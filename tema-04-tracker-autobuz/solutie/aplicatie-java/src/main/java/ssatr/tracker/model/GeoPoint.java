package ssatr.tracker.model;

public record GeoPoint(double lat, double lon) {

    public GeoPoint {
        if (!isValid(lat, lon)) {
            throw new IllegalArgumentException("coordonate invalide: " + lat + ", " + lon);
        }
    }

    public static boolean isValid(double lat, double lon) {
        return Double.isFinite(lat) && Double.isFinite(lon)
                && lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180
                && !(lat == 0 && lon == 0);
    }
}
