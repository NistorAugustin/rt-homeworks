#include "led_patterns.h"

#include <stddef.h>

// duratele pasilor in ms, alternand aprins/stins, incepand cu aprins
struct Pattern {
    const uint16_t* steps;
    uint8_t count;
};

static const uint16_t STEPS_FAR[] = {100, 1900};
static const uint16_t STEPS_SOON[] = {500, 500};
static const uint16_t STEPS_LEAVE[] = {125, 125};
static const uint16_t STEPS_NO_DATA[] = {100, 150, 100, 1650};

static bool pattern_on(const Pattern& p, uint32_t elapsed_ms) {
    uint32_t total = 0;
    for (uint8_t i = 0; i < p.count; i++) total += p.steps[i];
    if (total == 0) return false;
    uint32_t t = elapsed_ms % total;
    for (uint8_t i = 0; i < p.count; i++) {
        if (t < p.steps[i]) return (i % 2) == 0;
        t -= p.steps[i];
    }
    return false;
}

bool led_pattern_on(LedMode mode, uint32_t elapsed_ms) {
    switch (mode) {
        case LED_OFF: return false;
        case LED_AT_STOP: return true;
        case LED_FAR: return pattern_on({STEPS_FAR, 2}, elapsed_ms);
        case LED_SOON: return pattern_on({STEPS_SOON, 2}, elapsed_ms);
        case LED_LEAVE: return pattern_on({STEPS_LEAVE, 2}, elapsed_ms);
        case LED_NO_DATA: return pattern_on({STEPS_NO_DATA, 4}, elapsed_ms);
    }
    return false;
}

LedMode led_choose_mode(const LedInputs* in, uint32_t* eta_now_s) {
    if (eta_now_s != NULL) *eta_now_s = 0;
    if (in == NULL) return LED_OFF;

    if (!in->tracking) return LED_OFF;
    if (!in->have_state || in->state_age_ms > STATE_TIMEOUT_MS) return LED_NO_DATA;
    if (!in->has_vehicle) return LED_NO_DATA;

    uint32_t elapsed_s = in->state_age_ms / 1000;
    uint32_t eta = in->eta_s > elapsed_s ? in->eta_s - elapsed_s : 0;
    if (eta_now_s != NULL) *eta_now_s = eta;

    if (in->dist_m <= AT_STOP_DIST_M) return LED_AT_STOP;
    if (eta <= in->walk_s + LEAVE_MARGIN_S) return LED_LEAVE;
    if (eta <= in->walk_s + READY_MARGIN_S) return LED_SOON;
    return LED_FAR;
}

const char* led_mode_name(LedMode mode) {
    switch (mode) {
        case LED_OFF: return "OFF (stins)";
        case LED_FAR: return "FAR (puls rar: ai timp)";
        case LED_SOON: return "SOON (1 Hz: pregateste-te)";
        case LED_LEAVE: return "LEAVE (4 Hz: pleaca acum)";
        case LED_AT_STOP: return "AT_STOP (aprins: autobuzul e in statie)";
        case LED_NO_DATA: return "NO_DATA (dublu-puls: fara date)";
    }
    return "?";
}
