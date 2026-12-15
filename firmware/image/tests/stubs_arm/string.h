/* For the size estimate (clang for the Cortex-M0+, no C library): the two functions the sources use. */
#ifndef STRING_H_STUB
#define STRING_H_STUB
#include <stddef.h>
void *memcpy(void *d, const void *s, size_t n);
void *memset(void *d, int c, size_t n);
#endif
