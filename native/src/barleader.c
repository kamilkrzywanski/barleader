// SPDX-License-Identifier: Apache-2.0
#define BL_BUILD
#include <stddef.h>
#include "barleader.h"
#include "blengine.h"

int32_t bl_abi_version(void) {
    return BL_ABI_VERSION;
}

/* The opaque context is the runtime handle itself. An attachment, in contrast,
 * belongs only to the OS thread making the current call. */
int32_t bl_v1_create(bl_context **out) {
    graal_isolate_t *isolate;
    graal_isolatethread_t *thread;
    if (!out) return BL_INVALID;
    *out = NULL;
    if (graal_create_isolate(NULL, &isolate, &thread)) return BL_FAILURE;
    if (graal_detach_thread(thread)) {
        graal_tear_down_isolate(thread);
        return BL_FAILURE;
    }
    *out = (bl_context *)isolate;
    return BL_OK;
}

int32_t bl_v1_destroy(bl_context *ctx) {
    graal_isolatethread_t *thread;
    if (!ctx) return BL_INVALID;
    if (graal_attach_thread((graal_isolate_t *)ctx, &thread)) return BL_FAILURE;
    return graal_tear_down_isolate(thread) ? BL_FAILURE : BL_OK;
}

int32_t bl_v1_read(bl_context *ctx, const uint8_t *pixels, int32_t size,
                   int32_t width, int32_t height, int32_t stride,
                   int32_t mode, int32_t find_all, int32_t timeout_ms,
                   const char *formats, bl_hit_fn hit, void *user) {
    graal_isolatethread_t *thread;
    if (!ctx) return BL_INVALID;
    if (graal_attach_thread((graal_isolate_t *)ctx, &thread)) return BL_FAILURE;
    int count = bl_engine_read(thread, (char *)pixels, size, width, height, stride,
                               mode, find_all, timeout_ms, (char *)formats, (void *)hit, user);
    return graal_detach_thread(thread) ? BL_FAILURE : count;
}

int32_t bl_v1_read_rgba(bl_context *ctx, const uint8_t *pixels, int32_t size,
                        int32_t width, int32_t height, int32_t stride,
                        int32_t mode, int32_t find_all, int32_t timeout_ms,
                        const char *formats, bl_hit_fn hit, void *user) {
    graal_isolatethread_t *thread;
    if (!ctx) return BL_INVALID;
    if (graal_attach_thread((graal_isolate_t *)ctx, &thread)) return BL_FAILURE;
    int count = bl_engine_rgba(thread, (char *)pixels, size, width, height, stride,
                               mode, find_all, timeout_ms, (char *)formats, (void *)hit, user);
    return graal_detach_thread(thread) ? BL_FAILURE : count;
}

int32_t bl_v1_write(bl_context *ctx, const char *format, const char *text, int32_t text_size,
                    int32_t scale, bl_image_fn image, void *user) {
    graal_isolatethread_t *thread;
    if (!ctx) return BL_INVALID;
    if (graal_attach_thread((graal_isolate_t *)ctx, &thread)) return BL_FAILURE;
    int status = bl_engine_write(thread, (char *)format, (char *)text, text_size, scale,
                                 (void *)image, user);
    return graal_detach_thread(thread) ? BL_FAILURE : status;
}
