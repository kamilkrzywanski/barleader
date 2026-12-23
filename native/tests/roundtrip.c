// SPDX-License-Identifier: Apache-2.0
#include "barleader.h"
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

typedef struct {
    uint8_t *pixels;
    int32_t w, h;
} image;

static void save(void *user, const uint8_t *pixels, int32_t w, int32_t h) {
    image *out = (image *)user;
    out->w = w;
    out->h = h;
    out->pixels = (uint8_t *)malloc(w * h);
    assert(out->pixels);
    memcpy(out->pixels, pixels, w * h);
}

static void check(void *user, const char *format, const char *text, int32_t n,
                  const uint8_t *raw, int32_t size, int32_t angle, double confidence,
                  const double *points, int32_t count) {
    assert(strcmp(format, "QR_CODE") == 0);
    assert(n == 5 && !memcmp(text, "AB\0CD", 5));
    assert(size == 5 && !memcmp(raw, text, 5));
    assert(points && count == 4 && confidence > 0 && angle >= 0);
    ++*(int *)user;
}

int main(void) {
    bl_context *ctx = NULL;
    image qr = {0};
    int hits = 0;
    assert(bl_abi_version() == BL_ABI_VERSION);
    assert(bl_v1_create(&ctx) == BL_OK);
    assert(bl_v1_write(ctx, "EAN_13", "bad", 3, 3, save, &qr) == BL_INVALID);
    assert(bl_v1_write(ctx, "QR_CODE", "\xff", 1, 4, save, &qr) == BL_INVALID);
    assert(bl_v1_write(ctx, "QR_CODE", "AB\0CD", 5, 512, save, &qr) == BL_TOO_LARGE);
    assert(!qr.pixels);
    assert(bl_v1_write(ctx, "QR_CODE", "AB\0CD", 5, 5, save, &qr) == BL_OK);
    assert(bl_v1_read(ctx, qr.pixels, 1, qr.w, qr.h, qr.w, BL_FAST,
                      0, 0, "", check, &hits) == BL_INVALID);
    assert(bl_v1_read(ctx, qr.pixels, qr.w * qr.h, qr.w, qr.h, qr.w, BL_FAST,
                      0, 0, "QR_CODE", check, &hits) == 1);
    assert(hits == 1);
    free(qr.pixels);
    assert(bl_v1_destroy(ctx) == BL_OK);
    puts("C ABI round trip passed");
    return 0;
}
