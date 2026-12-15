#include <stdint.h>
#include "co_utils.h"
#include "prf_types.h"
#include "attm_db_128.h"
#include "user_custs1_def.h"

static const uint16_t ring_service_uuid = RING_SERVICE_UUID;
static const uint16_t ring_command_uuid = RING_COMMAND_UUID;
static const uint16_t ring_motion_uuid = RING_MOTION_UUID;
static const uint16_t att_decl_svc = ATT_DECL_PRIMARY_SERVICE;
static const uint16_t att_decl_char = ATT_DECL_CHARACTERISTIC;
static const uint16_t att_desc_cfg = ATT_DESC_CLIENT_CHAR_CFG;

const uint8_t custs1_services[] = {RING_IDX_SVC, CUSTS1_IDX_NB};
const uint8_t custs1_services_size = ARRAY_LEN(custs1_services) - 1;
const uint16_t custs1_att_max_nb = CUSTS1_IDX_NB;

const struct attm_desc_128 custs1_att_db[CUSTS1_IDX_NB] = {
    [RING_IDX_SVC] = {
        (uint8_t *)&att_decl_svc, ATT_UUID_16_LEN, PERM(RD, ENABLE),
        sizeof(ring_service_uuid), sizeof(ring_service_uuid), (uint8_t *)&ring_service_uuid
    },
    [RING_IDX_COMMAND_CHAR] = {
        (uint8_t *)&att_decl_char, ATT_UUID_16_LEN, PERM(RD, ENABLE), 0, 0, NULL
    },
    [RING_IDX_COMMAND_VAL] = {
        (uint8_t *)&ring_command_uuid, ATT_UUID_16_LEN,
        PERM(WR, ENABLE) | PERM(WRITE_REQ, ENABLE) | PERM(WRITE_COMMAND, ENABLE),
        RING_PACKET_LENGTH, 0, NULL
    },
    [RING_IDX_MOTION_CHAR] = {
        (uint8_t *)&att_decl_char, ATT_UUID_16_LEN, PERM(RD, ENABLE), 0, 0, NULL
    },
    [RING_IDX_MOTION_VAL] = {
        (uint8_t *)&ring_motion_uuid, ATT_UUID_16_LEN,
        PERM(RD, ENABLE) | PERM(NTF, ENABLE),
        PERM(RI, ENABLE) | RING_PACKET_LENGTH, 0, NULL
    },
    [RING_IDX_MOTION_NTF_CFG] = {
        (uint8_t *)&att_desc_cfg, ATT_UUID_16_LEN,
        PERM(RD, ENABLE) | PERM(WR, ENABLE) | PERM(WRITE_REQ, ENABLE),
        sizeof(uint16_t), 0, NULL
    },
};
