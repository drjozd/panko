/* The trial-boot safety net (src/pk_trial.c) on the SPI NOR model from test_suota.c. */
#define main suota_main
#include "test_suota.c"
#undef main
#include "../src/pk_trial.h"

static int boot(void)          /* one power-on: returns 1 if the firmware restarted the chip */
{
    int before = resets;
    if (setjmp(reset_jump) == 0) pk_trial_boot();
    return resets > before;
}

int main(void)
{
    printf("trial\n");
    memset(nor, 0xFF, sizeof nor);
    /* a valid slot as an install leaves it: pQ, 0xAA, 0x00, CRC at 8 */
    const uint8_t hdr[12] = { 0x70, 0x51, 0xAA, 0x00, 0, 0, 0, 0, 0x11, 0x22, 0x33, 0x44 };
    memcpy(nor + 0x10000, hdr, sizeof hdr);
    asleep = 1;

    CHECK(!boot() && !pk_trial_confirmed(), "first start: on trial");
    CHECK(nor[0x64010] == 0 && nor[0x64011] == 0xFF, "first start: one attempt recorded");
    CHECK(!boot() && !boot(), "second and third start");
    CHECK(nor[0x64012] == 0 && nor[0x64013] == 0xFF, "three attempts recorded");
    CHECK(!boot(), "fourth start still runs");
    CHECK(nor[0x10002] == 0xAA, "slot still valid after four starts");
    CHECK(boot(), "fifth unconfirmed start: falls back (restart)");
    CHECK(nor[0x10002] == 0x00, "fifth start: slot flag cleared, so the bootloader starts the factory image");
    CHECK(memcmp(nor + 0x10000, "\x70\x51", 2) == 0 && nor[0x10008] == 0x11, "rest of the slot header untouched");
    CHECK(nor[0x64000] == 0xFF && nor[0x64010] == 0xFF, "falling back forgets the trial");

    /* the same build installed again from the factory firmware: a fresh trial, not an instant fall-back */
    nor[0x10002] = 0xAA;
    CHECK(!boot() && !pk_trial_confirmed(), "same build again: runs, on trial");
    CHECK(nor[0x10002] == 0xAA && nor[0x64010] == 0 && nor[0x64011] == 0xFF, "same build again: attempt 1");
    for (int i = 0; i < 3; i++) boot();

    /* falling back fails (the flag write doesn't take): keep running instead of restarting forever */
    drop_next_program = 1;
    CHECK(!boot(), "flag write fails: no restart");
    CHECK(nor[0x10002] != 0x00 && pk_trial_confirmed(), "flag write fails: keeps running without the net");
    CHECK(!boot() && !pk_trial_confirmed() && nor[0x64010] == 0, "next start: a fresh trial (the record was erased first)");
    for (int i = 0; i < 3; i++) boot();
    CHECK(boot() && nor[0x10002] == 0x00, "and after four more starts it falls back");

    /* a new image: new trial; a connection confirms it for good */
    memcpy(nor + 0x10000, hdr, sizeof hdr);   /* (the model's memcpy can set bits back, as an install would) */
    nor[0x10008] = 0x99;
    CHECK(!boot() && !pk_trial_confirmed(), "new image: new trial");
    CHECK(nor[0x64010] == 0 && nor[0x64011] == 0xFF, "new image: attempts start again");
    pk_trial_confirm();
    CHECK(pk_trial_confirmed(), "confirmed after a connection");
    for (int i = 0; i < 6; i++) CHECK(!boot() && pk_trial_confirmed(), "confirmed image: start %d stays", i);
    CHECK(nor[0x10002] == 0xAA, "confirmed image never falls back");

    /* started from somewhere else (slot flag not 0xAA): the trial stays out of the way */
    nor[0x10002] = 0x00;
    CHECK(!boot() && pk_trial_confirmed(), "not started from the slot: no trial");

    /* the escape hatch */
    nor[0x10002] = 0xAA;
    int r = 0;
    if (setjmp(reset_jump) == 0) pk_trial_fall_back(); else r = 1;
    CHECK(r && nor[0x10002] == 0x00, "escape hatch clears the flag and restarts");
    CHECK(lowest_write >= 0x10000 && sr_writes == 0, "no write below 0x10000, no status register write");
    printf(failures ? "trial: %d FAILED\n" : "trial: ok\n", failures);
    return failures != 0;
}
