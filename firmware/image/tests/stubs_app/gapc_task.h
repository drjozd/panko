#ifndef GAPC_TASK_H
#define GAPC_TASK_H
#include <stdint.h>
struct gapc_connection_req_ind { uint16_t conhdl; };
struct gapc_disconnect_ind { uint16_t conhdl; uint8_t reason; };
#endif
