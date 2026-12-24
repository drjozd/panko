#include "pk_ppg.h"
#include "arch.h"
#include "ring_motion.h"
#include "pk_ppg_table.h"

#define ADDR 0x44
enum { ST_OFF, ST_CAL0, ST_CAL1, ST_CAL2, ST_RUN, ST_LIGHT, ST_OX0, ST_OX1, ST_OX2, ST_OX3, ST_OXRUN, ST_WP0, ST_WP1 };

#define LED_PROBE 0x40      /* stock 0x07fc46bc: LED current and on-time for the first measurement */
#define ON_PROBE 5
#define ON_RUN 0x30
#define LED_MAX 0x19        /* stock's cap (struct byte +0x59) */
#define IDAC_START 5
#define IDAC_MAX 120
#define CAL_LO 150000u      /* stock 0x07fc5556 / 0x07fc5418 */
#define CAL_HI 350000u
#define RUN_LO 100000u      /* stock 0x07fc589a / 0x07fc58ee */
#define RUN_HI 400000u
#define DARK_KNEE 280000    /* stock 0x07fc5434 */

/* blood oxygen (stock 0x07fc4cea, 0x07fc53d0-0x07fc563c, 0x07fc578c-0x07fc59a6) */
#define OX_RED_PROBE 4      /* LED currents for the first measurement: red (register 0x27), infrared (0x29) */
#define OX_IR_PROBE 16
#define OX_RED_MAX 37       /* stock's caps (struct bytes +122, +123) */
#define OX_IR_MAX 150
#define OX_TARGET 260000u   /* LED current = this / the finger's response to one unit */
#define OX_ON_RUN 0x20      /* on-time while measuring (heart rate: 0x30) */
#define OX_IDAC_START 19
#define OX_IDAC_TOP 199     /* an offset above this ends the search */
#define OX_COARSE_HI 450000 /* above this the offset goes up two at a time */
#define OX_WORN_STEP 140000 /* stock's worth of one offset step when it checks for a finger (0x07fc5838) */
#define OX_WORN_MIN 250000

static uint8_t st __SECTION_ZERO("retention_mem_area0");
static uint8_t led __SECTION_ZERO("retention_mem_area0");
static uint8_t idac __SECTION_ZERO("retention_mem_area0");
static uint8_t idac_dark __SECTION_ZERO("retention_mem_area0");
static uint8_t out_cnt __SECTION_ZERO("retention_mem_area0");
static uint8_t have0 __SECTION_ZERO("retention_mem_area0");     /* a word is waiting for its partner from the other channel */
static uint8_t tag0 __SECTION_ZERO("retention_mem_area0");
static int32_t pend0 __SECTION_ZERO("retention_mem_area0");
static pk_ppg_stats_t stats __SECTION_ZERO("retention_mem_area0");
static uint8_t led_ir __SECTION_ZERO("retention_mem_area0");    /* blood oxygen: led is the red LED's current, */
static uint8_t idac_ir __SECTION_ZERO("retention_mem_area0");   /* idac the red offset; these the infrared ones */
static uint8_t ox_on_time __SECTION_ZERO("retention_mem_area0");
static uint8_t ox_mask __SECTION_ZERO("retention_mem_area0");   /* phases of the frame being collected */
static int32_t ox_w[3] __SECTION_ZERO("retention_mem_area0");   /* its words: phase 0 (no LED), 1 (red), 3 (infrared) */
/* light-based wear check (1.215, pk_ppg.h): all zero after start-up = on, built-in thresholds */
/* One struct, so the retained RAM it takes is known (24 bytes, all used from 1.219; 1.215 left about 20 to spare). Thresholds are kept in
 * eighths (0 = the built-in default). */
static struct {
    pk_ppg_wear_probe_t wp;     /* the last reading's wear probe */
    uint16_t green_min8, dark_max8, ir_min8;
    uint8_t off;                /* 1: the light check is turned off */
    uint8_t reason;             /* why the sensor stopped itself (PK_OFF_*) */
    uint8_t n;                  /* probe results seen in this probe */
    uint8_t mode;               /* how the light check takes part in the reading that runs (PK_WEAR_*, pk_ppg_start) */
    uint8_t said;               /* 1.219, PK_WEAR_ADVISE: what its probes made of this reading (PK_OFF_*) */
    uint8_t pass;               /* 1.219: results of the probe that runs which sent enough light back */
} wear __SECTION_ZERO("retention_mem_area0");
#define wp wear.wp
#define wear_light_off wear.off
#define light_check (!wear.off && wear.mode != PK_WEAR_SKIP)    /* the probes run in the reading that is running */
#define light_veto (light_check && wear.mode == PK_WEAR_JUDGE)  /* ... and "no finger" ends it */
#define off_reason wear.reason
#define probe_n wear.n

static uint16_t eighths(uint32_t v) { v = (v + 7u) / 8u; return (uint16_t)(v > 0xFFFFu ? 0xFFFFu : v); }

void pk_ppg_wear_config(bool enabled, uint32_t reflect_min, uint32_t dark_max, uint32_t ir_min)
{
    wear_light_off = enabled ? 0 : 1;
    wear.green_min8 = eighths(reflect_min);
    wear.dark_max8 = eighths(dark_max);
    wear.ir_min8 = eighths(ir_min);
}

void pk_ppg_wear_get(bool *enabled, uint32_t *reflect_min, uint32_t *dark_max, uint32_t *ir_min)
{
    *enabled = !wear_light_off;
    *reflect_min = wear.green_min8 ? wear.green_min8 * 8u : PK_WEAR_REFLECT_MIN;
    *dark_max = wear.dark_max8 ? wear.dark_max8 * 8u : PK_WEAR_DARK_MAX;
    *ir_min = wear.ir_min8 ? wear.ir_min8 * 8u : PK_WEAR_IR_MIN;
}

const pk_ppg_wear_probe_t *pk_ppg_wear_probe(void) { return &wp; }

uint8_t pk_ppg_off_reason(void) { return off_reason; }
uint8_t pk_ppg_wear_said(void) { return wear.said; }

/* One probe result: counted when enough of the LED's light came back (each result is the LED-on phase less the
 * LED-off phase beside it, so steady room light is already taken off). */
static void probe_result(uint32_t reflect, bool infrared)
{
    bool on;
    uint32_t rmin, dmax, irmin;
    pk_ppg_wear_get(&on, &rmin, &dmax, &irmin);
    if (probe_n == 0) wear.pass = 0;
    if (reflect >= (infrared ? irmin : rmin)) wear.pass++;
}

/* A probe's verdict: true = no finger. 1.219: by the most of its results, not the worst one. Half of them or more
 * must have sent enough light back. Up to 1.218 a single low result of the four ended the reading, and a light that
 * flickers, or a finger that shifts, throws single results far either way (a desk, 15 Dec: 28k once, 5.8k twice).
 * That desk still fails (one of three); a finger no longer has to hold all four. In light brighter than dark_max
 * there is no verdict (1.217, pk_ppg.h). */
static bool probe_off(uint8_t results)
{
    bool on;
    uint32_t rmin, dmax, irmin;
    pk_ppg_wear_get(&on, &rmin, &dmax, &irmin);
    return on && wp.dark <= dmax && wear.pass * 2u < results;
}
#define PROBE_RESULTS 4     /* light check on: this many probe results (one a pass, 100 ms apart) before judging */

const pk_ppg_stats_t *pk_ppg_stats(void)
{
    stats.state = st; stats.led = led; stats.idac = idac; stats.led_ir = led_ir; stats.idac_ir = idac_ir;
    return &stats;
}


static bool wr(uint8_t reg, uint8_t v) { return ring_i2c_write(ADDR, reg, v); }
static uint8_t rd(uint8_t reg) { uint8_t v = 0; ring_i2c_read(ADDR, reg, &v, 1); return v; }

/* Stock's pause (0x07fc1fec) waits n x 8 ticks of the BLE clock: 5 ms a unit at most. */
static void pause(uint8_t units)
{
    while (units--) arch_asm_delay_us(5000);
}

static bool wr_table(const uint8_t t[][2], uint16_t n)
{
    bool ok = true;
    for (uint16_t i = 0; i < n; i++) {
        if (t[i][0] == 0xff) pause(t[i][1]);
        else ok = wr(t[i][0], t[i][1]) && ok;
    }
    return ok;
}
#define WR_TABLE(t) wr_table(t, (uint16_t)(sizeof t / sizeof t[0]))

/* The four phase results (registers 0x02-0x0d), 24 bits unsigned each. Stock reads them as two halves. */
static bool phases4(uint32_t ph[4])
{
    uint8_t b[12];
    if (!ring_i2c_read(ADDR, 0x02, b, 6)) return false;
    if (!ring_i2c_read(ADDR, 0x08, b + 6, 6)) return false;
    for (uint8_t i = 0; i < 4; i++) ph[i] = b[3 * i] | ((uint32_t)b[3 * i + 1] << 8) | ((uint32_t)b[3 * i + 2] << 16);
    return true;
}

/* heart rate: green (register 0x08) and dark (0x0b) */
static bool phases(uint32_t *green, uint32_t *dark)
{
    uint32_t ph[4];
    if (!phases4(ph)) return false;
    *green = ph[2]; *dark = ph[3];
    return true;
}

bool pk_ppg_stop(void)
{
    bool ok = false;
    wr(0x2a, 0x00); wr(0x2b, 0x00); wr(0x16, 0x00);
    for (uint8_t i = 0; i < 3 && !(ok = wr(0x01, 0x01)); i++) arch_asm_delay_us(100);
    st = ST_OFF;
    have0 = 0; ox_mask = 0; probe_n = 0;
    return ok;
}

bool pk_ppg_init_off(void)
{
    wr(0x01, 0x01); wr(0x01, 0x00); pause(5);
    bool ok = rd(0x00) == 0x27;
    pk_ppg_stop();
    return ok;
}

/* stock's order: stop, reset, ID (twice), the trim values when register 0x47 reads 0, then the default register set */
static bool reset_and_defaults(void)
{
    wr(0x2a, 0x00); wr(0x2b, 0x00); wr(0x16, 0x00);
    wr(0x01, 0x01); wr(0x01, 0x00); pause(5);
    if (rd(0x00) != 0x27) return false;
    wr(0x01, 0x00); pause(5);
    if (rd(0x00) != 0x27) return false;
    if (rd(0x47) == 0) {
        wr(0x4b, 0x10); wr(0x4d, 0x18); wr(0x4e, 0x40); wr(0x4c, 0x04); arch_asm_delay_us(2000); wr(0x4c, 0x00);
        uint8_t c[4];
        for (uint8_t i = 0; i < 4; i++) c[i] = rd((uint8_t)(0x45 + i));
        wr(0x4b, 0x20);
        for (uint8_t i = 0; i < 4; i++) wr((uint8_t)(0x45 + i), c[i]);
        wr(0x4b, 0x00); wr(0x4d, 0x20); wr(0x4e, 0x00); wr(0x4c, 0x00);
    }
    return WR_TABLE(ppg_default_table);
}

/* The mode table for heart rate (column 1 of ppg_mode_diff), the charging light (2), the full light (3) or blood
 * oxygen (4). */
static bool mode_table(uint8_t col)
{
    bool ok = true;
    for (uint16_t i = 0; i < sizeof ppg_mode_hr / sizeof ppg_mode_hr[0]; i++) {
        uint8_t reg = ppg_mode_hr[i][0], v = ppg_mode_hr[i][1];
        if (reg == 0xff) { pause(v); continue; }
        if (reg >= 0x17 && reg <= 0x3d)
            for (uint8_t k = 0; k < sizeof ppg_mode_diff / sizeof ppg_mode_diff[0]; k++)
                if (ppg_mode_diff[k][0] == reg) v = ppg_mode_diff[k][col];
        ok = wr(reg, v) && ok;
    }
    return ok;
}

static bool ox_apply(uint8_t mask);

/* The heart-rate start proper (stock's): the green probe settings, then ST_CAL0. */
static bool hr_setup(void)
{
    if (!reset_and_defaults()) { pk_ppg_stop(); return false; }
    bool ok = mode_table(1);
    /* calibration: the probe settings (stock 0x07fc4678 case 3) */
    ok = WR_TABLE(ppg_cal_start) && ok;
    led = LED_PROBE; idac = 0; idac_dark = 0;
    ok = wr(0x28, led) && wr(0x2e, idac) && wr(0x2f, idac_dark) && wr(0x1e, ON_PROBE) && wr(0x1f, ON_PROBE) && ok;
    have0 = 0;
    if (!ok) { pk_ppg_stop(); return false; }   /* a write went unanswered: don't leave the LED on */
    st = ST_CAL0;
    return true;
}

/*
 * The infrared wear probe (1.215): blood oxygen's mode with only the infrared LED at its probe current (16, on-time
 * 5, offsets 0), as stock's own blood-oxygen probe, for WP_RESULTS results. Skin and blood send infrared back far
 * better than air, cloth or most surfaces.
 */
#define WP_RESULTS 4
static bool wear_probe_start(void)
{
    if (!reset_and_defaults()) { pk_ppg_stop(); return false; }
    bool ok = mode_table(4);
    ok = WR_TABLE(ppg_cal_start) && ok;
    led = 0; led_ir = OX_IR_PROBE; idac = 0; idac_ir = 0; ox_on_time = ON_PROBE;
    ok = ox_apply(15) && ok;
    if (!ok) { pk_ppg_stop(); return false; }
    probe_n = 0; wp.ir_reflect = 0; wp.green_reflect = 0; wp.dark = 0;
    st = ST_WP0;
    return true;
}

/* One wear-probe pass: the first result is dropped (the settings were written in it, as stock writes its probe
 * twice), then the least infrared back and the most dark light over WP_RESULTS; then the heart-rate start. */
static void wear_probe_step(void)
{
    uint32_t ph[4];
    if (st == ST_WP0) { if (!ox_apply(15)) { pk_ppg_stop(); return; } st = ST_WP1; return; }
    if (!phases4(ph)) return;
    uint32_t dark = ph[0], r = ph[3] > dark ? ph[3] - dark : 0;
    probe_result(r, true);
    if (probe_n == 0 || r < wp.ir_reflect) wp.ir_reflect = r;
    if (dark > wp.dark) wp.dark = dark;
    if (++probe_n < WP_RESULTS) return;
    probe_n = 0;
    if (probe_off(WP_RESULTS)) {
        if (light_veto) { pk_ppg_stop(); off_reason = PK_OFF_IR; return; }
        wear.said = PK_OFF_IR;                          /* 1.219: noted, and the reading goes on */
    }
    if (!hr_setup()) off_reason = PK_OFF_NONE;          /* the sensor stopped answering: stopped, no verdict */
}

bool pk_ppg_start(uint8_t wear_mode)
{
    wear.mode = wear_mode; wear.said = PK_OFF_NONE;
    off_reason = PK_OFF_NONE;
    stats.words = 0; stats.tags = 0; stats.max_count = 0; stats.recals = 0; stats.green = 0;
    if (light_check) return wear_probe_start();
    return hr_setup();
}

bool pk_ppg_light(uint8_t kind)
{
    if (kind != PK_LIGHT_CHARGING && kind != PK_LIGHT_FULL) { pk_ppg_stop(); return false; }
    if (!reset_and_defaults() || !mode_table((uint8_t)(kind + 1))) { pk_ppg_stop(); return false; }
    st = ST_LIGHT;
    return true;
}

bool pk_ppg_running(void) { return st != ST_OFF && st != ST_LIGHT; }

/* back to the measuring mode: stock's table with register 0x3d as the mode wants it */
static void cal_end_table(uint8_t col)
{
    for (uint16_t i = 0; i < sizeof ppg_cal_end / sizeof ppg_cal_end[0]; i++) {
        uint8_t reg = ppg_cal_end[i][0], v = ppg_cal_end[i][1];
        if (reg == 0xff) { pause(v); continue; }
        if (reg == 0x3d) v = ppg_mode_diff[sizeof ppg_mode_diff / sizeof ppg_mode_diff[0] - 1][col];
        wr(reg, v);
    }
}

static void cal_done(void)
{
    cal_end_table(1);
    st = ST_RUN;
    out_cnt = 3;
    have0 = 0;
}

/* ---- blood oxygen ---- */

/* Stock 0x07fc4d60: writes the settings its mask names, then waits. All writes must be acknowledged. */
static bool ox_apply(uint8_t mask)
{
    bool ok = true;
    if (mask & 1) ok = wr(0x27, led) && wr(0x29, led_ir) && ok;
    if (mask & 2) ok = wr(0x2d, idac) && wr(0x2f, idac_ir) && ok;
    if (mask & 4) ok = wr(0x2c, 0) && ok;
    if (mask & 8) for (uint8_t r = 0x1c; r <= 0x1f; r++) ok = wr(r, ox_on_time) && ok;
    pause(10);
    return ok;
}

bool pk_ppg_start_ox(void)
{
    off_reason = PK_OFF_NONE;
    stats.words = 0; stats.tags = 0; stats.max_count = 0; stats.recals = 0; stats.green = 0;
    if (!reset_and_defaults()) { pk_ppg_stop(); return false; }
    bool ok = mode_table(4);
    ok = WR_TABLE(ppg_cal_start) && ok;
    led = OX_RED_PROBE; led_ir = OX_IR_PROBE; idac = 0; idac_ir = 0; ox_on_time = ON_PROBE;
    ok = ox_apply(15) && ok;
    ox_mask = 0;
    if (!ok) { pk_ppg_stop(); return false; }
    st = ST_OX0;
    return true;
}

static void ox_done(void)
{
    cal_end_table(4);
    st = ST_OXRUN;
    out_cnt = 3;
    ox_mask = 0;
}

/* One calibration step (stock 0x07fc53d0-0x07fc563c): probe, LED currents from the finger's response, then the two
 * offsets: up two at a time while a result is above 450000, then one at a time until both lie in 150000..350000. */
static void ox_cal_step(void)
{
    uint32_t ph[4];
    if (st == ST_OX0) {
        if (!ox_apply(15)) { pk_ppg_stop(); return; }
        st = ST_OX1;
        return;
    }
    if (!phases4(ph)) return;
    uint32_t dark = ph[0], red = ph[1], ir = ph[3];
    stats.green = ir;
    if (st == ST_OX1) {
        if (dark + 128u < red) {
            uint32_t l = OX_TARGET / ((red - dark) / OX_RED_PROBE);
            led = (uint8_t)(l > OX_RED_MAX ? OX_RED_MAX : l);
            idac = OX_IDAC_START;
        }
        if (dark + 128u < ir) {
            uint32_t l = OX_TARGET / ((ir - dark) / OX_IR_PROBE);
            led_ir = (uint8_t)(l > OX_IR_MAX ? OX_IR_MAX : l);
            idac_ir = OX_IDAC_START;
        }
        ox_on_time = OX_ON_RUN;
        /* never the new LED currents without the rest: all must be acknowledged */
        for (uint8_t i = 0; i < 3; i++) if (ox_apply(15)) { st = ST_OX2; return; }
        pk_ppg_stop();
        return;
    }
    bool done = false;
    if (st == ST_OX2) {
        bool fine = false;
        if (red > OX_COARSE_HI && idac <= OX_IDAC_TOP) idac = (uint8_t)(idac + 2);
        if (ir > OX_COARSE_HI) {
            if (idac_ir > OX_IDAC_TOP) done = true;
            else idac_ir = (uint8_t)(idac_ir + 2);
        } else if (red <= OX_COARSE_HI) {
            fine = true;
        }
        if (!done && !fine && (idac_ir > OX_IDAC_TOP || idac > OX_IDAC_TOP)) done = true;
        if (fine) st = ST_OX3;
    } else {                                /* ST_OX3 */
        if (red > CAL_HI) { if (idac <= OX_IDAC_TOP) idac++; }
        else if (red < CAL_LO && idac) idac--;
        if (ir > CAL_HI) { if (idac_ir <= OX_IDAC_TOP) idac_ir++; }
        else if (ir < CAL_LO && idac_ir) idac_ir--;
        /* both results inside the window as they were read (stock 0x07fc55d6: 150001..349999), or an offset at its end */
        if (red - 150001u < 199999u && ir - 150001u < 199999u) done = true;
        else if (idac_ir > OX_IDAC_TOP || idac > OX_IDAC_TOP) done = true;
    }
    if (done) { ox_done(); return; }
    ox_apply(2);
}

void pk_ppg_ox_offsets(uint8_t *red, uint8_t *ir) { *red = idac; *ir = idac_ir; }

uint8_t pk_ppg_read_ox(int32_t *red, int32_t *ir, uint8_t max)
{
    if (st < ST_OX0 || st > ST_OXRUN) return 0;
    wr(0x35, 0x08); wr(0x35, 0x00);
    if (st != ST_OXRUN) {
        ox_cal_step();
        if (st != ST_OXRUN) return 0;       /* stock reads the FIFO in the pass that ends the calibration */
    }
    uint8_t words = rd(0x40);
    uint8_t n = 0;
    bool out = false;
    stats.last_count = words;
    if (words > stats.max_count) stats.max_count = words;
    while (words && n < max) {
        uint8_t k = words > 12 ? 12 : words;
        uint8_t b[36];
        if (!ring_i2c_read(ADDR, 0x41, b, (uint8_t)(k * 3))) break;
        words = (uint8_t)(words - k);
        for (uint8_t i = 0; i < k; i++) {
            const uint8_t *w = b + 3 * i;
            int32_t v = (int32_t)(w[0] | (w[1] << 8) | ((uint32_t)(w[2] & 0x1f) << 16));
            if (w[2] & 0x10) v |= (int32_t)0xFFE00000;
            uint8_t tag = (uint8_t)((w[2] >> 5) & 3);
            if (stats.words < 0xFFFF) stats.words++;
            stats.tags |= (uint8_t)(1u << tag);
            /* a frame is four words, one from each phase; a phase seen twice starts a new frame */
            if (ox_mask & (1u << tag)) ox_mask = 0;
            ox_mask |= (uint8_t)(1u << tag);
            if (tag == 0) ox_w[0] = v; else if (tag == 1) ox_w[1] = v; else if (tag == 3) ox_w[2] = v;
            if (ox_mask != 0x0f) continue;
            ox_mask = 0;
            stats.green = (uint32_t)ox_w[2];
            /* no finger (stock 0x07fc5838): the infrared result, with its offset put back, hardly above the dark one */
            if ((int32_t)idac_ir * OX_WORN_STEP + ox_w[2] - ox_w[0] < OX_WORN_MIN) { pk_ppg_stop(); off_reason = PK_OFF_OX; return n; }
            if (ox_w[1] < (int32_t)RUN_LO || ox_w[1] > (int32_t)RUN_HI || ox_w[2] < (int32_t)RUN_LO || ox_w[2] > (int32_t)RUN_HI)
                out = true;
            if (n < max) { red[n] = ox_w[1]; ir[n] = ox_w[2]; n++; }
        }
    }
    /* a result outside 100000..400000 in three passes running: search the offsets again (stock 0x07fc58a4) */
    if (!out) {
        out_cnt = 3;
    } else if (--out_cnt == 0) {
        out_cnt = 3;
        WR_TABLE(ppg_cal_start);
        st = ST_OX2;
        ox_mask = 0;
        ox_apply(2);
        if (stats.recals < 255) stats.recals++;
    }
    return n;
}

/* One calibration step (stock 0x07fc539a-0x07fc563c). */
static void cal_step(void)
{
    uint32_t green, dark;
    if (st == ST_CAL0) {                    /* stock writes the probe settings once more and waits a tick */
        wr(0x28, led); wr(0x2e, idac); wr(0x2f, idac_dark); wr(0x1e, ON_PROBE); wr(0x1f, ON_PROBE);
        st = ST_CAL1;
        return;
    }
    if (!phases(&green, &dark)) return;
    stats.green = green;
    if (st == ST_CAL1) {
        stats.probe_green = green; stats.probe_dark = dark;
        if (light_check) {
            uint32_t r = green > dark ? green - dark : 0;
            probe_result(r, false);
            if (probe_n == 0 || r < wp.green_reflect) wp.green_reflect = r;
            if (dark > wp.dark) wp.dark = dark;                    /* the infrared probe's dark too */
            if (++probe_n < PROBE_RESULTS) return;                 /* the same probe settings, the next result */
            probe_n = 0;
            uint8_t off = probe_off(PROBE_RESULTS) ? PK_OFF_DIM : PK_OFF_NONE;
            if (off && light_veto) { pk_ppg_stop(); off_reason = off; return; }  /* no finger: the green light goes out */
            if (off && !wear.said) wear.said = off;                /* 1.219: noted, and the reading goes on */
        }
        idac_dark = dark > DARK_KNEE ? (uint8_t)((dark - DARK_KNEE) / 10000u) : 0;
        led = LED_MAX;
        if (dark + 128u < green) {
            uint32_t resp = ((green - dark) / 64u) & 0xFFFFu;       /* the finger's response to the probe */
            if (resp) {
                uint32_t l = ((uint32_t)idac_dark * 5000u + 50000u) / resp;
                led = (uint8_t)(l > LED_MAX ? LED_MAX : l);
            }
        }
        idac = IDAC_START;
        /* stock's order; all five must be acknowledged (never the probe's LED current with the long on-time) */
        for (uint8_t i = 0; i < 3; i++) {
            if (wr(0x28, led) && wr(0x2e, idac) && wr(0x2f, idac_dark) && wr(0x1e, ON_RUN) && wr(0x1f, ON_RUN)) {
                st = ST_CAL2;
                return;
            }
        }
        pk_ppg_stop();                      /* the sensor stopped answering: end the reading with the LED off */
        return;
    }
    /* ST_CAL2: step the green offset until the result is inside the window */
    if (green > CAL_HI) {
        if (idac > IDAC_MAX) { cal_done(); return; }
        idac++;
    } else if (green >= CAL_LO || idac == 0) {
        cal_done();
        return;
    } else {
        idac--;
    }
    wr(0x2e, idac);
}

uint8_t pk_ppg_read(int32_t *ch0, int32_t *ch1, uint8_t max)
{
    if (st == ST_WP0 || st == ST_WP1) { wr(0x35, 0x08); wr(0x35, 0x00); wear_probe_step(); return 0; }
    if (st == ST_OFF || st >= ST_LIGHT) return 0;
    /* stock reads some registers back through 0x35 = 8 on every pass (0x07fc4bcc) and leaves 0x35 at 0 */
    wr(0x35, 0x08); wr(0x35, 0x00);
    if (st != ST_RUN) { cal_step(); return 0; }
    /* watch the level (stock 0x07fc5894): three results in a row outside the window start a new offset search */
    uint32_t green, dark;
    if (phases(&green, &dark)) {
        stats.green = green;
        if (green < RUN_LO || green > RUN_HI) {
            if (--out_cnt == 0) {
                WR_TABLE(ppg_cal_start);
                if (stats.recals < 255) stats.recals++;
                if (light_veto) {
                    /* 1.215: the wear probe again from the start (infrared, then green), so a ring taken off
                     * mid-reading is found within about a second (pk_ppg.h) */
                    wear_probe_start();
                    return 0;
                }
                wr(0x2e, idac);
                st = ST_CAL2;
                return 0;
            }
        } else {
            out_cnt = 3;
        }
    }
    uint8_t words = rd(0x40);
    uint8_t n = 0;
    stats.last_count = words;
    if (words > stats.max_count) stats.max_count = words;
    while (words && n < max) {
        uint8_t k = words > 12 ? 12 : words;          /* stock reads at most 12 words (36 bytes) at a time */
        uint8_t b[36];
        if (!ring_i2c_read(ADDR, 0x41, b, (uint8_t)(k * 3))) break;
        words = (uint8_t)(words - k);
        for (uint8_t i = 0; i < k; i++) {
            const uint8_t *w = b + 3 * i;
            int32_t v = (int32_t)(w[0] | (w[1] << 8) | ((uint32_t)(w[2] & 0x1f) << 16));
            if (w[2] & 0x10) v |= (int32_t)0xFFE00000;
            uint8_t tag = (uint8_t)((w[2] >> 5) & 3);
            if (stats.words < 0xFFFF) stats.words++;
            stats.tags |= (uint8_t)(1u << tag);
            /* frames are pairs of words from two channels (the lower channel number is channel 0) */
            if (!have0 || tag == tag0) { pend0 = v; tag0 = tag; have0 = 1; continue; }
            if (n < max) {
                if (tag0 < tag) { ch0[n] = pend0; ch1[n] = v; } else { ch0[n] = v; ch1[n] = pend0; }
                n++;
            }
            have0 = 0;
        }
    }
    return n;
}
