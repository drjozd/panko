/*
 * Stand-ins for the vendor kit headers that pk_app.c and ring_motion.c include, so `make -C firmware appcheck` can
 * compile the application sources without the kit (a compile check and a size estimate, not a build). Searched before
 * ../stubs, whose stand-ins they reuse. Only what the sources use; nothing here runs on the ring.
 */
#ifndef RWIP_CONFIG_H
#define RWIP_CONFIG_H
#include <stdint.h>
#include <stdbool.h>
#include <string.h>
#define BLE_SUOTA_RECEIVER 1
#define __SECTION_ZERO(x) __attribute__((section(x)))
#define __ALIGNED(n) __attribute__((aligned(n)))
#endif
