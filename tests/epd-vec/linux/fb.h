/* SPDX-License-Identifier: GPL-3.0-or-later */
/* Minimal linux/fb.h for tests/epd-vec-test.sh: epd.c only reads the controller id. */
#ifndef EPD_VEC_LINUX_FB_H
#define EPD_VEC_LINUX_FB_H
#include <stdint.h>
struct fb_fix_screeninfo { char id[16]; };
#define FBIOGET_FSCREENINFO 0x4602
#endif
