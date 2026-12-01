package ssatr.tracker.model;

import java.util.List;

public record LineInfo(int routeId, String line, String name, String type, List<DirectionInfo> directions) {

    public LineInfo {
        directions = List.copyOf(directions);
    }

    public String display() {
        StringBuilder sb = new StringBuilder(line);
        if (type != null && !type.isBlank()) {
            sb.append(" (").append(type).append(')');
        }
        if (name != null && !name.isBlank()) {
            sb.append(' ').append(name);
        }
        return sb.toString();
    }
}
