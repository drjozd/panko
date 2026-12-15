/*
 * Trial boot: a safety net for a new image.
 *
 * The vendor bootloader starts the image in the slot at 0x10000 whenever its CRC is right, even if the image then
 * hangs; it falls back to the factory firmware at 0x4000 (V1.101, which takes updates like stock) only when the slot
 * is invalid. So each new image is on trial until a phone has sent it a command (an OS reconnect alone doesn't count:
 * a command proves the write path the escape hatch and updates depend on):
 *   - every start before that counts one attempt (a flash byte cleared in the trial sector);
 *   - with no command within PK_TRIAL_WINDOW_MS of a start, the firmware restarts itself (one more attempt), even
 *     while connected (a link whose command writes don't arrive must not hold the image on trial forever);
 *   - a crash or hang ends in a watchdog or fault reset, which is one more attempt too;
 *   - after PK_TRIAL_ATTEMPTS unconfirmed starts, the next start clears the slot's valid flag (0xAA -> 0x00 at 0x10002, a
 *     flash write that only clears bits, no erase) and restarts: the bootloader then starts the factory firmware,
 *     from which an update puts V124/V125 back.
 * The first command confirms the image for good; a new image (a different CRC in the slot header) starts a new
 * trial. Escape hatch: command `b9 46 41 43` ("FAC") falls back to the factory firmware on purpose.
 *
 * Trial sector: flash 0x64000 (the sector after the two logs: minute log 0x51000-0x60FFF, rest blocks 0x61000-0x63FFF).
 *   0x00 u32 magic 'PKT1' (written last)   0x04 u32 CRC of the image on trial   0x08 u32 ~CRC
 *   0x10..0x2F  one byte per start, cleared to 0x00     0x40 u32 'CONF' when a phone has sent a command
 * Falling back erases the trial sector (before clearing the flag), so the same build installed again
 * from the factory firmware gets a fresh trial.
 */
#ifndef PK_TRIAL_H
#define PK_TRIAL_H
#include <stdint.h>

#define PK_TRIAL_SECTOR 0x64000u
#define PK_TRIAL_ATTEMPTS 4
#define PK_TRIAL_WINDOW_MS (5u * 60u * 1000u)

/* Call once per power-on, after the SPI pins are set up (from periph_init). Doesn't return when it falls back. */
void pk_trial_boot(void);
/* 1 when the image in the slot has been confirmed (or the trial can't run, e.g. flash unreadable). */
int pk_trial_confirmed(void);
/* A phone sent a command: confirm the image (writes flash; call from normal app context). */
void pk_trial_confirm(void);
/* Clear the slot's valid flag and restart into the factory firmware. Returns -1 (and keeps running) only if the
 * flag could not be cleared. */
int pk_trial_fall_back(void);
#endif
