#ifndef PK_SUOTA_H
#define PK_SUOTA_H
/* Called on disconnect when suota_state.reboot_requested is set: installs a verified staged image, then resets. */
void pk_suota_finish(void);
/* Called on any other disconnect: forgets a transfer in progress. */
void pk_suota_on_link_lost(void);
#endif
