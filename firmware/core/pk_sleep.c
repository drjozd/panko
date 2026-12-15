#include "pk_sleep.h"

#define ASLEEP_MEAN 25              /* weighted mean movement of the nine-minute window at or below this: asleep */
#define DEEP_SUM 30                 /* a block asleep throughout whose movement adds up to this or less: deep */

static const uint8_t w[9] = {1, 1, 2, 3, 4, 3, 2, 1, 1};

uint8_t pk_sleep_block(const uint8_t *m, const uint8_t *off, uint8_t *codes)
{
    uint8_t n = 0;
    uint16_t total = 0;
    for (uint8_t i = 0; i < 15; i++) {
        codes[i] = 0;
        uint8_t c = m[4 + i];
        if (c != PK_SLEEP_NONE) total = (uint16_t)(total + c);
        if (off[i] || c == PK_SLEEP_NONE) continue;
        uint32_t sum = 0, wsum = 0;
        for (uint8_t k = 0; k < 9; k++) {
            uint8_t v = m[i + k];
            if (v == PK_SLEEP_NONE) continue;
            sum += (uint32_t)w[k] * v; wsum += w[k];
        }
        if (sum > ASLEEP_MEAN * wsum) continue;         /* wsum >= 4: the minute itself is known */
        codes[i] = PK_SLEEP_LIGHT;
        n++;
    }
    if (n == 15 && total <= DEEP_SUM)
        for (uint8_t i = 0; i < 15; i++) codes[i] = PK_SLEEP_DEEP;
    return n;
}
