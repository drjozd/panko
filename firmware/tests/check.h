/* A very small test framework: CHECK records failures and carries on, so one run shows every problem. */
#ifndef CHECK_H
#define CHECK_H
#include <stdio.h>
extern int check_failures;
#define CHECK(cond, ...) do { if (!(cond)) { check_failures++; printf("  FAIL %s:%d: ", __FILE__, __LINE__); printf(__VA_ARGS__); printf("\n"); } } while (0)
#endif
