package ssatr.tracker.rabbit;

import com.rabbitmq.client.BuiltinExchangeType;
import com.rabbitmq.client.CancelCallback;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.DeliverCallback;
import com.rabbitmq.client.Recoverable;
import com.rabbitmq.client.RecoveryListener;
import ssatr.tracker.config.AppConfig;
import ssatr.tracker.model.VehiclePosition;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

public final class VehicleFeed implements AutoCloseable {

    private final AppConfig config;
    private final Consumer<VehiclePosition> listener;
    private final VehicleMessageParser parser = new VehicleMessageParser();

    private final AtomicLong received = new AtomicLong();
    private final AtomicLong rejected = new AtomicLong();
    private final AtomicReference<Instant> lastMessage = new AtomicReference<>();

    private volatile Connection connection;
    private volatile Channel channel;
    private volatile String queueName;

    public VehicleFeed(AppConfig config, Consumer<VehiclePosition> listener) {
        this.config = config;
        this.listener = listener;
    }

    public synchronized void start() throws IOException, TimeoutException {
        if (connection != null) {
            throw new IllegalStateException("fluxul RabbitMQ este deja pornit");
        }
        ConnectionFactory factory = new ConnectionFactory();
        factory.setHost(config.rabbitHost());
        factory.setPort(config.rabbitPort());
        factory.setUsername(config.rabbitUser());
        factory.setPassword(config.rabbitPassword());
        factory.setVirtualHost(config.rabbitVhost());
        factory.setConnectionTimeout(10_000);
        factory.setRequestedHeartbeat(30);
        factory.setAutomaticRecoveryEnabled(true);
        factory.setTopologyRecoveryEnabled(true);
        factory.setNetworkRecoveryInterval(5_000);

        connection = factory.newConnection("ssatr-" + config.student() + "-tracker");
        try {
            channel = connection.createChannel();
            channel.exchangeDeclare(config.rabbitExchange(), BuiltinExchangeType.FANOUT);
            // coada proprie: nedurabila, exclusiva, auto-delete (dispare la inchiderea aplicatiei)
            queueName = config.rabbitQueue();
            channel.queueDeclare(queueName, false, true, true, null);
            channel.queueBind(queueName, config.rabbitExchange(), "");
            channel.basicConsume(queueName, true, deliverCallback(), cancelCallback());
        } catch (IOException | RuntimeException e) {
            closeQuietly();
            throw e;
        }

        if (connection instanceof Recoverable recoverable) {
            recoverable.addRecoveryListener(new RecoveryListener() {
                @Override
                public void handleRecovery(Recoverable r) {
                    System.out.println("[rabbit] conexiune refacuta, primesc din nou pozitiile");
                }

                @Override
                public void handleRecoveryStarted(Recoverable r) {
                    System.out.println("[rabbit] conexiune pierduta, reincerc...");
                }
            });
        }
        System.out.println("[rabbit] conectat la " + config.rabbitHost() + ":" + config.rabbitPort()
                + ", coada proprie " + queueName + " legata de " + config.rabbitExchange());
    }

    private DeliverCallback deliverCallback() {
        return (tag, delivery) -> {
            Instant now = Instant.now();
            received.incrementAndGet();
            lastMessage.set(now);
            Optional<VehiclePosition> position = parser.parse(delivery.getBody(), now);
            if (position.isEmpty()) {
                rejected.incrementAndGet();
                return;
            }
            try {
                listener.accept(position.get());
            } catch (RuntimeException e) {
                rejected.incrementAndGet();
                System.out.println("[rabbit] eroare la procesarea unei pozitii: " + e);
            }
        };
    }

    private CancelCallback cancelCallback() {
        return tag -> System.out.println("[rabbit] consumatorul a fost anulat de server (coada " + queueName + ")");
    }

    public String statusText(Instant now) {
        Instant last = lastMessage.get();
        String lastText = last == null ? "niciun mesaj inca"
                : "ultimul acum " + Math.max(0, Duration.between(last, now).toSeconds()) + " s";
        boolean open = connection != null && connection.isOpen();
        return "RabbitMQ " + (open ? "conectat" : "DECONECTAT") + ": " + received.get() + " mesaje ("
                + rejected.get() + " respinse), " + lastText;
    }

    public Optional<Instant> lastMessageTime() {
        return Optional.ofNullable(lastMessage.get());
    }

    @Override
    public synchronized void close() {
        closeQuietly();
    }

    private void closeQuietly() {
        try {
            if (channel != null && channel.isOpen()) {
                channel.close();
            }
        } catch (IOException | TimeoutException | RuntimeException e) {
        }
        try {
            if (connection != null && connection.isOpen()) {
                connection.close(3_000);
            }
        } catch (IOException | RuntimeException e) {
        }
        channel = null;
        connection = null;
    }
}
