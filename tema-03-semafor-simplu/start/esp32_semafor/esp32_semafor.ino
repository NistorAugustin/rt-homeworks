// Semafor pentru pietoni, cu buton, pe ESP32-C3 Super Mini.
//
// Placa este controlerul semaforului; lămpile sunt desenate de dashboard, care
// le aprinde după mesajele "lights" publicate de placă. Patru activități:
//
//   ISR buton BOOT ----+
//                      +--(coada butonului)--> task sporadic
//   command_received --+   (BUTTON)                 |
//                                                   v
//                                         [ starea semaforului ] <-- mutex
//                                            ^          |
//                                            |          v
//                         task periodic de control   task periodic de ieșire
//                         (fazele, T = 100 ms)       (lămpile, T = 500 ms) --> lights
//
// Gata implementate (nu trebuie modificate):
//   config.h         setările: Wi-Fi, broker, STUDENT, pinii, perioadele, duratele fazelor
//   connection.h/cpp Wi-Fi, ora exactă (SNTP), clientul MQTT, mqtt_publish(), epoch_ms()
//
// Așa cum este, schița se conectează la Wi-Fi și la broker și afișează pe
// Serial comenzile primite. Restul îl scrieți voi: TODO 0 ... TODO 3.
//
// Placa: ESP32C3 Dev Module, USB CDC On Boot: Enabled. Serial Monitor: 115200 baud.

#include "config.h"
#include "connection.h"

// Fazele semaforului (vezi tabelul și diagrama din README.md). Numele din
// PHASE_NAMES sunt cele din mesajul "lights", în aceeași ordine ca în enum.
enum Phase { CAR_GREEN, CAR_YELLOW, ALL_RED, PED_GREEN };
const char* const PHASE_NAMES[] = {"CAR_GREEN", "CAR_YELLOW", "ALL_RED", "PED_GREEN"};

// Culorile unei lămpi, cu numele din mesajul "lights".
enum Light { RED, YELLOW, GREEN };
const char* const LIGHT_NAMES[] = {"RED", "YELLOW", "GREEN"};

// ---------------------------------------------------------------------------
// TODO 0 (c): STAREA SEMAFORULUI, partajată de taskuri și protejată de un mutex
// ---------------------------------------------------------------------------
struct SemaforState {
    Phase phase;            // faza curentă
    uint32_t phase_start;   // momentul intrării în faza curentă (millis())
    bool ped_request;       // cererea pietonului = lampa AȘTEPTAȚI
};

static SemaforState g_state;
static SemaphoreHandle_t g_state_mutex = NULL;  // mutexul stării

enum PressSource { SRC_BOOT, SRC_MQTT };
struct ButtonPress {
    TickType_t tick;     // momentul sosirii
    PressSource source;  // de unde vine apăsarea, doar pentru mesajele de pe Serial
};

static QueueHandle_t g_button_queue = NULL;  // coada butonului
const UBaseType_t BUTTON_QUEUE_LEN = 10;


// controlul (T = 100 ms) are prioritate mai mare decât ieșirea (T = 500 ms).
// Taskul sporadic este cel mai prioritar: face foarte puțin și trebuie să
const UBaseType_t PRIO_SPORADIC = 5;
const UBaseType_t PRIO_CONTROL = 4;
const UBaseType_t PRIO_OUTPUT = 3;
const uint32_t TASK_STACK = 4096;  // octeți

// Copiază starea într-o variabilă locală, cu mutexul ținut cât mai puțin.
static SemaforState read_state(void) {
    SemaforState copy;
    xSemaphoreTake(g_state_mutex, portMAX_DELAY);
    copy = g_state;
    xSemaphoreGive(g_state_mutex);
    return copy;
}

// ---------------------------------------------------------------------------
// TODO 1: TASK PERIODIC DE CONTROL, cu perioada CONTROL_PERIOD_MS
// ---------------------------------------------------------------------------
// Automatul cu fazele semaforului. Nu publică nimic: doar actualizează starea.
static void control_task(void* arg) {
    (void)arg;
    const TickType_t period = pdMS_TO_TICKS(CONTROL_PERIOD_MS);
    TickType_t last_release = xTaskGetTickCount();  // r_0

    for (;;) {
        // așteptare absolută: eliberările respectă grila r_k = r_0 + kT, fără derivă
        xTaskDelayUntil(&last_release, period);

        bool changed = false;
        Phase new_phase;
        bool request;

        // --- secțiunea critică: doar citiri și scrieri ale câmpurilor ---
        xSemaphoreTake(g_state_mutex, portMAX_DELAY);
        uint32_t now = millis();  // timp monoton, nu epoch_ms()
        uint32_t elapsed = now - g_state.phase_start;  // corect și la depășirea lui millis()

        switch (g_state.phase) {
            case CAR_GREEN:
                if (elapsed >= CAR_GREEN_MIN_MS && g_state.ped_request) {
                    g_state.phase = CAR_YELLOW;
                    changed = true;
                }
                break;
            case CAR_YELLOW:
                if (elapsed >= CAR_YELLOW_MS) {
                    g_state.phase = ALL_RED;
                    changed = true;
                }
                break;
            case ALL_RED:
                if (elapsed >= ALL_RED_MS) {
                    g_state.phase = PED_GREEN;
                    g_state.ped_request = false;  // pietonul primește ce a cerut
                    changed = true;
                }
                break;
            case PED_GREEN:
                if (elapsed >= PED_GREEN_MS) {
                    g_state.phase = CAR_GREEN;
                    changed = true;
                }
                break;
        }
        if (changed) g_state.phase_start = now;  // momentul intrării în faza nouă
        new_phase = g_state.phase;
        request = g_state.ped_request;
        xSemaphoreGive(g_state_mutex);
        // --- sfârșitul secțiunii critice ---

        if (changed) {
            Serial.printf("[control] faza nouă: %s (AȘTEPTAȚI %s)\n",
                          PHASE_NAMES[new_phase], request ? "aprinsă" : "stinsă");
        }
    }
}

// ---------------------------------------------------------------------------
// TODO 2: TASK PERIODIC DE IEȘIRE, cu perioada OUTPUT_PERIOD_MS
// ---------------------------------------------------------------------------
// Stabilește lămpile din faza curentă și le publică pe "lights".
static void output_task(void* arg) {
    (void)arg;
    const TickType_t period = pdMS_TO_TICKS(OUTPUT_PERIOD_MS);
    TickType_t last_release = xTaskGetTickCount();

    for (;;) {
        // 1. copia stării, cu mutexul ținut doar cât se copiază
        SemaforState s = read_state();
        uint32_t now = millis();

        // 2. culorile lămpilor, din faza copiată
        Light cars = RED;
        Light peds = RED;
        switch (s.phase) {
            case CAR_GREEN:  cars = GREEN;  peds = RED;   break;
            case CAR_YELLOW: cars = YELLOW; peds = RED;   break;
            case ALL_RED:    cars = RED;    peds = RED;   break;
            case PED_GREEN:  cars = RED;    peds = GREEN; break;
        }

        // 3. secundele rămase pentru pietoni, rotunjite în sus; 0 în celelalte faze
        uint32_t seconds = 0;
        if (s.phase == PED_GREEN) {
            uint32_t elapsed = now - s.phase_start;
            // controlul poate observa sfârșitul fazei cu până la o perioadă
            // întârziere; până atunci afișăm 1, nu 0 (0 = nu se afișează)
            uint32_t remaining = (elapsed < PED_GREEN_MS) ? PED_GREEN_MS - elapsed : 1;
            seconds = (remaining + 999) / 1000;  // 7200 ms -> 8, 300 ms -> 1
        }

        // 4. mesajul "lights" și LED-ul plăcii (aprins pe LOW cât timp AȘTEPTAȚI e aprinsă)
        char msg[128];
        snprintf(msg, sizeof(msg), "%s;%lld;%s;%s;%s;%d;%lu",
                 DEVICE_ID, (long long)epoch_ms(), PHASE_NAMES[s.phase],
                 LIGHT_NAMES[cars], LIGHT_NAMES[peds],
                 s.ped_request ? 1 : 0, (unsigned long)seconds);
        mqtt_publish("lights", msg);
        digitalWrite(LED_PIN, s.ped_request ? LOW : HIGH);

        xTaskDelayUntil(&last_release, period);  // așteptare absolută
    }
}

// ---------------------------------------------------------------------------
// TODO 3: TASK SPORADIC, tratează apăsările butonului pentru pietoni
// ---------------------------------------------------------------------------
static void button_task(void* arg) {
    (void)arg;
    const TickType_t min_interarrival = pdMS_TO_TICKS(MIN_INTERARRIVAL_MS);
    bool have_last = false;   // nicio apăsare acceptată încă
    TickType_t last_accepted = 0;

    for (;;) {
        ButtonPress press;
        // blocat până sosește o apăsare: taskul este eliberat de evenimente, nu de ceas
        if (xQueueReceive(g_button_queue, &press, portMAX_DELAY) != pdTRUE) continue;

        const char* src = (press.source == SRC_BOOT) ? "BOOT" : "BUTTON (MQTT)";

        // intervalul minim între sosiri, măsurat între momentele SOSIRII
        if (have_last && (TickType_t)(press.tick - last_accepted) < min_interarrival) {
            Serial.printf("[buton] %s RESPINS: la %lu ms după ultima apăsare acceptată (minim %lu ms)\n",
                          src, (unsigned long)pdTICKS_TO_MS(press.tick - last_accepted),
                          (unsigned long)MIN_INTERARRIVAL_MS);
            continue;
        }
        have_last = true;
        last_accepted = press.tick;

        // înregistrează cererea pietonului (mai multe apăsări = tot o cerere)
        xSemaphoreTake(g_state_mutex, portMAX_DELAY);
        bool already = g_state.ped_request;
        g_state.ped_request = true;
        Phase phase = g_state.phase;
        xSemaphoreGive(g_state_mutex);

        Serial.printf("[buton] %s acceptat în faza %s: %s\n", src, PHASE_NAMES[phase],
                      already ? "cererea exista deja" : "cerere înregistrată, AȘTEPTAȚI aprinsă");
    }
}

// ---------------------------------------------------------------------------
// TODO 3: RUTINA DE ÎNTRERUPERE a butonului BOOT
// ---------------------------------------------------------------------------
// Scurtă: pune apăsarea în coadă și atât. Fără Serial, mqtt_publish() sau mutex.
// Bounce-ul nu se filtrează aici: îl respinge taskul sporadic.
void IRAM_ATTR button_isr(void) {
    ButtonPress press;
    press.tick = xTaskGetTickCountFromISR();  // momentul apăsării
    press.source = SRC_BOOT;
    BaseType_t woken = pdFALSE;
    xQueueSendFromISR(g_button_queue, &press, &woken);  // dacă e plină, apăsarea se pierde
    portYIELD_FROM_ISR(woken);  // dacă a fost trezit un task mai prioritar, rulează imediat
}

// Apelată de clientul MQTT pentru fiecare comandă primită (vezi connection.h).
void command_received(const char* text) {
    Serial.printf("[mqtt] comandă primită: %s\n", text);
    // "BUTTON" (eventual urmat de spații sau Enter, ca din MQTTX) = o apăsare
    size_t n = strlen(text);
    while (n > 0 && isspace((unsigned char)text[n - 1])) n--;
    if (n == 6 && strncmp(text, "BUTTON", 6) == 0) {
        ButtonPress press;
        press.tick = xTaskGetTickCount();  // momentul sosirii, pus aici, nu de task
        press.source = SRC_MQTT;
        // fără blocare (timeout 0): suntem pe taskul clientului MQTT
        if (xQueueSend(g_button_queue, &press, 0) != pdTRUE) {
            Serial.println("[mqtt] coada butonului e plină, BUTTON pierdut");
        }
    } else {
        Serial.println("[mqtt] comandă necunoscută, ignorată");
    }
}

void setup() {
    Serial.begin(115200);
    // Fără așteptare la scriere: cu placa la USB, dar fără Serial Monitor deschis,
    // fiecare Serial.printf() ar aștepta până la 2 s să fie citit și ar întârzia
    // taskul care scrie. Așa, textul pe care nu-l citește nimeni se pierde.
    Serial.setTxTimeoutMs(0);
    uint32_t t = millis();
    while (!Serial && millis() - t < 3000) delay(10);  // așteptăm Serial Monitor, cel mult 3 s
    delay(200);
    Serial.println();
    Serial.printf("=== tema 03: STUDENT %s, DEVICE_ID %s ===\n", STUDENT, DEVICE_ID);

    pinMode(LED_PIN, OUTPUT);
    digitalWrite(LED_PIN, HIGH);  // LED stins
    pinMode(BUTTON_PIN, INPUT_PULLUP);

    wifi_connect();
    time_sync();

    // TODO 0 (a): mutexul stării și coada butonului, înainte de mqtt_start()
    g_state_mutex = xSemaphoreCreateMutex();
    g_button_queue = xQueueCreate(BUTTON_QUEUE_LEN, sizeof(ButtonPress));
    if (g_state_mutex == NULL || g_button_queue == NULL) {
        Serial.println("EROARE: nu s-a putut crea mutexul sau coada");
        for (;;) delay(1000);
    }
    g_state.phase = CAR_GREEN;          // faza inițială
    g_state.phase_start = millis();     // momentul intrării în ea
    g_state.ped_request = false;

    mqtt_start();

    // TODO 0 (b): cele trei taskuri, apoi întreruperea butonului
    xTaskCreate(control_task, "control", TASK_STACK, NULL, PRIO_CONTROL, NULL);
    xTaskCreate(output_task, "output", TASK_STACK, NULL, PRIO_OUTPUT, NULL);
    xTaskCreate(button_task, "button", TASK_STACK, NULL, PRIO_SPORADIC, NULL);
    attachInterrupt(digitalPinToInterrupt(BUTTON_PIN), button_isr, FALLING);

    Serial.printf("taskuri pornite: control (prio %u, T=%lu ms), ieșire (prio %u, T=%lu ms), "
                  "sporadic (prio %u, interval minim %lu ms)\n",
                  (unsigned)PRIO_CONTROL, (unsigned long)CONTROL_PERIOD_MS,
                  (unsigned)PRIO_OUTPUT, (unsigned long)OUTPUT_PERIOD_MS,
                  (unsigned)PRIO_SPORADIC, (unsigned long)MIN_INTERARRIVAL_MS);
    Serial.printf("faza inițială: %s\n", PHASE_NAMES[CAR_GREEN]);
}

void loop() {
    delay(1000);
}
