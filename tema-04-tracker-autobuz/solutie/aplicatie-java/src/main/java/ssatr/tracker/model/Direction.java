package ssatr.tracker.model;

import java.util.List;

public record Direction(String tripId, int directionId, String headsign, List<GeoPoint> shape, List<Stop> stops) {

    public Direction {
        shape = List.copyOf(shape);
        stops = List.copyOf(stops);
    }

    public boolean isUsable() {
        return tripId != null && !tripId.isBlank() && shape.size() >= 2 && !stops.isEmpty();
    }
}
