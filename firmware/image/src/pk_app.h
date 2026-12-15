#ifndef PK_APP_H
#define PK_APP_H
#include "gapc_task.h"
#include "ke_msg.h"

void pk_app_on_init(void);
void pk_app_on_connect(uint8_t conidx, struct gapc_connection_req_ind const *param);
void pk_app_on_disconnect(struct gapc_disconnect_ind const *param);
void pk_app_adv_complete(const uint8_t status);
void pk_app_suotar_status(const uint8_t event);
void pk_app_catch_rest(ke_msg_id_t const msgid, void const *param, ke_task_id_t const dest_id, ke_task_id_t const src_id);
#endif
