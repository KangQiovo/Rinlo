#ifndef RINLO_CHAT_GIF_OPTIMIZER_H
#define RINLO_CHAT_GIF_OPTIMIZER_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

/* Output is private scratch space. False tells the caller to retain the source file. */
bool rinlo_gif_optimize(int input_fd, int output_fd, uint64_t max_output_bytes);

/* Normalized crop after clockwise quarter-turns and optional horizontal mirroring. */
size_t rinlo_gif_edit(const uint8_t *source, size_t length, uint8_t *output, size_t capacity,
                      const float bounds[4], int turns, bool mirrored, const float *color_matrix);

#endif
