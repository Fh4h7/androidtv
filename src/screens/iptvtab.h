#ifndef SB_IPTVTAB_H
#define SB_IPTVTAB_H
#include "core/app.h"
extern Screen iptvTabScreen;
void iptvtab_from_bar(void);                                   /* Down from the top bar: into the tab (its type buttons) */
int  iptvtab_row_items(const char *id, const Item **row);      /* the list on screen when it holds that channel: Live TV's line-up for zapping (0 none) */
#endif
