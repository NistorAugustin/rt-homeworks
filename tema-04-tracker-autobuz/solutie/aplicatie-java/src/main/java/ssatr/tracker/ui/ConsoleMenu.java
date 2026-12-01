package ssatr.tracker.ui;

import ssatr.tracker.api.ApiException;
import ssatr.tracker.api.CtpApiClient;
import ssatr.tracker.model.Direction;
import ssatr.tracker.model.LineInfo;
import ssatr.tracker.model.Stop;
import ssatr.tracker.model.TrackingTarget;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

public final class ConsoleMenu {

    public static final int DEFAULT_WALK_MINUTES = 5;

    private final BufferedReader in;
    private final PrintStream out;
    private final CtpApiClient api;

    private List<LineInfo> linesCache;
    private final Map<Integer, List<Direction>> directionsCache = new HashMap<>();

    public static final class EndOfInputException extends Exception {
        public EndOfInputException() {
            super("sfarsitul intrarii");
        }
    }

    public ConsoleMenu(BufferedReader in, PrintStream out, CtpApiClient api) {
        this.in = in;
        this.out = out;
        this.api = api;
    }

    public Optional<TrackingTarget> chooseTarget() throws EndOfInputException {
        List<LineInfo> lines;
        try {
            lines = lines();
        } catch (ApiException e) {
            out.println("Nu pot citi lista de linii: " + e.getMessage());
            return Optional.empty();
        }
        if (lines.isEmpty()) {
            out.println("API-ul nu a intors nicio linie.");
            return Optional.empty();
        }

        while (true) {
            Optional<LineInfo> line = chooseLine(lines);
            if (line.isEmpty()) {
                return Optional.empty();
            }
            List<Direction> directions;
            try {
                directions = directions(line.get().routeId());
            } catch (ApiException e) {
                out.println("Nu pot citi traseul liniei " + line.get().line() + ": " + e.getMessage());
                continue;
            }
            if (directions.isEmpty()) {
                out.println("Linia " + line.get().line() + " nu are trasee cu statii utilizabile. Alegeti alta linie.");
                continue;
            }
            Optional<Direction> direction = chooseDirection(directions);
            if (direction.isEmpty()) {
                continue;
            }
            Optional<Stop> stop = chooseStop(direction.get());
            if (stop.isEmpty()) {
                continue;
            }
            int walkMinutes = readInt("Cate minute faci pe jos pana la statie? [" + DEFAULT_WALK_MINUTES + "]: ",
                    0, 60, DEFAULT_WALK_MINUTES);
            TrackingTarget target = new TrackingTarget(line.get(), direction.get(), stop.get(), walkMinutes * 60);
            out.println("Ales: " + target.describe() + ", " + walkMinutes + " min pe jos.");
            return Optional.of(target);
        }
    }

    private List<LineInfo> lines() throws ApiException {
        if (linesCache == null) {
            out.println("Citesc lista de linii...");
            linesCache = api.fetchLines();
        }
        return linesCache;
    }

    private List<Direction> directions(int routeId) throws ApiException {
        List<Direction> cached = directionsCache.get(routeId);
        if (cached == null) {
            cached = api.fetchLine(routeId);
            directionsCache.put(routeId, cached);
        }
        return cached;
    }

    private Optional<LineInfo> chooseLine(List<LineInfo> lines) throws EndOfInputException {
        while (true) {
            String query = readLine("Linia (ex. 24B, M26) sau o parte din nume; Enter = renunta: ");
            if (query.isEmpty()) {
                return Optional.empty();
            }
            List<LineInfo> matches = new ArrayList<>();
            for (LineInfo l : lines) {
                if (l.line().equalsIgnoreCase(query)) {
                    matches.add(l);
                }
            }
            if (matches.isEmpty()) {
                String q = normalize(query);
                for (LineInfo l : lines) {
                    if (normalize(l.line()).contains(q) || normalize(l.name()).contains(q)) {
                        matches.add(l);
                    }
                }
            }
            if (matches.isEmpty()) {
                out.println("Nicio linie nu se potriveste cu \"" + query + "\".");
                continue;
            }
            if (matches.size() == 1) {
                out.println("Linia " + matches.get(0).display());
                return Optional.of(matches.get(0));
            }
            // mai multe potriviri (de exemplu doua linii "12"): alegere din lista
            Optional<LineInfo> chosen = pick("Linii gasite:", matches, LineInfo::display);
            if (chosen.isPresent()) {
                return chosen;
            }
        }
    }

    private Optional<Direction> chooseDirection(List<Direction> directions) throws EndOfInputException {
        if (directions.size() == 1) {
            out.println("Sens unic: spre " + directions.get(0).headsign());
            return Optional.of(directions.get(0));
        }
        return pick("Sensul de mers:", directions, d -> "spre " + d.headsign() + " (din "
                + d.stops().get(0).name() + ", " + d.stops().size() + " statii)");
    }

    private Optional<Stop> chooseStop(Direction direction) throws EndOfInputException {
        List<Stop> stops = direction.stops();
        out.println("Statiile spre " + direction.headsign() + ", in ordinea parcurgerii:");
        for (int i = 0; i < stops.size(); i++) {
            out.printf("  %2d) %s%n", i + 1, stops.get(i).name());
        }
        while (true) {
            String answer = readLine("Statia (numar sau o parte din nume); Enter = inapoi: ");
            if (answer.isEmpty()) {
                return Optional.empty();
            }
            Optional<Integer> number = parseInt(answer);
            if (number.isPresent()) {
                int n = number.get();
                if (n >= 1 && n <= stops.size()) {
                    return Optional.of(stops.get(n - 1));
                }
                out.println("Numarul trebuie sa fie intre 1 si " + stops.size() + ".");
                continue;
            }
            String q = normalize(answer);
            List<Stop> matches = new ArrayList<>();
            for (Stop s : stops) {
                if (normalize(s.name()).contains(q)) {
                    matches.add(s);
                }
            }
            if (matches.isEmpty()) {
                out.println("Nicio statie nu se potriveste cu \"" + answer + "\".");
            } else if (matches.size() == 1) {
                out.println("Statia " + matches.get(0).name());
                return Optional.of(matches.get(0));
            } else {
                Optional<Stop> chosen = pick("Statii gasite:", matches, Stop::name);
                if (chosen.isPresent()) {
                    return chosen;
                }
            }
        }
    }

    private <T> Optional<T> pick(String title, List<T> items, Function<T, String> label) throws EndOfInputException {
        out.println(title);
        for (int i = 0; i < items.size(); i++) {
            out.printf("  %2d) %s%n", i + 1, label.apply(items.get(i)));
        }
        while (true) {
            String answer = readLine("Numarul (1-" + items.size() + "); Enter = inapoi: ");
            if (answer.isEmpty()) {
                return Optional.empty();
            }
            Optional<Integer> n = parseInt(answer);
            if (n.isPresent() && n.get() >= 1 && n.get() <= items.size()) {
                return Optional.of(items.get(n.get() - 1));
            }
            out.println("Raspuns invalid.");
        }
    }

    private int readInt(String prompt, int min, int max, int defaultValue) throws EndOfInputException {
        while (true) {
            String answer = readLine(prompt);
            if (answer.isEmpty()) {
                return defaultValue;
            }
            Optional<Integer> n = parseInt(answer);
            if (n.isPresent() && n.get() >= min && n.get() <= max) {
                return n.get();
            }
            out.println("Introduceti un numar intre " + min + " si " + max + ".");
        }
    }

    public String readLine(String prompt) throws EndOfInputException {
        out.print(prompt);
        out.flush();
        try {
            String line = in.readLine();
            if (line == null) {
                throw new EndOfInputException();
            }
            return line.trim();
        } catch (IOException e) {
            throw new EndOfInputException();
        }
    }

    private static Optional<Integer> parseInt(String s) {
        try {
            return Optional.of(Integer.parseInt(s.trim()));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    static String normalize(String s) {
        if (s == null) {
            return "";
        }
        String decomposed = Normalizer.normalize(s, Normalizer.Form.NFD);
        return decomposed.replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).trim();
    }
}
