#include "ring_motion.h"

#include "arch.h"
#include "gpio.h"
#include "user_periph_setup.h"

#define ACCEL_ADDR 0x18

static uint8_t accel_variant;
static uint8_t last_overrun;        /* the last FIFO read found it overrun (read in the same tick: needs no retention) */

static void i2c_delay(void)
{
    arch_asm_delay_us(2);
}

static void sda(bool high)
{
    if (high) {
        GPIO_SetActive(RING_I2C_SDA_PORT, RING_I2C_SDA_PIN);
    } else {
        GPIO_SetInactive(RING_I2C_SDA_PORT, RING_I2C_SDA_PIN);
    }
}

static void scl(bool high)
{
    if (high) {
        GPIO_SetActive(RING_I2C_SCL_PORT, RING_I2C_SCL_PIN);
    } else {
        GPIO_SetInactive(RING_I2C_SCL_PORT, RING_I2C_SCL_PIN);
    }
}

static void i2c_start(void)
{
    sda(true); scl(true); i2c_delay();
    sda(false); i2c_delay();
    scl(false);
}

static void i2c_stop(void)
{
    sda(false); i2c_delay();
    scl(true); i2c_delay();
    sda(true); i2c_delay();
}

static bool sw_i2c_write_byte(uint8_t value)
{
    uint8_t bit;
    for (bit = 0; bit < 8; ++bit) {
        sda((value & 0x80) != 0);
        i2c_delay();
        scl(true); i2c_delay();
        scl(false);
        value <<= 1;
    }

    GPIO_ConfigurePin(RING_I2C_SDA_PORT, RING_I2C_SDA_PIN, INPUT_PULLUP, PID_GPIO, true);
    i2c_delay();
    scl(true); i2c_delay();
    bool ack = !GPIO_GetPinStatus(RING_I2C_SDA_PORT, RING_I2C_SDA_PIN);
    scl(false);
    GPIO_ConfigurePin(RING_I2C_SDA_PORT, RING_I2C_SDA_PIN, OUTPUT, PID_GPIO, true);
    return ack;
}

static uint8_t sw_i2c_read_byte(bool ack)
{
    uint8_t value = 0;
    uint8_t bit;
    GPIO_ConfigurePin(RING_I2C_SDA_PORT, RING_I2C_SDA_PIN, INPUT_PULLUP, PID_GPIO, true);
    for (bit = 0; bit < 8; ++bit) {
        value <<= 1;
        scl(true); i2c_delay();
        if (GPIO_GetPinStatus(RING_I2C_SDA_PORT, RING_I2C_SDA_PIN)) {
            value |= 1;
        }
        scl(false); i2c_delay();
    }
    GPIO_ConfigurePin(RING_I2C_SDA_PORT, RING_I2C_SDA_PIN, OUTPUT, PID_GPIO, true);
    sda(!ack);
    scl(true); i2c_delay();
    scl(false);
    sda(true);
    return value;
}

bool ring_i2c_write(uint8_t addr, uint8_t reg, uint8_t value)
{
    bool ok;
    i2c_start();
    ok = sw_i2c_write_byte((addr << 1) | 0);
    ok = sw_i2c_write_byte(reg) && ok;
    ok = sw_i2c_write_byte(value) && ok;
    i2c_stop();
    return ok;
}

bool ring_i2c_read(uint8_t addr, uint8_t reg, uint8_t *data, uint8_t length)
{
    uint8_t i;
    bool ok;
    i2c_start();
    ok = sw_i2c_write_byte((addr << 1) | 0);
    ok = sw_i2c_write_byte(reg) && ok;
    i2c_start();
    ok = sw_i2c_write_byte((addr << 1) | 1) && ok;
    for (i = 0; i < length; ++i) {
        data[i] = sw_i2c_read_byte(i + 1 < length);
    }
    i2c_stop();
    return ok;
}

static bool accel_write(uint8_t reg, uint8_t value) { return ring_i2c_write(ACCEL_ADDR, reg, value); }
static bool accel_read(uint8_t reg, uint8_t *data, uint8_t length) { return ring_i2c_read(ACCEL_ADDR, reg, data, length); }

static bool write_table(const uint8_t *pairs)
{
    bool ok = true;
    while (pairs[0] != 0xff || pairs[1] != 0xff) {
        ok = accel_write(pairs[0], pairs[1]) && ok;
        pairs += 2;
    }
    return ok;
}

bool ring_accel_init(void)
{
    static const uint8_t reset_table[] = {
        0x68, 0xa5, 0x24, 0x80, 0xff, 0xff
    };
    static const uint8_t config_table[] = {
        0x57, 0x08, 0x2e, 0x00, 0x20, 0x47, 0x23, 0xa8,
        0x24, 0x4e, 0x2e, 0x9f, 0x21, 0x82, 0x36, 0x03,
        0x37, 0x02, 0x34, 0x0a, 0xff, 0xff
    };
    uint8_t value = 0;

    if (!accel_read(0x0f, &value, 1) || value != 0x11) {
        accel_variant = 0;
        return false;
    }
    accel_read(0x70, &value, 1);
    accel_variant = (value == 0x28) ? 3 : 2;

    if (!write_table(reset_table)) {
        return false;
    }
    arch_asm_delay_us(10000);
    if (accel_variant != 3) {
        accel_write(0x1e, 0x05);
    }
    return write_table(config_table);
}

uint8_t ring_accel_variant(void)
{
    return accel_variant;
}

/*
 * 1.214: the output rate, 50 or 100 readings a second (ring spells, only while the phone has armed them). CTRL_REG1
 * keeps everything ring_accel_init wrote but the rate nibble (0x47: 50 Hz, 0x57: 100 Hz; X, Y, Z on, normal power).
 * The FIFO is restarted afterwards so that it never holds readings of both rates.
 */
bool ring_accel_set_rate(bool fast)
{
    bool ok = accel_write(0x20, fast ? 0x57 : 0x47);
    ok = accel_write(0x2e, 0x00) && ok;
    ok = accel_write(0x2e, 0x9f) && ok;
    return ok;
}

bool ring_accel_overrun(void)
{
    return last_overrun != 0;
}

uint8_t ring_accel_read_fifo(ring_sample_t *samples, uint8_t capacity)
{
    uint8_t source = 0;
    uint8_t raw[6];
    uint8_t count;
    uint8_t read_count = 0;

    last_overrun = 0;
    if (!accel_read(0x2f, &source, 1)) {
        return 0;
    }
    last_overrun = (source & 0x40) != 0;
    count = source & 0x1f;
    if ((source & 0x40) != 0) {
        count = 32;                 /* overrun: the FIFO is full; read it rather than drop it */
    } else if ((source & 0x20) != 0) {
        count = 0;                  /* empty */
    }
    while (count-- && read_count < capacity) {
        if (!accel_read(0xa8, raw, sizeof(raw))) {
            break;
        }
        samples[read_count].x = (int16_t)((uint16_t)raw[0] | ((uint16_t)raw[1] << 8));
        samples[read_count].y = (int16_t)((uint16_t)raw[2] | ((uint16_t)raw[3] << 8));
        samples[read_count].z = (int16_t)((uint16_t)raw[4] | ((uint16_t)raw[5] << 8));
        ++read_count;
    }

    if ((source & 0x40) != 0) {            /* re-arm the FIFO after an overrun */
        accel_write(0x2e, 0x00);
        accel_write(0x2e, 0x9f);
    }
    return read_count;
}
