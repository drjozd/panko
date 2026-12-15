#ifndef GPIO_H
#define GPIO_H
#include <stdint.h>
#include <stdbool.h>
typedef enum { GPIO_PORT_0 = 0 } GPIO_PORT;
typedef enum { GPIO_PIN_0 = 0, GPIO_PIN_1, GPIO_PIN_2, GPIO_PIN_3, GPIO_PIN_4, GPIO_PIN_5, GPIO_PIN_6, GPIO_PIN_7,
               GPIO_PIN_8, GPIO_PIN_9, GPIO_PIN_10, GPIO_PIN_11 } GPIO_PIN;
typedef enum { INPUT = 0, INPUT_PULLUP, INPUT_PULLDOWN, OUTPUT } GPIO_PUPD;
typedef enum { PID_GPIO = 0, PID_SPI_EN, PID_SPI_CLK, PID_SPI_DO, PID_SPI_DI, PID_ADC } GPIO_FUNCTION;
void GPIO_SetActive(GPIO_PORT port, GPIO_PIN pin);
void GPIO_SetInactive(GPIO_PORT port, GPIO_PIN pin);
bool GPIO_GetPinStatus(GPIO_PORT port, GPIO_PIN pin);
void GPIO_ConfigurePin(GPIO_PORT port, GPIO_PIN pin, GPIO_PUPD mode, GPIO_FUNCTION function, bool high);
#endif
