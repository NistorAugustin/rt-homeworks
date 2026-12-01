package ssatr.tracker.rabbit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ssatr.tracker.model.GeoPoint;
import ssatr.tracker.model.VehiclePosition;
import ssatr.tracker.util.Json;

import java.io.IOException;
import java.time.Instant;
import java.util.Optional;

public final class VehicleMessageParser {

    private final ObjectMapper mapper = new ObjectMapper();

    public Optional<VehiclePosition> parse(byte[] body, Instant receivedAt) {
        if (body == null || body.length == 0) {
            return Optional.empty();
        }
        try {
            JsonNode node = mapper.readTree(body);
            if (node == null || !node.isObject()) {
                return Optional.empty();
            }
            return fromNode(node, receivedAt);
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    static Optional<VehiclePosition> fromNode(JsonNode n, Instant receivedAt) {
        Optional<Integer> id = Json.optInt(n, "id");
        Optional<Double> lat = Json.optDouble(n, "lat");
        Optional<Double> lon = Json.optDouble(n, "lon");
        if (id.isEmpty() || lat.isEmpty() || lon.isEmpty() || !GeoPoint.isValid(lat.get(), lon.get())) {
            return Optional.empty();
        }
        return Optional.of(new VehiclePosition(
                id.get(),
                Json.optText(n, "label").orElse(String.valueOf(id.get())),
                Json.optInt(n, "route_id").orElse(null),
                Json.optText(n, "trip_id").orElse(null),
                Json.optText(n, "line").orElse("?"),
                Json.optText(n, "headsign").orElse(""),
                new GeoPoint(lat.get(), lon.get()),
                Json.optDouble(n, "speed").orElse(null),
                Json.optInstant(n, "timestamp").orElse(null),
                Json.optInstant(n, "fetched_at").orElse(null),
                Json.optInt(n, "age").orElse(null),
                receivedAt));
    }
}
