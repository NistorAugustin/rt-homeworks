package ssatr.tracker.model;

import java.time.Duration;
import java.time.Instant;

public record TrackingSnapshot(
        Instant computedAt,
        Integer vehicleId,
        String vehicleLabel,
        double distanceAlongM,
        double straightDistanceM,
        long etaSeconds,
        double speedKmh,
        boolean speedMeasured,
        Duration positionAge,
        int candidates) {

    public static TrackingSnapshot none(Instant computedAt, int candidates) {
        return new TrackingSnapshot(computedAt, null, null, 0, 0, 0, 0, false, Duration.ZERO, candidates);
    }

    public boolean hasVehicle() {
        return vehicleId != null;
    }
}
