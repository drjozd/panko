/*
 * The optical (heart-rate) sensor at I2C 0x44 (ID 0x27 in register 0x00). No datasheet: this is stock V114/V125's
 * driver, ported from its code and checked against it in the emulator (tests/emu: same sensor model, same registers
 * at the end) and against the test ring (25 Nov: stock settled on LED 25, offset 4 on the finger).
 *
 * A reading (stock 0x07fc50c0 / 0x07fc5378):
 *   1. reset, ID, trim, the default register set and the heart-rate mode (pk_ppg_table.h);
 *   2. calibration mode (100 samples a second, results in registers 0x02-0x0d: 0x08 = green, 0x0b = dark):
 *      a probe at LED 64 / on-time 5 gives the finger's response; LED current = 50000 / response, at most 25;
 *      then the green offset DAC (0x2e) is stepped until the green result lies in 150000..350000;
 *   3. measuring mode: 25 frames a second through the FIFO (register 0x40 = words waiting, 0x41 = 3-byte words:
 *      21-bit two's complement, channel in bits 5-6 of the last byte; channel 1 is the green pulse signal).
 *      If the green result leaves 100000..400000 three times in a row, the offset is searched again.
 * Stop: LED currents and channels off, then the chip's power-down bit (2a 00, 2b 00, 16 00, 01 01).
 */
#ifndef PK_PPG_H
#define PK_PPG_H

#include <stdbool.h>
#include <stdint.h>

/* At start-up: checks the ID and leaves the sensor powered down. */
bool pk_ppg_init_off(void);
/* Starts a heart-rate reading (steps 1 and the start of 2). */
bool pk_ppg_start(void);
/* Returns whether the sensor acknowledged the power-down. */
bool pk_ppg_stop(void);
bool pk_ppg_running(void);
/* The charger's lights, as stock shows them (requests 0x400 and 0x800): the sensor's LEDs lit, nothing measured.
 * pk_ppg_stop() puts the light out. */
#define PK_LIGHT_CHARGING 1
#define PK_LIGHT_FULL 2
bool pk_ppg_light(uint8_t kind);
/*
 * Blood oxygen (stock's request 2): the red and the infrared LED, all four phases through the FIFO.
 *   Calibration: a probe (red 4, infrared 16, on-time 5) gives the finger's response to each; LED current =
 *   260000 / response (at most 37 and 150); then the two offsets are stepped until both results lie in
 *   150000..350000. Measuring: 25 frames a second; a result outside 100000..400000 in three passes running starts the
 *   offset search again; an infrared result hardly above the dark one means no finger, and the sensor is stopped
 *   (pk_ppg_running() turns false).
 * pk_ppg_read_ox(): call every tick; returns up to `max` frames (red, infrared: the FIFO's words).
 * pk_ppg_ox_offsets(): the offsets in use (they are part of each channel's level).
 */
bool pk_ppg_start_ox(void);
uint8_t pk_ppg_read_ox(int32_t *red, int32_t *ir, uint8_t max);
void pk_ppg_ox_offsets(uint8_t *red, uint8_t *ir);
/* Call every tick while running (stock: every 40 ms; 100 ms is fine): runs the calibration, watches the level, and
 * returns up to `max` frames (channel 0, channel 1) once measuring. */
uint8_t pk_ppg_read(int32_t *ch0, int32_t *ch1, uint8_t max);

typedef struct {
    uint16_t words;          /* FIFO words read since the last start */
    uint8_t tags;            /* channel numbers seen (bit per channel) */
    uint8_t last_count;      /* register 0x40 at the last read */
    uint8_t max_count;
    uint8_t state;           /* 0 off, 1-3 calibrating, 4 measuring, 5 a charger light; blood oxygen: 6-9, 10 */
    uint8_t led;             /* LED current chosen (register 0x28; blood oxygen: red, 0x27) */
    uint8_t idac;            /* green offset chosen (register 0x2e; blood oxygen: red, 0x2d) */
    uint8_t recals;          /* offset searches after the first */
    uint32_t green;          /* last green result (register 0x08; blood oxygen: the infrared one) */
    uint8_t led_ir;          /* blood oxygen: the infrared LED current (0x29) and offset (0x2f) */
    uint8_t idac_ir;
    /* heart rate: the calibration probe (LED 64, on-time 5, offsets 0) of the last reading. green - dark is how much
     * of the light comes back: from a finger, or from whatever the ring lies on (1.211 collects both for a wear
     * check; 25 Nov on a finger: green about 160000, dark 260877 at stock's settings) */
    uint32_t probe_green;
    uint32_t probe_dark;
} pk_ppg_stats_t;
const pk_ppg_stats_t *pk_ppg_stats(void);

#endif
