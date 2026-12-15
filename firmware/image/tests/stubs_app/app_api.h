#ifndef APP_API_H
#define APP_API_H
#include <stdint.h>
#include "gapc_task.h"
#include "suotar_stub.h"
struct bd_addr { uint8_t addr[6]; };
extern const struct bd_addr co_default_bdaddr;
void default_app_on_init(void);
void default_app_on_connection(uint8_t conidx, struct gapc_connection_req_ind const *param);
void default_app_on_disconnect(struct gapc_disconnect_ind const *param);
#endif
