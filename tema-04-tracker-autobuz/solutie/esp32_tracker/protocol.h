// Mesajele text schimbate cu aplicatia Java (descrierea completa in README.md).

#pragma once

#include <stddef.h>
#include <stdint.h>

const size_t VEHICLE_LABEL_LEN = 16;
const size_t PROTOCOL_MAX_LEN = 64;   // ca COMMAND_MAX_LEN din connection.h

enum InboundType : uint8_t {
    IN_CONFIG,
    IN_STATE,
    IN_STOP,
};

struct InboundMsg {
    InboundType type;
    uint32_t rx_ms;                    // millis() la primire: ETA se numara de aici
    uint32_t walk_s;
    bool has_vehicle;
    char vehicle[VEHICLE_LABEL_LEN];
    uint32_t dist_m;
    uint32_t eta_s;
    int64_t ts_ms;
};

// false pentru mesaje necunoscute sau gresite; *error primeste motivul
bool protocol_parse(const char* text, uint32_t rx_ms, InboundMsg* out, const char** error);

// "KIND;ts_ms", de exemplu "HELLO;1764517800000"; -1 daca nu incape
int protocol_format_event(char* buf, size_t size, const char* kind, int64_t ts_ms);

const char* inbound_type_name(InboundType type);
