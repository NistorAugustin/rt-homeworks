package ssatr.tracker.tracking;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public final class EtaEstimator {

    public static final double DEFAULT_SPEED_MPS = 18 / 3.6;
    public static final double MIN_SPEED_MPS = 8 / 3.6;
    public static final double MAX_SPEED_MPS = 45 / 3.6;

    static final Duration WINDOW = Duration.ofMinutes(5);
    static final Duration MIN_SPAN = Duration.ofSeconds(45);
    static final int MAX_SAMPLES = 30;
    static final double MAX_BACKWARD_M = 200;

    public record Speed(double metersPerSecond, boolean measured) {
        public double kmh() {
            return metersPerSecond * 3.6;
        }
    }

    private record Sample(Instant time, double alongM) {
    }

    private final Map<Integer, Deque<Sample>> history = new HashMap<>();

    public void record(int vehicleId, Instant time, double alongM) {
        Deque<Sample> samples = history.computeIfAbsent(vehicleId, k -> new ArrayDeque<>());
        Sample last = samples.peekLast();
        if (last != null) {
            if (!time.isAfter(last.time())) {
                return;
            }
            if (alongM < last.alongM() - MAX_BACKWARD_M) {
                samples.clear();
            }
        }
        samples.addLast(new Sample(time, alongM));
        Instant oldestAllowed = time.minus(WINDOW);
        while (samples.size() > 1 && samples.peekFirst().time().isBefore(oldestAllowed)) {
            samples.removeFirst();
        }
        while (samples.size() > MAX_SAMPLES) {
            samples.removeFirst();
        }
    }

    public Optional<Double> lastAlong(int vehicleId) {
        Deque<Sample> samples = history.get(vehicleId);
        if (samples == null || samples.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(samples.peekLast().alongM());
    }

    // viteza medie pe ultimele 5 minute; viteza raportata de vehicul e instantanee (0 la semafor)
    public Speed speed(int vehicleId) {
        Deque<Sample> samples = history.get(vehicleId);
        if (samples == null || samples.size() < 2) {
            return new Speed(DEFAULT_SPEED_MPS, false);
        }
        Sample first = samples.peekFirst();
        Sample last = samples.peekLast();
        Duration span = Duration.between(first.time(), last.time());
        if (span.compareTo(MIN_SPAN) < 0) {
            return new Speed(DEFAULT_SPEED_MPS, false);
        }
        double progress = last.alongM() - first.alongM();
        double mps = progress / (span.toMillis() / 1000.0);
        return new Speed(Math.max(MIN_SPEED_MPS, Math.min(MAX_SPEED_MPS, mps)), true);
    }

    public static long etaSeconds(double distanceM, Speed speed) {
        if (distanceM <= 0) {
            return 0;
        }
        return (long) Math.ceil(distanceM / speed.metersPerSecond());
    }

    public void retainOnly(Set<Integer> vehicleIds) {
        history.keySet().retainAll(vehicleIds);
    }

    public void clear() {
        history.clear();
    }
}
