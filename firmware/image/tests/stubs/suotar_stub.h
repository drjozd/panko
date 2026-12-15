#ifndef SUOTAR_STUB_H
#define SUOTAR_STUB_H
#include <stdint.h>
/* values copied from the kit (app_suotar.h, suotar.h, SDK 6.0.22) */
enum { SUOTAR_MEM_INT_SYSRAM = 0x00, SUOTAR_MEM_INT_RETRAM = 0x01, SUOTAR_MEM_I2C_EEPROM = 0x02, SUOTAR_MEM_SPI_FLASH = 0x03,
       SUOTAR_IMG_INT_SYSRAM = 0x10, SUOTAR_IMG_INT_RETRAM = 0x11, SUOTAR_IMG_I2C_EEPROM = 0x12, SUOTAR_IMG_SPI_FLASH = 0x13,
       SUOTAR_MEM_INVAL_DEV = 0x14, SUOTAR_REBOOT = 0xFD, SUOTAR_IMG_END = 0xFE, SUOTAR_MEM_SERVICE_EXIT = 0xFF };
enum { SUOTAR_SRV_STARTED = 0x01, SUOTAR_CMP_OK = 0x02, SUOTAR_SRV_EXIT = 0x03, SUOTAR_CRC_ERR = 0x04,
       SUOTAR_PATCH_LEN_ERR = 0x05, SUOTAR_EXT_MEM_WRITE_ERR = 0x06, SUOTAR_INT_MEM_ERR = 0x07, SUOTAR_INVAL_MEM_TYPE = 0x08, SUOTAR_APP_ERROR = 0x09,
       SUOTAR_IMG_STARTED = 0x10, SUOTAR_INVAL_IMG_BANK = 0x11, SUOTAR_INVAL_IMG_HDR = 0x12, SUOTAR_INVAL_IMG_SIZE = 0x13,
       SUOTAR_EXT_MEM_READ_ERR = 0x16 };
#define SUOTAR_START 1
#define SUOTAR_END 0
#define SUOTAR_IMAGE 1
#define SUOTAR_IS_FOR_IMAGE(m) ((((m) & 0x10) >> 4) == SUOTAR_IMAGE)
#define SUOTAR_READ_MEM_DEV_TYPE 0xFF000000
#define SUOTAR_READ_MEM_BASE_ADD 0x0000FFFF
#define SUOTA_OVERALL_PD_SIZE 0x200
#define RESET_AFTER_SUOTA_UPDATE 0x11111111
typedef struct {
    uint8_t mem_dev; uint32_t mem_base_add; uint32_t gpio_map; uint32_t new_patch_len; uint8_t suota_pd_idx;
    uint8_t suota_image_bank; uint32_t suota_block_idx; uint32_t suota_img_idx; uint8_t crc_calc;
    uint32_t suota_image_len; void (*status_ind_func)(const uint8_t); uint8_t reboot_requested;
} app_suota_state;
extern app_suota_state suota_state;
extern uint8_t suota_all_pd[SUOTA_OVERALL_PD_SIZE];
struct suotar_status_update_req { uint8_t status; };
struct suotar_patch_mem_info_update_req { uint32_t mem_info; };
struct suotar_db_cfg { uint8_t features; };
struct gapm_profile_task_add_cmd { uint8_t operation, sec_lvl; uint16_t prf_task_id, app_task, start_hdl; uint8_t param[8]; };
enum { SUOTAR_STATUS_UPDATE_REQ = 1, SUOTAR_PATCH_MEM_INFO_UPDATE_REQ = 2, GAPM_PROFILE_TASK_ADD_CMD = 3 };
enum { TASK_ID_SUOTAR = 1, TASK_APP = 2, TASK_GAPM = 3, GAPM_PROFILE_TASK_ADD = 4, GAP_INVALID_CONIDX = 0xFF };
void *test_alloc(int id, unsigned size);
void test_send(void *msg);
#define KE_MSG_ALLOC(id, dest, src, type) ((struct type *)test_alloc(id, sizeof(struct type)))
#define KE_MSG_ALLOC_DYN(id, dest, src, type, n) ((struct type *)test_alloc(id, sizeof(struct type) + (n)))
#define KE_MSG_SEND(m) test_send(m)
static inline int prf_get_task_from_id(int id) { return id; }
static inline int get_user_prf_srv_perm(int id) { (void)id; return 0; }
struct app_suotar_cb { void (*on_suotar_status_change)(const uint8_t); };
extern const struct app_suotar_cb user_app_suotar_cb;
#define CALLBACK_ARGS_1(cb, a) do { if (cb) (cb)(a); } while (0)
struct app_env_tag { uint8_t conidx; };
extern struct app_env_tag app_env[1];
void app_easy_gap_disconnect(uint8_t conidx);
void app_suotar_stop(void);
void app_suotar_reset(void);
void platform_reset(uint32_t code);
#endif
