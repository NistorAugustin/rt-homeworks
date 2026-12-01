package ssatr.tracker.model;

public record TrackingTarget(LineInfo line, Direction direction, Stop stop, int walkSeconds) {

    public static final int MAX_WALK_SECONDS = 3600;

    public TrackingTarget {
        if (line == null || direction == null || stop == null) {
            throw new IllegalArgumentException("linia, sensul si statia sunt obligatorii");
        }
        if (!direction.isUsable()) {
            throw new IllegalArgumentException("sensul ales nu are traseu sau statii");
        }
        if (walkSeconds < 0 || walkSeconds > MAX_WALK_SECONDS) {
            throw new IllegalArgumentException("timpul de mers trebuie sa fie intre 0 si 60 de minute");
        }
    }

    public String describe() {
        return line.line() + " spre " + direction.headsign() + ", statia " + stop.name();
    }
}
