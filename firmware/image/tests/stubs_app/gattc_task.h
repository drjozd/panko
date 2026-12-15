#ifndef GATTC_TASK_H
#define GATTC_TASK_H
#include <stdint.h>
#include "ke_msg.h"
enum { GATTC_EVENT_REQ_IND = 0x0c15, GATTC_EVENT_CFM };
struct gattc_event_ind { uint8_t operation; uint16_t length; uint16_t handle; uint8_t value[]; };
struct gattc_event_cfm { uint16_t handle; };
#endif
