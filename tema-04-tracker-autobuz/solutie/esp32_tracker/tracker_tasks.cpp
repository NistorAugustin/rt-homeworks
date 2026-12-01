#include "tracker_tasks.h"

#include <Arduino.h>

#include "config.h"
#include "connection.h"
#include "led_patterns.h"
#include "protocol.h"

// butonul reactioneaza imediat; LED-ul clipeste regulat chiar daca reteaua e lenta
static const UBaseType_t PRIO_BUTTON = 5;
static const UBaseType_t PRIO_LED = 4;
static const UBaseType_t PRIO_LOGIC = 3;
static const uint32_t TASK_STACK = 4096;

static const UBaseType_t INBOX_LEN = 8;
static const UBaseType_t BUTTON_QUEUE_LEN = 4;

static QueueHandle_t g_inbox = NULL;         // InboundMsg: MQTT -> logica
static QueueHandle_t g_led_mailbox = NULL;   // LedMode, lungime 1: logica -> LED
static QueueHandle_t g_button_queue = NULL;  // TickType_t: ISR -> buton

// ISR: doar noteaza momentul apasarii; bounce-ul il filtreaza button_task
static void IRAM_ATTR button_isr(void) {
    TickType_t tick = xTaskGetTickCountFromISR();
    BaseType_t woken = pdFALSE;
    xQueueSendFromISR(g_button_queue, &tick, &woken);
    portYIELD_FROM_ISR(woken);
}

// task sporadic: apasarea = "am urcat in autobuz"
static void button_task(void* arg) {
    (void)arg;
    const TickType_t min_interarrival = pdMS_TO_TICKS(MIN_INTERARRIVAL_MS);
    bool have_last = false;
    TickType_t last_accepted = 0;

    for (;;) {
        TickType_t tick;
        if (xQueueReceive(g_button_queue, &tick, portMAX_DELAY) != pdTRUE) continue;

        if (have_last && (TickType_t)(tick - last_accepted) < min_interarrival) {
            Serial.printf("[buton] respins: la %lu ms dupa ultima apasare acceptata\n",
                          (unsigned long)pdTICKS_TO_MS(tick - last_accepted));
            continue;
        }
        have_last = true;
        last_accepted = tick;

        char msg[40];
        if (protocol_format_event(msg, sizeof(msg), "BOARDED", epoch_ms()) > 0 && mqtt_publish("events", msg)) {
            Serial.printf("[buton] am urcat: trimis %s; aplicatia raspunde cu STOP\n", msg);
        } else {
            Serial.println("[buton] BOARDED nu a putut fi trimis");
        }
    }
}

// task periodic (1 s): singurul care modifica starea, deci fara mutex
struct TrackerState {
    bool tracking;  // intre CONFIG si STOP
    uint32_t walk_s;
    bool have_state;
    bool has_vehicle;
    char vehicle[VEHICLE_LABEL_LEN];
    uint32_t dist_m;
    uint32_t eta_s;
    uint32_t state_rx_ms;
};

static void apply_message(TrackerState* s, const InboundMsg* m) {
    switch (m->type) {
        case IN_CONFIG:
            s->walk_s = m->walk_s;
            s->tracking = true;
            s->have_state = false;
            Serial.printf("[logica] CONFIG: %lu s pe jos pana la statie\n", (unsigned long)m->walk_s);
            break;
        case IN_STATE:
            // un STATE intarziat, sosit dupa STOP, nu reaprinde LED-ul
            if (!s->tracking) break;
            s->have_state = true;
            s->has_vehicle = m->has_vehicle;
            memcpy(s->vehicle, m->vehicle, sizeof(s->vehicle));
            s->dist_m = m->dist_m;
            s->eta_s = m->eta_s;
            s->state_rx_ms = m->rx_ms;
            break;
        case IN_STOP:
            s->tracking = false;
            s->have_state = false;
            Serial.println("[logica] STOP: nu se mai urmareste nimic");
            break;
    }
}

static void send_hello(void) {
    char msg[40];
    if (protocol_format_event(msg, sizeof(msg), "HELLO", epoch_ms()) > 0) {
        mqtt_publish("events", msg);
    }
}

static void logic_task(void* arg) {
    (void)arg;
    const TickType_t period = pdMS_TO_TICKS(LOGIC_PERIOD_MS);
    TickType_t last_release = xTaskGetTickCount();

    TrackerState s;
    memset(&s, 0, sizeof(s));
    s.walk_s = DEFAULT_WALK_S;
    LedMode last_mode = LED_OFF;
    bool hello_sent = false;
    uint32_t last_hello_ms = 0;

    for (;;) {
        uint32_t now = millis();

        InboundMsg m;
        while (xQueueReceive(g_inbox, &m, 0) == pdTRUE) {
            apply_message(&s, &m);
        }

        LedInputs in;
        in.tracking = s.tracking;
        in.have_state = s.have_state;
        in.state_age_ms = s.have_state ? now - s.state_rx_ms : 0;
        in.has_vehicle = s.has_vehicle;
        in.dist_m = s.dist_m;
        in.eta_s = s.eta_s;
        in.walk_s = s.walk_s;
        uint32_t eta_now = 0;
        LedMode mode = led_choose_mode(&in, &eta_now);
        xQueueOverwrite(g_led_mailbox, &mode);

        if (mode != last_mode) {
            if (in.has_vehicle && s.have_state && mode != LED_OFF) {
                Serial.printf("[logica] LED %s: autobuzul %s la %lu m, ETA %lu s (mers pe jos %lu s)\n",
                              led_mode_name(mode), s.vehicle, (unsigned long)s.dist_m,
                              (unsigned long)eta_now, (unsigned long)s.walk_s);
            } else {
                Serial.printf("[logica] LED %s\n", led_mode_name(mode));
            }
            last_mode = mode;
        }

        if (!hello_sent || now - last_hello_ms >= HELLO_PERIOD_MS) {
            send_hello();
            hello_sent = true;
            last_hello_ms = now;
        }

        xTaskDelayUntil(&last_release, period);  // fara deriva
    }
}

// task periodic (50 ms): modelul de clipire
static void led_task(void* arg) {
    (void)arg;
    const TickType_t period = pdMS_TO_TICKS(LED_PERIOD_MS);
    TickType_t last_release = xTaskGetTickCount();
    LedMode current = LED_OFF;
    uint32_t mode_start = millis();

    for (;;) {
        LedMode requested;
        if (xQueuePeek(g_led_mailbox, &requested, 0) == pdTRUE && requested != current) {
            current = requested;
            mode_start = millis();
        }
        bool on = led_pattern_on(current, millis() - mode_start);
        digitalWrite(LED_PIN, on ? LOW : HIGH);

        xTaskDelayUntil(&last_release, period);
    }
}

void tracker_init(void) {
    g_inbox = xQueueCreate(INBOX_LEN, sizeof(InboundMsg));
    g_led_mailbox = xQueueCreate(1, sizeof(LedMode));
    g_button_queue = xQueueCreate(BUTTON_QUEUE_LEN, sizeof(TickType_t));
    if (g_inbox == NULL || g_led_mailbox == NULL || g_button_queue == NULL) {
        Serial.println("EROARE: nu s-au putut crea cozile (memorie insuficienta)");
        for (;;) delay(1000);
    }
    LedMode initial = LED_OFF;
    xQueueOverwrite(g_led_mailbox, &initial);
}

void tracker_start(void) {
    bool ok = xTaskCreate(button_task, "button", TASK_STACK, NULL, PRIO_BUTTON, NULL) == pdPASS;
    ok = ok && xTaskCreate(led_task, "led", TASK_STACK, NULL, PRIO_LED, NULL) == pdPASS;
    ok = ok && xTaskCreate(logic_task, "logic", TASK_STACK, NULL, PRIO_LOGIC, NULL) == pdPASS;
    if (!ok) {
        Serial.println("EROARE: nu s-au putut crea taskurile");
        for (;;) delay(1000);
    }
    attachInterrupt(digitalPinToInterrupt(BUTTON_PIN), button_isr, FALLING);

    Serial.printf("taskuri pornite: buton (sporadic, prio %u), LED (T=%lu ms, prio %u), "
                  "logica (T=%lu ms, prio %u)\n",
                  (unsigned)PRIO_BUTTON, (unsigned long)LED_PERIOD_MS, (unsigned)PRIO_LED,
                  (unsigned long)LOGIC_PERIOD_MS, (unsigned)PRIO_LOGIC);
}

void tracker_on_command(const char* text) {
    Serial.printf("[mqtt] primit: %s\n", text);
    InboundMsg m;
    const char* error = NULL;
    if (!protocol_parse(text, millis(), &m, &error)) {
        Serial.printf("[mqtt] ignorat: %s\n", error);
        return;
    }
    // timeout 0: suntem pe taskul clientului MQTT
    if (xQueueSend(g_inbox, &m, 0) != pdTRUE) {
        Serial.println("[mqtt] coada logicii e plina, mesaj pierdut");
    }
}
