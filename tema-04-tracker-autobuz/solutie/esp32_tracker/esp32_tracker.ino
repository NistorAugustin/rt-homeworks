// Tracker personal de autobuz pe ESP32-C3 Super Mini.
// Placa: ESP32C3 Dev Module, USB CDC On Boot: Enabled. Serial Monitor: 115200 baud.

#include "config.h"
#include "connection.h"
#include "tracker_tasks.h"

void command_received(const char* text) {
    tracker_on_command(text);
}

void setup() {
    Serial.begin(115200);
    // fara Serial Monitor deschis, fiecare printf ar astepta pana la 2 s
    Serial.setTxTimeoutMs(0);
    uint32_t t = millis();
    while (!Serial && millis() - t < 3000) delay(10);
    delay(200);
    Serial.println();
    Serial.printf("=== tema 04, tracker de autobuz: STUDENT %s, DEVICE_ID %s ===\n", STUDENT, DEVICE_ID);

    pinMode(LED_PIN, OUTPUT);
    digitalWrite(LED_PIN, HIGH);
    pinMode(BUTTON_PIN, INPUT_PULLUP);

    wifi_connect();
    time_sync();

    tracker_init();
    mqtt_start();
    tracker_start();

    Serial.println("astept CONFIG de la aplicatia Java (alegeti linia si statia acolo)");
}

void loop() {
    delay(1000);
}
