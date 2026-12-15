#ifndef KE_MSG_H
#define KE_MSG_H
#include <stdint.h>
#include "suotar_stub.h"
typedef uint16_t ke_msg_id_t;
typedef uint16_t ke_task_id_t;
void ke_msg_send(void const *param);
#endif
