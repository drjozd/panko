#include "pk_board.h"
#include "adc.h"
#include "gpio.h"
#include "ring_motion.h"
#include "pk_flash.h"
#include "otp_cs.h"

uint16_t pk_battery_mv(void)
{
    /* stock V114 0x07fc0b44: single-ended, input 2 (P0_6), sample time x2, 2x attenuator, oversampling 1 */
    adc_config_t cfg = {
        .input_mode = ADC_INPUT_MODE_SINGLE_ENDED,
        .input = ADC_INPUT_SE_P0_6,
        .smpl_time_mult = 2,
        .continuous = false,
        .interval_mult = 0,
        .input_attenuator = ADC_INPUT_ATTN_2X,
        .chopping = false,
        .oversampling = 1,
    };
    adc_offset_calibrate(ADC_INPUT_MODE_SINGLE_ENDED);
    adc_init(&cfg);
    uint16_t s = adc_correct_sample(adc_get_sample());
    adc_disable();
    return (uint16_t)(((uint32_t)s * 0x3f1ecu) / 0x137d9u);   /* stock's scale */
}

/*
 * The share of the charge left, from the voltage. Up to 4.10 V: fitted on the ring's discharge of 6-8 Dec 2026
 * (firmware 1.209, rest windows on; 55 h from 4.10 V to the brown-out at 21:27), as the share of that run's time
 * still to come when the voltage first reached each point. That run began after a short charge, at about 4.10 V.
 * After a full charge the ring stays above 4.10 V for another 12-18 h (11 Dec: 12 h at 100 % off the charger, and
 * the same on 22 Nov, 30 Nov, 3 Dec and 9 Dec), so 4.10 V is 79 % of a full charge (55 h of about 70 h) and the
 * points below are scaled to match. Above 4.10 V the level runs straight up to `top_mv`, the voltage a full charge
 * rests at (pk_app learns it after each long charge; PK_BATTERY_TOP_MV until then).
 * Stock's curve (0x07fc0c40: 3.45 V = 0, 3.87 V = 50 %, 4.10 V = 100 %) put the knee too low.
 */
static const uint16_t batt_mv[] = { 3450, 3600, 3700, 3745, 3785, 3830, 3870, 3915, 3960, 4010, 4055, 4100 };
static const uint8_t batt_pct[] = {    0,    2,    4,    6,   15,   25,   34,   46,   58,   64,   69,   79 };

uint8_t pk_battery_percent(uint16_t mv, uint16_t top_mv)
{
    const unsigned n = sizeof batt_mv / sizeof batt_mv[0];
    if (mv <= batt_mv[0]) return 0;
    for (unsigned i = 1; i < n; i++) {
        if (mv <= batt_mv[i]) {
            uint32_t span = batt_mv[i] - batt_mv[i - 1], into = mv - batt_mv[i - 1];
            return (uint8_t)(batt_pct[i - 1] + (into * (batt_pct[i] - batt_pct[i - 1]) + span / 2u) / span);
        }
    }
    if (top_mv <= batt_mv[n - 1] + 10u) top_mv = PK_BATTERY_TOP_MV;
    if (mv >= top_mv) return 100;
    uint32_t span = top_mv - batt_mv[n - 1], into = mv - batt_mv[n - 1];
    return (uint8_t)(batt_pct[n - 1] + (into * (100u - batt_pct[n - 1]) + span / 2u) / span);
}

bool pk_charging(void)
{
    return !GPIO_GetPinStatus(GPIO_PORT_0, GPIO_PIN_7);
}

void pk_probe(pk_probe_t *p)
{
    uint8_t v = 0;
    p->accel_id = ring_i2c_read(0x18, 0x0f, &v, 1) ? v : 0;
    v = 0;
    p->optical_id = ring_i2c_read(0x44, 0x00, &v, 1) ? v : 0;
    if (pk_flash_probe(p->jedec, &p->flash_status)) { p->jedec[0] = p->jedec[1] = p->jedec[2] = 0; p->flash_status = 0; }
}

void pk_chip_temp(uint16_t *cal, uint16_t *raw)
{
    /* as V120 (A0 10): the die sensor, ADC offsets back to 0x200, 128x hardware oversampling, one sample */
    adc_config_t cfg = {
        .input_mode = ADC_INPUT_MODE_SINGLE_ENDED,
        .input = ADC_INPUT_SE_TEMP_SENS,
        .smpl_time_mult = 5,
        .continuous = false,
        .interval_mult = 0,
        .input_attenuator = ADC_INPUT_ATTN_NO,
        .chopping = true,
        .oversampling = 7,
    };
    adc_init(&cfg);
    adc_reset_offsets();
    adc_set_oversampling(7);
    *raw = adc_get_sample();
    adc_temp_sensor_disable();
    adc_disable();
    *cal = otp_cs_get_adc_25_cal();
    if (*cal == 0) *cal = 44218;            /* what stock's adc_init found on the test ring (V120, 19 Nov) */
}
