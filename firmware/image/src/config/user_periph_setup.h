#ifndef _USER_PERIPH_SETUP_H_
#define _USER_PERIPH_SETUP_H_

#include "gpio.h"
#include "spi.h"
#include "spi_flash.h"

/* Pin map recovered from the Anko/JRing V114 DA14535 firmware. */
#define SPI_EN_PORT              GPIO_PORT_0
#define SPI_EN_PIN               GPIO_PIN_1
#define SPI_CLK_PORT             GPIO_PORT_0
#define SPI_CLK_PIN              GPIO_PIN_4
#define SPI_DO_PORT              GPIO_PORT_0
#define SPI_DO_PIN               GPIO_PIN_0
#define SPI_DI_PORT              GPIO_PORT_0
#define SPI_DI_PIN               GPIO_PIN_3

#define SPI_MS_MODE              SPI_MS_MODE_MASTER
#define SPI_CP_MODE              SPI_CP_MODE_0
#define SPI_WSZ                  SPI_MODE_8BIT
#define SPI_CS                   SPI_CS_0
#define SPI_SPEED_MODE           SPI_SPEED_MODE_4MHz
#define SPI_FLASH_DEV_SIZE       ((256 * 1024) * 4)

/* The stock image drives this bus in software, not through the I2C block. */
#define RING_I2C_SDA_PORT        GPIO_PORT_0
/* Stock V114's bit-banged I2C (0x07fc4fbc-0x07fc5050) drives SDA on bit 9 and SCL on bit 8 of P0, and reads the
 * ACK by switching P0_09_MODE_REG (0x50003018) to input. The October build had them the other way round. */
#define RING_I2C_SDA_PIN         GPIO_PIN_9
#define RING_I2C_SCL_PORT        GPIO_PORT_0
#define RING_I2C_SCL_PIN         GPIO_PIN_8

/* P0_7 is the charger's status line (input, active low) and must never be driven: no LED or alert pins here. */

void periph_init(void);
void GPIO_reservations(void);
void set_pad_functions(void);

#endif
