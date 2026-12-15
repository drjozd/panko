#ifndef USER_CUSTS1_DEF_H
#define USER_CUSTS1_DEF_H

#include "attm_db_128.h"

#define RING_SERVICE_UUID        0x56ff
#define RING_COMMAND_UUID        0x33f3
#define RING_MOTION_UUID         0x33f4
#define RING_PACKET_LENGTH       20

enum {
    RING_IDX_SVC = 0,
    RING_IDX_COMMAND_CHAR,
    RING_IDX_COMMAND_VAL,
    RING_IDX_MOTION_CHAR,
    RING_IDX_MOTION_VAL,
    RING_IDX_MOTION_NTF_CFG,
    CUSTS1_IDX_NB,
};

#endif
