/* SPDX-License-Identifier: GPL-3.0-or-later */
/* The vector test never writes a PNG; this satisfies epd.c's FBINK_FOR_KOBO block. */
#ifndef EPD_VEC_STBIW_H
#define EPD_VEC_STBIW_H
static inline int stbi_write_png(const char *f, int w, int h, int c, const void *d, int s)
{ (void)f; (void)w; (void)h; (void)c; (void)d; (void)s; return 0; }
#endif
