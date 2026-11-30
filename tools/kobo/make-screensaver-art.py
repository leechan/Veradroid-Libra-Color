#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Draw the Libra Colour sleep-screen illustration (flat poster, no text).

1264x1680. Bold mid-dark colours so Kaleido 3 keeps them; caption is added by
make-screensaver.py afterwards.
"""
import math
import os
import sys
from PIL import Image, ImageDraw

W, H = 1264, 1680
PAPER = (251, 243, 230)
INK = (30, 33, 38)
TEAL = (0, 117, 104)
TEAL_SOFT = (126, 178, 164)
CORAL = (216, 52, 31)
AMBER = (201, 138, 27)
PLUM = (142, 58, 107)
SKY = (44, 111, 168)
PEACH = (243, 201, 166)
CREAM = (255, 246, 232)


def rr(d, box, r, fill, outline=None, w=0):
    d.rounded_rectangle(box, radius=r, fill=fill, outline=outline, width=w)


def circle(d, cx, cy, r, fill, outline=None, w=0):
    d.ellipse((cx - r, cy - r, cx + r, cy + r), fill=fill, outline=outline, width=w)


def star(d, cx, cy, r, fill):
    pts = []
    for i in range(8):
        a = -math.pi / 2 + i * math.pi / 4
        rad = r if i % 2 == 0 else r * 0.36
        pts.append((cx + math.cos(a) * rad, cy + math.sin(a) * rad))
    d.polygon(pts, fill=fill)


def cat(d, cx, cy, scale=1.0):
    """A chubby sleeping cat, curled up; cx/cy = centre of the body."""
    bw, bh = 210 * scale, 132 * scale
    # tail curled around the front
    d.arc((cx - bw * 0.88, cy - bh * 0.30, cx + bw * 0.62, cy + bh * 1.05), 190, 430,
          fill=CORAL, width=int(34 * scale))
    # body
    circle(d, cx, cy, bh, PEACH, INK, int(5 * scale))
    circle(d, cx + 30 * scale, cy - 6 * scale, bh * 0.86, PEACH, None)
    # head
    hx, hy, hr = cx - 118 * scale, cy - 54 * scale, 96 * scale
    # ears
    d.polygon([(hx - hr * 0.78, hy - hr * 0.55), (hx - hr * 0.30, hy - hr * 1.12),
               (hx - hr * 0.05, hy - hr * 0.42)], fill=PEACH)
    d.polygon([(hx + hr * 0.05, hy - hr * 1.12), (hx + hr * 0.55, hy - hr * 0.50),
               (hx + hr * 0.95, hy - hr * 0.05)], fill=PEACH)
    circle(d, hx, hy, hr, PEACH, INK, int(5 * scale))
    # closed eyes + nose + cheeks
    d.arc((hx - hr * 0.58, hy - hr * 0.22, hx - hr * 0.12, hy + hr * 0.22), 200, 340,
          fill=INK, width=int(7 * scale))
    d.arc((hx + hr * 0.12, hy - hr * 0.22, hx + hr * 0.58, hy + hr * 0.22), 200, 340,
          fill=INK, width=int(7 * scale))
    d.polygon([(hx - 10 * scale, hy + hr * 0.16), (hx + 10 * scale, hy + hr * 0.16),
               (hx, hy + hr * 0.30)], fill=CORAL)
    circle(d, hx - hr * 0.62, hy + hr * 0.34, 12 * scale, (232, 150, 120))
    circle(d, hx + hr * 0.62, hy + hr * 0.34, 12 * scale, (232, 150, 120))
    # whiskers
    for dy in (-6, 8):
        d.line((hx - hr * 0.98, hy + hr * 0.26 + dy, hx - hr * 1.28, hy + hr * 0.20 + dy),
               fill=INK, width=int(3 * scale))
        d.line((hx + hr * 0.98, hy + hr * 0.26 + dy, hx + hr * 1.28, hy + hr * 0.20 + dy),
               fill=INK, width=int(3 * scale))
    # little stripes
    for i in range(3):
        x = cx + 34 * scale + i * 34 * scale
        d.line((x, cy - bh * 0.72, x + 12 * scale, cy - bh * 0.34), fill=AMBER, width=int(6 * scale))
    # zzz
    for i, (dx, dy, s) in enumerate(((120, -150, 1.0), (188, -214, 0.8), (246, -264, 0.62))):
        d.line((hx + dx * scale, hy + dy * scale, hx + (dx + 26 * s) * scale, hy + dy * scale),
               fill=INK, width=int(5 * scale))
        d.line((hx + (dx + 26 * s) * scale, hy + dy * scale, hx + dx * scale, hy + (dy + 28 * s) * scale),
               fill=INK, width=int(5 * scale))
        d.line((hx + dx * scale, hy + (dy + 28 * s) * scale, hx + (dx + 26 * s) * scale, hy + (dy + 28 * s) * scale),
               fill=INK, width=int(5 * scale))


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else "screensaver-new.png"
    img = Image.new("RGB", (W, H), PAPER)
    d = ImageDraw.Draw(img)

    # --- large background shapes (bold, bleeding off the edges) ---
    circle(d, 1355, 120, 430, TEAL)                       # top-right teal sun
    d.pieslice((620, 250, 1180, 810), 180, 360, fill=CORAL)  # coral arch behind the cat
    d.polygon([(60, 60), (360, 60), (210, 330)], fill=AMBER)  # amber triangle top-left
    d.pieslice((-330, 1240, 250, 1820), 300, 120, fill=PLUM)  # plum arc bottom-left
    # sky dotted field, bottom-right
    for yy in range(1290, 1620, 46):
        for xx in range(880, 1240, 46):
            circle(d, xx, yy, 5, SKY)
    # plum squiggle, top-left under the triangle
    pts = []
    for i in range(60):
        t = i / 59
        pts.append((90 + t * 330, 430 + math.sin(t * math.pi * 3) * 26))
    d.line(pts, fill=PLUM, width=10, joint="curve")

    # --- books ---
    rr(d, (352, 1042, 918, 1150), 26, PLUM, INK, 6)
    rr(d, (398, 952, 872, 1040), 24, SKY, INK, 6)
    rr(d, (452, 874, 818, 956), 22, AMBER, INK, 6)
    for x in (500, 566, 632):           # page lines on the top book
        d.line((x, 894, x, 936), fill=CREAM, width=8)

    # --- cat on the stack ---
    cat(d, 636, 760, 1.0)

    # --- cup of cocoa ---
    rr(d, (196, 1000, 336, 1120), 18, CREAM, INK, 6)
    d.arc((320, 1022, 390, 1092), 270, 90, fill=INK, width=8)
    d.line((216, 1032, 316, 1032), fill=CORAL, width=10)
    for i, dx in enumerate((236, 276, 306)):
        d.line((dx, 986, dx + 6, 950 - i * 6), fill=INK, width=5)

    # --- moon + stars ---
    circle(d, 1006, 296, 88, AMBER, INK, 6)
    d.arc((966, 276, 996, 312), 200, 340, fill=INK, width=7)
    d.arc((1016, 276, 1046, 312), 200, 340, fill=INK, width=7)
    d.arc((988, 306, 1024, 336), 20, 160, fill=INK, width=6)
    circle(d, 958, 322, 10, (232, 150, 120))
    circle(d, 1054, 322, 10, (232, 150, 120))
    for (sx, sy, sr, col) in ((880, 300, 26, AMBER), (356, 700, 20, SKY), (968, 860, 18, INK),
                              (300, 560, 14, PLUM), (1120, 980, 22, TEAL), (150, 850, 16, CORAL)):
        star(d, sx, sy, sr, col)

    # --- small plant, bottom-right above the dots ---
    rr(d, (1080, 1120, 1180, 1230), 14, CORAL, INK, 6)
    for a, b in (((1130, 1120), (1110, 1040)), ((1130, 1120), (1152, 1030)),
                 ((1130, 1120), (1130, 1010))):
        d.line((a[0], a[1], b[0], b[1]), fill=TEAL, width=8)
        circle(d, b[0], b[1], 20, TEAL)

    img.save(out, optimize=True)
    print(f"{out}: {img.width}x{img.height}")


if __name__ == "__main__":
    main()
