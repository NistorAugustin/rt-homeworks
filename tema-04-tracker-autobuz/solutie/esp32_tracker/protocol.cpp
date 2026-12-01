#include "protocol.h"

#include <ctype.h>
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static bool parse_u32(const char* s, uint32_t* out) {
    if (s == NULL || *s == '\0') return false;
    for (const char* p = s; *p; p++) {
        if (!isdigit((unsigned char)*p)) return false;
    }
    errno = 0;
    char* end = NULL;
    unsigned long long v = strtoull(s, &end, 10);
    if (errno != 0 || end == s || *end != '\0' || v > 0xFFFFFFFFULL) return false;
    *out = (uint32_t)v;
    return true;
}

static bool parse_i64(const char* s, int64_t* out) {
    if (s == NULL || *s == '\0') return false;
    for (const char* p = s; *p; p++) {
        if (!isdigit((unsigned char)*p)) return false;
    }
    errno = 0;
    char* end = NULL;
    long long v = strtoll(s, &end, 10);
    if (errno != 0 || end == s || *end != '\0' || v < 0) return false;
    *out = (int64_t)v;
    return true;
}

// "-" inseamna "niciun vehicul"
static bool copy_vehicle(const char* s, InboundMsg* out) {
    if (s == NULL || *s == '\0' || strcmp(s, "-") == 0) {
        out->has_vehicle = false;
        out->vehicle[0] = '\0';
        return true;
    }
    if (strlen(s) >= VEHICLE_LABEL_LEN) return false;
    strcpy(out->vehicle, s);
    out->has_vehicle = true;
    return true;
}

bool protocol_parse(const char* text, uint32_t rx_ms, InboundMsg* out, const char** error) {
    const char* dummy;
    if (error == NULL) error = &dummy;
    *error = "";
    if (text == NULL || out == NULL) {
        *error = "mesaj gol";
        return false;
    }

    // fara spatii/Enter la final
    char buf[PROTOCOL_MAX_LEN];
    size_t n = strlen(text);
    if (n >= sizeof(buf)) {
        *error = "mesaj prea lung";
        return false;
    }
    memcpy(buf, text, n + 1);
    while (n > 0 && isspace((unsigned char)buf[n - 1])) buf[--n] = '\0';
    if (n == 0) {
        *error = "mesaj gol";
        return false;
    }

    // impartire manuala dupa ';' (strtok ar sari peste campurile goale)
    const size_t MAX_FIELDS = 6;
    char* fields[MAX_FIELDS];
    size_t count = 0;
    char* start = buf;
    for (char* p = buf;; p++) {
        if (*p == ';' || *p == '\0') {
            bool last = (*p == '\0');
            *p = '\0';
            if (count == MAX_FIELDS) {
                *error = "prea multe campuri";
                return false;
            }
            fields[count++] = start;
            if (last) break;
            start = p + 1;
        }
    }

    memset(out, 0, sizeof(*out));
    out->rx_ms = rx_ms;
    const char* kind = fields[0];

    if (strcmp(kind, "CONFIG") == 0) {
        if (count != 2 || !parse_u32(fields[1], &out->walk_s) || out->walk_s > 3600) {
            *error = "CONFIG asteapta CONFIG;walk_s (0..3600)";
            return false;
        }
        out->type = IN_CONFIG;
        return true;
    }
    if (strcmp(kind, "STATE") == 0) {
        if (count != 5 || !parse_i64(fields[1], &out->ts_ms) || !copy_vehicle(fields[2], out)
            || !parse_u32(fields[3], &out->dist_m) || !parse_u32(fields[4], &out->eta_s)) {
            *error = "STATE asteapta STATE;ts_ms;vehicul;dist_m;eta_s";
            return false;
        }
        out->type = IN_STATE;
        return true;
    }
    if (strcmp(kind, "STOP") == 0) {
        if (count != 1) {
            *error = "STOP nu are campuri";
            return false;
        }
        out->type = IN_STOP;
        return true;
    }
    *error = "comanda necunoscuta";
    return false;
}

int protocol_format_event(char* buf, size_t size, const char* kind, int64_t ts_ms) {
    if (buf == NULL || size == 0 || kind == NULL) return -1;
    int n = snprintf(buf, size, "%s;%lld", kind, (long long)(ts_ms < 0 ? 0 : ts_ms));
    if (n < 0 || (size_t)n >= size) return -1;
    return n;
}

const char* inbound_type_name(InboundType type) {
    switch (type) {
        case IN_CONFIG: return "CONFIG";
        case IN_STATE: return "STATE";
        case IN_STOP: return "STOP";
    }
    return "?";
}
