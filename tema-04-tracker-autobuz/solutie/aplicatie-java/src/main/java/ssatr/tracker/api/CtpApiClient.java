package ssatr.tracker.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ssatr.tracker.model.Direction;
import ssatr.tracker.model.DirectionInfo;
import ssatr.tracker.model.GeoPoint;
import ssatr.tracker.model.LineInfo;
import ssatr.tracker.model.Stop;
import ssatr.tracker.util.Json;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public final class CtpApiClient {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);

    private final HttpClient http;
    private final ObjectMapper mapper = new ObjectMapper();
    private final String baseUrl;
    private final String apiKey;

    public CtpApiClient(String baseUrl, String apiKey) {
        this.baseUrl = baseUrl;
        this.apiKey = apiKey;
        this.http = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    public List<LineInfo> fetchLines() throws ApiException {
        return parseLines(getJson("/api/lines"));
    }

    public List<Direction> fetchLine(int routeId) throws ApiException {
        if (routeId < 0) {
            throw new ApiException("route_id invalid: " + routeId, 400);
        }
        return parseLine(getJson("/api/line?route_id=" + routeId));
    }

    private JsonNode getJson(String pathAndQuery) throws ApiException {
        URI uri;
        try {
            uri = URI.create(baseUrl + pathAndQuery);
        } catch (IllegalArgumentException e) {
            throw new ApiException("Adresa API invalida: " + baseUrl + pathAndQuery, e);
        }
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(REQUEST_TIMEOUT)
                .header("X-API-Key", apiKey)
                .header("Accept", "application/json")
                .GET()
                .build();
        try {
            HttpResponse<String> response = http.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            if (status != 200) {
                throw new ApiException(describeStatus(status, pathAndQuery) + errorDetail(response.body()), status);
            }
            return parseBody(response.body(), pathAndQuery);
        } catch (IOException e) {
            throw new ApiException("Nu pot contacta API-ul (" + uri.getHost() + "): " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException("Cererea catre API a fost intrerupta", e);
        }
    }

    private JsonNode parseBody(String body, String path) throws ApiException {
        try {
            return mapper.readTree(body);
        } catch (JsonProcessingException e) {
            throw new ApiException("Raspuns JSON invalid de la " + path + ": " + e.getOriginalMessage(), 200);
        }
    }

    private String errorDetail(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        try {
            JsonNode node = mapper.readTree(body);
            return Json.optText(node, "error").map(e -> " (" + e + ")").orElse("");
        } catch (JsonProcessingException e) {
            return "";
        }
    }

    private static String describeStatus(int status, String path) {
        return switch (status) {
            case 400 -> "Parametru gresit in cererea " + path;
            case 401 -> "Cheie API lipsa sau gresita (verificati api.key din config.properties)";
            case 404 -> "Linie sau adresa necunoscuta: " + path;
            case 502 -> "Sursa de date CTP nu a raspuns corect";
            case 503 -> "Serverul nu are inca date (abia a pornit); reincercati peste un minut";
            default -> "Raspuns neasteptat " + status + " la " + path;
        };
    }


    static List<LineInfo> parseLines(JsonNode root) throws ApiException {
        JsonNode lines = root.get("lines");
        if (lines == null || !lines.isArray()) {
            throw new ApiException("Raspunsul /api/lines nu contine lista 'lines'", 200);
        }
        List<LineInfo> result = new ArrayList<>();
        for (JsonNode n : lines) {
            Optional<Integer> routeId = Json.optInt(n, "route_id");
            if (routeId.isEmpty()) {
                continue;
            }
            List<DirectionInfo> directions = new ArrayList<>();
            JsonNode dirs = n.get("directions");
            if (dirs != null && dirs.isArray()) {
                int index = 0;
                for (JsonNode d : dirs) {
                    Optional<String> tripId = Json.optText(d, "trip_id");
                    if (tripId.isPresent()) {
                        directions.add(new DirectionInfo(tripId.get(),
                                Json.optInt(d, "direction_id").orElse(index),
                                Json.optText(d, "headsign").orElse("?")));
                    }
                    index++;
                }
            }
            result.add(new LineInfo(routeId.get(),
                    Json.optText(n, "line").orElse("?"),
                    Json.optText(n, "name").orElse(""),
                    Json.optText(n, "type").orElse(""),
                    directions));
        }
        return result;
    }

    static List<Direction> parseLine(JsonNode root) throws ApiException {
        JsonNode dirs = root.get("directions");
        if (dirs == null || !dirs.isArray()) {
            throw new ApiException("Raspunsul /api/line nu contine lista 'directions'", 200);
        }
        List<Direction> result = new ArrayList<>();
        int index = 0;
        for (JsonNode d : dirs) {
            Optional<String> tripId = Json.optText(d, "trip_id");
            if (tripId.isPresent()) {
                Direction direction = new Direction(tripId.get(),
                        Json.optInt(d, "direction_id").orElse(index),
                        Json.optText(d, "headsign").orElse("?"),
                        parseShape(d.get("shape")),
                        parseStops(d.get("stops")));
                if (direction.isUsable()) {
                    result.add(direction);
                }
            }
            index++;
        }
        return result;
    }

    private static List<GeoPoint> parseShape(JsonNode shape) {
        List<GeoPoint> points = new ArrayList<>();
        if (shape == null || !shape.isArray()) {
            return points;
        }
        for (JsonNode p : shape) {
            if (p.isArray() && p.size() >= 2 && p.get(0).isNumber() && p.get(1).isNumber()) {
                double lat = p.get(0).doubleValue();
                double lon = p.get(1).doubleValue();
                if (GeoPoint.isValid(lat, lon)) {
                    points.add(new GeoPoint(lat, lon));
                }
            }
        }
        return points;
    }

    private static List<Stop> parseStops(JsonNode stops) {
        List<Stop> result = new ArrayList<>();
        if (stops == null || !stops.isArray()) {
            return result;
        }
        for (JsonNode s : stops) {
            Optional<Double> lat = Json.optDouble(s, "lat");
            Optional<Double> lon = Json.optDouble(s, "lon");
            if (lat.isEmpty() || lon.isEmpty() || !GeoPoint.isValid(lat.get(), lon.get())) {
                continue;
            }
            result.add(new Stop(Json.optInt(s, "id").orElse(-1),
                    Json.optText(s, "name").orElse("statie fara nume"),
                    new GeoPoint(lat.get(), lon.get())));
        }
        return result;
    }
}
