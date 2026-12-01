package ssatr.tracker.config;

import java.io.IOException;
import java.io.Reader;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.regex.Pattern;

public final class AppConfig {

    public static final String FILE_NAME = "config.properties";

    private static final String PLACEHOLDER = "COMPLETEAZA";
    private static final Pattern STUDENT_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,32}");

    private final Path file;
    private final String apiUrl;
    private final String apiKey;
    private final String rabbitHost;
    private final int rabbitPort;
    private final String rabbitUser;
    private final String rabbitPassword;
    private final String rabbitVhost;
    private final String rabbitExchange;
    private final String rabbitQueue;
    private final String mqttBroker;
    private final String student;

    private AppConfig(Path file, Properties p, List<String> errors) {
        this.file = file;
        this.apiUrl = stripTrailingSlash(value(p, "api.url", "https://control.aut.utcluj.ro/publictransport"));
        this.apiKey = required(p, "api.key", errors);
        this.rabbitHost = value(p, "rabbit.host", "control.aut.utcluj.ro");
        this.rabbitPort = port(value(p, "rabbit.port", "11156"), errors);
        this.rabbitUser = required(p, "rabbit.user", errors);
        this.rabbitPassword = required(p, "rabbit.password", errors);
        this.rabbitVhost = value(p, "rabbit.vhost", "/");
        this.rabbitExchange = value(p, "rabbit.exchange", "cluj.vehicles");
        this.rabbitQueue = value(p, "rabbit.queue", "queue-nistor-augustin");
        this.mqttBroker = value(p, "mqtt.broker", "tcp://control.aut.utcluj.ro:11188");
        this.student = value(p, "student", "");

        if (!isHttpUrl(apiUrl)) {
            errors.add("api.url trebuie sa fie o adresa http(s), de exemplu https://control.aut.utcluj.ro/publictransport");
        }
        if (!mqttBroker.startsWith("tcp://") && !mqttBroker.startsWith("ssl://")) {
            errors.add("mqtt.broker trebuie sa inceapa cu tcp:// (de exemplu tcp://control.aut.utcluj.ro:11188)");
        }
        if (!STUDENT_PATTERN.matcher(student).matches()) {
            errors.add("student trebuie sa contina doar litere, cifre, '-' sau '_' (acelasi nume ca STUDENT din config.h)");
        }
    }

    public static Optional<Path> locate() {
        Path inWorkingDir = Path.of(FILE_NAME).toAbsolutePath();
        if (Files.isRegularFile(inWorkingDir)) {
            return Optional.of(inWorkingDir);
        }
        try {
            CodeSource cs = AppConfig.class.getProtectionDomain().getCodeSource();
            if (cs != null && cs.getLocation() != null) {
                // config.properties langa pom.xml, daca IntelliJ ruleaza din alt folder
                Path classes = Path.of(cs.getLocation().toURI()); // aplicatie-java/target/classes
                Path project = classes.getParent() == null ? null : classes.getParent().getParent();
                if (project != null && Files.isRegularFile(project.resolve(FILE_NAME))) {
                    return Optional.of(project.resolve(FILE_NAME));
                }
            }
        } catch (URISyntaxException | IllegalArgumentException | SecurityException e) {
        }
        return Optional.empty();
    }

    public static AppConfig load(Optional<Path> location) throws ConfigException {
        if (location.isEmpty()) {
            throw new ConfigException("Nu am gasit " + FILE_NAME + ". In folderul aplicatie-java copiati "
                    + "config.example.properties in config.properties si completati cheia API si contul RabbitMQ.");
        }
        Path path = location.get();
        Properties props = new Properties();
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            props.load(reader);
        } catch (IOException e) {
            throw new ConfigException("Nu pot citi " + path + ": " + e.getMessage(), e);
        }

        List<String> errors = new ArrayList<>();
        AppConfig config = new AppConfig(path, props, errors);
        if (!errors.isEmpty()) {
            StringBuilder sb = new StringBuilder("Configuratie invalida in ").append(path).append(':');
            for (String error : errors) {
                sb.append(System.lineSeparator()).append("  - ").append(error);
            }
            throw new ConfigException(sb.toString());
        }
        return config;
    }

    private static String value(Properties p, String key, String def) {
        String v = p.getProperty(key);
        return (v == null || v.isBlank()) ? def : v.trim();
    }

    private static String required(Properties p, String key, List<String> errors) {
        String v = value(p, key, "");
        if (v.isEmpty() || PLACEHOLDER.equalsIgnoreCase(v)) {
            errors.add(key + " lipseste (completati-l in " + FILE_NAME + ")");
            return "";
        }
        return v;
    }

    private static int port(String text, List<String> errors) {
        try {
            int p = Integer.parseInt(text);
            if (p >= 1 && p <= 65535) {
                return p;
            }
        } catch (NumberFormatException e) {
        }
        errors.add("rabbit.port trebuie sa fie un numar intre 1 si 65535");
        return 0;
    }

    private static boolean isHttpUrl(String text) {
        try {
            URI uri = new URI(text);
            return uri.getHost() != null
                    && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()));
        } catch (URISyntaxException e) {
            return false;
        }
    }

    private static String stripTrailingSlash(String s) {
        String r = s;
        while (r.endsWith("/")) {
            r = r.substring(0, r.length() - 1);
        }
        return r;
    }

    public String describe() {
        return "config: " + file + System.lineSeparator()
                + "  API REST : " + apiUrl + System.lineSeparator()
                + "  RabbitMQ : " + rabbitUser + "@" + rabbitHost + ":" + rabbitPort + ", coada " + rabbitQueue
                + " legata de " + rabbitExchange
                + System.lineSeparator()
                + "  MQTT     : " + mqttBroker + ", topicuri ssatr/" + student + "/devices/<placa>/...";
    }

    public String apiUrl() { return apiUrl; }
    public String apiKey() { return apiKey; }
    public String rabbitHost() { return rabbitHost; }
    public int rabbitPort() { return rabbitPort; }
    public String rabbitUser() { return rabbitUser; }
    public String rabbitPassword() { return rabbitPassword; }
    public String rabbitVhost() { return rabbitVhost; }
    public String rabbitExchange() { return rabbitExchange; }
    public String rabbitQueue() { return rabbitQueue; }
    public String mqttBroker() { return mqttBroker; }
    public String student() { return student; }
}
