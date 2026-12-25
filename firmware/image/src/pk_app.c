/*
 * Panko ring firmware 1.201 (phase 1 + the stock protocol Panko uses). See ../README.md and ../../docs/protocol.md.
 *
 * Speaks the stock V114 protocol the Panko app already uses (core/src/main/kotlin/panko/core/Commands.kt, Decoder.kt):
 *   01 time, 02 profile, 03 live step totals (pushed), 0b battery (asked and pushed), 0c device info, 10 step history,
 *   14/15 live heart rate (14 packets, 27 when done), 16 heart-rate history, 19 automatic heart rate, 20 features,
 *   23 SpO2 (not measured: answered 28 at once), 3a keep-alive, 50 accelerometer stream (bit 0) and raw pulse frames
 *   (bit 1, A1 packets as V124), a0 stream rate.
 * Plus Panko's own: b0 hello, b1 minute log, b2 hardware probe, b4 log summary, b9 'FAC' back to the factory firmware.
 * 1.202 adds: 11 sleep codes in the step history (core/pk_sleep.c), 06 02 knocks in gesture mode (07 01), a0 10 chip
 * temperature (V120's a0 11 reply). 1.205: the optical sensor driven as stock drives it. 1.206: the charger's lights
 * and the a0 30/31 flash, stock's battery level on the charger, a consistency gate on the heart rate.
 * 1.207: sleep codes fitted to the first night's log (stock's 40 / 99, deep by the block).
 * 1.214: ring spells (docs/flick-1.214.md): armed by the phone (ba 01), the accelerometer runs at 100 a second and
 * core/pk_flick finds flicks, snaps and shakes (06 03); steps, sleep motion, knocks and the stream still see 50 a
 * second. a0 32 flashes the green light. Dormant unless armed.
 * 1.216: a live reading with no finger waits for it (bc 03 / bc 04), cutoffs from the 1.215 tests.
 * 1.217: bright light on the sensor no longer means "no finger" (pk_ppg.h): daylight through the ring's clear band
 * had stopped every reading outdoors.
 * 1.218: the light check judges only readings the wearer asks for; timed readings and rest windows run without it
 * (it was still ending a worn ring's readings by the hundred).
 * 1.221: heartbeat proof (core/pk_hr.h): no heart rate from a signal too small to be blood, whoever asked for the
 * reading. A ring on a desk no longer makes up a pulse from its ripple.
 * 1.220: the chip-temperature wear check only counts on a ring that has lain still for WEAR_GATE_MIN minutes: a
 * cool hand out walking is no longer taken for a ring on a table.
 * 1.219: the light check has no say over any heart-rate reading. The ring's own timed readings and rest windows
 * always run (unless the chip is cold, as since 1.211), and a reading the wearer asks for is never refused, stopped
 * or put on hold (it ends HR_LIVE_HOLD_MS after the last 14, pulse or not). The probes still run first, for the LED
 * level and so that bc 05 can tally how the ring's own readings ended against what the probes said. No steps are
 * counted on the charger.
 * 1.215: light-based wear check (pk_ppg.h): an infrared probe and each reading's calibration probe see whether a finger sends the LEDs'
 * light back and whether room light reaches the sensor. No finger: the green light goes out within a second, the
 * reading ends with 27 01/02/04 (28 03 for blood oxygen), and the ring counts as off until it moves. bc reads/tunes it.
 */
#include "rwip_config.h"
#include <string.h>
#include "gattc_task.h"
#include "gapc_task.h"
#include "app_api.h"
#include "app_task.h"
#include "app_easy_timer.h"
#include "arch.h"
#include "custs1_task.h"
#include "prf_utils.h"
#include "lld_evt.h"
#include "user_custs1_def.h"
#include "ring_motion.h"
#include "pk_app.h"
#include "pk_board.h"
#include "pk_flash.h"
#include "pk_hist.h"
#include "pk_hr.h"
#include "pk_hrq.h"
#include "pk_log.h"
#include "pk_ppg.h"
#include "pk_spo2.h"
#include "pk_hrv.h"
#include "pk_block.h"
#include "pk_flick.h"
#include "pk_steps.h"
#include "pk_trial.h"
#if BLE_SUOTA_RECEIVER
#include "app_suotar.h"
#include "pk_suota.h"
#endif

#define FW_VERSION 222             /* reported in 0c (stock reports 114, our patches 116-125) */
#define FW_BUILD 14                 /* reported in b0 */
#define PROTO 1
#define TICK_FAST 10               /* app timer, 10 ms units: 100 ms while streaming, measuring or sending history */
#define TICK_SLOW 50               /* 500 ms otherwise: the accelerometer FIFO holds 640 ms at 50 a second */
#define TICK_KNOCK 20              /* 200 ms while knocks are wanted (07 01 and connected): a knock shouldn't wait */
#define PKT 20
#define CID 0x0001                 /* what stock reports on the test ring (00010058) */
#define DID 0x0058

#define CAP_LOG 0x01
#define CAP_HR 0x02
#define CAP_STEPS 0x04
#define CAP_PROBE 0x10
#define CAP_FLICK 0x20             /* 1.214: ba / 06 03 / bb / a0 32 (ring spells) */

#define HR_NONE 0
#define HR_LIVE 1
#define HR_AUTO 2
#define HR_REST 3                  /* a rest window (below) */
#define HR_LIVE_HOLD_MS 25000u     /* a live reading runs this long after the last 14 (stock: 22 s) */
#define HR_AUTO_MAX_MS 40000u
#define HR_AUTO_MIN_MS 20000u
#define HR_REPORT_MS 1500u
#define HOLD_LOOK_TICKS 10         /* 1.215: a live reading on hold looks for the finger every 10 ticks (1 s) */
/*
 * Rest windows. While the hand lies still the ring measures by itself: every ten minutes a two-minute heart-rate
 * window (variability, breathing rate, irregular beats), and once the hand has been still for twenty minutes a short
 * blood-oxygen check after it. Each window leaves one record in the rest-block log (core/pk_block.h), a steady pulse
 * or not: that is also the evidence of whether the ring is on a finger. While windows run, the automatic readings
 * the phone asked for (19) are not taken: the window gives those minutes their heart rate. A ring lying about
 * (three windows without a pulse) is measured every half hour only, until it moves.
 */
#define REST_EVERY_MIN 10u
#define REST_EVERY_OFF_MIN 30u     /* ... after three windows in a row without a steady pulse (a ring lying about), */
#define REST_FAILS 3               /* until the ring moves again */
#define REST_WINDOW_MS 120000u
#define REST_STILL_MIN 5           /* still minutes before the first window */
#define REST_OX_STILL_MIN 20       /* ... before a window gets an oxygen check */
#define REST_OX_MS 45000u          /* the check ends at OX_ENOUGH windows or after this */
#define STILL_MOTION 5             /* a minute's movement count (as logged) up to this, and no steps, is still */
#define REST_WINDOWS 1             /* rest_cfg bits: windows on, */
#define REST_OXYGEN 2              /* oxygen checks on, */
#define REST_INSTEAD 4             /* no automatic readings while windows run */
#define OX_MAX_MS 45000u           /* a blood-oxygen reading lasts this long at most (stock: always 45 s) */
/*
 * Wear (1.211). Off the finger the pulse detector can lock onto noise: 26 Nov - 11 Dec 1.209 logged 67 "steady"
 * windows at 137-160 bpm on a table, every one with the chip under 30 °C; worn, the chip reads 31-39 °C. So before a
 * timed reading or a rest window, and every few minutes of lying still, the chip's temperature is
 * read (no LED, a few ms of ADC). Under 30 °C the ring counts as off: no timed readings and no rest windows until it
 * moves, and the minutes are logged as tried without a pulse, so the wear rule (core/pk_hist.c) turns them "off" at
 * once. A reading someone asks for (14, 23 02) always runs. The optical probe of each reading is kept (b7) to fit
 * a light-based check later.
 */
#define WEAR_WARM_RAW 736          /* chip ADC above its 25 °C word for 30 °C: 5 x 147.2 (core Decoder.ChipTemperature) */
/* 1.220: the chip's temperature only counts once the ring has lain still this many minutes. A worn hand out walking
 * often reads under 30 °C (88 of 1021 temperature polls with 100+ steps in the five minutes before, 27 Nov - 16 Dec;
 * 25 Dec: an hour's walk at 30-31 °C logged 2 readings), while asleep a worn ring is warm (5 of 1408 polls under
 * 30 °C) but lies still for hours, so stillness alone cannot tell. Still and cold together is off the finger. */
#define WEAR_GATE_MIN 10
#define OX_ENOUGH 6                /* ... and ends once this many four-second windows counted */
#define KNOCK_JUMP 251             /* stock's threshold (0x07fc1e10) on the magnitude of its samples: about 1000 a g,
                                      the units of the 50 frames (raw >> 2). So a jump of a quarter g. Builds up to
                                      1.206 compared it with raw >> 4 (250 a g): a knock needed 1 g and never fired. */
#define KNOCK_LOCKOUT 13           /* samples: 260 ms (V122 uses 250 ms) */
#define MOTION_DEADBAND 2          /* 1/256 g of sample-to-sample change that is sensor noise */
/*
 * Ring spells (1.214, docs/flick-1.214.md). Nothing here runs until the phone arms it with ba 01 01, and it disarms
 * on disconnect and SPELL_IDLE_MS after the last ba command. On the charger it stays armed (spell_on kept) but pauses
 * at 50 a second, and reads 100 again once lifted. Armed, the accelerometer reads 100 times a second for core/pk_flick;
 * every two readings are averaged into one for what has always seen 50 a second (steps, the minute's movement, the 50
 * stream), so those don't change. The knock detector takes the reading of each two whose magnitude moved further
 * instead (the mean halves a jolt that rings back: tests/test_flick.c, test_knock_rate_armed). A knock while armed is
 * held KNOCK_HOLD_MS: if it turns out to be a flick's jolt it is dropped and the flick (06 03) goes instead; with the
 * tick at up to 200 ms that delays a knock by up to ~320 ms while armed.
 */
#define SPELL_IDLE_MS (10u * 60000u)
#define KNOCK_HOLD_MS 120u
#define KNOCK_CLAIM_BACK_MS 300u    /* a move this long before the knock still claims it (the app's MOVE_KNOCK_MS) */
#define REC_N 80                   /* recorder: readings kept (0.8 s at 100 a second), int8 at 1/16 g, in `meas` */
#define REC_REJECT 5               /* a burst's prim for a group the detector turned down; 0 = asked for (ba 03 02) */

static timer_hnd timer __SECTION_ZERO("retention_mem_area0");
static uint8_t connected __SECTION_ZERO("retention_mem_area0");
static uint8_t notify_on __SECTION_ZERO("retention_mem_area0");
static uint8_t in_flight __SECTION_ZERO("retention_mem_area0");
static uint8_t stream __SECTION_ZERO("retention_mem_area0");       /* 50 flag: bit 0 accelerometer, bit 1 raw pulse */
static uint8_t rate __SECTION_ZERO("retention_mem_area0");         /* a0: 0 = 1 Hz, 1 = 20 Hz, 2 = 50 Hz */
static uint8_t accel_ok __SECTION_ZERO("retention_mem_area0");
static uint8_t ppg_ok __SECTION_ZERO("retention_mem_area0");
static uint8_t charging __SECTION_ZERO("retention_mem_area0");
static uint8_t battery __SECTION_ZERO("retention_mem_area0");
static uint16_t battery_mv __SECTION_ZERO("retention_mem_area0");
static uint8_t sent_battery __SECTION_ZERO("retention_mem_area0");
static uint8_t sent_charging __SECTION_ZERO("retention_mem_area0");
/* time: the BLE core's 625 us counter (27 bits, kept across sleep), accumulated into milliseconds since start-up */
static uint32_t ble_last __SECTION_ZERO("retention_mem_area0");
static uint32_t ble_frac __SECTION_ZERO("retention_mem_area0");    /* 625 us units not yet in uptime_ms, x 8 */
static uint32_t uptime_ms __SECTION_ZERO("retention_mem_area0");   /* wraps after 49 days: for intervals only */
static uint32_t uptime_s __SECTION_ZERO("retention_mem_area0");    /* for the clock */
static uint16_t sec_ms __SECTION_ZERO("retention_mem_area0");
static uint8_t clock_started __SECTION_ZERO("retention_mem_area0");
static uint32_t last_battery_ms __SECTION_ZERO("retention_mem_area0");
static uint32_t utc_at_boot __SECTION_ZERO("retention_mem_area0"); /* 0 = clock not set */
static int16_t tz_min __SECTION_ZERO("retention_mem_area0");       /* local offset from the last time sync */
static uint8_t height_cm __SECTION_ZERO("retention_mem_area0");
static uint8_t weight_kg __SECTION_ZERO("retention_mem_area0");
/* minute log */
static uint32_t motion_acc __SECTION_ZERO("retention_mem_area0");
static uint8_t log_ok __SECTION_ZERO("retention_mem_area0");
static uint32_t cur_minute __SECTION_ZERO("retention_mem_area0");  /* UTC minute being accumulated (0 = none) */
static uint8_t minute_steps __SECTION_ZERO("retention_mem_area0");
static uint8_t minute_hr __SECTION_ZERO("retention_mem_area0");
static uint8_t minute_hr_ticks __SECTION_ZERO("retention_mem_area0");  /* ticks of this minute with a heart-rate reading running */
static uint8_t still_min __SECTION_ZERO("retention_mem_area0");    /* minutes in a row lying still (stops at 255) */
/* wear */
static uint8_t off_finger __SECTION_ZERO("retention_mem_area0");   /* the last check found the chip cold; cleared on movement */
static uint16_t wear_cal __SECTION_ZERO("retention_mem_area0");    /* the last check's chip reading (a0 11 format) */
static uint16_t wear_raw __SECTION_ZERO("retention_mem_area0");
static uint16_t wear_offs __SECTION_ZERO("retention_mem_area0");   /* checks that found it off, since start-up */
/* Flat and still = off (1.222). On a finger the hole never stands upright for long: only a ring laid on a table
 * does that. The hole runs along x. Flat = x within 12 degrees of straight up or down (tan^2 12 = 1/22); two still
 * minutes in a row that end flat and the ring counts as off, whatever its temperature, until it moves. */
#define FLAT_OFF_MIN 2
static uint8_t flat_now __SECTION_ZERO("retention_mem_area0");     /* the latest accelerometer reading lies flat */
static uint8_t flat_min __SECTION_ZERO("retention_mem_area0");     /* still minutes in a row that ended flat */
static uint16_t light_offs __SECTION_ZERO("retention_mem_area0");  /* 1.215: readings the light check ended, since start-up */
/* 1.219: the ring's own readings since start-up, by how they ended against what the light check's probes said */
#define WT_PULSE 0                 /* a pulse; the light check agreed */
#define WT_PULSE_SAID_OFF 1        /* a pulse, though the light check said no finger: its false alarms */
#define WT_NONE 2                  /* no pulse; the light check saw a finger */
#define WT_NONE_IR 3               /* no pulse, and too little infrared came back */
#define WT_NONE_GREEN 4            /* no pulse, and too little green came back */
static uint16_t wear_tally[5] __SECTION_ZERO("retention_mem_area0");
/* rest windows */
static pk_log_t blocks_ __SECTION_ZERO("retention_mem_area0");
static uint8_t blocks_ok __SECTION_ZERO("retention_mem_area0");
static uint8_t rest_cfg __SECTION_ZERO("retention_mem_area0");
static uint8_t rest_ox __SECTION_ZERO("retention_mem_area0");      /* the blood-oxygen reading running is a window's check */
static uint32_t rest_last_min __SECTION_ZERO("retention_mem_area0");   /* UTC minute the last window began */
static uint16_t rest_ticks __SECTION_ZERO("retention_mem_area0");  /* ticks of the window so far, and those with a heart */
static uint16_t rest_good __SECTION_ZERO("retention_mem_area0");   /* rate on show */
static pk_block_t rest_blk __SECTION_ZERO("retention_mem_area0");  /* the record being put together */
static uint8_t rest_fails __SECTION_ZERO("retention_mem_area0");   /* windows in a row without a steady pulse */
static pk_hrv_t hrv __SECTION_ZERO("retention_mem_area0");
static pk_log_t log_ __SECTION_ZERO("retention_mem_area0");
/* steps */
static pk_steps_t stepper __SECTION_ZERO("retention_mem_area0");
static uint32_t steps_today __SECTION_ZERO("retention_mem_area0");
static uint32_t steps_day __SECTION_ZERO("retention_mem_area0");   /* local day number steps_today belongs to */
static uint32_t sent_steps __SECTION_ZERO("retention_mem_area0");
static pk_log_iter_t reload_it __SECTION_ZERO("retention_mem_area0");
static uint8_t reloading __SECTION_ZERO("retention_mem_area0");
static uint32_t reload_sum __SECTION_ZERO("retention_mem_area0");
static uint32_t reload_from __SECTION_ZERO("retention_mem_area0");    /* UTC minute the reloaded day starts */
static uint32_t sent_steps_ms __SECTION_ZERO("retention_mem_area0");
static int32_t last_mag __SECTION_ZERO("retention_mem_area0");     /* magnitude of the last sample, 1/256 g */
static int32_t last_mag4 __SECTION_ZERO("retention_mem_area0");    /* ... in stock's units (raw >> 2) */
static uint8_t have_last __SECTION_ZERO("retention_mem_area0");
/* knock (06 02, as stock): a jump of the magnitude between two samples, while gesture mode (07 01) is on */
static uint8_t gesture_on __SECTION_ZERO("retention_mem_area0");
static uint32_t sample_n __SECTION_ZERO("retention_mem_area0");
static uint32_t knock_n __SECTION_ZERO("retention_mem_area0");
static uint8_t send_div __SECTION_ZERO("retention_mem_area0");
/* heart rate */
static uint8_t hr_mode __SECTION_ZERO("retention_mem_area0");
static uint32_t hr_start_ms __SECTION_ZERO("retention_mem_area0");
static uint32_t hr_until_ms __SECTION_ZERO("retention_mem_area0");
static uint32_t hr_report_ms __SECTION_ZERO("retention_mem_area0");
static uint32_t hr_frames __SECTION_ZERO("retention_mem_area0");    /* frames read in this reading */
static uint32_t hr_first_ms __SECTION_ZERO("retention_mem_area0");  /* when the first frame came */
/* a heart-rate reading and a blood-oxygen one never run together: one piece of memory for both. 1.214: the spell
 * recorder's readings use it too, only while neither runs (rec_store, rec_tick), so it costs no retained memory. */
static union { pk_hr_t hr; pk_spo2_t ox; int8_t rec[REC_N][3]; } meas __SECTION_ZERO("retention_mem_area0");
typedef char rec_fits_in_meas[sizeof(pk_hr_t) >= REC_N * 3 ? 1 : -1];
static pk_hrq_t hrq __SECTION_ZERO("retention_mem_area0");          /* the running reading as a whole (core/pk_hrq.h) */
static uint32_t hrq_ms __SECTION_ZERO("retention_mem_area0");       /* when it last got its vote for a second */
static uint32_t step_n __SECTION_ZERO("retention_mem_area0");       /* sample_n at the last step */
static uint8_t minute_moving __SECTION_ZERO("retention_mem_area0"); /* this minute's heart rate was read on a moving hand */
static uint8_t ox_on __SECTION_ZERO("retention_mem_area0");        /* a blood-oxygen reading is running */
static uint8_t ox_held __SECTION_ZERO("retention_mem_area0");      /* meas holds the last blood-oxygen reading */
static uint8_t ox_recals __SECTION_ZERO("retention_mem_area0");
static uint16_t ox_moved __SECTION_ZERO("retention_mem_area0");    /* movement since the reading last looked */
static uint32_t ox_until_ms __SECTION_ZERO("retention_mem_area0");
static uint8_t ox_out __SECTION_ZERO("retention_mem_area0");       /* still to send: bit 0 the last 24, bit 1 the 28 */
static uint8_t ox_out_v __SECTION_ZERO("retention_mem_area0");     /* that 24's value and heart rate */
static uint8_t ox_out_bpm __SECTION_ZERO("retention_mem_area0");
static uint8_t ox_out_why __SECTION_ZERO("retention_mem_area0");   /* 1.215: byte 1 of that 28: PK_OFF_OX when no finger */
static uint8_t auto_hr_on __SECTION_ZERO("retention_mem_area0");
static uint8_t auto_hr_every __SECTION_ZERO("retention_mem_area0"); /* minutes */
/* 1.215: a live reading on hold, its sensor off for want of a finger: bits 4-7 the reason (PK_OFF_*; 0 = not on
 * hold), bits 0-3 ticks since the last look for a finger. One byte, beside
 * the other bytes (retained RAM is nearly full). */
static uint8_t hr_hold_b __SECTION_ZERO("retention_mem_area0");
#define hr_hold ((uint8_t)(hr_hold_b >> 4))
static uint32_t auto_hr_last __SECTION_ZERO("retention_mem_area0"); /* UTC minute of the last automatic reading */
static int32_t pulse_buf[2] __SECTION_ZERO("retention_mem_area0");  /* one frame waiting for its A1 partner */
static uint8_t pulse_have __SECTION_ZERO("retention_mem_area0");
/* history */
static pk_hist_t hist __SECTION_ZERO("retention_mem_area0");
static uint8_t hist_pkt[PKT] __SECTION_ZERO("retention_mem_area0");
static uint8_t hist_pending __SECTION_ZERO("retention_mem_area0");
/* safety net */
static uint8_t fall_back_pending __SECTION_ZERO("retention_mem_area0");
static uint8_t got_command __SECTION_ZERO("retention_mem_area0");
static uint8_t spo2_pending __SECTION_ZERO("retention_mem_area0");
static uint8_t battery_known __SECTION_ZERO("retention_mem_area0");
/* lights */
static uint8_t light_on __SECTION_ZERO("retention_mem_area0");      /* 0, PK_LIGHT_CHARGING, PK_LIGHT_FULL */
static uint8_t full_latched __SECTION_ZERO("retention_mem_area0");
/* the voltage a full charge rests at, learned 10 min after a long charge ends (0: not yet, PK_BATTERY_TOP_MV) */
static uint16_t batt_top_mv __SECTION_ZERO("retention_mem_area0");
static uint32_t docked_ms __SECTION_ZERO("retention_mem_area0");
static uint32_t lifted_ms __SECTION_ZERO("retention_mem_area0");
static uint8_t top_pending __SECTION_ZERO("retention_mem_area0");
static uint8_t chg_seen __SECTION_ZERO("retention_mem_area0");
static uint8_t flash __SECTION_ZERO("retention_mem_area0");             /* the light to flash (a0 31 / a0 32), 0 none */
static uint32_t flash_until_ms __SECTION_ZERO("retention_mem_area0");
/* ring spells (1.214) */
static pk_flick_t flick __SECTION_ZERO("retention_mem_area0");
static uint8_t spell_on __SECTION_ZERO("retention_mem_area0");          /* ba 01: armed */
static uint8_t accel_fast __SECTION_ZERO("retention_mem_area0");        /* the accelerometer reads 100 a second now */
static uint8_t dec_have __SECTION_ZERO("retention_mem_area0");          /* dec_prev waits for its partner */
static ring_sample_t dec_prev __SECTION_ZERO("retention_mem_area0");
static uint32_t spell_cmd_ms __SECTION_ZERO("retention_mem_area0");     /* the last ba command */
static uint32_t knock_idx __SECTION_ZERO("retention_mem_area0");        /* flick.idx at the knock being held */
static uint8_t knock_held __SECTION_ZERO("retention_mem_area0");
static uint8_t knock_out __SECTION_ZERO("retention_mem_area0");         /* a 06 02 the link had no room for */
static uint8_t prim_out __SECTION_ZERO("retention_mem_area0");          /* a 06 03 the link had no room for */
static uint8_t prim_seq __SECTION_ZERO("retention_mem_area0");
static pk_flick_event_t prim_ev __SECTION_ZERO("retention_mem_area0");
static uint16_t knocks_claimed __SECTION_ZERO("retention_mem_area0");
static uint16_t spell_overruns __SECTION_ZERO("retention_mem_area0");
static uint16_t walk_drops __SECTION_ZERO("retention_mem_area0");       /* moves not sent: steps were being counted */
/* the recorder (ba 03): the last REC_N readings in meas.rec, sent as bb packets after a decided group */
static uint8_t rec_mode __SECTION_ZERO("retention_mem_area0");
static uint8_t rec_state __SECTION_ZERO("retention_mem_area0");         /* 1: a burst is being sent */
static uint8_t rec_pos __SECTION_ZERO("retention_mem_area0");
static uint8_t rec_fill __SECTION_ZERO("retention_mem_area0");
static uint8_t rec_sent __SECTION_ZERO("retention_mem_area0");          /* next reading to send; 0xff the header */
static uint8_t rec_id __SECTION_ZERO("retention_mem_area0");
static pk_flick_event_t rec_ev __SECTION_ZERO("retention_mem_area0");

static int lf_read(uint32_t a, void *b, uint32_t n) { return pk_flash_read(a, b, n); }
static int lf_write(uint32_t a, const void *b, uint32_t n) { return pk_flash_write(a, b, n); }
static int lf_erase(uint32_t a) { return pk_flash_erase_sector(a); }
static const pk_flash_ops_t log_ops = { lf_read, lf_write, lf_erase };

static void put16(uint8_t *d, uint16_t v) { d[0] = (uint8_t)v; d[1] = (uint8_t)(v >> 8); }
static void put32(uint8_t *d, uint32_t v) { d[0] = (uint8_t)v; d[1] = (uint8_t)(v >> 8); d[2] = (uint8_t)(v >> 16); d[3] = (uint8_t)(v >> 24); }
static uint32_t get32(const uint8_t *s) { return s[0] | (s[1] << 8) | ((uint32_t)s[2] << 16) | ((uint32_t)s[3] << 24); }
static uint32_t iabs(int32_t v) { return (uint32_t)(v < 0 ? -v : v); }
/* A reading's magnitude in stock's knock units (raw >> 2, about 1000 a g). */
static int32_t mag4_of(const ring_sample_t *r)
{
    int32_t bx = r->x >> 2, by = r->y >> 2, bz = r->z >> 2;
    return (int32_t)pk_isqrt((uint32_t)(bx * bx + by * by + bz * bz));
}

/* ---- time ---- */

static void clock_update(void)
{
    uint32_t now = lld_evt_time_get() & BLE_BASETIMECNT_MASK;
    if (!clock_started) { ble_last = now; clock_started = 1; return; }
    uint32_t d = (now - ble_last) & BLE_BASETIMECNT_MASK;   /* 625 us units; wraps after 23 h, ticks come every 0.5 s */
    ble_last = now;
    ble_frac += d * 5u;                                     /* 625 us = 5/8 ms */
    uint32_t ms = ble_frac / 8u;
    ble_frac %= 8u;
    uptime_ms += ms;
    ms += sec_ms;
    uptime_s += ms / 1000u;
    sec_ms = (uint16_t)(ms % 1000u);
}

static bool clock_set(void) { return utc_at_boot != 0; }
static uint32_t utc_now(void) { return utc_at_boot + uptime_s; }
static uint32_t local_now(void) { return (uint32_t)((int32_t)utc_now() + tz_min * 60); }

/* ---- sending ---- */

/* Up to four notifications in flight: one at a time can't carry 50 frames a second. */
static bool send(const uint8_t *p)
{
    if (!connected || !notify_on || in_flight >= 4) return false;
    struct custs1_val_ntf_ind_req *req = KE_MSG_ALLOC_DYN(CUSTS1_VAL_NTF_REQ, prf_get_task_from_id(TASK_ID_CUSTS1),
            TASK_APP, custs1_val_ntf_ind_req, PKT);
    req->handle = RING_IDX_MOTION_VAL;
    req->length = PKT;
    req->notification = true;
    memcpy(req->value, p, PKT);
    in_flight++;
    ke_msg_send(req);
    return true;
}

static bool room(void) { return connected && notify_on && in_flight < 4; }

/* 1.213: after a charge of at least TOP_CHARGE_MS, the first reading TOP_SETTLE_MS off the charger is taken as 100 %. */
#define TOP_CHARGE_MS (45u * 60000u)
#define TOP_SETTLE_MS (10u * 60000u)

/* As stock's battery routine (0x07fc0b44): off the charger the level follows the voltage; on it (where the voltage
 * reads high) the level creeps up one point per regular reading (`creep`) and reaches 100 only above 4.1 V. */
static void read_battery(bool creep)
{
    battery_mv = pk_battery_mv();
    if (!battery_known) charging = chg_seen = pk_charging();   /* afterwards light_tick follows the pin, debounced */
    if (top_pending && !charging && uptime_ms - lifted_ms >= TOP_SETTLE_MS) {
        top_pending = 0;
        if (battery_mv > 4120u && battery_mv < 4300u) batt_top_mv = battery_mv;
    }
    uint8_t pct = pk_battery_percent(battery_mv, batt_top_mv);
    if (!battery_known) { battery = (uint8_t)(charging && pct > 99 ? 99 : pct); battery_known = 1; }
    else if (!charging) battery = pct;
    else if (battery >= 99) battery = (uint8_t)((battery == 100 || battery_mv > 4099) ? 100 : 99);
    else if (creep) battery++;
}

/*
 * The charger's lights, as stock shows them: one light while charging, another once full (level 100 and still on
 * the charger). A0 31 lights the charging one for at most a second (Panko's gesture flash; A0 30 ends it sooner).
 * A light outranks a heart-rate reading, as in stock.
 */
static void hr_end(void);
static void ox_end(void);
static void rest_window_end(bool moved);
static void light_tick(void)
{
    bool pin = pk_charging();
    bool chg = charging;
    if (pin == chg_seen) chg = pin;                    /* the same on two ticks running: no flicker on a loose contact */
    chg_seen = pin;
    if (chg != charging) {                             /* docked or lifted: read now */
        charging = chg; last_battery_ms = uptime_ms - 60000u;
        if (chg) { docked_ms = uptime_ms; top_pending = 0; }
        else { lifted_ms = uptime_ms; top_pending = uptime_ms - docked_ms >= TOP_CHARGE_MS; }
    }
    if (!chg) full_latched = 0;
    else if (battery >= 100) full_latched = 1;
    if (chg || (int32_t)(uptime_ms - flash_until_ms) >= 0) flash = 0;
    uint8_t want = 0;
    if (chg) want = full_latched ? PK_LIGHT_FULL : PK_LIGHT_CHARGING;
    else if (flash) want = flash;                       /* a0 31: the charging light, a0 32 (1.214): the green one */
    if (want == light_on) return;
    if (want && hr_mode == HR_REST) rest_window_end(true);      /* cut short: its record says so */
    else if (want && hr_mode != HR_NONE) hr_end();
    if (want && ox_on) ox_end();
    if (want) { if (ppg_ok) pk_ppg_light(want); }      /* if it fails the sensor is left off; no retry until a change */
    else if (ppg_ok && !pk_ppg_stop()) return;         /* not acknowledged: try again next tick */
    light_on = want;
}

static void send_battery(void)
{
    uint8_t p[PKT] = {0x0b, battery, charging ? 1 : 0};
    put16(p + 3, battery_mv);                          /* 1.213: the voltage too (stock sends zeros here) */
    if (send(p)) { sent_battery = battery; sent_charging = charging; }
}

static void send_frame(const ring_sample_t *s)
{
    /* stock's frames are about 1024 a g; the raw readings (+-8 g, 16 bits) are 4096 a g */
    uint8_t p[PKT] = {0x50, 0x00};
    p[2] = charging ? 0x02 : 0x00;
    put16(p + 11, (uint16_t)(s->x >> 2));
    put16(p + 13, (uint16_t)(s->y >> 2));
    put16(p + 15, (uint16_t)(s->z >> 2));
    p[18] = battery;
    p[19] = (uint8_t)steps_today;
    send(p);
}

static void send_activity(void)
{
    if (!clock_set()) return;
    uint32_t h = height_cm ? height_cm : 170, w = weight_kg ? weight_kg : 70;
    uint8_t p[PKT] = {0x03};
    put32(p + 1, local_now());
    put32(p + 5, steps_today);
    put32(p + 9, steps_today * h * 415u / 100000u);          /* stride about 0.415 x height */
    put32(p + 13, steps_today * w / 2000u);                  /* about 0.0005 kcal per kg per step */
    if (send(p)) { sent_steps = steps_today; sent_steps_ms = uptime_ms; }
}

/* ---- wear ---- */

/* Reads the chip's temperature; returns (and remembers) whether the ring is off the finger. On the charger it is
 * never "off": the charger warms the chip, and nothing is measured there anyway. */
static bool wear_check(void)
{
    if (charging) return false;
    pk_chip_temp(&wear_cal, &wear_raw);
    off_finger = (int32_t)wear_raw - (int32_t)wear_cal < WEAR_WARM_RAW;
    if (off_finger && wear_offs < 0xFFFF) wear_offs++;
    return off_finger;
}

/* 1.215: the optical sensor found no finger and stopped itself. Off until the ring moves, as a cold chip; this
 * minute counts as tried without a pulse, so the wear rule (core/pk_hist.c) turns its block "off". */
static void light_off_seen(uint8_t why)
{
    if (light_offs < 0xFFFF) light_offs++;
    if (charging) return;
    off_finger = 1;
    minute_hr = 0;
    minute_hr_ticks = 255;
}

/* ---- minute log ---- */

static void minute_roll(void)
{
    if (!clock_set()) return;
    uint32_t minute = utc_now() / 60u;
    if (minute == cur_minute) return;
    if (cur_minute && log_ok) {
        if (hr_mode == HR_LIVE || hr_mode == HR_AUTO) {  /* a reading that runs across the minute: its verdict so far */
            uint8_t grade, bpm = pk_hrq_result(&hrq, &grade);
            if (bpm) { minute_hr = bpm; minute_moving = grade == PK_HRQ_MOVING; }
        }
        if (off_finger && hr_mode == HR_NONE && !minute_hr) minute_hr_ticks = 255;   /* tried: no pulse, it lies off */
        pk_log_rec_t r = {0};
        r.steps = minute_steps;
        r.hr = minute_hr;
        r.motion = (uint8_t)(motion_acc > 255u * 16u ? 255 : motion_acc / 16u);   /* core/pk_sleep.h */
        r.battery = battery;
        r.flags = (uint8_t)((charging ? PK_LOG_CHARGING : 0) | (minute_hr ? PK_LOG_WORN : 0)
                            | (minute_hr_ticks >= 200 ? PK_LOG_TRIED : 0)         /* 20 s of 100 ms ticks */
                            | (minute_hr && minute_moving ? PK_LOG_MOVING : 0));
        pk_log_append(&log_, cur_minute, &r);
    }
    if (cur_minute) {
        bool still = motion_acc <= STILL_MOTION * 16u + 15u && !minute_steps && !charging;
        still_min = (uint8_t)(!still ? 0 : still_min < 255 ? still_min + 1 : 255);
        flat_min = (uint8_t)(!still || !flat_now ? 0 : flat_min < 255 ? flat_min + 1 : 255);
        if (!still) { rest_fails = 0; off_finger = 0; } /* it moved: perhaps it is on a finger again */
        else if (flat_min >= FLAT_OFF_MIN) {            /* flat on a table: off, and no need to ask the chip */
            if (!off_finger && wear_offs < 0xFFFF) wear_offs++;
            off_finger = 1;
        }
        else if (still_min >= WEAR_GATE_MIN && still_min % 5 == 0 && hr_mode == HR_NONE && !ox_on) wear_check();
    }
    cur_minute = minute;
    minute_steps = 0; minute_hr = 0; minute_hr_ticks = 0; motion_acc = 0; minute_moving = 0;
    uint32_t day = local_now() / 86400u;
    if (day != steps_day) { steps_day = day; steps_today = 0; reloading = 0; }
}

/* Today's steps logged before this start-up (an update or a restart loses the running total), read from the log a
 * few hundred records a tick once the clock is set. Steps counted since start-up stay in steps_today and are added. */

static void reload_steps_start(void)
{
    if (!log_ok) return;
    steps_day = local_now() / 86400u;
    reload_from = (uint32_t)((int32_t)(steps_day * 1440u) - tz_min);
    pk_log_iter_start(&log_, &reload_it);
    pk_log_iter_range(&reload_it, reload_from, reload_from + 1440u);
    reload_sum = 0;
    reloading = 1;
}

static void reload_steps_tick(void)
{
    if (!reloading) return;
    uint32_t seq, m; pk_log_rec_t r;
    for (uint16_t k = 0; k < 400; k++) {
        if (!pk_log_iter_next(&log_, &reload_it, &seq, &m, &r)) {
            reloading = 0;
            steps_today += reload_sum;           /* the walk stopped at the records logged before it began */
            return;
        }
        if (m - reload_from < 1440u) reload_sum += r.steps;
    }
}

/* ---- heart rate ---- */

static void tick(void);

/* Back to the fast tick now (the slow one may be up to 500 ms away). */
static void tick_soon(void)
{
    if (timer != EASY_TIMER_INVALID_TIMER) app_easy_timer_cancel(timer);
    timer = app_easy_timer(TICK_FAST, tick);
}

static void ox_end(void);
static void hr_begin(uint8_t mode)
{
    if (mode == HR_LIVE && rest_ox) ox_end();           /* the wearer's reading comes before a window's oxygen check */
    /* still and cold: off the finger, nothing to measure (1.220: a moving ring is worn, whatever its temperature) */
    if (hr_mode == HR_NONE && mode != HR_LIVE && flat_min >= FLAT_OFF_MIN) return;      /* flat on a table */
    if (hr_mode == HR_NONE && mode != HR_LIVE && still_min >= WEAR_GATE_MIN && wear_check()) return;
    if (hr_mode == HR_NONE) {
        /* on the charger, or while a light shows, there is no reading (stock: the light request outranks it); nor
         * during a blood-oxygen reading (stock: that request outranks heart rate) */
        if (!ppg_ok || light_on || ox_on || pk_charging() || !pk_ppg_start(PK_WEAR_ADVISE)) {   /* 1.219: no reading is judged by the light check */
            if (mode == HR_LIVE) { uint8_t p[PKT] = {0x27}; send(p); }
            return;
        }
        pk_hr_reset(&meas.hr);
        pk_hrq_reset(&hrq);
        hrq_ms = uptime_ms;
        ox_held = 0;
        hr_frames = 0;
        tick_soon();
        hr_start_ms = uptime_ms;
        hr_report_ms = uptime_ms;
        pulse_have = 0;
    }
    if (mode == HR_LIVE) { hr_mode = HR_LIVE; hr_until_ms = uptime_ms + HR_LIVE_HOLD_MS; }   /* takes a window over */
    else if (hr_mode == HR_NONE) { hr_mode = mode; hr_until_ms = uptime_ms + (mode == HR_REST ? REST_WINDOW_MS : HR_AUTO_MAX_MS); }
}

/* 1.219: one of the ring's own readings ended (pulse: it found one). Its place in the tally. The light check has no
 * say over these readings: the tally is there to show how often its probes are wrong on a worn ring. */
static void wear_tally_add(bool pulse)
{
    uint8_t said = pk_ppg_wear_said();
    uint8_t k = pulse ? (said ? WT_PULSE_SAID_OFF : WT_PULSE) : said == PK_OFF_IR ? WT_NONE_IR : said ? WT_NONE_GREEN : WT_NONE;
    if (wear_tally[k] < 0xFFFF) wear_tally[k]++;
}

static void hr_end(void)
{
    if (hr_mode == HR_NONE) return;
    bool full = uptime_ms - hr_start_ms >= HR_AUTO_MIN_MS;  /* it ran long enough to have found a pulse */
    if (hr_mode == HR_REST) {                           /* a rest window: the hand lay still, the value on show stands */
        uint8_t bpm = pk_hr_bpm(&meas.hr);
        if (bpm) { minute_hr = bpm; minute_moving = 0; }
        if (full && pk_ppg_running()) wear_tally_add(bpm != 0);
    } else {                                            /* a reading: judged as a whole (core/pk_hrq.h) */
        uint8_t grade, bpm = pk_hrq_result(&hrq, &grade);
        if (bpm) { minute_hr = bpm; minute_moving = grade == PK_HRQ_MOVING; }
        else if (pk_hrq_moved(&hrq)) minute_hr_ticks = 0;   /* no pulse found on a moving hand says nothing about wear */
        if (hr_mode == HR_AUTO && full && pk_ppg_running()) wear_tally_add(bpm != 0);
    }
    uint8_t why = hr_hold ? hr_hold : pk_ppg_off_reason();   /* 1.215: no finger (PK_OFF_*), or 0 */
    if (hr_mode == HR_LIVE) { uint8_t p[PKT] = {0x27, why}; send(p); }   /* 1.215: 27 01/02/04 = not worn */
    pk_ppg_stop();
    hr_mode = HR_NONE;
    hr_hold_b = 0;
    pulse_have = 0;
    if (why) light_off_seen(why);
}

/* 1.215: bc 03 <reason> = a live reading is on hold (no finger, light off); bc 04 = a finger again, it carries on */
static void send_hold(uint8_t kind, uint8_t why)
{
    uint8_t p[PKT] = {0xbc, kind, why};
    send(p);
}

static void send_pulse(int32_t a0, int32_t a1)
{
    if (!(stream & 2)) return;
    if (!pulse_have) { pulse_buf[0] = a0; pulse_buf[1] = a1; pulse_have = 1; return; }
    uint8_t p[PKT] = {0xa1, 2};
    put32(p + 4, (uint32_t)pulse_buf[0]); put32(p + 8, (uint32_t)pulse_buf[1]);
    put32(p + 12, (uint32_t)a0); put32(p + 16, (uint32_t)a1);
    send(p);
    pulse_have = 0;
}

/* ---- rest windows ---- */

static void rest_block_write(void)
{
    if (!blocks_ok || !clock_set()) return;
    pk_log_rec_t r = pk_block_pack(&rest_blk);
    pk_log_append(&blocks_, utc_now() / 60u, &r);
}

static bool ox_start(bool rest);

/* The window is over (moved: cut short because the hand moved): its record, then the oxygen check or the log. */
__attribute__((noinline)) static void rest_window_end(bool moved)
{
    pk_hrv_out_t o;
    memset(&rest_blk, 0, sizeof rest_blk);
    if (moved) rest_blk.flags |= PK_BLOCK_MOVED;
    /* a steady pulse: enough beats that fit each other, and a heart rate on show for half of the window or more */
    if (pk_hrv_result(&hrv, meas.hr.fs_x10, &o) && o.mean_ms && rest_good * 2u >= rest_ticks) {
        uint32_t bpm = (60000u + o.mean_ms / 2u) / o.mean_ms;
        rest_blk.flags |= PK_BLOCK_STEADY;
        rest_blk.rmssd = (uint8_t)(o.rmssd_ms > 255 ? 255 : o.rmssd_ms);
        rest_blk.bpm = (uint8_t)(bpm > 255u ? 255u : bpm);
        rest_blk.breaths_x4 = o.breaths_x4;
        rest_blk.odd_pct = o.odd_pct;
    }
    if (rest_blk.flags & PK_BLOCK_STEADY) rest_fails = 0;
    else if (!moved && rest_fails < 255) rest_fails++;
    hr_end();
    if ((rest_cfg & REST_OXYGEN) && (rest_blk.flags & PK_BLOCK_STEADY) && !moved && still_min >= REST_OX_STILL_MIN
        && ox_start(true)) return;                      /* the record is written when the check ends */
    rest_block_write();
}

static bool rest_wanted(void)
{
    return (rest_cfg & REST_WINDOWS) && blocks_ok && clock_set() && !charging && !light_on && !flash
           && still_min >= REST_STILL_MIN && !off_finger;
}

__attribute__((noinline)) static void rest_start(void)
{
    hr_begin(HR_REST);
    if (hr_mode != HR_REST) return;                     /* the sensor didn't start: the next try is in ten minutes */
    pk_hrv_reset(&hrv);
    rest_ticks = 0; rest_good = 0;
}

static void rest_tick(void)
{
    if (!rest_wanted() || hr_mode != HR_NONE || ox_on) return;
    uint32_t now = utc_now();
    if (now / 60u - rest_last_min < (rest_fails >= REST_FAILS ? REST_EVERY_OFF_MIN : REST_EVERY_MIN)) return;
    if (now % 60u >= 10u) return;                       /* from the top of a minute: the window fills two whole ones */
    rest_last_min = now / 60u;
    rest_start();
}

static void hr_tick(void)
{
    if (hr_mode == HR_NONE) return;
    int32_t c0[12], c1[12];
    uint8_t n = pk_ppg_read(c0, c1, 12);
    if (!pk_ppg_running()) {                            /* the sensor stopped itself: no finger (1.215), or it fell silent */
        uint8_t why = pk_ppg_off_reason();
        if (hr_hold && !why) why = hr_hold;             /* a look for the finger that found none */
        /* a reading someone asked for waits, light off, for the finger to come back while it is still wanted (the
         * app re-posts 14): the infrared probe, invisible, once a second */
        if (why && hr_mode == HR_LIVE && (int32_t)(uptime_ms - hr_until_ms) < 0 && !pk_charging() && !light_on) {
            if (!hr_hold) { hr_hold_b = (uint8_t)(why << 4); send_hold(3, why); }
            hr_hold_b++;                                /* ticks in the low bits (HOLD_LOOK_TICKS < 16) */
            if ((hr_hold_b & 15u) >= HOLD_LOOK_TICKS) { hr_hold_b &= 0xF0u; if (!pk_ppg_start(PK_WEAR_JUDGE)) hr_end(); }
            return;
        }
        if (hr_mode == HR_REST) rest_window_end(false); else hr_end();
        return;
    }
    if (hr_hold && n) {                                 /* the finger is back: the reading starts afresh */
        hr_hold_b = 0;
        send_hold(4, 0);
        pk_hr_reset(&meas.hr);
        pk_hrq_reset(&hrq);
        hrq_ms = uptime_ms; hr_start_ms = uptime_ms; hr_report_ms = uptime_ms;
        hr_frames = 0; pulse_have = 0;
    }
    if (n && !hr_frames) hr_first_ms = uptime_ms;
    hr_frames += n;
    uint32_t ran_ms = uptime_ms - hr_first_ms;
    if (hr_frames > 60u && hr_frames < 200000u && ran_ms >= 3000u) {   /* the sensor's real frame rate (about 24 a second) */
        uint32_t fs = hr_frames * 10000u / ran_ms;
        if (fs >= 150u && fs <= 400u) meas.hr.fs_x10 = (uint16_t)fs;
    }
    for (uint8_t i = 0; i < n; i++) {
        uint8_t run = meas.hr.have_last;
        int beat = pk_hr_feed(&meas.hr, c1[i]);
        if (hr_mode == HR_REST) {
            if (beat) pk_hrv_beat(&hrv, meas.hr.last);
            else if (run && !meas.hr.have_last) pk_hrv_gap(&hrv);      /* the detector started again */
        }
        send_pulse(c0[i], c1[i]);
    }
    uint8_t bpm = pk_hr_bpm(&meas.hr);
    if (hr_mode == HR_REST && bpm) { minute_hr = bpm; minute_moving = 0; }
    if (uptime_ms - hrq_ms >= 1000u) { hrq_ms += 1000u; pk_hrq_second(&hrq, bpm); }
    if (minute_hr_ticks < 255) minute_hr_ticks++;
    if (hr_mode == HR_REST) {
        if (rest_ticks < 0xFFFF) rest_ticks++;
        if (bpm) rest_good++;
        if (still_min == 0) { rest_window_end(true); return; }      /* the hand moved */
    }
    if (hr_mode == HR_LIVE && !hr_hold && uptime_ms - hr_report_ms >= HR_REPORT_MS) {
        hr_report_ms = uptime_ms;
        uint8_t p[PKT] = {0x14};
        if (bpm && clock_set()) put32(p + 1, local_now());
        p[5] = bpm;                                     /* 1.215: also before the clock is set (time 0) */
        send(p);
    }
    uint32_t ran = uptime_ms - hr_start_ms;
    if (hr_mode != HR_LIVE && pk_charging()) hr_end();
    else if ((int32_t)(uptime_ms - hr_until_ms) >= 0) { if (hr_mode == HR_REST) rest_window_end(false); else hr_end(); }
    else if (hr_mode == HR_AUTO && ran >= HR_AUTO_MIN_MS) {
        /* settled, on a still hand: done. A moving hand gets the full 40 s to gather votes. */
        uint8_t grade;
        if (pk_hrq_result(&hrq, &grade) && grade == PK_HRQ_STILL) hr_end();
    }
}

/* ---- blood oxygen (23 02): a 24 with the value as it firms up, 28 when done ---- */

static void ox_send(void)
{
    uint8_t v = pk_spo2_value(&meas.ox);
    if (!v) return;
    /* 24: heart rate, two blood-pressure bytes (stock makes those up from the heart rate; not sent), blood oxygen */
    uint8_t p[PKT] = {0x24, pk_spo2_bpm(&meas.ox), 0, 0, v};
    send(p);
}

/* The reading's last 24 and its 28 must arrive (Panko waits for the 28): kept until the link takes them. */
static void ox_flush(void)
{
    if (!connected || !notify_on) { ox_out = 0; return; }      /* nobody to tell */
    if (ox_out & 1) {
        uint8_t p[PKT] = {0x24, ox_out_bpm, 0, 0, ox_out_v};
        if (!send(p)) return;
        ox_out &= (uint8_t)~1u;
    }
    if (ox_out & 2) {
        uint8_t p[PKT] = {0x28, ox_out_why};         /* 1.215: 28 03 = no finger */
        if (send(p)) ox_out = 0;
    }
}

__attribute__((noinline)) static void ox_end(void)
{
    if (!ox_on) return;
    if (pk_ppg_off_reason()) light_off_seen(pk_ppg_off_reason());
    if (rest_ox) {
        /* a window's check: its figure into the window's record, nothing sent */
        if (meas.ox.nval >= PK_SPO2_MIN_WINDOWS) {
            int32_t x = pk_spo2_x(&meas.ox) >> 10;
            rest_blk.ox = (uint8_t)(x < 1 ? 1 : x > 255 ? 255 : x);
            rest_blk.flags |= PK_BLOCK_OX;
        }
        pk_ppg_stop();
        ox_on = 0; rest_ox = 0; pulse_have = 0;
        rest_block_write();
        return;
    }
    ox_out_why = pk_ppg_off_reason();
    ox_out_v = pk_spo2_value(&meas.ox);
    ox_out_bpm = pk_spo2_bpm(&meas.ox);
    ox_out = (uint8_t)((ox_out_v ? 1 : 0) | 2);
    pk_ppg_stop();
    ox_on = 0;
    pulse_have = 0;
    ox_flush();
}

/* Starts the red/infrared reading: the wearer's (23 02) or a rest window's check. False if it can't start. */
static bool ox_start(bool rest)
{
    if (!ppg_ok || light_on || pk_charging() || !pk_ppg_start_ox()) return false;
    pk_spo2_reset(&meas.ox);
    ox_held = 1; ox_on = 1; rest_ox = rest; ox_recals = 0; ox_moved = 0;
    hr_frames = 0; pulse_have = 0;
    ox_until_ms = uptime_ms + (rest ? REST_OX_MS : OX_MAX_MS);
    tick_soon();
    return true;
}

__attribute__((noinline)) static void ox_begin(void)
{
    if (rest_ox) ox_end();                              /* the wearer's reading comes before a window's check */
    if (ox_on) return;
    if (hr_mode != HR_NONE) hr_end();                   /* (a rest window is given up: no record) */
    ox_out = 0; spo2_pending = 0;                       /* nothing left over from an earlier reading */
    if (!ox_start(false)) spo2_pending = 1;             /* "done", no value */
}

static void ox_tick(void)
{
    if (!ox_on) return;
    int32_t red[16], ir[16];
    uint8_t o_red, o_ir;
    uint8_t n = pk_ppg_read_ox(red, ir, 16);
    pk_ppg_ox_offsets(&o_red, &o_ir);
    pk_spo2_offsets(&meas.ox, o_red, o_ir);
    uint8_t recals = pk_ppg_stats()->recals;
    if (recals != ox_recals) { ox_recals = recals; pk_spo2_gap(&meas.ox); hr_frames = 0; }
    pk_spo2_moved(&meas.ox, ox_moved);
    ox_moved = 0;
    /* the sensor's real frame rate, for the heart rate that goes with the value */
    if (n && !hr_frames) hr_first_ms = uptime_ms;
    hr_frames += n;
    uint32_t ran_ms = uptime_ms - hr_first_ms;
    if (hr_frames > 60u && hr_frames < 200000u && ran_ms >= 3000u) {
        uint32_t fs = hr_frames * 10000u / ran_ms;
        if (fs >= 200u && fs <= 280u) meas.ox.fs_x10 = (uint16_t)fs;
    }
    bool fresh = false;
    for (uint8_t i = 0; i < n; i++) {
        if (pk_spo2_feed(&meas.ox, red[i], ir[i])) fresh = true;
        send_pulse(red[i], ir[i]);
    }
    if (!rest_ox && fresh && meas.ox.nval >= PK_SPO2_MIN_WINDOWS && meas.ox.nval < OX_ENOUGH) ox_send();
    /* done: enough windows, time up, the sensor stopped itself (no finger), or the ring went on its charger */
    if (meas.ox.nval >= OX_ENOUGH || (int32_t)(uptime_ms - ox_until_ms) >= 0 || !pk_ppg_running() || pk_charging()
        || (rest_ox && still_min == 0)) ox_end();
}

static void auto_hr_tick(void)
{
    if (!auto_hr_on || !auto_hr_every || !clock_set() || hr_mode != HR_NONE || ox_on || charging || off_finger) return;
    if ((rest_cfg & REST_INSTEAD) && rest_wanted()) return;     /* the rest windows measure these minutes */
    uint32_t minute = utc_now() / 60u;
    uint32_t local_min = (uint32_t)((int32_t)minute + tz_min);
    if (local_min % auto_hr_every) return;
    if (minute == auto_hr_last) return;
    auto_hr_last = minute;
    hr_begin(HR_AUTO);
}

/* ---- history ---- */

static void hist_start(uint8_t kind, uint8_t day)
{
    if (!clock_set() || !log_ok) {
        if (kind == 0x16) {                       /* nothing to say: an empty day, so the app moves on */
            uint8_t p[PKT] = {0x16, 0xf0}; send(p);
            uint8_t e[PKT] = {0x16, 0xff}; send(e);
        }
        return;
    }
    pk_hist_start(&hist, &log_, kind, day, local_now() / 60u, tz_min);
    hist_pending = 0;
    tick_soon();
}

static void hist_tick(void)
{
    while (hist.kind || hist_pending) {
        if (!room()) return;
        if (hist_pending) { if (!send(hist_pkt)) return; hist_pending = 0; continue; }
        int st = pk_hist_next(&hist, &log_, hist_pkt, 400);
        if (st == 2) return;                       /* used this tick's budget */
        if (st == 0) return;
        hist_pending = 1;
    }
}

/* ---- ring spells (1.214, docs/flick-1.214.md) ---- */

static void send_prim(void)
{
    uint8_t p[PKT] = {0x06, 0x03, prim_ev.prim, prim_ev.dir, prim_ev.strength, prim_ev.pose, prim_ev.dur_4ms, prim_seq};
    prim_out = !send(p);
}

static void send_knock(void)
{
    uint8_t k[PKT] = {0x06, 0x02};
    knock_out = !send(k);
}

/* A move or a held knock the link had no room for: sent before the stream takes the slots again. */
static void spell_flush(void)
{
    if (!connected || !notify_on) { prim_out = 0; knock_out = 0; return; }
    if (knock_out) send_knock();
    if (prim_out) send_prim();
}

/* A knock with 07 01 on. While the flick detector runs it waits KNOCK_HOLD_MS for a move to claim it. */
static void knock_report(void)
{
    if (accel_fast) {
        if (!knock_held) { knock_held = 1; knock_idx = flick.idx; }
        return;
    }
    uint8_t k[PKT] = {0x06, 0x02};
    send(k);
}

static void knock_release(bool claimed)
{
    if (!knock_held) return;
    knock_held = 0;
    if (claimed) { if (knocks_claimed < 0xFFFF) knocks_claimed++; }
    else if (gesture_on) send_knock();
}

/* The recorder keeps the last REC_N readings in meas.rec, only while no heart-rate or oxygen reading owns meas. */
static void rec_store(const ring_sample_t *r)
{
    if (!rec_mode || rec_state || hr_mode != HR_NONE || ox_on) return;
    ox_held = 0;                                        /* meas no longer holds the last oxygen reading (b3) */
    int8_t *d = meas.rec[rec_pos];
    d[0] = (int8_t)(r->x >> 8); d[1] = (int8_t)(r->y >> 8); d[2] = (int8_t)(r->z >> 8);   /* 1/16 g */
    rec_pos = (uint8_t)((rec_pos + 1) % REC_N);
    if (rec_fill < REC_N) rec_fill++;
}

/* Freezes the readings kept and starts sending them (prim: the event's, REC_REJECT, or 0 when asked for). */
static void rec_trigger(uint8_t prim, const pk_flick_event_t *ev)
{
    if (!rec_mode || rec_state || !rec_fill) return;
    if (ev) rec_ev = *ev; else memset(&rec_ev, 0, sizeof rec_ev);
    rec_ev.prim = prim;
    rec_id++;
    rec_sent = 0xff;
    rec_state = 1;
}

/* bb id ff fs n prim dir strength pose dur lobes 16, then bb id first count x y z (int8, 1/16 g) x up to 5 */
static void rec_tick(void)
{
    if (!rec_state && !rec_fill) return;
    if (hr_mode != HR_NONE || ox_on || !rec_mode || !accel_fast || !connected || !notify_on) {
        rec_state = 0; rec_fill = 0;                    /* meas taken by a reading, or nobody to send to */
        return;
    }
    while (rec_state && room()) {
        uint8_t p[PKT] = {0xbb, rec_id};
        if (rec_sent == 0xff) {
            p[2] = 0xff; p[3] = flick.fs; p[4] = rec_fill;
            p[5] = rec_ev.prim; p[6] = rec_ev.dir; p[7] = rec_ev.strength; p[8] = rec_ev.pose; p[9] = rec_ev.dur_4ms;
            p[10] = rec_ev.lobes; p[11] = 16;
            if (send(p)) rec_sent = 0;
            continue;
        }
        if (rec_sent >= rec_fill) { rec_state = 0; rec_fill = 0; break; }
        uint8_t first = (uint8_t)((rec_pos + REC_N - rec_fill) % REC_N);
        uint8_t n = (uint8_t)(rec_fill - rec_sent > 5 ? 5 : rec_fill - rec_sent);
        p[2] = rec_sent; p[3] = n;
        for (uint8_t k = 0; k < n; k++) {
            const int8_t *d = meas.rec[(first + rec_sent + k) % REC_N];
            p[4 + 3 * k] = (uint8_t)d[0]; p[5 + 3 * k] = (uint8_t)d[1]; p[6 + 3 * k] = (uint8_t)d[2];
        }
        if (send(p)) rec_sent = (uint8_t)(rec_sent + n);
    }
}

/* One reading at 100 a second, while armed. */
static void spell_sample(const ring_sample_t *r)
{
    pk_flick_event_t ev;
    uint16_t rejects = flick.rejects;
    int decided = pk_flick_feed(&flick, r->x, r->y, r->z, 4, &ev);
    rec_store(r);
    if (decided && ev.prim != PK_FLICK_KNOCK) {
        knock_release(true);                            /* a knock held now was this move's jolt */
        if (stepper.counting) { if (walk_drops < 0xFFFF) walk_drops++; }   /* walking: arms swing, no spells */
        else if (gesture_on) { prim_ev = ev; prim_seq++; send_prim(); }
    }
    if (decided) rec_trigger(ev.prim, &ev);
    else if (flick.rejects != rejects) rec_trigger(REC_REJECT, NULL);
    if (knock_held && flick.idx - knock_idx >= KNOCK_HOLD_MS * flick.fs / 1000u)
        knock_release(pk_flick_claims(&flick, knock_idx - KNOCK_CLAIM_BACK_MS * flick.fs / 1000u));
}

static void reply_spell(void);

/* To 100 readings a second (fast) or back to 50. */
static void spell_rate(bool fast)
{
    bool ok = ring_accel_set_rate(fast);
    if (!ok && !fast) return;                           /* still fast as far as we know: tried again next tick */
    if (!ok) { spell_on = 0; rec_mode = 0; fast = true; }   /* rate unknown: the next tick writes 50 again */
    knock_release(false);
    accel_fast = fast; dec_have = 0; rec_state = 0; rec_fill = 0;
    pk_flick_cfg_t c = flick.cfg;
    pk_flick_reset(&flick, &c, 100);
    if (!ok) reply_spell();                             /* tell the phone it isn't armed: it arms again later */
}

static void reply_spell(void)
{
    uint8_t p[PKT] = {0xba};
    p[1] = (uint8_t)(spell_on | (accel_fast << 1) | (rec_mode << 2) | (gesture_on << 3) | (rec_state << 4));
    p[2] = accel_fast ? 100 : 50;
    put16(p + 3, flick.cfg.a_min_mg); put16(p + 5, flick.cfg.j_min_mg); p[7] = flick.cfg.dom_x10;
    put16(p + 8, flick.events); put16(p + 10, flick.rejects); put16(p + 12, knocks_claimed);
    put16(p + 14, spell_overruns); put16(p + 16, walk_drops); p[18] = prim_seq; p[19] = rec_id;
    send(p);
}

__attribute__((noinline)) static void spell_command(const uint8_t *c, uint16_t len)   /* noinline: tests/emu/check_spells.py calls it */
{
    spell_cmd_ms = uptime_ms;
    if (len >= 3 && c[1] == 1) {                        /* ba 01 on: arm / disarm */
        spell_on = c[2] & 1;
        if (!spell_on) rec_mode = 0;
    } else if (len >= 16 && c[1] == 2) {                /* ba 02: thresholds (pk_flick_cfg_t's order), clipped */
        pk_flick_cfg_t k = flick.cfg;
        k.a_min_mg = (uint16_t)(c[2] | (c[3] << 8)); k.j_min_mg = (uint16_t)(c[4] | (c[5] << 8));
        k.snap_mg = (uint16_t)(c[6] | (c[7] << 8));
        k.min_lobe_ms = c[8]; k.max_lobe_ms = c[9]; k.dom_x10 = c[10]; k.cool_10ms = c[11]; k.quiet_ms = c[12];
        k.snap_pct = c[13]; k.shake_lobes = c[14]; k.settle_10ms = c[15];
        if (len >= 17) k.snap_win_10ms = c[16];
        if (len >= 18) k.shake_win_10ms = c[17];
        if (len >= 19) k.quiet_10mg = c[18];
        if (len >= 20) k.freeze_10mg = c[19];
        knock_release(false);
        pk_flick_reset(&flick, &k, accel_fast ? 100 : 50);   /* clips */
    } else if (len >= 3 && c[1] == 3) {                 /* ba 03: recorder off / on / one burst now */
        if (c[2] == 2) rec_trigger(0, NULL);
        else { rec_mode = (uint8_t)(spell_on && (c[2] & 1)); if (!rec_mode) { rec_state = 0; rec_fill = 0; } }
    }
    reply_spell();
}

/* ---- the tick ---- */

static void tick(void)
{
    bool fast = (stream & 1) || hr_mode != HR_NONE || ox_on || ox_out || hist.kind || hist_pending || reloading || flash
                || rec_state;
    uint8_t period = fast ? TICK_FAST : (gesture_on && connected) ? TICK_KNOCK : TICK_SLOW;
    if (accel_fast && period > TICK_KNOCK) period = TICK_KNOCK;   /* the FIFO holds 320 ms at 100 a second */
    timer = app_easy_timer(period, tick);
    clock_update();
    minute_roll();
    if (ox_out) ox_flush();                             /* before the stream below takes the link's four slots */
    spell_flush();                                      /* likewise a flick or knock the link had no room for */
    if (spell_on && uptime_ms - spell_cmd_ms >= SPELL_IDLE_MS) { spell_on = 0; rec_mode = 0; }   /* forgotten: disarm */
    if (accel_ok) {
        ring_sample_t s[32];
        uint8_t n = ring_accel_read_fifo(s, 32);
        if (accel_fast && ring_accel_overrun() && spell_overruns < 0xFFFF) spell_overruns++;
        for (uint8_t i = 0; i < n; i++) {
            ring_sample_t m = s[i];
            int32_t kmag = -1;                          /* armed: the knock detector's reading (below) */
            if (accel_fast) {                           /* 100 a second: the flick detector sees every reading, */
                spell_sample(&s[i]);
                if (!dec_have) { dec_prev = s[i]; dec_have = 1; continue; }
                dec_have = 0;                           /* the rest the mean of each two (50 a second, as always) */
                m.x = (int16_t)(((int32_t)dec_prev.x + s[i].x) / 2);
                m.y = (int16_t)(((int32_t)dec_prev.y + s[i].y) / 2);
                m.z = (int16_t)(((int32_t)dec_prev.z + s[i].z) / 2);
                int32_t ka = mag4_of(&dec_prev), kb = mag4_of(&s[i]);   /* knocks: the one of the two that moved further */
                kmag = (!have_last || iabs(ka - last_mag4) >= iabs(kb - last_mag4)) ? ka : kb;
            }
            int32_t ax = m.x >> 4, ay = m.y >> 4, az = m.z >> 4;
            int32_t mag = (int32_t)pk_isqrt((uint32_t)(ax * ax + ay * ay + az * az));
            flat_now = (ay * ay + az * az) * 22 <= ax * ax && iabs(ax) >= 192;   /* 192 = 3/4 g: not in free fall */
            int32_t mag4 = kmag >= 0 ? kmag : mag4_of(&m);
            sample_n++;
            if (have_last) {
                uint32_t d = iabs(mag - last_mag);
                if (d > MOTION_DEADBAND) {
                    motion_acc += d - MOTION_DEADBAND;
                    if (hr_mode != HR_NONE) pk_hrq_motion(&hrq, d - MOTION_DEADBAND);
                    if (ox_on) { uint32_t m = ox_moved + (d - MOTION_DEADBAND); ox_moved = (uint16_t)(m > 0xFFFF ? 0xFFFF : m); }
                }
                if (iabs(mag4 - last_mag4) >= KNOCK_JUMP && sample_n - knock_n >= KNOCK_LOCKOUT) {
                    knock_n = sample_n;
                    if (gesture_on) knock_report();
                }
            }
            last_mag = mag; last_mag4 = mag4; have_last = 1;
            uint8_t k = pk_steps_feed(&stepper, m.x, m.y, m.z, 4);
            if (charging) k = 0;                        /* 1.219: a ring on its charger takes no steps */
            if (k) {
                if (k == 1 && hr_mode != HR_NONE) pk_hrq_step(&hrq, sample_n - step_n);
                step_n = sample_n;
                steps_today += k;
                minute_steps = (uint8_t)(minute_steps + k > 255 ? 255 : minute_steps + k);
            }
            if (stream & 1) {
                /* the FIFO runs at 50 a second: send all, every 2nd and a half (20/s), or one a second */
                if (rate == 2) send_frame(&m);
                else if (rate == 1) { if ((send_div = (uint8_t)((send_div + 2) % 5)) < 2) send_frame(&m); }
                else if (++send_div >= 50) { send_div = 0; send_frame(&m); }
            }
        }
        /* armed, connected and off the charger: 100 a second; otherwise 50 (the charger only pauses: spell_on stays) */
        bool want_fast = spell_on && connected && !charging;
        if (want_fast != (accel_fast != 0)) spell_rate(want_fast);
    }
    hr_tick();
    ox_tick();
    rest_tick();
    auto_hr_tick();
    hist_tick();
    rec_tick();
    reload_steps_tick();
    if (steps_today != sent_steps && uptime_ms - sent_steps_ms >= 3000u && !hist.kind && !reloading) send_activity();
    /* trial boot: confirm on the first command from a phone; restart if none came within the window, connected or not */
    if (!pk_trial_confirmed()) {
        if (got_command) pk_trial_confirm();
        else if (uptime_ms >= PK_TRIAL_WINDOW_MS) platform_reset(RESET_AFTER_SUOTA_UPDATE);
    }
    if (fall_back_pending && ++fall_back_pending > 3) {   /* after the reply has gone out */
        fall_back_pending = 0;
        pk_ppg_stop();                                    /* a software reset leaves the sensor as it is */
        pk_trial_fall_back();                             /* returns only if the flag couldn't be cleared */
    }
    if (spo2_pending && ++spo2_pending > 10) { ox_out |= 2; spo2_pending = 0; }
    light_tick();
    /*
     * Not while a reading's LED draws current: a due reading waits for the first tick with the LED off. Until 1.211 a
     * due moment that fell inside a reading was skipped and the next one set a minute later; with a heart-rate reading
     * at the start of every minute both kept the same phase, so after a restart the level could freeze for good
     * (1.211, 11 Dec: 100 % for hours off the charger).
     */
    if (uptime_ms - last_battery_ms >= (charging ? 30000u : 60000u) && hr_mode == HR_NONE && !ox_on) {
        last_battery_ms = uptime_ms;
        read_battery(true);
    }
    if (connected && (battery != sent_battery || charging != sent_charging) && !hist.kind) send_battery();
}

/* ---- commands ---- */

static void reply_unsupported(uint8_t cmd)
{
    uint8_t p[PKT] = {0xEE, cmd};
    send(p);
}

static void reply_log_summary(void)
{
    uint8_t p[PKT] = {0xb4};
    put32(p + 1, pk_log_first(&log_));
    put32(p + 5, pk_log_next(&log_));
    put32(p + 9, cur_minute);
    p[13] = log_ok;
    send(p);
}

static void reply_log(uint32_t seq, uint8_t n)
{
    /* one record a packet; stops early when the notification queue is full (the phone asks again from there) */
    uint32_t first = pk_log_first(&log_), next = pk_log_next(&log_);
    if (seq - first >= next - first) seq = first;
    for (; n && seq != next; n--, seq++) {
        uint32_t minute = 0; pk_log_rec_t r;
        int st = pk_log_read(&log_, seq, &minute, &r);
        uint8_t p[PKT] = {0xb1};
        put32(p + 1, seq);
        p[5] = (uint8_t)(st == 0 ? 0 : st == 1 ? 1 : 2);   /* 0 ok, 1 lost to a power cut, 2 gone */
        put32(p + 6, minute);
        p[10] = r.steps; p[11] = r.hr; p[12] = r.motion; p[13] = r.temp; p[14] = r.battery; p[15] = r.flags;
        if (st < 0) memset(p + 6, 0, 10);
        if (!send(p)) return;
    }
    uint8_t e[PKT] = {0xb1, 0xff, 0xff, 0xff, 0xff};
    put32(e + 5, seq);
    put32(e + 9, next);
    put32(e + 13, first);
    send(e);
}

static void handle(const uint8_t *c, uint16_t len)
{
    uint8_t p[PKT] = {0};
    if (len == 0) return;
    got_command = 1;
    clock_update();
    p[0] = c[0];
    switch (c[0]) {
    case 0x01:                                  /* time: local seconds @1, offset hours @5 (as stock) */
        if (len >= 6) {
            tz_min = (int16_t)((int8_t)c[5] * 60);
            uint32_t utc = (uint32_t)((int32_t)get32(c + 1) - tz_min * 60);
            bool first = !clock_set();
            minute_roll();                      /* close the minute under the old clock */
            utc_at_boot = utc - uptime_s;
            cur_minute = utc_now() / 60u;       /* start logging from this minute */
            if (first) reload_steps_start();
            else steps_day = local_now() / 86400u;
            put32(p + 1, local_now());
            send(p);
        }
        break;
    case 0x02:                                  /* profile: age | male, height cm, weight kg */
        if (len >= 4) { height_cm = c[2]; weight_kg = c[3]; }
        break;
    case 0x0b:
        if (hr_mode == HR_NONE && !ox_on) read_battery(false);
        send_battery();
        break;
    case 0x0c: {
        put16(p + 1, FW_VERSION);
        extern struct bd_addr dev_bdaddr;
        const struct bd_addr *a = &dev_bdaddr;
        bool blank = true;
        for (int i = 0; i < 6; i++) if (a->addr[i] != 0x00 && a->addr[i] != 0xFF) blank = false;
        if (blank) a = &co_default_bdaddr;
        for (int i = 0; i < 6; i++) p[3 + i] = a->addr[5 - i];
        put16(p + 9, CID);
        put16(p + 11, DID);
        send(p);
        break;
    }
    case 0x10:                                  /* step history for day offset c[1] */
        hist_start(0x10, len >= 2 ? (uint8_t)(c[1] > 6 ? 6 : c[1]) : 0);
        break;
    case 0x14:                                  /* live heart rate (re-posting keeps it running) */
        hr_begin(HR_LIVE);
        break;
    case 0x15:
        if (hr_mode == HR_LIVE) hr_end();
        break;
    case 0x16:                                  /* heart-rate history for day offset c[1] */
        hist_start(0x16, len >= 2 ? (uint8_t)(c[1] > 6 ? 6 : c[1]) : 0);
        break;
    case 0x19:                                  /* automatic heart rate: on @5, interval minutes @6 */
        if (len >= 7) { auto_hr_on = c[5] == 1; auto_hr_every = c[6]; }
        memcpy(p, c, len < PKT ? len : PKT);
        send(p);
        break;
    case 0x20: {                                /* feature bitmap: stock's */
        static const uint8_t f[12] = {0x62, 0xe0, 0x07, 0x28, 0x09, 0x0a, 0xfe, 0xbb, 0, 0, 0, 0};
        memcpy(p + 1, f, sizeof f);
        send(p);
        break;
    }
    case 0x23:                                  /* blood oxygen: 02 starts a reading, 00 ends it */
        if (len >= 2 && c[1] == 2) ox_begin();
        else if (len >= 2 && c[1] == 0 && !rest_ox) ox_end();
        break;
    case 0x3a:
        send(p);
        break;
    case 0x50:
        stream = len >= 2 ? (c[1] & 3) : 0;
        if (!(stream & 2)) pulse_have = 0;
        break;
    case 0xa0:
        if (len >= 2 && c[1] <= 2) {
            rate = c[1];
        } else if (len >= 2 && c[1] == 0x10) {  /* chip temperature (V120's reply): a0 11 <cal u16> <raw u32> */
            uint16_t cal, raw;
            pk_chip_temp(&cal, &raw);
            if (hr_mode == HR_NONE && !ox_on) read_battery(false);   /* not while an LED draws current */
            p[1] = 0x11; put16(p + 2, cal); put32(p + 4, raw);
            send(p);
        } else if (len >= 2 && c[1] == 0x31) {  /* V123's light switch: the charging light, for a second at most */
            /* not over a reading someone asked for or a timed one; a rest window or its oxygen check gives way
             * (light_tick ends it as cut short), or a knock on a resting hand would get no flash */
            if ((hr_mode == HR_NONE || hr_mode == HR_REST) && (!ox_on || rest_ox)) {
                flash = 1; flash_until_ms = uptime_ms + 1000u; tick_soon();
            }
        } else if (len >= 2 && c[1] == 0x32) {  /* 1.214: the green light, short: c[2] x 10 ms (default 150 ms, 1 s at most) */
            if ((hr_mode == HR_NONE || hr_mode == HR_REST) && (!ox_on || rest_ox)) {   /* as a0 31 */
                uint32_t d = (len >= 3 && c[2]) ? c[2] * 10u : 150u;
                flash = PK_LIGHT_FULL; flash_until_ms = uptime_ms + (d > 1000u ? 1000u : d); tick_soon();
            }
        } else if (len >= 2 && c[1] == 0x30) {
            flash = 0;
        } else {
            reply_unsupported(0xa0);
        }
        break;
    case 0x07:                                  /* gesture mode: knocks are reported as 06 02 */
        gesture_on = len >= 2 && c[1] == 1;
        break;
    /* stock commands Panko sends that change nothing here */
    case 0x04: case 0x08: case 0x1a: case 0x1b: case 0x1d: case 0x31: case 0x48: case 0x4b: case 0x52:
        break;
    case 0xb0:
        p[1] = 'P'; p[2] = 'K'; p[3] = PROTO;
        put16(p + 4, FW_BUILD);
        put32(p + 6, CAP_LOG | CAP_PROBE | (ppg_ok ? CAP_HR : 0) | (accel_ok ? CAP_STEPS | CAP_FLICK : 0));
        put16(p + 10, battery_mv);
        send(p);
        break;
    case 0xb1:
        if (len >= 6) reply_log(get32(c + 1), c[5]);
        break;
    case 0xb2: {
        pk_probe_t pr;
        pk_probe(&pr);
        p[1] = pr.accel_id; p[2] = pr.optical_id;
        p[3] = pr.jedec[0]; p[4] = pr.jedec[1]; p[5] = pr.jedec[2]; p[6] = pr.flash_status;
        p[7] = accel_ok; p[8] = log_ok; p[9] = ppg_ok; p[10] = hr_mode;
        const pk_ppg_stats_t *ps = pk_ppg_stats();     /* optical FIFO diagnostics from the last reading */
        put16(p + 11, ps->words); p[13] = (uint8_t)((ps->tags & 0x0f) | (ps->state << 4)); p[14] = ps->max_count;
        p[15] = ps->led; p[16] = ps->idac; p[17] = ps->recals;
        put16(p + 18, (uint16_t)(ps->green / 16u));   /* the green result / 16 */
        send(p);
        break;
    }
    case 0xb3: {                                /* the blood-oxygen reading, running or last */
        const pk_ppg_stats_t *ps = pk_ppg_stats();
        p[1] = ox_on; p[2] = ps->state; p[3] = ps->led; p[4] = ps->led_ir; p[5] = ps->idac; p[6] = ps->idac_ir; p[7] = ps->recals;
        if (ox_held) {
            int32_t x = pk_spo2_x(&meas.ox) / 16;
            p[8] = meas.ox.windows; p[9] = meas.ox.nval;
            memcpy(p + 10, meas.ox.why, PK_SPO2_WHYS);
            put16(p + 16, (uint16_t)(int16_t)(x > 32767 ? 32767 : x < -32768 ? -32768 : x));
            p[18] = pk_spo2_value(&meas.ox); p[19] = pk_spo2_bpm(&meas.ox);
        }
        send(p);
        break;
    }
    case 0xb4:
        reply_log_summary();
        break;
    case 0xb5:                                  /* rest windows: b5 = state; b5 01 <bits> sets what runs */
        if (len >= 3 && c[1] == 1) rest_cfg = (uint8_t)(c[2] & (REST_WINDOWS | REST_OXYGEN | REST_INSTEAD));
        p[1] = rest_cfg; p[2] = still_min; p[3] = hr_mode; p[4] = (uint8_t)(ox_on | (rest_ox << 1)); p[5] = blocks_ok;
        p[18] = rest_fails;
        put32(p + 6, pk_log_first(&blocks_)); put32(p + 10, pk_log_next(&blocks_));
        put32(p + 14, rest_last_min);
        send(p);
        break;
    case 0xb6: {                                /* b6 <seq u32>: the rest block `seq`, or the oldest kept after it */
        uint32_t seq = len >= 5 ? get32(c + 1) : 0, minute = 0;
        uint32_t first = pk_log_first(&blocks_), next = pk_log_next(&blocks_);
        pk_log_rec_t r;
        if (seq - first >= next - first && seq != next) seq = first;       /* older than the oldest kept */
        /* [1]: 1 a record, 0 none from seq on, 2 a slot lost to a power cut (ask for the next) */
        int st = (blocks_ok && seq != next) ? pk_log_read(&blocks_, seq, &minute, &r) : -1;
        p[1] = (uint8_t)(st == 0 ? 1 : st == 1 ? 2 : 0);
        put32(p + 2, seq); put32(p + 16, next);
        if (st == 0) {
            pk_block_t b = pk_block_unpack(&r);
            put32(p + 6, minute);
            p[10] = b.rmssd; p[11] = b.bpm; p[12] = b.breaths_x4; p[13] = b.odd_pct; p[14] = b.ox; p[15] = b.flags;
        }
        send(p);
        break;
    }
    case 0xb7: {                                /* wear (1.211): b7 = state; b7 01 = check the chip now */
        if (len >= 2 && c[1] == 1 && hr_mode == HR_NONE && !ox_on) wear_check();
        const pk_ppg_stats_t *ps = pk_ppg_stats();
        p[1] = off_finger; p[2] = still_min;
        put16(p + 3, wear_cal); put16(p + 5, wear_raw); put16(p + 7, wear_offs);
        put32(p + 9, ps->probe_green); put32(p + 13, ps->probe_dark);   /* the last reading's optical probe */
        p[17] = ps->led; p[18] = ps->idac; p[19] = charging;
        send(p);
        break;
    }
    case 0xbc: {                                /* light wear check (1.215), docs/protocol.md */
        bool on;
        uint32_t rmin, dmax, irmin;
        if (len >= 15 && c[1] == 1)
            pk_ppg_wear_config(c[2] != 0, get32(c + 3), get32(c + 7), get32(c + 11));   /* 0 = the built-in default */
        pk_ppg_wear_get(&on, &rmin, &dmax, &irmin);
        if (len >= 2 && c[1] == 5) {                            /* 1.219: how the ring's own readings ended */
            p[1] = 5; p[3] = pk_ppg_wear_said();
            for (uint8_t i = 0; i < 5; i++) put16(p + 4 + 2 * i, wear_tally[i]);
        } else if (len >= 2 && (c[1] == 1 || c[1] == 2)) {       /* the thresholds */
            p[1] = 1; p[2] = on;
            put32(p + 3, rmin); put32(p + 7, dmax); put32(p + 11, irmin);
        } else {                                                /* the state and the last reading's probe */
            const pk_ppg_wear_probe_t *w = pk_ppg_wear_probe();
            p[1] = 0; p[2] = on; p[3] = off_finger; p[4] = hr_hold; p[5] = pk_ppg_off_reason();
            put16(p + 6, light_offs);
            put32(p + 8, w->ir_reflect); put32(p + 12, w->green_reflect); put32(p + 16, w->dark);
        }
        send(p);
        break;
    }
    case 0xba:                                  /* ring spells (1.214): ba state, 01 arm, 02 thresholds, 03 recorder */
        spell_command(c, len);
        break;
    case 0xb9:                                  /* escape hatch: b9 'F' 'A' 'C' = back to the factory firmware */
        if (len >= 4 && c[1] == 'F' && c[2] == 'A' && c[3] == 'C') {
            p[1] = 'F'; p[2] = 'A'; p[3] = 'C';
            send(p);
            fall_back_pending = 1;
        } else {
            reply_unsupported(0xb9);
        }
        break;
    default:
        reply_unsupported(c[0]);
        break;
    }
}

void pk_app_on_init(void)
{
    default_app_on_init();
    accel_ok = ring_accel_init();
    ppg_ok = pk_ppg_init_off();
    pk_steps_reset(&stepper);
    { pk_flick_cfg_t fc; pk_flick_defaults(&fc); pk_flick_reset(&flick, &fc, 50); }
    /* the logs sit at 0x51000-0x63FFF: only on a chip that reports at least 512 KB (JEDEC capacity byte >= 0x13) */
    pk_probe_t pr;
    pk_probe(&pr);
    log_ok = pr.jedec[2] >= 0x13 && pr.jedec[2] < 0x20
             && pk_log_open(&log_, &log_ops, PK_FLASH_LOG_BASE, PK_FLASH_LOG_SECTORS) == 0;
    blocks_ok = log_ok && pk_log_open_as(&blocks_, &log_ops, PK_FLASH_BLOCK_BASE, PK_FLASH_BLOCK_SECTORS, PK_BLOCK_MAGIC) == 0;
    rest_cfg = REST_WINDOWS | REST_OXYGEN | REST_INSTEAD;
    read_battery(false);
    last_battery_ms = 0;
    sent_battery = battery; sent_charging = charging;
    auto_hr_on = 1; auto_hr_every = 30;         /* stock's default until the phone says otherwise */
    clock_update();
    timer = app_easy_timer(TICK_SLOW, tick);
}

void pk_app_on_connect(uint8_t conidx, struct gapc_connection_req_ind const *param)
{
    connected = 1;
    default_app_on_connection(conidx, param);
}

void pk_app_on_disconnect(struct gapc_disconnect_ind const *param)
{
    connected = 0; notify_on = 0; in_flight = 0; stream = 0; pulse_have = 0; gesture_on = 0;
    spell_on = 0; rec_mode = 0; rec_state = 0; rec_fill = 0; knock_held = 0; knock_out = 0; prim_out = 0;   /* the next tick: 50 a second */
    hist.kind = 0; hist_pending = 0;
    if (hr_mode == HR_LIVE) hr_end();
    if (ox_on && !rest_ox) { pk_ppg_stop(); ox_on = 0; }       /* a rest window's check goes on without the phone */
    ox_out = 0; spo2_pending = 0;
    default_app_on_disconnect(param);
#if BLE_SUOTA_RECEIVER
    if (suota_state.reboot_requested) { pk_ppg_stop(); pk_suota_finish(); }
    else pk_suota_on_link_lost();
#endif
}

void pk_app_adv_complete(const uint8_t status) { (void)status; }

void pk_app_suotar_status(const uint8_t event) { (void)event; }

void pk_app_catch_rest(ke_msg_id_t const msgid, void const *param, ke_task_id_t const dest_id, ke_task_id_t const src_id)
{
    switch (msgid) {
    case CUSTS1_VAL_WRITE_IND: {
        const struct custs1_val_write_ind *w = param;
        if (w->handle == RING_IDX_COMMAND_VAL) {
            handle(w->value, w->length);
        } else if (w->handle == RING_IDX_MOTION_NTF_CFG && w->length >= 2) {
            notify_on = ((w->value[0] | (w->value[1] << 8)) == PRF_CLI_START_NTF);
        }
        break;
    }
    case CUSTS1_VAL_NTF_CFM:
        if (in_flight) in_flight--;
        break;
    case CUSTS1_VALUE_REQ_IND: {
        const struct custs1_value_req_ind *rq = param;
        struct custs1_value_req_rsp *rsp = KE_MSG_ALLOC_DYN(CUSTS1_VALUE_REQ_RSP, src_id, dest_id,
                custs1_value_req_rsp, PKT);
        rsp->conidx = rq->conidx;
        rsp->att_idx = rq->att_idx;
        rsp->length = 0;
        rsp->status = ATT_ERR_REQUEST_NOT_SUPPORTED;
        ke_msg_send(rsp);
        break;
    }
    case GATTC_EVENT_REQ_IND: {
        const struct gattc_event_ind *ind = param;
        struct gattc_event_cfm *cfm = KE_MSG_ALLOC(GATTC_EVENT_CFM, src_id, dest_id, gattc_event_cfm);
        cfm->handle = ind->handle;
        KE_MSG_SEND(cfm);
        break;
    }
    default:
        break;
    }
}
