/* Host-test stand-ins for the vendor kit headers pk_suota.c and pk_flash.c include. Only what they use. */
#ifndef RWIP_CONFIG_H
#define RWIP_CONFIG_H
#include <stdint.h>
#include <stdbool.h>
#include <string.h>
#define BLE_SUOTA_RECEIVER 1
#define __SECTION_ZERO(x)
#define __ALIGNED(n) __attribute__((aligned(n)))
#endif
