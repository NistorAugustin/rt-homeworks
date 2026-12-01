package ssatr.tracker.mqtt;

import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken;
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

public final class DeviceLink implements AutoCloseable {

    public interface Listener {
        void onHello(String deviceId);

        void onBoarded(String deviceId, long timestampMs);
    }

    private static final int QOS_RELIABLE = 1;
    private static final int QOS_STATE = 0;

    private final String broker;
    private final String student;
    private final ExecutorService dispatcher;

    private volatile Listener listener;
    private volatile MqttClient client;
    private volatile String deviceId;

    public DeviceLink(String broker, String student) {
        this.broker = broker;
        this.student = student;
        this.dispatcher = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "mqtt-events");
            t.setDaemon(true);
            return t;
        });
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public void connect() throws MqttException {
        if (client != null) {
            throw new IllegalStateException("legatura MQTT este deja pornita");
        }
        String clientId = student + "-tracker-" + UUID.randomUUID().toString().substring(0, 8);
        MqttClient c = new MqttClient(broker, clientId, new MemoryPersistence());
        MqttConnectOptions options = new MqttConnectOptions();
        options.setCleanSession(true);
        options.setAutomaticReconnect(true);
        options.setConnectionTimeout(10);
        options.setKeepAliveInterval(30);

        c.setCallback(new MqttCallbackExtended() {
            @Override
            public void connectComplete(boolean reconnect, String serverURI) {
                // sesiune curata: abonarea se reface la fiecare (re)conectare
                submit(() -> subscribe(reconnect));
            }

            @Override
            public void connectionLost(Throwable cause) {
                System.out.println("[mqtt] conexiune pierduta (" + cause.getMessage() + "), reincerc automat");
            }

            @Override
            public void messageArrived(String topic, MqttMessage message) {
                // tratat pe alt fir: din callback-ul Paho nu se poate publica raspunsul
                String payload = new String(message.getPayload(), StandardCharsets.UTF_8);
                submit(() -> handle(topic, payload));
            }

            @Override
            public void deliveryComplete(IMqttDeliveryToken token) {
            }
        });
        client = c;
        try {
            c.connect(options);
        } catch (MqttException e) {
            client = null;
            closeClient(c);
            throw e;
        }
        System.out.println("[mqtt] conectat la " + broker);
    }

    private void submit(Runnable task) {
        try {
            dispatcher.execute(task);
        } catch (RejectedExecutionException e) {
        }
    }

    private void subscribe(boolean reconnect) {
        MqttClient c = client;
        if (c == null) {
            return;
        }
        String filter = "ssatr/" + student + "/devices/+/events";
        try {
            c.subscribe(filter, QOS_RELIABLE);
            System.out.println("[mqtt] " + (reconnect ? "reconectat, " : "") + "abonat la " + filter);
        } catch (MqttException e) {
            System.out.println("[mqtt] abonarea la " + filter + " a esuat: " + e.getMessage());
        }
    }

    private void handle(String topic, String payload) {
        Optional<String> sender = deviceFromTopic(topic);
        if (sender.isEmpty()) {
            return;
        }
        String id = sender.get();
        if (deviceId == null) {
            deviceId = id; // prima placa care se anunta ramane placa aplicatiei
            System.out.println("[mqtt] placa detectata: " + id);
        } else if (!deviceId.equals(id)) {
            return; // mesaj de la alta placa: ignorat
        }

        Optional<DeviceProtocol.DeviceEvent> event = DeviceProtocol.parseEvent(payload);
        if (event.isEmpty()) {
            System.out.println("[mqtt] mesaj necunoscut de la placa: " + payload);
            return;
        }
        Listener l = listener;
        if (l == null) {
            return;
        }
        try {
            switch (event.get().type()) {
                case HELLO -> l.onHello(id);
                case BOARDED -> l.onBoarded(id, event.get().timestampMs());
            }
        } catch (RuntimeException e) {
            System.out.println("[mqtt] eroare la tratarea mesajului " + payload + ": " + e);
        }
    }

    private Optional<String> deviceFromTopic(String topic) {
        String[] parts = topic.split("/");
        if (parts.length != 5 || !"ssatr".equals(parts[0]) || !student.equals(parts[1])
                || !"devices".equals(parts[2]) || !"events".equals(parts[4]) || parts[3].isBlank()) {
            return Optional.empty();
        }
        return Optional.of(parts[3]);
    }

    public boolean sendReliable(String payload) {
        return send(payload, QOS_RELIABLE);
    }

    public boolean sendState(String payload) {
        return send(payload, QOS_STATE);
    }

    private boolean send(String payload, int qos) {
        String id = deviceId;
        MqttClient c = client;
        if (id == null || c == null || !c.isConnected()) {
            return false; // placa nu s-a anuntat inca
        }
        String topic = "ssatr/" + student + "/devices/" + id + "/commands";
        try {
            MqttMessage message = new MqttMessage(payload.getBytes(StandardCharsets.UTF_8));
            message.setQos(qos);
            message.setRetained(false);
            c.publish(topic, message);
            return true;
        } catch (MqttException e) {
            System.out.println("[mqtt] nu am putut trimite \"" + payload + "\": " + e.getMessage());
            return false;
        }
    }

    public String statusText() {
        MqttClient c = client;
        String connection = (c != null && c.isConnected()) ? "MQTT conectat" : "MQTT DECONECTAT";
        String id = deviceId;
        return connection + ", " + (id == null ? "placa nedetectata inca (asteapta HELLO)" : "placa " + id);
    }

    @Override
    public void close() {
        MqttClient c = client;
        client = null;
        if (c != null) {
            closeClient(c);
        }
        dispatcher.shutdown();
        try {
            dispatcher.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void closeClient(MqttClient c) {
        try {
            if (c.isConnected()) {
                c.disconnect(2_000);
            }
        } catch (MqttException e) {
        }
        try {
            c.close();
        } catch (MqttException e) {
        }
    }
}
