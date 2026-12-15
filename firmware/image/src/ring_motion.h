#ifndef RING_MOTION_H
#define RING_MOTION_H

#include <stdbool.h>
#include <stdint.h>

typedef struct {
    int16_t x;
    int16_t y;
    int16_t z;
} ring_sample_t;

bool ring_accel_init(void);
uint8_t ring_accel_variant(void);
uint8_t ring_accel_read_fifo(ring_sample_t *samples, uint8_t capacity);
/* 1.214: 100 readings a second (fast) or the usual 50; the FIFO starts empty after a change. */
bool ring_accel_set_rate(bool fast);
/* The last ring_accel_read_fifo found the FIFO overrun (readings were lost). */
bool ring_accel_overrun(void);
/* The bit-banged I2C bus on P0_9 SDA / P0_8 SCL (accelerometer 0x18, optical sensor 0x44). */
bool ring_i2c_read(uint8_t addr, uint8_t reg, uint8_t *data, uint8_t length);
bool ring_i2c_write(uint8_t addr, uint8_t reg, uint8_t value);

#endif
