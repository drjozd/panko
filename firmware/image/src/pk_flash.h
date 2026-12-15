/*
 * SPI NOR flash driver: a C port of stock V114's driver at 0x07fc1aa0 (same commands, same order, watchdog
 * reloaded first, chip put back to deep power-down after every call). See docs/update-path.md.
 *
 * Writes and erases are refused outside the two areas this firmware owns:
 *   0x51000-0x60FFF  minute log (to 0x63FFF before firmware 1.209)
 *   0x61000-0x63FFF  rest-block log (core/pk_block.h)
 *   0x64000-0x64FFF  trial-boot record (pk_trial.h)
 *   0x65000-0x70FFF  update staging
 * The running image (0x10000-0x1BFFF) is written only by pk_flash_install(), and nothing below 0x10000 ever.
 */
#ifndef PK_FLASH_H
#define PK_FLASH_H

#include <stdint.h>

#define PK_FLASH_LOG_BASE 0x51000u
#define PK_FLASH_LOG_SECTORS 16u
#define PK_FLASH_BLOCK_BASE 0x61000u
#define PK_FLASH_BLOCK_SECTORS 3u
#define PK_FLASH_STAGE 0x65000u
#define PK_FLASH_STAGE_END 0x71000u
#define PK_FLASH_IMAGE 0x10000u
#define PK_FLASH_IMAGE_MAX 0xC000u        /* 48 KB: header + code */

int pk_flash_read(uint32_t addr, void *buf, uint32_t n);
int pk_flash_write(uint32_t addr, const void *buf, uint32_t n);
int pk_flash_erase(uint32_t addr, uint32_t n);      /* whole 4 KB sectors covering addr..addr+n-1 */
int pk_flash_erase_sector(uint32_t addr);           /* for pk_log */

/* Probe: JEDEC ID (9F) and status register (05). Read-only. */
int pk_flash_probe(uint8_t jedec[3], uint8_t *status);

/*
 * The install step, identical to stock: erase 0x10000-0x1BFFF, copy 48 x 1 KB from staging, write 0xAA at
 * 0x10002. The flag is written only when the copied code (code_len bytes after the header) has CRC32 `crc`.
 * Call only after pk_suota has verified the staged image. Returns 0 on success.
 */
int pk_flash_install(uint32_t code_len, uint32_t crc);

/* Clears the slot's valid flag (0xAA -> 0x00 at 0x10002, bits cleared only, no erase): the bootloader then starts
 * the factory firmware at 0x4000. The only other write this driver allows into the slot. */
int pk_flash_invalidate_slot(void);

#endif
