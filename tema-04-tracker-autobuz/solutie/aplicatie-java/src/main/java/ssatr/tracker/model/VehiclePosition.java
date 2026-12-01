package ssatr.tracker.model;

import java.time.Duration;
import java.time.Instant;

public record VehiclePosition(
        int id,
        String label,
        Integer routeId,
        String tripId,
        String line,
        String headsign,
        GeoPoint position,
        Double speed,
        Instant timestamp,
        Instant fetchedAt,
        Integer ageSeconds,
        Instant receivedAt) {

    // vechimea pozitiei, calculata cu momentele serverului, nu cu ceasul calculatorului
    public Duration staleness(Instant now) {
        Duration sinceReceived = nonNegative(Duration.between(receivedAt, now));
        if (fetchedAt != null && timestamp != null) {
            return nonNegative(Duration.between(timestamp, fetchedAt)).plus(sinceReceived);
        }
        if (ageSeconds != null && ageSeconds >= 0) {
            return Duration.ofSeconds(ageSeconds).plus(sinceReceived);
        }
        if (timestamp != null) {
            return nonNegative(Duration.between(timestamp, now));
        }
        return sinceReceived;
    }

    public Instant positionTime() {
        return timestamp != null ? timestamp : receivedAt;
    }

    public boolean isNewerThan(VehiclePosition other) {
        if (timestamp != null && other.timestamp != null) {
            return timestamp.isAfter(other.timestamp);
        }
        return receivedAt.isAfter(other.receivedAt);
    }

    private static Duration nonNegative(Duration d) {
        return d.isNegative() ? Duration.ZERO : d;
    }
}
