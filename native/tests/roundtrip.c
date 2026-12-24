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

static void check_eci(void *user, const char *format, const char *text, int32_t n,
                      const uint8_t *raw, int32_t size, int32_t angle, double confidence,
                      const double *points, int32_t count) {
    assert(raw && size > 0 && points && count == 4 && confidence > 0 && angle >= 0);
    const char expected[] = "sample-\xc5\xbb\xc3\xb3\xc5\x82\xc4\x87";
    assert(!strcmp(format, "QR_CODE"));
    assert(n == (int32_t)sizeof(expected) - 1 && !memcmp(text, expected, n));
    ++*(int *)user;
}

/* QR version 1, ECI 4 (ISO-8859-2), generated independently of the SDK
 * with the Java writer. Skip padding bytes between rows, no trailing padding. */
static void read_eci(bl_context *ctx) {
    static const uint32_t rows[] = {
        0x1fc37f, 0x104c41, 0x17545d, 0x17555d, 0x175d5d, 0x105641, 0x1fd57f,
        0x001400, 0x17ca7c, 0x0d110f, 0x1e7549, 0x00bdf4, 0x1de988, 0x00106c,
        0x1fcb52, 0x1050f4, 0x175ace, 0x175aec, 0x1759e0, 0x104a1b, 0x1fd4ce,
    };
    enum { width = 105, stride = 112 };
    uint8_t data[stride * (width - 1) + width];
    memset(data, 0, sizeof(data));
    for (int y = 0; y < width; ++y) {
        for (int x = 0; x < width; ++x) {
            data[y * stride + x] = ((rows[y / 5] >> (20 - x / 5)) & 1) ? 0 : 255;
        }
    }
    int hits = 0;
    assert(bl_v1_read(ctx, data, sizeof(data), width, width, stride, BL_FAST,
                      0, 0, "QR_CODE", check_eci, &hits) == 1);
    assert(hits == 1);
}

/* Odd stride, no padding after the last row. The same QR must survive
 * transparent paper, translucent ink and two colours of equal gray level. */
static void read_rgba(bl_context *ctx, image qr) {
    int32_t stride = qr.w * 4 + 7;
    int32_t size = (qr.h - 1) * stride + qr.w * 4;
    uint8_t *pixels = malloc(size);
    assert(pixels);
    memset(pixels, 0x55, size);
    int hits = 0;
    assert(bl_v1_read_rgba(ctx, pixels, size - 1, qr.w, qr.h, stride, BL_FAST,
                           0, 0, "", check, &hits) == BL_INVALID);
    assert(bl_v1_read_rgba(ctx, pixels, size, qr.w, qr.h, 4 * qr.w - 1, BL_FAST,
                           0, 0, "", check, &hits) == BL_INVALID);
    assert(bl_v1_read_rgba(ctx, pixels, size, INT32_MAX, 1, stride, BL_FAST,
                           0, 0, "", check, &hits) == BL_INVALID);
    static const uint8_t ink[][4] = {{0, 0, 0, 190}, {220, 20, 20, 255}, {0, 0, 0, 0}};
    static const uint8_t paper[][4] = {{0, 0, 0, 0}, {20, 123, 20, 255}, {255, 255, 255, 0}};
    for (int k = 0; k < 3; ++k) {
        for (int y = 0; y < qr.h; ++y) {
            for (int x = 0; x < qr.w; ++x) {
                memcpy(pixels + y * stride + x * 4, qr.pixels[y * qr.w + x] ? paper[k] : ink[k], 4);
            }
        }
        int expected = k == 2 ? 0 : 1;
        hits = 0;
        assert(bl_v1_read_rgba(ctx, pixels, size, qr.w, qr.h, stride, BL_AGGRESSIVE,
                               0, 30000, "QR_CODE", check, &hits) == expected);
        assert(hits == expected);
    }
    free(pixels);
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
    read_rgba(ctx, qr);
    free(qr.pixels);
    read_eci(ctx);
    assert(bl_v1_destroy(ctx) == BL_OK);
    puts("C ABI round trip passed");
    return 0;
}
