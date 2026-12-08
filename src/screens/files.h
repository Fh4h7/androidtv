/* Local files: browse USB / internal storage and pick a video. */
#ifndef SB_FILES_H
#define SB_FILES_H
#include "core/app.h"
extern Screen filesScreen;
void files_from_bar(void);   /* Down from the top bar into the list */
/* a video's own subtitle files (same name, .srt / .vtt, same folder): count, paths in out */
int files_find_subs(const char *video, char (*out)[1024], int max);
#endif
