package ssatr.tracker.tracking;

import ssatr.tracker.geo.GeoUtils;
import ssatr.tracker.geo.RouteGeometry;
import ssatr.tracker.model.TrackingSnapshot;
import ssatr.tracker.model.TrackingTarget;
import ssatr.tracker.model.VehiclePosition;
import ssatr.tracker.mqtt.DeviceLink;
import ssatr.tracker.mqtt.DeviceProtocol;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public final class TrackerService implements DeviceLink.Listener, AutoCloseable {

    public static final Duration TICK = Duration.ofSeconds(2);
    public static final Duration PUBLISH_MAX_INTERVAL = Duration.ofSeconds(5);
    public static final Duration MAX_POSITION_AGE = Duration.ofSeconds(90);
    public static final Duration PURGE_AFTER = Duration.ofMinutes(3);
    public static final double MAX_OFFSET_M = 250;
    public static final double PAST_STOP_TOLERANCE_M = 40;
    public static final double STOP_OFFSET_WARNING_M = 150;

    static final double SEARCH_BACK_M = 300;
    static final double SEARCH_FORWARD_M = 3000;
    static final Duration CONSOLE_INTERVAL = Duration.ofSeconds(15);

    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.of("Europe/Bucharest"));

    private final VehicleRegistry registry;
    private final DeviceLink device;
    private final Clock clock;
    private final ScheduledExecutorService scheduler;

    // starea urmaririi se modifica doar pe firul "tracker", deci nu e nevoie de blocari
    private Session session;
    private volatile String lastStatus = "nu se urmareste nicio linie";

    private static final class Session {
        final TrackingTarget target;
        final RouteGeometry geometry;
        final double stopAlongM;
        final EtaEstimator eta = new EtaEstimator();
        TrackingSnapshot last;
        Instant lastPublish;
        TrackingSnapshot lastPublished;
        Instant lastConsole;

        Session(TrackingTarget target, RouteGeometry geometry, double stopAlongM) {
            this.target = target;
            this.geometry = geometry;
            this.stopAlongM = stopAlongM;
        }
    }

    public TrackerService(VehicleRegistry registry, DeviceLink device, Clock clock) {
        this.registry = Objects.requireNonNull(registry);
        this.device = Objects.requireNonNull(device);
        this.clock = Objects.requireNonNull(clock);
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "tracker");
            t.setDaemon(true);
            return t;
        });
    }

    public void start() {
        scheduler.scheduleAtFixedRate(this::safeTick, 0, TICK.toMillis(), TimeUnit.MILLISECONDS);
    }

    public void startTracking(TrackingTarget target) {
        runOnTracker(() -> doStart(target));
    }

    public void stopTracking() {
        runOnTracker(this::doStop);
    }

    public String statusText() {
        return lastStatus;
    }

    @Override
    public void onHello(String deviceId) {
        submit(() -> doHello(deviceId));
    }

    @Override
    public void onBoarded(String deviceId, long timestampMs) {
        submit(() -> doBoarded(deviceId, timestampMs));
    }

    private void doStart(TrackingTarget target) {
        RouteGeometry geometry = new RouteGeometry(target.direction().shape());
        RouteGeometry.Projection stop = geometry.project(target.stop().position());
        Session s = new Session(target, geometry, stop.alongM());
        session = s;

        System.out.printf(Locale.ROOT, "[tracker] urmaresc %s; traseul are %.1f km, statia e la %.1f km de capat%n",
                target.describe(), geometry.lengthM() / 1000, stop.alongM() / 1000);
        if (stop.offsetM() > STOP_OFFSET_WARNING_M) {
            System.out.printf(Locale.ROOT, "[tracker] atentie: statia e la %.0f m de traseu; distantele pot fi aproximative%n",
                    stop.offsetM());
        }
        if (!device.sendReliable(DeviceProtocol.config(target.walkSeconds()))) {
            System.out.println("[tracker] CONFIG nu a ajuns la placa inca; il retrimit cand placa trimite HELLO");
        }
        tick();
    }

    private void doStop() {
        if (session == null) {
            System.out.println("[tracker] nu se urmarea nimic");
        } else {
            System.out.println("[tracker] urmarire oprita: " + session.target.describe());
            session = null;
        }
        lastStatus = "nu se urmareste nicio linie";
        device.sendReliable(DeviceProtocol.stop());
    }

    private void doHello(String deviceId) {
        Session s = session;
        if (s == null) {
            return;
        }
        // placa poate fi abia repornita: ii retrimitem configuratia si ultima stare
        device.sendReliable(DeviceProtocol.config(s.target.walkSeconds()));
        if (s.last != null) {
            publish(s, s.last, clock.instant());
        }
    }

    private void doBoarded(String deviceId, long timestampMs) {
        Instant when = timestampMs > 0 ? Instant.ofEpochMilli(timestampMs) : clock.instant();
        Session s = session;
        System.out.println();
        System.out.println("================================================================");
        if (s == null) {
            System.out.println("  BOARDED de la placa " + deviceId + " la " + TIME.format(when)
                    + ", dar nu se urmarea nicio linie");
        } else {
            TrackingSnapshot snap = s.last;
            System.out.printf(Locale.ROOT, "  CONFIRMARE: ai urcat in linia %s, statia %s, la %s%n",
                    s.target.line().line(), s.target.stop().name(), TIME.format(when));
            if (snap != null && snap.hasVehicle()) {
                System.out.printf(Locale.ROOT, "  autobuzul urmarit: %s, la %.0f m de statie%n",
                        snap.vehicleLabel(), snap.distanceAlongM());
            }
            System.out.println("  urmarirea s-a oprit; comanda n pentru un traseu nou");
            lastStatus = "ultima confirmare: linia " + s.target.line().line() + ", statia "
                    + s.target.stop().name() + " la " + TIME.format(when);
        }
        System.out.println("================================================================");
        session = null;
        device.sendReliable(DeviceProtocol.stop());
    }

    private void safeTick() {
        try {
            tick();
        } catch (RuntimeException e) {
            // o exceptie ar opri executiile periodice urmatoare: o afisam si continuam
            System.out.println("[tracker] eroare la calcul: " + e);
        }
    }

    private void tick() {
        Instant now = clock.instant();
        registry.purge(PURGE_AFTER, now);
        Session s = session;
        if (s == null) {
            return;
        }
        TrackingSnapshot snap = compute(s, now);
        s.last = snap;
        lastStatus = describe(s, snap);

        boolean print = shouldPrint(s, snap, now); // inainte de publish, care schimba lastPublished
        if (shouldPublish(s, snap, now)) {
            publish(s, snap, now);
        }
        if (print) {
            s.lastConsole = now;
            System.out.println(lastStatus + " | " + device.statusText());
        }
    }

    TrackingSnapshot compute(Session s, Instant now) {
        int routeId = s.target.line().routeId();
        String tripId = s.target.direction().tripId();
        List<VehiclePosition> candidates = registry.select(v ->
                v.routeId() != null && v.routeId() == routeId
                        && tripId.equals(v.tripId())
                        && v.staleness(now).compareTo(MAX_POSITION_AGE) <= 0);

        Set<Integer> seen = new HashSet<>();
        VehiclePosition best = null;
        double bestDistance = Double.MAX_VALUE;

        for (VehiclePosition v : candidates) {
            seen.add(v.id());
            Optional<RouteGeometry.Projection> projection = project(s, v);
            if (projection.isEmpty()) {
                continue;
            }
            double along = projection.get().alongM();
            s.eta.record(v.id(), v.positionTime(), along);
            double distance = s.stopAlongM - along;
            if (distance < -PAST_STOP_TOLERANCE_M) {
                continue; // a trecut de statie
            }
            if (distance < bestDistance) {
                bestDistance = distance;
                best = v;
            }
        }
        s.eta.retainOnly(seen);

        if (best == null) {
            return TrackingSnapshot.none(now, candidates.size());
        }
        EtaEstimator.Speed speed = s.eta.speed(best.id());
        double distance = Math.max(0, bestDistance);
        return new TrackingSnapshot(now, best.id(), best.label(), distance,
                GeoUtils.haversine(best.position(), s.target.stop().position()),
                EtaEstimator.etaSeconds(distance, speed), speed.kmh(), speed.measured(),
                best.staleness(now), candidates.size());
    }

    private Optional<RouteGeometry.Projection> project(Session s, VehiclePosition v) {
        Optional<Double> hint = s.eta.lastAlong(v.id());
        RouteGeometry.Projection p = hint.isPresent()
                ? s.geometry.projectNear(v.position(), hint.get(), SEARCH_BACK_M, SEARCH_FORWARD_M)
                : s.geometry.project(v.position());
        if (p.offsetM() > MAX_OFFSET_M && hint.isPresent()) {
            p = s.geometry.project(v.position());
        }
        return p.offsetM() <= MAX_OFFSET_M ? Optional.of(p) : Optional.empty();
    }

    private boolean shouldPublish(Session s, TrackingSnapshot snap, Instant now) {
        TrackingSnapshot prev = s.lastPublished;
        if (prev == null || s.lastPublish == null) {
            return true;
        }
        if (Duration.between(s.lastPublish, now).compareTo(PUBLISH_MAX_INTERVAL) >= 0) {
            return true;
        }
        if (!Objects.equals(prev.vehicleId(), snap.vehicleId())) {
            return true;
        }
        return Math.abs(prev.etaSeconds() - snap.etaSeconds()) >= 5
                || Math.abs(prev.distanceAlongM() - snap.distanceAlongM()) >= 25;
    }

    private void publish(Session s, TrackingSnapshot snap, Instant now) {
        String payload = snap.hasVehicle()
                ? DeviceProtocol.state(now.toEpochMilli(), snap.vehicleLabel(),
                Math.round(snap.distanceAlongM()), snap.etaSeconds())
                : DeviceProtocol.state(now.toEpochMilli(), null, 0, 0);
        if (device.sendState(payload)) {
            s.lastPublish = now;
            s.lastPublished = snap;
        }
    }

    private boolean shouldPrint(Session s, TrackingSnapshot snap, Instant now) {
        if (s.lastConsole == null) {
            return true;
        }
        TrackingSnapshot prev = s.lastPublished;
        boolean vehicleChanged = prev != null && !Objects.equals(prev.vehicleId(), snap.vehicleId());
        return vehicleChanged || Duration.between(s.lastConsole, now).compareTo(CONSOLE_INTERVAL) >= 0;
    }

    static String describe(Session s, TrackingSnapshot snap) {
        String head = "[" + TIME.format(snap.computedAt()) + "] " + s.target.line().line() + " -> "
                + s.target.stop().name() + ": ";
        if (!snap.hasVehicle()) {
            return head + "niciun autobuz nu vine spre statie (" + snap.candidates()
                    + " vehicule pe acest sens, cu pozitie recenta)";
        }
        return head + String.format(Locale.ROOT,
                "autobuzul %s la %s pe traseu (%s in linie dreapta), ETA ~%s, viteza %.0f km/h %s, pozitie veche de %d s",
                snap.vehicleLabel(), formatDistance(snap.distanceAlongM()), formatDistance(snap.straightDistanceM()),
                formatDuration(snap.etaSeconds()), snap.speedKmh(), snap.speedMeasured() ? "(masurata)" : "(implicita)",
                snap.positionAge().toSeconds());
    }

    static String formatDistance(double meters) {
        if (meters < 1000) {
            return String.format(Locale.ROOT, "%.0f m", meters);
        }
        return String.format(Locale.ROOT, "%.2f km", meters / 1000);
    }

    static String formatDuration(long seconds) {
        if (seconds < 60) {
            return seconds + " s";
        }
        return (seconds / 60) + " min " + (seconds % 60) + " s";
    }

    private void submit(Runnable task) {
        try {
            scheduler.execute(() -> {
                try {
                    task.run();
                } catch (RuntimeException e) {
                    System.out.println("[tracker] eroare: " + e);
                }
            });
        } catch (RejectedExecutionException e) {
        }
    }

    private void runOnTracker(Runnable task) {
        try {
            scheduler.submit(task).get(10, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            throw new IllegalStateException(cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("operatie intrerupta", e);
        } catch (java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException("tracker-ul nu a raspuns in 10 s", e);
        } catch (RejectedExecutionException e) {
            throw new IllegalStateException("tracker-ul este oprit", e);
        }
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
        try {
            scheduler.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
