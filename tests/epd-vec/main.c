// SPDX-License-Identifier: GPL-3.0-or-later
/* Byte-exact checks for the NEON paths in display/legacy/epd.c (180 rotation and COLORBOOST).
   Built by tests/epd-vec-test.sh; includes the real epd.c so the functions under test are exactly
   the ones that ship. */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#ifndef __linux__
#include <unistd.h>
#define pipe2(a, b) pipe(a)
#endif

#define main epd_main
#include "../../display/legacy/epd.c"
#undef main

int fbink_open(void) { return 0; }
int fbink_close(int fd) { (void)fd; return 0; }
int fbink_init(int fd, const FBInkConfig *restrict c) { (void)fd; (void)c; return 0; }
void fbink_get_state(const FBInkConfig *restrict c, FBInkState *restrict s) { (void)c; memset(s, 0, sizeof(*s)); }
static int cap_calls, cap_len, cap_w, cap_h, cap_x, cap_y;
int fbink_print_raw_data(int fd, const unsigned char *restrict d, const int w, const int h,
                         const size_t len, short x, short y, const FBInkConfig *restrict c)
{ (void)fd; (void)d; (void)c; cap_calls++; cap_len = (int)len; cap_w = w; cap_h = h; cap_x = x; cap_y = y; return 0; }
int fbink_print_image(int fd, const char *file, short x, short y, const FBInkConfig *restrict c)
{ (void)fd; (void)file; (void)x; (void)y; (void)c; return 0; }
int fbink_wait_for_complete(int fd, uint32_t m) { (void)fd; (void)m; return 0; }
uint32_t fbink_get_last_marker(void) { return 0; }
int fbink_mtk_set_swipe_data(MTK_SWIPE_DIRECTION_INDEX_T d, uint8_t s) { (void)d; (void)s; return 0; }

static void ref_rot180(const uint8_t *src, int x, int y, int w, int h, uint8_t *dst)
{
    const int stride = LW * 4;
    for (int j = 0; j < h; j++) {
        const uint8_t *p = src + (size_t)(y + j) * stride + (size_t)x * 4;
        uint8_t *o = dst + (size_t)(H - 1 - (y + j)) * W + (VW - 1 - x);
        for (int i = 0; i < w; i++, p += 4)
            *o-- = lut[(77u * p[0] + 151u * p[1] + 28u * p[2]) >> 8];
    }
}

static void ref_rgba180(const uint8_t *src, int x, int y, int w, int h, uint8_t *dst)
{
    const int stride = LW * 4;
    for (int j = 0; j < h; j++) {
        const uint8_t *p = src + (size_t)(y + j) * stride + (size_t)x * 4;
        uint8_t *o = dst + ((size_t)(H - 1 - (y + j)) * W + (VW - 1 - x)) * 4;
        for (int i = 0; i < w; i++, p += 4, o -= 4) memcpy(o, p, 4);
    }
}

static void ref_rot(const uint8_t *src, int x, int y, int w, int h, uint8_t *dst, int deg, int rgba)
{
    const int stride = LW * 4;
    for (int j = 0; j < h; j++) {
        for (int i = 0; i < w; i++) {
            int lx = x + i, ly = y + j;
            const uint8_t *p = src + (size_t)ly * stride + (size_t)lx * 4;
            size_t o = deg == 90 ? (size_t)lx * W + (VW - 1 - ly) : (size_t)(H - 1 - lx) * W + ly;
            if (rgba) memcpy(dst + o * 4, p, 4);
            else dst[o] = lut[(77u * p[0] + 151u * p[1] + 28u * p[2]) >> 8];
        }
    }
}

static void ref_boost(uint8_t *buf, size_t n, int amount)
{
    int k = 256 + amount * 256 / 100;
    for (size_t i = 0; i + 3 < n; i += 4) {
        int r = buf[i], g = buf[i + 1], b = buf[i + 2];
        int l = (r * 77 + g * 150 + b * 29) >> 8;
        int nr = l + (((r - l) * k) >> 8);
        int ng = l + (((g - l) * k) >> 8);
        int nb = l + (((b - l) * k) >> 8);
        buf[i]     = (uint8_t)(nr < 0 ? 0 : nr > 255 ? 255 : nr);
        buf[i + 1] = (uint8_t)(ng < 0 ? 0 : ng > 255 ? 255 : ng);
        buf[i + 2] = (uint8_t)(nb < 0 ? 0 : nb > 255 ? 255 : nb);
    }
}

int main(void)
{
    W = 1272; H = 1696; LW = W; LH = H; VW = W; g_rot = 180;
    g_invert = 0; g_lightf = 0; g_darken = 0;
    build_lut(1.3);

    size_t n = (size_t)W * H;
    uint8_t *src = malloc(n * 4), *a = malloc(n), *b = malloc(n);
    uint8_t *c = malloc(n * 4), *d = malloc(n * 4);
    if (!src || !a || !b || !c || !d) return 2;
    for (size_t i = 0; i < n * 4; i++) src[i] = (uint8_t)(i * 2654435761u >> 13);

    int fails = 0;
    static const int widths[] = { 1, 3, 4, 15, 16, 17, 31, 64, 1271, 1272 };
    for (unsigned k = 0; k < sizeof(widths) / sizeof(widths[0]); k++) {
        int w = widths[k], x = (W - w) / 2, y = 37, h = 53;
        rgba_to_y8_rot(src, x, y, w, h, a);
        ref_rot180(src, x, y, w, h, b);
        if (memcmp(a, b, n)) { printf("FAIL rot180 w=%d\n", w); fails++; }
        memset(c, 0xA5, n * 4); memset(d, 0xA5, n * 4);
        rgba_to_rgba_rot(src, x, y, w, h, c);
        ref_rgba180(src, x, y, w, h, d);
        if (memcmp(c, d, n * 4)) { printf("FAIL rgba180 w=%d\n", w); fails++; }
    }

    static const int degs[] = { 90, 270 };
    for (unsigned di = 0; di < sizeof(degs) / sizeof(degs[0]); di++) {
        g_rot = degs[di];
        LW = H; LH = VW;
        static const int rects[][4] = {
            { 0, 0, 1696, 1272 }, { 3, 5, 17, 33 }, { 0, 0, 1, 1 }, { 1677, 1261, 19, 11 },
            { 7, 9, 15, 8 }, { 1, 2, 16, 7 }, { 5, 3, 31, 23 }, { 100, 200, 1271, 53 },
            { 3, 5, 17, 7 }, { 0, 0, 32, 64 }
        };
        for (unsigned ri = 0; ri < sizeof(rects) / sizeof(rects[0]); ri++) {
            int x = rects[ri][0], y = rects[ri][1], w = rects[ri][2], h = rects[ri][3];
            memset(a, 0, n); memset(b, 0, n);
            rgba_to_y8_rot(src, x, y, w, h, a);
            ref_rot(src, x, y, w, h, b, degs[di], 0);
            if (memcmp(a, b, n)) { printf("FAIL y8 rot%d rect=%d,%d %dx%d\n", degs[di], x, y, w, h); fails++; }
            memset(c, 0xA5, n * 4); memset(d, 0xA5, n * 4);
            rgba_to_rgba_rot(src, x, y, w, h, c);
            ref_rot(src, x, y, w, h, d, degs[di], 1);
            if (memcmp(c, d, n * 4)) { printf("FAIL rgba rot%d rect=%d,%d %dx%d\n", degs[di], x, y, w, h); fails++; }
        }
    }
    g_rot = 180; LW = W; LH = H;

    {
        static const int aw[] = { 1, 3, 15, 16, 17, 31, 64, 1271, 1272 };
        for (unsigned k = 0; k < sizeof(aw) / sizeof(aw[0]); k++) {
            int w = aw[k], x = (W - w) / 2, y = 11, h = 71;
            for (size_t i = 0; i < n * 4; i++) src[i] = (uint8_t)(i * 2654435761u >> 13);
            rgba_to_y8(src, W * 4, x, y, w, h, a);
            const int stride = W * 4;
            for (int j = 0; j < h; j++)
                for (int i = 0; i < w; i++) {
                    const uint8_t *q = src + (size_t)(y + j) * stride + (size_t)(x + i) * 4;
                    unsigned al = q[3];
                    unsigned yy = (77 * q[0] + 151 * q[1] + 28 * q[2]) >> 8;
                    if (al != 255) yy = (yy * al + 255 * (255 - al)) / 255;
                    b[(size_t)j * w + i] = lut[yy];
                }
            if (memcmp(a, b, (size_t)w * h)) { printf("FAIL y8 alpha w=%d\n", w); fails++; }
        }
        for (size_t i = 0; i < n * 4; i += 4) src[i + 3] = 255;
        rgba_to_y8(src, W * 4, 0, 0, W, H, a);
        b[0] = b[0];
    }

    {
        // light filter: NEON rows vs scalar reference (all four border/interior row cases, invert on/off)
        static const int lfgs[] = { 1, 2, 3 };
        int lw = W, lh = 96;
        uint8_t *la = malloc((size_t)lw * lh), *lb = malloc((size_t)lw * lh);
        for (size_t i = 0; i < (size_t)lw * lh; i++) la[i] = (uint8_t)(i * 2654435761u >> 13);
        for (int inv = 0; inv <= 1; inv++) for (unsigned li = 0; li < 3; li++) {
            g_invert = inv; g_lightf = lfgs[li]; g_darken = 0;
            build_lut(1.3);
            memcpy(lb, la, (size_t)lw * lh);
            // scalar reference identical to the LF_PIX macro
            const uint8_t m = g_invert ? 0xFF : 0, ct = lf_ct, cd = lf_cd, white = (uint8_t)(255 ^ m);
            for (int y = 0; y < lh; y++) {
                uint8_t *r = lb + (size_t)y * lw;
                const uint8_t *up = y > 0 ? r - lw : NULL, *dn = y + 1 < lh ? r + lw : NULL;
                for (int x = 0; x < lw; x++) {
                    uint8_t u = r[x] ^ m;
                    if (u >= ct && u != 255 &&
                        !((x > 0 && (uint8_t)(r[x - 1] ^ m) < cd) || (x + 1 < lw && (uint8_t)(r[x + 1] ^ m) < cd) ||
                          (up && (uint8_t)(up[x] ^ m) < cd) || (dn && (uint8_t)(dn[x] ^ m) < cd))) r[x] = white;
                }
            }
            lightf_pass(la, lw, lw, lh, 0, lh);
            if (memcmp(la, lb, (size_t)lw * lh)) { printf("FAIL lightf inv=%d lf=%d\n", inv, lfgs[li]); fails++; }
            memcpy(la, lb, (size_t)lw * lh);
        }
        g_invert = 0; g_lightf = 0; g_darken = 0; build_lut(1.3);
        free(la); free(lb);
    }

    size_t bn = 4u * 1024u * 1024u;
    uint8_t *e = malloc(bn), *f = malloc(bn);
    if (!e || !f) return 2;
    for (size_t i = 0; i < bn; i++) e[i] = (uint8_t)(i * 2654435761u >> 13);
    for (int amount = 0; amount <= 100; amount++) {
        memcpy(e, src, bn);
        memcpy(f, e, bn);
        ref_boost(f, bn, amount);
        boost_rgba(e, bn, amount);
        if (memcmp(e, f, bn)) { printf("FAIL boost amount=%d\n", amount); fails++; break; }
    }

    {
        /* show_page_rows() monochrome-frame fast path: a gray full frame skips the
           8.5 MB RGBA copy; a later partial band with chroma must refresh cur_rgba
           from the full shared page before any color push. */
        W = 200; H = 200; LW = W; LH = H; VW = W; g_rot = 0;
        g_color = 1; g_invert = 0; g_lightf = 0; g_darken = 0;
        anim_mode = 0; anim_next = 0; once_dir = -1; ui_mode = 0;
        flash_every = 0; pend_flash = 0; g_dark_crush = 0; g_is_mtk = 0;
        build_lut(1.3);
        size_t ps = (size_t)W * H * 4;
        uint8_t *shm = calloc(2, ps);
        cur_y8 = malloc((size_t)W * H); prev_y8 = malloc((size_t)W * H); cur_rgba = malloc(ps);
        if (!shm || !cur_y8 || !prev_y8 || !cur_rgba) return 2;
        memset(prev_y8, 0, (size_t)W * H); memset(cur_rgba, 0xff, ps);
        cur_rgba_mono = 1; prev_valid = 0;
        /* A: colored cover on page 0 */
        for (size_t i = 0; i < (size_t)W * H; i++) shm[i * 4] = shm[i * 4 + 1] = shm[i * 4 + 2] = 255, shm[i * 4 + 3] = 255;
        for (int y = 20; y < 100; y++) for (int x = 20; x < 100; x++) {
            uint8_t *q = shm + ((size_t)y * W + x) * 4; q[0] = 240; q[1] = 40; q[2] = 40;
        }
        cap_calls = 0; show_page_rows(shm, 0, M_AUTO, 0, 0, 0, 0, H);
        if (cap_calls != 1 || cap_len != (int)ps || cur_rgba_mono != 0 || memcmp(cur_rgba, shm, ps)) {
            printf("FAIL mono A color cover\n"); fails++;
        }
        /* B: gray full frame on page 1 -> copy skipped, cur_rgba still A */
        uint8_t *pb = shm + ps;
        for (size_t i = 0; i < (size_t)W * H; i++) pb[i * 4] = pb[i * 4 + 1] = pb[i * 4 + 2] = 255, pb[i * 4 + 3] = 255;
        for (int y = 50; y < 110; y++) for (int x = 50; x < 150; x++)
            pb[((size_t)y * W + x) * 4] = pb[((size_t)y * W + x) * 4 + 1] = pb[((size_t)y * W + x) * 4 + 2] = 0;
        cap_calls = 0; show_page_rows(shm, 1, M_AUTO, 0, 0, 0, 0, H);
        if (cap_calls != 1 || cap_len != cap_w * cap_h || cur_rgba_mono != 1 || memcmp(cur_rgba, shm, ps)) {
            printf("FAIL mono B full gray\n"); fails++;
        }
        /* small gray band on B: still mono, still no copy */
        for (int y = 120; y < 140; y++) for (int x = 10; x < 90; x++)
            pb[((size_t)y * W + x) * 4] = pb[((size_t)y * W + x) * 4 + 1] = pb[((size_t)y * W + x) * 4 + 2] = 0;
        cap_calls = 0; show_page_rows(shm, 1, M_AUTO, 0, 0, 0, 115, 145);
        if (cap_calls < 1 || cap_len == (int)ps || cur_rgba_mono != 1 || memcmp(cur_rgba, shm, ps)) {
            printf("FAIL mono B gray band\n"); fails++;
        }
        /* small band with chroma: full cur_rgba refresh + color push */
        for (int y = 125; y < 135; y++) for (int x = 10; x < 50; x++) {
            uint8_t *q = pb + ((size_t)y * W + x) * 4; q[0] = 240; q[1] = 40; q[2] = 40;
        }
        sp_valid = 0; sp_hits = 0;
        cap_calls = 0; show_page_rows(shm, 1, M_AUTO, 0, 0, 0, 115, 145);
        if (cap_calls < 1 || cap_len != cap_w * cap_h * 4 || cur_rgba_mono != 0 || memcmp(cur_rgba, pb, ps)) {
            printf("FAIL mono B color band\n"); fails++;
        }
        /* full gray frame C on page 0: skip copy again, cur_rgba stays B */
        for (size_t i = 0; i < (size_t)W * H; i++)
            shm[i * 4] = shm[i * 4 + 1] = shm[i * 4 + 2] = 255;
        for (int y = 80; y < 140; y++) for (int x = 80; x < 140; x++)
            shm[((size_t)y * W + x) * 4] = shm[((size_t)y * W + x) * 4 + 1] = shm[((size_t)y * W + x) * 4 + 2] = 0;
        cap_calls = 0; show_page_rows(shm, 0, M_AUTO, 0, 0, 0, 0, H);
        if (cap_calls != 1 || cap_len != cap_w * cap_h || cur_rgba_mono != 1 || memcmp(cur_rgba, pb, ps)) {
            printf("FAIL mono C full gray\n"); fails++;
        }
        free(shm); free(cur_y8); free(prev_y8); free(cur_rgba);
        cur_y8 = prev_y8 = cur_rgba = NULL;

        /* rgba_region_has_color NEON vs scalar sampled grid (exact step 2/4 sample positions). */
        W = 200; H = 200; LW = W; LH = H; VW = W; g_rot = 0;
        uint8_t *im = malloc((size_t)W * H * 4);
        if (!im) return 2;
        uint32_t sd = 0x1234567u;
        for (int trial = 0; trial < 120; trial++) {
            for (size_t i = 0; i < (size_t)W * H; i++) {
                sd = sd * 1664525u + 1013904223u;
                uint8_t g = (uint8_t)(sd >> 24);
                im[i * 4] = im[i * 4 + 1] = im[i * 4 + 2] = g;
                im[i * 4 + 3] = 255;
            }
            if (trial % 3 == 1) {
                /* sprinkle a few colored pixels, sometimes only at unsampled offsets */
                for (int k = 0; k < 20; k++) {
                    sd = sd * 1664525u + 1013904223u;
                    int px = (int)((sd >> 8) % (unsigned)W), py = (int)((sd >> 16) % (unsigned)H);
                    uint8_t *q = im + ((size_t)py * W + px) * 4;
                    q[0] = 240; q[1] = 30; q[2] = 30;
                }
            }
            int x, y, w, h;
            if (trial % 4 == 0) { x = 0; y = 0; w = W; h = H; }
            else {
                x = (int)((sd >> 4) % 60); y = (int)((sd >> 12) % 60);
                w = 20 + (int)((sd >> 20) % 80); h = 20 + (int)((sd >> 26) % 80);
                if (x + w > W) w = W - x;
                if (y + h > H) h = H - y;
            }
            int step = ((long)w * h > (long)W * H / 4) ? 4 : 2;
            int ref = 0;
            for (int j = 0; j < h && !ref; j += step)
                for (int i = 0; i < w; i += step) {
                    const uint8_t *q = im + ((size_t)(y + j) * W + x + i) * 4;
                    int mx = q[0], mn = q[0];
                    if (q[1] > mx) mx = q[1]; else if (q[1] < mn) mn = q[1];
                    if (q[2] > mx) mx = q[2]; else if (q[2] < mn) mn = q[2];
                    if (mx - mn >= COLOR_CHROMA_MIN) { ref = 1; break; }
                }
            int got = rgba_region_has_color(im, x, y, w, h);
            if (got != ref) { printf("FAIL has_color trial=%d rect=%d,%d %dx%d step=%d got=%d ref=%d\n", trial, x, y, w, h, step, got, ref); fails++; break; }
        }
        free(im);

        /* show_page() uses HWC's changed-row hint on Kobo too: an unflagged row changed in the
           shared buffer must not be converted or pushed; the flagged band is. */
        W = 200; H = 200; LW = W; LH = H; VW = W; g_rot = 0; g_color = 1;
        anim_mode = 0; anim_next = 0; once_dir = -1; ui_mode = 0;
        flash_every = 0; pend_flash = 0; g_dark_crush = 0; g_is_mtk = 0; g_tolerant = 1;
        build_lut(1.3);
        size_t ps2 = (size_t)W * H * 4;
        uint8_t *shm2 = calloc(2, ps2);
        cur_y8 = malloc((size_t)W * H); prev_y8 = malloc((size_t)W * H); cur_rgba = malloc(ps2);
        if (!shm2 || !cur_y8 || !prev_y8 || !cur_rgba) return 2;
        for (size_t i = 0; i < (size_t)W * H; i++) {
            shm2[i * 4] = shm2[i * 4 + 1] = shm2[i * 4 + 2] = 255; shm2[i * 4 + 3] = 255;
        }
        for (int y = 20; y < 40; y++) for (int x = 20; x < 80; x++)
            shm2[((size_t)y * W + x) * 4] = shm2[((size_t)y * W + x) * 4 + 1] = shm2[((size_t)y * W + x) * 4 + 2] = 0;
        cur_rgba_mono = 1; prev_valid = 0; need_full = 1; req_y0 = -1; last_page = 0;
        cap_calls = 0; show_page(shm2, 0, M_AUTO, 0, 0, 0);
        if (cap_calls != 1 || cap_len != W * H || prev_valid != 1) { printf("FAIL partial setup\n"); fails++; }
        /* change an unflagged row + a flagged band; only the band may be converted/pushed */
        for (int x = 10; x < 30; x++) {
            uint8_t *q = shm2 + ((size_t)80 * W + x) * 4;
            q[0] = q[1] = q[2] = 7;
        }
        for (int y = 120; y < 160; y++) for (int x = 0; x < W; x++) {
            uint8_t *q = shm2 + ((size_t)y * W + x) * 4;
            q[0] = q[1] = q[2] = 0;
        }
        req_y0 = 120; req_y1 = 160; need_full = 0; pend_y0 = -1;
        sp_valid = 0; sp_hits = 0;
        cap_calls = 0; show_page(shm2, 0, M_AUTO, 0, 0, 0);
        if (cap_calls != 1 || cur_y8[(size_t)80 * W + 10] == lut[7] ||
            cap_y > 120 || cap_y + cap_h < 160 || cap_y == 0 || cap_h >= H) {
            printf("FAIL partial rows calls=%d y=%d h=%d cur80=%d\n", cap_calls, cap_y, cap_h, cur_y8[(size_t)80 * W + 10]); fails++;
        }
        free(shm2); free(cur_y8); free(prev_y8); free(cur_rgba);
        cur_y8 = prev_y8 = cur_rgba = NULL;
    }

    free(src); free(a); free(b); free(c); free(d); free(e); free(f);
    if (fails) return 1;
    puts("epd-vec: ok");
    return 0;
}
