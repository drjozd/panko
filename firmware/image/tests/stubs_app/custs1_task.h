#ifndef CUSTS1_TASK_H
#define CUSTS1_TASK_H
#include <stdint.h>
#include <stdbool.h>
#include "ke_msg.h"
enum { CUSTS1_VAL_NTF_REQ = 0x5000, CUSTS1_VAL_NTF_CFM, CUSTS1_VAL_WRITE_IND, CUSTS1_VALUE_REQ_IND, CUSTS1_VALUE_REQ_RSP };
enum { TASK_ID_CUSTS1 = 0x40 };
#define PRF_CLI_START_NTF 0x0001
#define ATT_ERR_REQUEST_NOT_SUPPORTED 0x06
struct custs1_val_ntf_ind_req { uint8_t conidx; bool notification; uint16_t handle; uint16_t length; uint8_t value[]; };
struct custs1_val_write_ind { uint8_t conidx; uint16_t handle; uint16_t length; uint8_t value[]; };
struct custs1_value_req_ind { uint8_t conidx; uint16_t att_idx; };
struct custs1_value_req_rsp { uint8_t conidx; uint16_t att_idx; uint16_t length; uint8_t status; uint8_t value[]; };
#endif
