package ssatr.tracker.mqtt;

import java.util.Locale;
import java.util.Optional;

// Mesajele text schimbate cu placa (descrierea completa in README.md).
public final class DeviceProtocol {

    public static final int MAX_PAYLOAD = 63;
    public static final String NO_VEHICLE = "-";
    static final int MAX_LABEL = 12;
    static final long MAX_DISTANCE_M = 999_999;
    static final long MAX_ETA_S = 99_999;

    public enum EventType { HELLO, BOARDED }

    public record DeviceEvent(EventType type, long timestampMs) {
    }

    private DeviceProtocol() {
    }

    public static String config(int walkSeconds) {
        if (walkSeconds < 0 || walkSeconds > 3600) {
            throw new IllegalArgumentException("walkSeconds in afara intervalului 0..3600: " + walkSeconds);
        }
        return checked("CONFIG;" + walkSeconds);
    }

    public static String state(long timestampMs, String vehicleLabel, long distanceM, long etaSeconds) {
        long dist = Math.max(0, Math.min(MAX_DISTANCE_M, distanceM));
        long eta = Math.max(0, Math.min(MAX_ETA_S, etaSeconds));
        String label = sanitizeLabel(vehicleLabel);
        if (NO_VEHICLE.equals(label)) {
            dist = 0;
            eta = 0;
        }
        return checked("STATE;" + Math.max(0, timestampMs) + ";" + label + ";" + dist + ";" + eta);
    }

    public static String stop() {
        return "STOP";
    }

    static String sanitizeLabel(String label) {
        if (label == null) {
            return NO_VEHICLE;
        }
        StringBuilder sb = new StringBuilder();
        for (char c : label.trim().toCharArray()) {
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-') {
                sb.append(c);
            }
            if (sb.length() == MAX_LABEL) {
                break;
            }
        }
        return sb.length() == 0 ? NO_VEHICLE : sb.toString();
    }

    private static String checked(String payload) {
        if (payload.length() > MAX_PAYLOAD) {
            throw new IllegalStateException("mesaj prea lung pentru placa: " + payload);
        }
        return payload;
    }

    public static Optional<DeviceEvent> parseEvent(String payload) {
        if (payload == null) {
            return Optional.empty();
        }
        String[] parts = payload.trim().split(";", -1);
        EventType type;
        try {
            type = EventType.valueOf(parts[0].trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        long ts = 0;
        if (parts.length > 1 && !parts[1].isBlank()) {
            try {
                ts = Math.max(0, Long.parseLong(parts[1].trim()));
            } catch (NumberFormatException e) {
                ts = 0;
            }
        }
        return Optional.of(new DeviceEvent(type, ts));
    }
}
