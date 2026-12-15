#include "pk_flick.h"
#include "pk_steps.h"               /* pk_isqrt */

#define Q16(mg) ((int32_t)(((uint32_t)(mg) * 8192u + 62u) / 125u))   /* mg to 1/65536 g, rounded */
#define SHORT_MS 20                 /* a lobe this short or shorter is a knock's jolt (or its ringing), not a move */
#define F_QUIET 1
#define F_LONG 2
#define F_MOVE 4

void pk_flick_defaults(pk_flick_cfg_t *c)
{
    c->a_min_mg = 1200; c->j_min_mg = 500; c->snap_mg = 1500;
    c->min_lobe_ms = 30; c->max_lobe_ms = 150; c->dom_x10 = 16;
    c->cool_10ms = 25; c->quiet_ms = 60;
    c->snap_pct = 60; c->shake_lobes = 3;
    c->settle_10ms = 10; c->snap_win_10ms = 25; c->shake_win_10ms = 60;
    c->quiet_10mg = 30; c->freeze_10mg = 30; c->tau_10ms = 40;
}

#define CLIP(v, lo, hi) do { if ((v) < (lo)) (v) = (lo); if ((v) > (hi)) (v) = (hi); } while (0)

void pk_flick_clip(pk_flick_cfg_t *c)
{
    CLIP(c->a_min_mg, 300, 6000);
    CLIP(c->j_min_mg, 100, 4000);
    CLIP(c->snap_mg, 500, 7000);
    CLIP(c->min_lobe_ms, 10, 100);
    CLIP(c->max_lobe_ms, c->min_lobe_ms + 10, 250);
    CLIP(c->dom_x10, 10, 50);
    CLIP(c->cool_10ms, 5, 100);
    CLIP(c->quiet_ms, 0, 200);
    CLIP(c->snap_pct, 20, 100);
    CLIP(c->shake_lobes, 3, PK_FLICK_GROUP);
    CLIP(c->settle_10ms, 5, 30);
    CLIP(c->snap_win_10ms, 5, 50);
    CLIP(c->shake_win_10ms, 20, 150);
    CLIP(c->quiet_10mg, 5, 100);
    CLIP(c->freeze_10mg, 10, 100);
    CLIP(c->tau_10ms, 10, 200);
}

void pk_flick_reset(pk_flick_t *f, const pk_flick_cfg_t *cfg, uint16_t fs)
{
    uint8_t *p = (uint8_t *)f;
    for (uint32_t i = 0; i < sizeof *f; i++) p[i] = 0;
    f->cfg = *cfg;
    pk_flick_clip(&f->cfg);
    f->fs = fs == 100 ? 100 : 50;
    f->dt_ms = (uint8_t)(1000u / f->fs);
    f->idx = 0xFFFFFFFFu;
    f->open_dir = PK_FLICK_NONE;
}

static int32_t iabs32(int32_t v) { return v < 0 ? -v : v; }
static uint32_t ms(const pk_flick_t *f, uint32_t readings) { return readings * f->dt_ms; }

uint8_t pk_flick_pose(int32_t x, int32_t y, int32_t z)
{
    int32_t v[3] = { x, y, z };
    uint8_t k = 0;
    for (uint8_t i = 1; i < 3; i++) if (iabs32(v[i]) > iabs32(v[k])) k = i;
    return (uint8_t)(k * 2 + (v[k] < 0 ? 1 : 0));
}

int pk_flick_busy(const pk_flick_t *f) { return f->open_dir != PK_FLICK_NONE || f->n_group; }

int pk_flick_claims(const pk_flick_t *f, uint32_t from)
{
    uint16_t now = (uint16_t)f->idx, back = (uint16_t)(now - (uint16_t)from);   /* readings kept are 16 bits */
    if (f->open_dir != PK_FLICK_NONE && ms(f, (uint16_t)(now - f->open_start) + 1u) > SHORT_MS) return 1;
    if ((f->flags & F_LONG) && (uint16_t)(f->long_end - (uint16_t)from) <= back) return 1;
    if ((f->flags & F_MOVE) && (uint16_t)(f->move_idx - (uint16_t)from) <= back) return 1;
    return 0;
}

static uint16_t q8(int32_t v16)
{
    int32_t v = (v16 + 128) >> 8;
    return (uint16_t)(v > 0xFFFF ? 0xFFFF : v < 0 ? 0 : v);
}

static uint32_t lobe_readings(uint16_t start, uint16_t end) { return (uint16_t)(end - start) + 1u; }

/* The open lobe has ended: into the group if it is strong (and the detector armed, for a group's first lobe). */
static void close_lobe(pk_flick_t *f, int armed)
{
    uint32_t len = ms(f, lobe_readings(f->open_start, f->open_end));
    if (len > SHORT_MS) { f->long_end = f->open_end; f->flags |= F_LONG; }
    /* peak >= a_min; jerk (g per 10 ms) >= j_min: jerk per reading x 10 / dt */
    int strong = (int32_t)f->open_peak * 256 >= Q16(f->cfg.a_min_mg)
                 && (int32_t)f->open_jerk * 256 * 10 >= Q16(f->cfg.j_min_mg) * (int32_t)f->dt_ms;
    if (!strong || len > f->cfg.max_lobe_ms) return;
    if (!f->n_group && !armed) return;
    if (!f->n_group) { f->group_start = f->open_start; f->first_other = f->open_other; }
    f->group_end = f->open_end;
    if (f->n_group >= PK_FLICK_GROUP) return;
    pk_flick_lobe_t *l = &f->group[f->n_group++];
    l->start = f->open_start; l->end = f->open_end; l->peak = f->open_peak; l->dir = f->open_dir;
}

static int event(pk_flick_t *f, pk_flick_event_t *ev, uint8_t prim, const pk_flick_lobe_t *l, uint8_t n)
{
    uint32_t dur = ms(f, lobe_readings(l->start, l->end));
    uint32_t s = (l->peak + 8u) / 16u;
    ev->prim = prim;
    ev->dir = l->dir;
    ev->strength = (uint8_t)(s > 255 ? 255 : s);
    ev->pose = f->group_pose;
    ev->dur_4ms = (uint8_t)(dur / 4u > 255 ? 255 : dur / 4u);
    ev->lobes = n;
    f->events++;
    f->cool = (uint8_t)((f->cfg.cool_10ms * 10u + f->dt_ms / 2u) / f->dt_ms + 1u);
    f->flags |= F_QUIET; f->quiet_run = 0;
    if (prim != PK_FLICK_KNOCK) { f->move_idx = (uint16_t)f->idx; f->flags |= F_MOVE; }
    return 1;
}

static int is_short(const pk_flick_t *f, const pk_flick_lobe_t *l) { return ms(f, lobe_readings(l->start, l->end)) <= SHORT_MS; }

static int decide(pk_flick_t *f, pk_flick_event_t *ev)
{
    const pk_flick_lobe_t *g = f->group;
    uint8_t n = f->n_group;
    /* shake: the longest chain of alternating lobes on one axis within the window (a jolt's ringing is no shake) */
    uint8_t best = 1, best_start = 0;
    for (uint8_t s = 0; s < n; s++) {
        if (is_short(f, &g[s])) continue;
        uint8_t c = 1;
        for (uint8_t k = (uint8_t)(s + 1); k < n; k++) {
            const pk_flick_lobe_t *a = &g[k - 1], *b = &g[k];
            if ((b->dir >> 1) != (a->dir >> 1) || (b->dir & 1) == (a->dir & 1) || is_short(f, b)
                || ms(f, (uint16_t)(b->end - g[s].start)) > f->cfg.shake_win_10ms * 10u) break;
            c++;
        }
        if (c > best) { best = c; best_start = s; }
    }
    if (best >= f->cfg.shake_lobes) return event(f, ev, PK_FLICK_SHAKE, &g[best_start], best);
    /* snap: out and back, both hard (nor a jolt's ringing) */
    if (n >= 2) {
        const pk_flick_lobe_t *a = &g[0], *b = &g[1];
        int32_t snap = Q16(f->cfg.snap_mg);
        if ((b->dir >> 1) == (a->dir >> 1) && (b->dir & 1) != (a->dir & 1)
            && (int32_t)a->peak * 256 >= snap && (int32_t)b->peak * 256 >= snap && !is_short(f, a) && !is_short(f, b)
            && (uint32_t)b->peak * 100u >= (uint32_t)f->cfg.snap_pct * a->peak
            && ms(f, (uint16_t)(b->start - a->end)) <= f->cfg.snap_win_10ms * 10u)
            return event(f, ev, PK_FLICK_SNAP, a, 2);
    }
    uint32_t dur = ms(f, lobe_readings(g[0].start, g[0].end));
    if (dur >= f->cfg.min_lobe_ms && dur <= f->cfg.max_lobe_ms
        && (uint32_t)g[0].peak * 10u >= (uint32_t)f->cfg.dom_x10 * f->first_other)
        return event(f, ev, PK_FLICK_FLICK, &g[0], n);
    uint8_t all_short = 1;
    for (uint8_t k = 0; k < n; k++) if (!is_short(f, &g[k])) all_short = 0;
    if (all_short) return event(f, ev, PK_FLICK_KNOCK, &g[0], n);
    f->rejects++;
    return 0;
}

static uint16_t u16abs(int32_t v16) { return q8(iabs32(v16)); }

int pk_flick_feed(pk_flick_t *f, int16_t x, int16_t y, int16_t z, uint8_t shift, pk_flick_event_t *ev)
{
    const pk_flick_cfg_t *c = &f->cfg;
    int32_t a8[3] = { x >> shift, y >> shift, z >> shift };
    int32_t l[3], d[3];
    f->idx++;
    uint16_t now = (uint16_t)f->idx;
    /* forget a lobe or move long past, before its 16-bit reading number could alias a recent one */
    if ((uint16_t)(now - f->long_end) > 30000u) f->flags &= (uint8_t)~F_LONG;
    if ((uint16_t)(now - f->move_idx) > 30000u) f->flags &= (uint8_t)~F_MOVE;
    if (!f->started) { for (int k = 0; k < 3; k++) f->g[k] = a8[k] * 256; f->started = 1; }
    /* gravity: follows the readings while their size is near 1 g */
    uint32_t n12 = pk_isqrt((uint32_t)(a8[0] * a8[0] + a8[1] * a8[1] + a8[2] * a8[2]) << 8);   /* 1/4096 g */
    if (iabs32((int32_t)n12 - 4096) * 16 <= Q16(c->freeze_10mg * 10u)) {
        int32_t den = (int32_t)c->tau_10ms * 10 + f->dt_ms;
        for (int k = 0; k < 3; k++) {
            int32_t e = (a8[k] * 256 - f->g[k]) * f->dt_ms;
            f->g[k] += (e + (e < 0 ? -den / 2 : den / 2)) / den;
        }
    }
    uint8_t back = (uint8_t)((300u / f->dt_ms + 1u) / 2u);       /* readings in 150 ms, rounded */
    uint8_t pose = pk_flick_pose(f->g[0], f->g[1], f->g[2]);
    uint8_t *h = &f->hist[f->hist_pos >> 1];
    *h = (uint8_t)((f->hist_pos & 1) ? (*h & 0x0f) | (pose << 4) : (*h & 0xf0) | pose);
    f->hist_pos = (uint8_t)((f->hist_pos + 1) % PK_FLICK_HIST);
    if (f->hist_n < back + 1) f->hist_n++;
    for (int k = 0; k < 3; k++) {
        l[k] = a8[k] * 256 - f->g[k];
        d[k] = l[k] - f->lprev[k] * 256;         /* change since the last reading */
        int32_t r = (l[k] + (l[k] < 0 ? -128 : 128)) / 256;
        f->lprev[k] = (int16_t)(r > 32767 ? 32767 : r < -32768 ? -32768 : r);
    }

    /* calm after an event re-arms the detector */
    int32_t max_abs = iabs32(l[0]);
    if (iabs32(l[1]) > max_abs) max_abs = iabs32(l[1]);
    if (iabs32(l[2]) > max_abs) max_abs = iabs32(l[2]);
    if (f->cool) f->cool--;
    if (f->flags & F_QUIET) {
        if (max_abs < Q16(c->quiet_10mg * 10u)) { if (f->quiet_run < 255) f->quiet_run++; } else f->quiet_run = 0;
        if (!f->cool && f->quiet_run && ms(f, f->quiet_run) >= c->quiet_ms) f->flags &= (uint8_t)~F_QUIET;
    }
    int armed = !(f->flags & F_QUIET) && !f->cool;

    /* lobes */
    int32_t a_min = Q16(c->a_min_mg);
    if (f->open_dir != PK_FLICK_NONE) {
        uint8_t ax = f->open_dir >> 1;
        int32_t v = l[ax];
        if ((f->open_dir & 1 ? -v : v) * 2 >= a_min) {
            f->open_end = now;
            if (u16abs(v) > f->open_peak) f->open_peak = u16abs(v);
            for (int k = 0; k < 3; k++) if (k != ax && u16abs(l[k]) > f->open_other) f->open_other = u16abs(l[k]);
            if (u16abs(d[ax]) > f->open_jerk) f->open_jerk = u16abs(d[ax]);
        } else {
            close_lobe(f, armed);
            f->open_dir = PK_FLICK_NONE;
        }
    }
    if (f->open_dir == PK_FLICK_NONE) {
        uint8_t ax = 0;
        for (uint8_t k = 1; k < 3; k++) if (iabs32(l[k]) > iabs32(l[ax])) ax = k;
        int32_t v = l[ax];
        if (iabs32(v) * 2 >= a_min) {
            f->open_dir = (uint8_t)(ax * 2 + (v < 0 ? 1 : 0));
            f->open_start = f->open_end = now;
            f->open_peak = u16abs(v);
            f->open_other = 0;
            for (int k = 0; k < 3; k++) if (k != ax && u16abs(l[k]) > f->open_other) f->open_other = u16abs(l[k]);
            f->open_jerk = u16abs(d[ax]);
            if (!f->n_group) {   /* the pose 150 ms back: the oldest kept */
                uint8_t o = (uint8_t)((f->hist_pos + PK_FLICK_HIST - f->hist_n) % PK_FLICK_HIST);
                f->group_pose = (uint8_t)((f->hist[o >> 1] >> ((o & 1) * 4)) & 0x0f);
            }
        }
    }
    /* decide a group once it has settled (or has gone on too long) */
    if (f->n_group && f->open_dir == PK_FLICK_NONE) {
        uint32_t since_last = ms(f, (uint16_t)(now - f->group_end)), length = ms(f, (uint16_t)(now - f->group_start));
        uint32_t settle = c->settle_10ms * 10u;
        if (since_last >= settle || length >= c->shake_win_10ms * 10u + settle) {
            int r = decide(f, ev);
            f->n_group = 0;
            return r;
        }
    }
    return 0;
}
