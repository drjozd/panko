#ifndef PK_BOARD_H
#define PK_BOARD_H
#include <stdint.h>
#include <stdbool.h>

/* Battery in mV (ADC channel 2 on P0_6, read exactly as stock does) and the share of a full charge left; top_mv is
 * the voltage a full charge rests at (0: PK_BATTERY_TOP_MV). */
#define PK_BATTERY_TOP_MV 4180u
uint16_t pk_battery_mv(void);
uint8_t pk_battery_percent(uint16_t mv, uint16_t top_mv);
/* P0_7: the charger's status line, low while charging. Input only: never driven. */
bool pk_charging(void);

typedef struct {
    uint8_t accel_id;        /* SC7A20 WHO_AM_I (0x0f), expect 0x11; 0 = no answer */
    uint8_t optical_id;      /* optical sensor reg 0x00, expect 0x27; 0 = no answer */
    uint8_t jedec[3];        /* flash 9F */
    uint8_t flash_status;    /* flash 05 */
} pk_probe_t;
void pk_probe(pk_probe_t *p);
/* The chip's die temperature as V120 reported it: degrees C = 25 + (raw - cal) / 147.2. */
void pk_chip_temp(uint16_t *cal, uint16_t *raw);

#endif
