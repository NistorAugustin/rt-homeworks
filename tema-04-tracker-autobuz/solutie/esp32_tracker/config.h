// Setarile placii. Pragurile LED-ului sunt in led_patterns.h.

#pragma once

#include <Arduino.h>

#if __has_include("secrets.h")
#include "secrets.h"
#else
#error "Lipseste secrets.h: copiati secrets.example.h in secrets.h si completati reteaua Wi-Fi"
#endif

const char* const BROKER_URI = "mqtt://control.aut.utcluj.ro:11188";

const char* const NTP_SERVER = "pool.ntp.org";

// acelasi nume ca "student" din aplicatie-java/config.properties
const char* const STUDENT = "gustinistor";

// "esp32-" + ultimele 6 cifre hexa ale adresei MAC (connection.cpp)
extern const char* const DEVICE_ID;

const int BUTTON_PIN = 9;  // BOOT
const int LED_PIN = 8;     // LED-ul albastru, aprins pe LOW

const uint32_t LED_PERIOD_MS = 50;
const uint32_t LOGIC_PERIOD_MS = 1000;

const uint32_t HELLO_PERIOD_MS = 30000;

// intervalul minim intre doua apasari acceptate (filtreaza si bounce-ul)
const uint32_t MIN_INTERARRIVAL_MS = 1000;

// folosit pana soseste CONFIG
const uint32_t DEFAULT_WALK_S = 300;

// "ssatr/<STUDENT>/devices/<DEVICE_ID>/<kind>"; kind = "commands" sau "events"
inline void make_topic(char* buf, size_t size, const char* kind) {
    snprintf(buf, size, "ssatr/%s/devices/%s/%s", STUDENT, DEVICE_ID, kind);
}
