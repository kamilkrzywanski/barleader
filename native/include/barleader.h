// SPDX-License-Identifier: Apache-2.0
#ifndef BARLEADER_H
#define BARLEADER_H

#include <stdint.h>

#if defined(_WIN32)
# if defined(BL_BUILD)
#  define BL_API __declspec(dllexport)
# else
#  define BL_API __declspec(dllimport)
# endif
#else
# define BL_API __attribute__((visibility("default")))
#endif

#ifdef __cplusplus
extern "C" {
#endif

/* Public C ABI. A breaking change requires a new major and new symbol names. */
#define BL_ABI_VERSION 1
BL_API int32_t bl_abi_version(void);

typedef struct bl_context bl_context;
enum { BL_OK = 0, BL_INVALID = -1, BL_TOO_LARGE = -2, BL_FAILURE = -3 };
enum { BL_FAST = 0, BL_QUICK = 1, BL_AGGRESSIVE = 2 };

/* Reuse a context across calls. Serialize all access to each context, including
 * destruction. Do not reuse a context across fork. Destroy once after use. */
BL_API int32_t bl_v1_create(bl_context **out);
BL_API int32_t bl_v1_destroy(bl_context *ctx);

/* Callbacks run synchronously on the calling thread. Copy any data you keep
 * before returning. Do not reenter this context or throw through the callback.
 * Format names are NUL-terminated ASCII. Text is UTF-8 with an explicit length.
 * xy consists of point_count pairs (x,y) in source pixels from the top left. */
typedef void (*bl_hit_fn)(void *user, const char *format,
                          const char *text, int32_t text_size,
                          const uint8_t *raw, int32_t raw_size,
                          int32_t orientation_degrees, double confidence,
                          const double *xy, int32_t point_count);

/* 8-bit grayscale, black = 0. size counts accessible bytes including padding.
 * stride >= width. Max 32,000,000 pixels. find_all is 0 or 1. timeout_ms is
 * a soft budget, 0 uses mode defaults. formats is "" for defaults or a comma-
 * separated list of Symbology names. Returns the hit count or a negative error. */
BL_API int32_t bl_v1_read(bl_context *ctx, const uint8_t *pixels, int32_t size,
                          int32_t width, int32_t height, int32_t stride,
                          int32_t mode, int32_t find_all, int32_t timeout_ms,
                          const char *formats, bl_hit_fn hit, void *user);

/* Same options, limits, callback and result as bl_v1_read. The input is
 * straight (unpremultiplied) 8-bit R, G, B, A in that byte order. Composite
 * alpha over white. stride is in bytes, at least 4 * width. Keep pixels valid
 * and unchanged until the call returns. The last row needs no trailing padding. */
BL_API int32_t bl_v1_read_rgba(bl_context *ctx, const uint8_t *pixels, int32_t size,
                               int32_t width, int32_t height, int32_t stride,
                               int32_t mode, int32_t find_all, int32_t timeout_ms,
                               const char *formats, bl_hit_fn hit, void *user);

typedef void (*bl_image_fn)(void *user, const uint8_t *pixels,
                            int32_t width, int32_t height);

/* BarcodeType name, UTF-8 text (1..8192 bytes), scale in pixels per module
 * (1..512). Returns BL_OK after one tightly packed grayscale image including
 * quiet zones, or a negative error. Output is limited to 32,000,000 pixels. */
BL_API int32_t bl_v1_write(bl_context *ctx, const char *format,
                           const char *text, int32_t text_size, int32_t scale,
                           bl_image_fn image, void *user);

#ifdef __cplusplus
}
#endif
#endif
