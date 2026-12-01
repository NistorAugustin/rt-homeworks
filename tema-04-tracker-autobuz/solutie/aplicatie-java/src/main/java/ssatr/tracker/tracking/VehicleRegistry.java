package ssatr.tracker.tracking;

import ssatr.tracker.model.VehiclePosition;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

public final class VehicleRegistry {

    private final ConcurrentHashMap<Integer, VehiclePosition> latest = new ConcurrentHashMap<>();

    public boolean update(VehiclePosition position) {
        if (position == null) {
            return false;
        }
        VehiclePosition stored = latest.merge(position.id(), position,
                (old, fresh) -> fresh.isNewerThan(old) ? fresh : old);
        return stored == position;
    }

    public List<VehiclePosition> select(Predicate<VehiclePosition> filter) {
        List<VehiclePosition> result = new ArrayList<>();
        for (VehiclePosition p : latest.values()) {
            if (filter.test(p)) {
                result.add(p);
            }
        }
        return result;
    }

    public int purge(Duration maxStaleness, Instant now) {
        int before = latest.size();
        latest.values().removeIf(p -> p.staleness(now).compareTo(maxStaleness) > 0);
        return before - latest.size();
    }

    public int size() {
        return latest.size();
    }
}
