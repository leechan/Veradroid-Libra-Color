/* SPDX-License-Identifier: GPL-3.0-or-later */
/* The subset of FBInk's fbink.h that display/legacy/epd.c uses, for tests/epd-vec-test.sh.
   This is a host stand-in, not a replacement for the real FBInk headers. */
#ifndef EPD_VEC_FBINK_H
#define EPD_VEC_FBINK_H
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
typedef enum { WFM_AUTO = 0, WFM_DU, WFM_A2, WFM_GL16, WFM_REAGL, WFM_GC16, WFM_GCK16,
               WFM_GCC16, WFM_GLRC16, WFM_GLKW16 } WFM_MODE_INDEX_T;
typedef enum { HWD_PASSTHROUGH = 0, HWD_DEFAULT, HWD_FLOYD_STEINBERG, HWD_ATKINSON,
               HWD_ORDERED } HWD_MODE_INDEX_T;
typedef enum { CFA_DEFAULT = 0, CFA_SKIP } CFA_MODE_INDEX_T;
typedef enum { MTK_SWIPE_DIR_LEFT = 0, MTK_MAX_SWIPE } MTK_SWIPE_DIRECTION_INDEX_T;
typedef enum { NONE = 0, LEFT, CENTER, RIGHT } ALIGN_INDEX_T;
typedef struct {
    bool is_quiet, is_flashing, is_animated, no_refresh, ignore_alpha;
    WFM_MODE_INDEX_T wfm_mode;
    HWD_MODE_INDEX_T dithering_mode;
    CFA_MODE_INDEX_T cfa_mode;
    ALIGN_INDEX_T halign, valign;
    short scaled_width, scaled_height;
} FBInkConfig;
typedef struct {
    int is_mtk, screen_width, screen_height, bpp;
    int has_color_panel, has_eclipse_wfm, md;
    char device_platform[64], device_name[64], device_codename[64];
} FBInkState;
int fbink_open(void);
int fbink_close(int fd);
int fbink_init(int fd, const FBInkConfig *restrict c);
void fbink_get_state(const FBInkConfig *restrict c, FBInkState *restrict s);
int fbink_print_raw_data(int fd, const unsigned char *restrict d, const int w, const int h,
                         const size_t len, short x, short y, const FBInkConfig *restrict c);
int fbink_print_image(int fd, const char *file, short x, short y, const FBInkConfig *restrict c);
int fbink_wait_for_complete(int fd, uint32_t m);
uint32_t fbink_get_last_marker(void);
int fbink_mtk_set_swipe_data(MTK_SWIPE_DIRECTION_INDEX_T d, uint8_t s);
#endif
