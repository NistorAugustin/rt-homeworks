package ssatr.tracker.geo;

import ssatr.tracker.model.GeoPoint;

import java.util.Arrays;
import java.util.List;

public final class RouteGeometry {

    public record Projection(double alongM, double offsetM, int segmentIndex) {
    }

    private final List<GeoPoint> points;
    private final double[] cumulative;

    public RouteGeometry(List<GeoPoint> shape) {
        if (shape == null || shape.size() < 2) {
            throw new IllegalArgumentException("traseul trebuie sa aiba cel putin 2 puncte");
        }
        this.points = List.copyOf(shape);
        this.cumulative = new double[points.size()];
        for (int i = 1; i < points.size(); i++) {
            cumulative[i] = cumulative[i - 1] + GeoUtils.haversine(points.get(i - 1), points.get(i));
        }
        if (cumulative[cumulative.length - 1] <= 0) {
            throw new IllegalArgumentException("traseul are lungime 0 (toate punctele identice)");
        }
    }

    public double lengthM() {
        return cumulative[cumulative.length - 1];
    }

    public Projection project(GeoPoint p) {
        return projectRange(p, 0, points.size() - 2);
    }

    // cautare doar in jurul pozitiei anterioare: un autobuz nu sare pe traseu (bucle la capat)
    public Projection projectNear(GeoPoint p, double hintAlongM, double backM, double forwardM) {
        int from = segmentAt(hintAlongM - Math.max(0, backM));
        int to = segmentAt(hintAlongM + Math.max(0, forwardM));
        return projectRange(p, from, to);
    }

    int segmentAt(double alongM) {
        if (alongM <= 0) {
            return 0;
        }
        int lastSegment = points.size() - 2;
        if (alongM >= lengthM()) {
            return lastSegment;
        }
        int idx = Arrays.binarySearch(cumulative, alongM);
        int segment = idx >= 0 ? idx : -idx - 2;
        return Math.max(0, Math.min(lastSegment, segment));
    }

    private Projection projectRange(GeoPoint p, int from, int to) {
        Projection best = null;
        for (int i = from; i <= to; i++) {
            Projection candidate = projectOnSegment(p, i);
            if (best == null || candidate.offsetM() < best.offsetM()) {
                best = candidate;
            }
        }
        return best;
    }

    // proiectia pe segmentul i, intr-un plan local in metri
    private Projection projectOnSegment(GeoPoint p, int i) {
        GeoPoint a = points.get(i);
        GeoPoint b = points.get(i + 1);
        double cosLat = Math.cos(Math.toRadians(a.lat()));

        double bx = (b.lon() - a.lon()) * cosLat * GeoUtils.METERS_PER_DEGREE;
        double by = (b.lat() - a.lat()) * GeoUtils.METERS_PER_DEGREE;
        double px = (p.lon() - a.lon()) * cosLat * GeoUtils.METERS_PER_DEGREE;
        double py = (p.lat() - a.lat()) * GeoUtils.METERS_PER_DEGREE;

        double len2 = bx * bx + by * by;
        double t = len2 == 0 ? 0 : (px * bx + py * by) / len2;
        t = Math.max(0, Math.min(1, t));

        double dx = px - t * bx;
        double dy = py - t * by;
        double along = cumulative[i] + t * (cumulative[i + 1] - cumulative[i]);
        return new Projection(along, Math.hypot(dx, dy), i);
    }
}
