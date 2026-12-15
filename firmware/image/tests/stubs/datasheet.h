#ifndef DATASHEET_H
#define DATASHEET_H
#include <stdint.h>
extern int test_wdg_kicks;
#define WATCHDOG_REG 0x50003100
#define SetWord16(reg, v) do { if ((reg) == WATCHDOG_REG && (v) == 200) test_wdg_kicks++; } while (0)
#endif
