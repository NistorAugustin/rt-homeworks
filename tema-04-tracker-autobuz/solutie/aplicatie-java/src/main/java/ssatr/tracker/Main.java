package ssatr.tracker;

import org.eclipse.paho.client.mqttv3.MqttException;
import ssatr.tracker.api.CtpApiClient;
import ssatr.tracker.config.AppConfig;
import ssatr.tracker.config.ConfigException;
import ssatr.tracker.model.TrackingTarget;
import ssatr.tracker.mqtt.DeviceLink;
import ssatr.tracker.rabbit.VehicleFeed;
import ssatr.tracker.tracking.TrackerService;
import ssatr.tracker.tracking.VehicleRegistry;
import ssatr.tracker.ui.ConsoleMenu;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

public final class Main {

    private static final String HELP = String.join(System.lineSeparator(),
            "Comenzi: n = alege alt traseu, s = opreste urmarirea, i = informatii, h = ajutor, q = iesire");

    private final AtomicBoolean closed = new AtomicBoolean();
    private VehicleFeed feed;
    private DeviceLink device;
    private TrackerService tracker;

    public static void main(String[] args) {
        // amqp-client jurnalizeaza prin SLF4J; afisam doar avertismentele si erorile
        System.setProperty("org.slf4j.simpleLogger.defaultLogLevel", "warn");
        System.exit(new Main().run());
    }

    private int run() {
        System.out.println("=== Tema 04: tracker personal de autobuz ===");

        AppConfig config;
        try {
            config = AppConfig.load(AppConfig.locate());
        } catch (ConfigException e) {
            System.err.println(e.getMessage());
            return 1;
        }
        System.out.println(config.describe());

        CtpApiClient api = new CtpApiClient(config.apiUrl(), config.apiKey());
        VehicleRegistry registry = new VehicleRegistry();
        feed = new VehicleFeed(config, registry::update);
        device = new DeviceLink(config.mqttBroker(), config.student());
        tracker = new TrackerService(registry, device, Clock.systemUTC());
        device.setListener(tracker);

        Runtime.getRuntime().addShutdownHook(new Thread(this::shutdown, "oprire"));

        try {
            feed.start();
        } catch (IOException | TimeoutException e) {
            System.err.println("Nu ma pot conecta la RabbitMQ (" + config.rabbitHost() + ":" + config.rabbitPort()
                    + "): " + rootMessage(e));
            System.err.println("Verificati rabbit.user si rabbit.password (ACCESS_REFUSED = date gresite) si reteaua.");
            System.err.println("RESOURCE_LOCKED = aplicatia ruleaza deja (coada " + config.rabbitQueue()
                    + " e folosita): opriti cealalta rulare.");
            shutdown();
            return 2;
        }
        try {
            device.connect();
        } catch (MqttException e) {
            System.err.println("Nu ma pot conecta la brokerul MQTT " + config.mqttBroker() + ": " + rootMessage(e));
            System.err.println("Verificati mqtt.broker si daca reteaua permite portul brokerului.");
            shutdown();
            return 3;
        }
        tracker.start();

        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, consoleCharset()));
        ConsoleMenu menu = new ConsoleMenu(in, System.out, api);
        try {
            commandLoop(menu);
        } catch (ConsoleMenu.EndOfInputException e) {
            System.out.println();
        }
        shutdown();
        System.out.println("La revedere!");
        return 0;
    }

    private void commandLoop(ConsoleMenu menu) throws ConsoleMenu.EndOfInputException {
        System.out.println("Pozitiile vehiculelor sosesc pe masura ce se misca: imaginea completa se aduna in ~1 minut.");
        chooseAndTrack(menu);
        System.out.println(HELP);
        while (true) {
            String command = menu.readLine("> ").toLowerCase(Locale.ROOT);
            switch (command) {
                case "" -> {
                }
                case "n" -> chooseAndTrack(menu);
                case "s" -> tracker.stopTracking();
                case "i" -> {
                    System.out.println(tracker.statusText());
                    System.out.println(feed.statusText(Instant.now()));
                    System.out.println(device.statusText());
                }
                case "h", "?" -> System.out.println(HELP);
                case "q" -> {
                    return;
                }
                default -> System.out.println("Comanda necunoscuta. " + HELP);
            }
        }
    }

    private void chooseAndTrack(ConsoleMenu menu) throws ConsoleMenu.EndOfInputException {
        Optional<TrackingTarget> target = menu.chooseTarget();
        if (target.isEmpty()) {
            System.out.println("Nicio linie aleasa (comanda n pentru alegere).");
            return;
        }
        try {
            tracker.startTracking(target.get());
        } catch (RuntimeException e) {
            System.out.println("Nu pot urmari acest traseu: " + e.getMessage());
        }
    }

    private void shutdown() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        if (tracker != null) {
            try {
                tracker.stopTracking();
            } catch (RuntimeException e) {
            }
            tracker.close();
        }
        if (device != null) {
            device.close();
        }
        if (feed != null) {
            feed.close();
        }
    }

    private static Charset consoleCharset() {
        String name = System.getProperty("stdin.encoding");
        if (name == null) {
            name = System.getProperty("stdout.encoding");
        }
        try {
            return name != null ? Charset.forName(name) : Charset.defaultCharset();
        } catch (RuntimeException e) {
            return Charset.defaultCharset();
        }
    }

    private static String rootMessage(Throwable t) {
        Throwable c = t;
        while (c.getCause() != null && c.getCause() != c) {
            c = c.getCause();
        }
        return c.getMessage() != null ? c.getMessage() : c.toString();
    }
}
