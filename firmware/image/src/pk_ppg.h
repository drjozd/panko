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
/* Starts a heart-rate reading (steps 1 and the start of 2). wear_mode: the part the light-based wear check (below)
 * takes in it.
 *   PK_WEAR_JUDGE:  "no finger" ends the reading and puts the light out (1.215). For a reading the wearer asks for.
 *   PK_WEAR_SKIP:   no probes; the reading starts as stock's (1.218's timed readings).
 *   PK_WEAR_ADVISE: the probes run and their verdict is kept (pk_ppg_wear_said), but the reading goes on whatever
 *                   they say (1.219). For the ring's own timed readings and rest windows: pk_app.c only tallies
 *                   the verdict against whether a pulse was found.
 * Why: up to 1.217 one failed probe ended any reading. On the tester's worn ring that was 326 readings in the 18
 * hours after 1.217 went on, and 76 minutes with a still hand on the morning of 24 Dec logged no heart rate, though
 * readings asked for in full sun minutes later found a pulse. Which probe turned them down wasn't recorded. */
#define PK_WEAR_JUDGE 0
#define PK_WEAR_SKIP 1
#define PK_WEAR_ADVISE 2
bool pk_ppg_start(uint8_t wear_mode);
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

/*
 * Light-based wear check (1.215), the way cheap bands do it. First an infrared probe (blood oxygen's mode, the
 * infrared LED alone at 16, about 0.5 s; invisible): too little infrared back = no finger (PK_OFF_IR). Then the
 * heart-rate start as stock, whose calibration probe (LED 64, on-time 5, offsets 0)
 * measures two things before any long LED pulse:
 *   reflect = green - dark: how much of the LED's own light comes back. A finger sends back a lot (25 Nov: about
 *             44000, response 680 x 64); air almost nothing.
 *   dark:     the LED-off phase. About 260000-263000 under a finger; room light reaching the sensor lifts it.
 * The probe is read four times (about 0.4 s) and judged on the least light back and the most dark light: a
 * flickering room light can throw one result far off (desk run, 15 Dec: 28k once).
 * reflect below reflect_min means no finger: the sensor is stopped (the green light goes out) and
 * pk_ppg_off_reason() says why. While measuring it keeps checking: the level watch (three results outside
 * 100000..400000, which taking the ring off sets off) runs the whole wear probe again, infrared first, instead of
 * only searching the offset. So a ring pulled off mid-reading goes dark within about a second.
 * Bright light (1.217): up to 1.216 a dark result above dark_max meant "room light on the sensor, no finger"
 * (PK_OFF_AMBIENT), at the probes and on every pass of a reading. The ring's band is clear where it meets the hand,
 * and daylight comes through it onto the sensor of a worn ring: from 16 Dec, with 1.215 and 1.216 on the tester's
 * ring, whole days outdoors logged no reading at all (22 Dec: none from 09:23 to 17:01, 23,718 steps), while the
 * nights stayed whole. Now a probe whose dark result is above dark_max gives no verdict either way: the reading
 * starts as stock's would, and whether the ring is worn is left to the chip's temperature and to movement
 * (pk_app.c's wear_check, which every timed reading and rest window asks first). Nothing is checked per pass.
 * Blood oxygen keeps stock's own finger test (reason 3).
 * Thresholds: 0 = the built-in default. enabled 0 turns the light check off (stock's behaviour).
 * Defaults from the test ring, 15 Dec 2026 (1.214, b7 probe, 3 runs each):
 *   on a finger, still: reflect 29559-30623, dark 259874-259916
 *   on the desk sensor-up: 5777; in a closed drawer: about 13700; clothing on the sensor: below 0
 *   under a phone torch: reflect about 5300, dark 270206-270795 (about 10500 above a finger)
 * 1.215 on the same ring (four-result probe): finger 46000-50000, a closed box 17387. reflect_min 25000.
 * dark_max: 268000 (8000 above the finger indoors) up to 1.216; 320000 from 1.217, so the torch on the desk
 * (about 270500) is still judged by the light it sends back. Provisional: no probe has been read in daylight yet.
 */
#define PK_OFF_NONE 0
#define PK_OFF_DIM 1        /* too little of the LED's light came back */
#define PK_OFF_AMBIENT 2    /* room light reached the sensor (1.215 and 1.216 only; never given from 1.217) */
#define PK_OFF_OX 3         /* blood oxygen: stock's infrared test */
#define PK_OFF_IR 4         /* too little infrared came back (the wear probe before a heart-rate reading) */
#define PK_WEAR_REFLECT_MIN 25000u
#define PK_WEAR_DARK_MAX 320000u
#define PK_WEAR_IR_MIN 22000u     /* 15 Dec, 1.215: finger 43000-48000, closed box 12088, torch 1444, desk 1228 */
void pk_ppg_wear_config(bool enabled, uint32_t reflect_min, uint32_t dark_max, uint32_t ir_min);
void pk_ppg_wear_get(bool *enabled, uint32_t *reflect_min, uint32_t *dark_max, uint32_t *ir_min);
/* Thresholds are kept in steps of 8 (rounded up). The last heart-rate reading's wear probe: least infrared back, least green back (0 if it never got that far), most
 * dark light seen. */
typedef struct { uint32_t ir_reflect; uint32_t green_reflect; uint32_t dark; } pk_ppg_wear_probe_t;
const pk_ppg_wear_probe_t *pk_ppg_wear_probe(void);
/* Why the sensor stopped itself in the reading that just ended (PK_OFF_*); cleared by each start. */
uint8_t pk_ppg_off_reason(void);
/* PK_WEAR_ADVISE: what the probes made of the reading that runs or just ended (PK_OFF_NONE: a finger, or too bright
 * to say); cleared by each start. */
uint8_t pk_ppg_wear_said(void);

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
