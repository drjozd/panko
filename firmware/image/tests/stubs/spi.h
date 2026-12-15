#ifndef SPI_H
#define SPI_H
#include <stdint.h>
typedef enum { SPI_MODE_8BIT = 0 } SPI_WSZ_MODE_CFG;
void spi_set_bitmode(SPI_WSZ_MODE_CFG m);
void spi_cs_low(void);
void spi_cs_high(void);
uint32_t spi_access(uint32_t v);
#endif
