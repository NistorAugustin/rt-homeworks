// Modurile LED-ului si regula de alegere a modului.

#pragma once

#include <stdint.h>

enum LedMode : uint8_t {
    LED_OFF,      // stins: nu se urmareste nimic
    LED_FAR,      // puls scurt la 2 s: ai timp
    LED_SOON,     // 1 Hz: pregateste-te
    LED_LEAVE,    // 4 Hz: pleaca acum
    LED_AT_STOP,  // aprins: autobuzul e in statie
    LED_NO_DATA,  // dublu-puls: fara date
};

const uint32_t LEAVE_MARGIN_S = 60;     // LEAVE: ETA <= mers pe jos + 1 min
const uint32_t READY_MARGIN_S = 240;    // SOON:  ETA <= mers pe jos + 4 min
const uint32_t AT_STOP_DIST_M = 150;
const uint32_t STATE_TIMEOUT_MS = 30000; // fara STATE de 30 s: date vechi

struct LedInputs {
    bool tracking;
    bool have_state;
    uint32_t state_age_ms;
    bool has_vehicle;
    uint32_t dist_m;
    uint32_t eta_s;
    uint32_t walk_s;
};

// *eta_now_s primeste ETA scazut cu timpul trecut de la primirea STATE
LedMode led_choose_mode(const LedInputs* in, uint32_t* eta_now_s);

bool led_pattern_on(LedMode mode, uint32_t elapsed_ms);

const char* led_mode_name(LedMode mode);
