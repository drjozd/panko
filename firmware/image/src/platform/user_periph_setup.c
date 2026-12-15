#include "rwip_config.h"
#include "datasheet.h"
#include "user_periph_setup.h"
#include "co_bt.h"
#include "pk_trial.h"
#include "system_library.h"
#include "gpio.h"
#include "syscntl.h"

#if defined(CFG_SPI_FLASH_ENABLE)
#include "spi.h"
#include "spi_flash.h"
#endif

#if DEVELOPMENT_DEBUG
void GPIO_reservations(void)
{
    RESERVE_GPIO(FLASH_CS,  SPI_EN_PORT,  SPI_EN_PIN,  PID_SPI_EN);
    RESERVE_GPIO(FLASH_CLK, SPI_CLK_PORT, SPI_CLK_PIN, PID_SPI_CLK);
    RESERVE_GPIO(FLASH_DO,  SPI_DO_PORT,  SPI_DO_PIN,  PID_SPI_DO);
    RESERVE_GPIO(FLASH_DI,  SPI_DI_PORT,  SPI_DI_PIN,  PID_SPI_DI);
    RESERVE_GPIO(RING_SDA, RING_I2C_SDA_PORT, RING_I2C_SDA_PIN, PID_GPIO);
    RESERVE_GPIO(RING_SCL, RING_I2C_SCL_PORT, RING_I2C_SCL_PIN, PID_GPIO);
}
#endif

#if defined(CFG_SPI_FLASH_ENABLE)
static const spi_cfg_t spi_cfg = {
    .spi_ms = SPI_MS_MODE,
    .spi_cp = SPI_CP_MODE,
    .spi_speed = SPI_SPEED_MODE,
    .spi_wsz = SPI_WSZ,
    .spi_cs = SPI_CS,
    .cs_pad.port = SPI_EN_PORT,
    .cs_pad.pin = SPI_EN_PIN,
};

static const spi_flash_cfg_t spi_flash_cfg = {
    .chip_size = SPI_FLASH_DEV_SIZE,
};
#endif

void set_pad_functions(void)
{
#if defined(CFG_SPI_FLASH_ENABLE)
    GPIO_ConfigurePin(SPI_EN_PORT, SPI_EN_PIN, OUTPUT, PID_SPI_EN, true);
    GPIO_ConfigurePin(SPI_CLK_PORT, SPI_CLK_PIN, OUTPUT, PID_SPI_CLK, false);
    GPIO_ConfigurePin(SPI_DO_PORT, SPI_DO_PIN, OUTPUT, PID_SPI_DO, false);
    GPIO_ConfigurePin(SPI_DI_PORT, SPI_DI_PIN, INPUT, PID_SPI_DI, false);
#endif
    GPIO_ConfigurePin(RING_I2C_SDA_PORT, RING_I2C_SDA_PIN, OUTPUT, PID_GPIO, true);
    GPIO_ConfigurePin(RING_I2C_SCL_PORT, RING_I2C_SCL_PIN, OUTPUT, PID_GPIO, true);
    GPIO_ConfigurePin(GPIO_PORT_0, GPIO_PIN_6, INPUT, PID_ADC, false);
    GPIO_ConfigurePin(GPIO_PORT_0, GPIO_PIN_7, INPUT, PID_GPIO, false);
    GPIO_ConfigurePin(GPIO_PORT_0, GPIO_PIN_11, INPUT, PID_GPIO, false);
}

void periph_init(void)
{
    /* P0_0 doubles as the chip's hardware reset input; it is the flash's data-out line here. Stock turns the reset
     * function off first thing (0x07fc7142: HWR_CTRL_REG = 1). Without this, the first flash command resets the chip. */
    GPIO_Disable_HW_Reset();

    /* The ring's own Bluetooth address lives in flash at 0x3042 (the chip's OTP is blank); the vendor bootloader copies
     * it to RAM 0x07fc0112 before it starts the image, and stock reads it from there. Use it when it looks real, so
     * this firmware keeps the ring's address instead of the kit default. */
    {
        extern struct bd_addr dev_bdaddr;
        const volatile uint8_t *handed = (const volatile uint8_t *)0x07fc0112;
        uint8_t ones = 0xFF, zeros = 0;
        for (int i = 0; i < 6; i++) { ones &= handed[i]; zeros |= handed[i]; }
        if (ones != 0xFF && zeros != 0)
            for (int i = 0; i < 6; i++) dev_bdaddr.addr[i] = handed[i];
    }
    /* DA14535 shares the DA14531 power architecture.  In boost mode the
     * DCDC must supply VBAT_HIGH before the GPIOs and external flash are used. */
    syscntl_dcdc_turn_on_in_boost(SYSCNTL_DCDC_LEVEL_3V0);
    patch_func();

#if defined(CFG_SPI_FLASH_ENABLE)
    spi_flash_configure_env(&spi_flash_cfg);
    spi_initialize(&spi_cfg);
#endif

    set_pad_functions();
    GPIO_set_pad_latch_en(true);

    /* Once per power-on (periph_init also runs after every wake from sleep): the new-image safety net. */
    {
        static uint8_t trial_done __SECTION_ZERO("retention_mem_area0");
        if (!trial_done) {
            trial_done = 1;
            pk_trial_boot();
        }
    }
}
