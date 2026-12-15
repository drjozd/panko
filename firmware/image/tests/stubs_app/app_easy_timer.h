#ifndef APP_EASY_TIMER_H
#define APP_EASY_TIMER_H
#include <stdint.h>
typedef uint8_t timer_hnd;
#define EASY_TIMER_INVALID_TIMER ((timer_hnd)0)
timer_hnd app_easy_timer(uint32_t delay, void (*fn)(void));
void app_easy_timer_cancel(timer_hnd h);
#endif
