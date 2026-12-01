# Tema 04 – Tracker personal de autobuz (soluție)

Utilizatorul alege în aplicația Java o **linie**, un **sens** și **stația** lui, plus câte minute face pe jos până la ea. Aplicația urmărește în timp real autobuzele liniei (datele CTP Cluj din RabbitMQ), alege autobuzul cel mai apropiat care încă vine spre stație și trimite plăcii distanța și timpul estimat de sosire. Placa arată pe **LED** când e momentul să pleci spre stație, iar cu butonul **BOOT** confirmi că ai urcat. Confirmarea ajunge înapoi în aplicația Java.

## Arhitectura

```mermaid
flowchart LR
    subgraph Server["Serverul cursului"]
        R(("RabbitMQ<br/>exchange cluj.vehicles"))
        API["API REST<br/>/api/lines, /api/line"]
    end

    subgraph Java["Aplicația Java"]
        VF[VehicleFeed<br/>coadă proprie]
        REG[VehicleRegistry<br/>ultima poziție / vehicul]
        AC[CtpApiClient]
        UI[ConsoleMenu<br/>linie, sens, stație]
        TS[TrackerService<br/>la 2 s: autobuz, distanță, ETA]
        DL[DeviceLink<br/>MQTT]
    end

    B(("Broker MQTT<br/>:11188"))

    subgraph Placa["ESP32-C3"]
        LT[logic_task<br/>1 s]
        LED[led_task<br/>50 ms]
        BT[button_task<br/>sporadic]
        ISR{{ISR BOOT}}
    end

    R -- "JSON / vehicul" --> VF --> REG --> TS
    API --> AC --> UI --> TS
    TS --> DL
    DL -- "CONFIG, STATE, STOP" --> B --> LT
    LT --> LED
    ISR --> BT
    BT -- "BOARDED" --> B
    LT -- "HELLO" --> B
    B -- "HELLO, BOARDED" --> DL
```

**Împărțirea muncii.** Aplicația Java face partea de geometrie: are traseul și stațiile, deci știe unde e autobuzul pe traseu. Placa decide ce vede utilizatorul: primește distanța și ETA, scade singură ETA între mesaje, compară cu timpul de mers pe jos și alege modul LED-ului. Dacă mesajele nu mai vin, placa observă singură că datele sunt vechi.

### Aplicația Java (`aplicatie-java/`)

| Pachet / clasă | Rol |
|---|---|
| `config.AppConfig` | citește `config.properties` și validează totul la pornire |
| `api.CtpApiClient` | `/api/lines` și `/api/line?route_id=N`, cu cheia în `X-API-Key`; datele se citesc o dată și rămân în memorie |
| `rabbit.VehicleFeed` | coadă proprie `queue-nistor-augustin`, setată în `rabbit.queue` (exclusivă, auto-delete: dispare la închiderea aplicației), legată de exchange-ul fanout `cluj.vehicles`; reconectare automată |
| `rabbit.VehicleMessageParser` | JSON → `VehiclePosition`; câmpurile lipsă sau `null` nu opresc aplicația |
| `tracking.VehicleRegistry` | ultima poziție a fiecărui vehicul (`Map` după `id`); ignoră duplicatele și pozițiile mai vechi |
| `geo.RouteGeometry` | distanțele cumulate pe traseu și proiecția unui punct pe traseu |
| `tracking.EtaEstimator` | viteza medie a fiecărui autobuz, din progresul lui pe traseu |
| `tracking.TrackerService` | la fiecare 2 s alege autobuzul, calculează distanța și ETA, trimite `STATE`, tratează `BOARDED` |
| `mqtt.DeviceProtocol` / `DeviceLink` | mesajele text și legătura MQTT; află ID-ul plăcii din primul ei `HELLO` |
| `ui.ConsoleMenu` | alegerea liniei, a sensului, a stației și a timpului de mers pe jos |

**Firele de execuție:** firul RabbitMQ scrie pozițiile în `VehicleRegistry` (`ConcurrentHashMap`). Toată starea urmăririi este modificată doar de firul `tracker` (un `ScheduledExecutorService`). Consola și MQTT îi trimit sarcini, deci nu e nevoie de blocări. Mesajele MQTT primite sunt tratate pe un fir separat, pentru că Paho nu permite publicarea din callback-ul lui.

### Cum se calculează distanța și ETA

Distanța se măsoară **de-a lungul traseului**, nu în linie dreaptă. În linie dreaptă, un autobuz care tocmai a trecut de stație ar părea „foarte aproape”.

1. La alegerea sensului, pentru fiecare punct din `shape` se calculează distanța cumulată de la capăt (haversine între puncte consecutive).
2. Stația și fiecare autobuz se proiectează pe cel mai apropiat segment al traseului. Rezultatul este poziția lor pe traseu, în metri de la capăt.
3. `distanța = poziția stației − poziția autobuzului`. Dacă e negativă (cu o toleranță de 40 m), autobuzul a trecut de stație și e ignorat.
4. Pentru un autobuz deja urmărit, proiecția se caută doar în jurul poziției lui anterioare (300 m înapoi, 3 km înainte). Așa traseele care trec de două ori pe aceeași stradă nu îl „mută” pe sensul greșit.
5. **ETA = distanța / viteza medie.** Viteza medie este progresul pe traseu în ultimele 5 minute, limitată la 8–45 km/h. Până există 45 s de istoric se folosește 18 km/h. Viteza raportată de vehicul nu e folosită, pentru că e instantanee (0 la fiecare semafor).

### Datele reale și imperfecțiunile lor

| Situație | Ce face aplicația |
|---|---|
| `trip_id` lipsă | vehiculul nu poate fi pus pe un sens, deci e ignorat |
| `route_id` necunoscut, câmpuri `null` | parsare tolerantă, mesajul se folosește doar dacă are `id` și poziție validă |
| poziții vechi | vechimea se calculează cu momentele serverului (`fetched_at − timestamp`), ca să nu depindă de ceasul calculatorului; peste 90 s nu se folosesc |
| vehicule retrase (nu sunt anunțate) | șterse după 3 minute fără mesaje |
| aceeași poziție de mai multe ori | păstrată doar dacă `timestamp` e mai nou |
| vehicul departe de traseu (ocolire, GPS greșit) | ignorat dacă e la peste 250 m de traseu |
| RabbitMQ sau MQTT cad | ambele se reconectează singure; placa trece pe „fără date” după 30 s fără `STATE` |
| cereri API eșuate | mesaj clar (401: cheie greșită, 404: linie necunoscută, 503: serverul abia a pornit) |

## Mesajele MQTT

Topicuri: `ssatr/gustinistor/devices/<DEVICE_ID>/<kind>`, aceeași convenție ca în tema 03. Mesajele sunt text, cu câmpurile separate prin `;`, ca să fie ușor de parsat pe placă (maximum 63 de caractere).

| Direcție | `kind` | Mesaj | Exemplu | Când |
|---|---|---|---|---|
| Java → placă | `commands` | `CONFIG;walk_s` | `CONFIG;240` | la pornirea urmăririi și la fiecare `HELLO` |
| Java → placă | `commands` | `STATE;ts_ms;vehicul;dist_m;eta_s` | `STATE;1764517800000;848;1350;310` | la schimbare și cel puțin o dată la 5 s |
| Java → placă | `commands` | `STATE;ts_ms;-;0;0` | `STATE;1764517800000;-;0;0` | niciun autobuz nu vine spre stație |
| Java → placă | `commands` | `STOP` | `STOP` | la oprirea urmăririi, a aplicației și ca răspuns la `BOARDED` |
| placă → Java | `events` | `HELLO;ts_ms` | `HELLO;1764517800000` | la pornire și la fiecare 30 s |
| placă → Java | `events` | `BOARDED;ts_ms` | `BOARDED;1764518105000` | la apăsarea pe BOOT |

- `HELLO` îi spune aplicației ID-ul plăcii, deci ID-ul nu trebuie copiat manual în configurație. Prima placă care se anunță rămâne placa aplicației până la repornirea ei. Dacă placa repornește, aplicația îi retrimite `CONFIG` și ultima stare.
- `STATE` se trimite cu QoS 0, pentru că următorul îl înlocuiește oricum. `CONFIG` și `STOP` se trimit cu QoS 1.
- După `BOARDED`, aplicația răspunde cu `STOP`: așa placa știe că mesajul a ajuns, iar LED-ul se stinge.

```mermaid
sequenceDiagram
    participant U as Utilizator
    participant J as Aplicația Java
    participant B as Broker MQTT
    participant P as Placa
    P->>B: HELLO;ts (events)
    B->>J: HELLO → placa detectată
    U->>J: linia M26, stația X, 4 min pe jos
    J->>B: CONFIG;240 (commands)
    B->>P: CONFIG;240
    loop la 2–5 s
        J->>B: STATE;ts;848;1350;310
        B->>P: STATE → LED (rar / 1 Hz / 4 Hz / aprins)
    end
    U->>P: apasă BOOT (ISR)
    P->>B: BOARDED;ts (events)
    B->>J: BOARDED → confirmare în consolă
    J->>B: STOP
    B->>P: STOP → LED stins
```

## Taskurile de pe placă

| Task | Tip | Prioritate | Perioadă | Rol |
|---|---|---|---|---|
| `button_task` | sporadic | 5 | – (interval minim 1 s) | primește apăsările de la ISR, respinge bounce-ul și apăsările dese, publică `BOARDED` |
| `led_task` | periodic | 4 | 50 ms | generează modelul de clipire al modului curent, cu `xTaskDelayUntil` |
| `logic_task` | periodic | 3 | 1 s | aplică mesajele primite, scade ETA local, detectează datele vechi, alege modul LED-ului, trimite `HELLO` la 30 s |
| clientul MQTT (ESP-IDF) | aperiodic | al bibliotecii | – | `command_received()` parsează mesajul și îl pune în coada `inbox`, fără blocare |

**Comunicarea dintre taskuri, numai prin cozi:**

- `ISR → button_task`: coadă de `TickType_t`. ISR-ul doar notează momentul apăsării.
- `MQTT / button_task → logic_task`: coada `inbox` de `InboundMsg`, cu lungime 8.
- `logic_task → led_task`: „mailbox” de lungime 1, cu `xQueueOverwrite` / `xQueuePeek`. LED-ul vede mereu ultimul mod.

Starea tracker-ului are un **singur proprietar**, `logic_task`. Celelalte activități îi trimit mesaje, deci nu e nevoie de mutex. `mqtt_publish()` poate fi apelată din orice task, pentru că clientul MQTT din ESP-IDF are protecție internă.

**De ce aceste priorități:** butonul face foarte puțin și trebuie să reacționeze imediat. LED-ul trebuie să clipească regulat chiar când rețeaua sau logica întârzie. Logica lucrează la secundă și poate aștepta câteva milisecunde.

## LED-ul și butonul

Placa are un singur LED (albastru, GPIO8), așa că informația e dată de **ritmul clipirii**:

| LED | Mod | Înseamnă | Când |
|---|---|---|---|
| stins | `OFF` | nu se urmărește nimic, sau ai confirmat urcarea | înainte de `CONFIG` și după `STOP` |
| un puls scurt la 2 s | `FAR` | autobuzul e departe, ai timp | ETA > mers pe jos + 4 min |
| clipire 1 Hz | `SOON` | pregătește-te | ETA ≤ mers pe jos + 4 min |
| clipire rapidă 4 Hz | `LEAVE` | **pleacă acum spre stație** | ETA ≤ mers pe jos + 1 min |
| aprins continuu | `AT_STOP` | autobuzul e în stație sau la cel mult 150 m | distanța pe traseu ≤ 150 m |
| dublu-puls la 2 s | `NO_DATA` | nu există date utile | niciun autobuz nu vine, sau fără `STATE` de 30 s |

Exemplu: cu 4 minute de mers pe jos, LED-ul trece pe 1 Hz când autobuzul e la 8 minute de stație, pe 4 Hz la 5 minute și se aprinde continuu când autobuzul ajunge în stație.

**Butonul BOOT** (GPIO9) înseamnă „**am urcat în autobuz**”. Este tratat printr-o rutină de întrerupere pe frontul descendent. Apăsările la mai puțin de 1 s de cea acceptată anterior sunt respinse, ceea ce filtrează și bounce-ul. Aplicația Java afișează confirmarea (linia, stația, ora și autobuzul urmărit), oprește urmărirea și răspunde cu `STOP`, care stinge LED-ul.

## Cum se rulează

### 1. Aplicația Java

Necesită Java 17+ și Maven (sau IntelliJ IDEA, care are Maven inclus).

```
cd tema-04-tracker-autobuz\solutie\aplicatie-java
copy config.example.properties config.properties
```

În `config.properties` completați valorile `COMPLETEAZA`: `api.key`, `rabbit.user` și `rabbit.password`, primite la laborator. Fișierul e ignorat de git.

Pornire din terminal:

```
mvn -q compile exec:java
```

sau din IntelliJ: **File → Open** pe folderul `aplicatie-java` (proiect Maven), apoi **Run** pe `ssatr.tracker.Main`. Fișierul `config.properties` este găsit și dacă IntelliJ rulează din alt folder de lucru.

În consolă:

1. Introduceți linia (de exemplu `M26`). Merge și o parte din nume. Dacă există mai multe linii cu același număr, alegeți din listă.
2. Alegeți sensul și stația (după număr sau după o parte din nume, fără diacritice), apoi minutele de mers pe jos.
3. Starea urmăririi se afișează la fiecare 15 s și la fiecare schimbare de autobuz.
4. Comenzi: `n` = alt traseu, `s` = oprește urmărirea, `i` = informații (RabbitMQ, placă), `q` = ieșire.

Pozițiile vehiculelor sosesc pe măsură ce se mișcă, deci imaginea completă a flotei se adună în aproximativ un minut după pornire.

### 2. Placa ESP32-C3

1. În `esp32_tracker/`, copiați `secrets.example.h` în `secrets.h` și completați rețeaua Wi-Fi (doar 2.4 GHz). Fișierul e ignorat de git.
2. Verificați că `STUDENT` din `config.h` este același cu `student` din `config.properties`.
3. Deschideți `esp32_tracker.ino` în Arduino IDE. Placa: **ESP32C3 Dev Module**, **USB CDC On Boot: Enabled**. Încărcați schița.
4. În Serial Monitor (115200 baud) apar `DEVICE_ID`, conectarea și mesajele primite. Aplicația Java afișează `placa detectată: esp32-...` la primul `HELLO`.

Nu sunt necesare biblioteci suplimentare: clientul MQTT este cel din ESP-IDF, inclus în core-ul Arduino ESP32.

### 3. Test fără placă

Cu MQTTX sau alt client MQTT pe `control.aut.utcluj.ro:11188`:

- abonare la `ssatr/gustinistor/devices/+/commands`, ca să vedeți ce trimite aplicația;
- publicare pe `ssatr/gustinistor/devices/esp32-test/events` a mesajului `HELLO;0` (aplicația „detectează” placa `esp32-test`), apoi `BOARDED;0` (aplicația afișează confirmarea și răspunde cu `STOP`). Reporniți apoi aplicația, ca să detecteze placa reală.

### 4. Verificare pe hartă

Pe <https://control.aut.utcluj.ro/publictransport/> se vede poziția reală a autobuzelor. Numărul de parc afișat în consolă (de exemplu `848`) trebuie să corespundă cu vehiculul de pe hartă, iar distanța trebuie să scadă pe măsură ce autobuzul se apropie de stație.

## Structura

```
solutie/
├── README.md
├── .gitignore                    config.properties, secrets.h, target/
├── aplicatie-java/
│   ├── pom.xml
│   ├── config.example.properties
│   └── src/
│       └── main/java/ssatr/tracker/
│           ├── Main.java
│           ├── api/        CtpApiClient, ApiException
│           ├── config/     AppConfig, ConfigException
│           ├── geo/        GeoUtils, RouteGeometry
│           ├── model/      GeoPoint, LineInfo, DirectionInfo, Direction, Stop,
│           │               VehiclePosition, TrackingTarget, TrackingSnapshot
│           ├── mqtt/       DeviceProtocol, DeviceLink
│           ├── rabbit/     VehicleFeed, VehicleMessageParser
│           ├── tracking/   VehicleRegistry, EtaEstimator, TrackerService
│           ├── ui/         ConsoleMenu
│           └── util/       Json
└── esp32_tracker/
    ├── esp32_tracker.ino
    ├── config.h
    ├── secrets.example.h
    ├── connection.h, connection.cpp      (din tema 03)
    ├── protocol.h, protocol.cpp
    ├── led_patterns.h, led_patterns.cpp
    └── tracker_tasks.h, tracker_tasks.cpp
```
