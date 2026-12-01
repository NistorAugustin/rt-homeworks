// Taskurile FreeRTOS si intreruperea butonului BOOT (diagrama in README.md).

#pragma once

// inainte de mqtt_start(): o comanda poate sosi imediat dupa conectare
void tracker_init(void);

void tracker_start(void);

void tracker_on_command(const char* text);
