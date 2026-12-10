#ifndef SMART_VNC_AUDIT_H
#define SMART_VNC_AUDIT_H
#include <stdint.h>
#include <stddef.h>
typedef struct audit_task audit_task;
audit_task *audit_open(const char *source, const char *output, int fps, int bitrate_kbps, const char *encoder);
int audit_run(audit_task *task);
void audit_cancel(audit_task *task);
void audit_progress(audit_task *task, int64_t values[4]);
const char *audit_error(audit_task *task);
void audit_close(audit_task *task);
int audit_verify(const char *path, int64_t expected_frames, int fixed_fps, int64_t values[5], char *error, size_t error_size);
audit_task *audit_live_open(int width, int height);
int audit_live_command(audit_task *task, const uint8_t *payload, size_t length, int64_t time_us);
int audit_live_frame(audit_task *task, uint32_t frame_id, int64_t time_us);
int audit_live_advance(audit_task *task, int64_t time_us, int finish);
int audit_live_output(audit_task *task, const uint8_t **data, size_t *length);
void audit_live_stats(audit_task *task, int64_t values[12]);
#endif
