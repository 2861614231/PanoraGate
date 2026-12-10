#ifndef SMART_RDP_GRAPHICS_H
#define SMART_RDP_GRAPHICS_H
#include <stddef.h>
#include <stdint.h>

typedef struct rdp_graphics rdp_graphics;
rdp_graphics *rdp_graphics_new(int width, int height);
void rdp_graphics_free(rdp_graphics *graphics);
int rdp_graphics_command(rdp_graphics *graphics, const uint8_t *data, size_t size);
int rdp_graphics_compose(rdp_graphics *graphics, uint8_t *bgra, int width, int height);
int rdp_graphics_commit(rdp_graphics *graphics);
int rdp_graphics_compose_committed(rdp_graphics *graphics, uint8_t *bgra, int width, int height);
void rdp_graphics_committed_dimensions(const rdp_graphics *graphics, int *width, int *height);
void rdp_graphics_stats(const rdp_graphics *graphics, int64_t values[4]);
void rdp_graphics_dimensions(const rdp_graphics *graphics, int *width, int *height);
const char *rdp_graphics_error(const rdp_graphics *graphics);
#endif
