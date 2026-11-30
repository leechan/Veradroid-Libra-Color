#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Draw the second Libra Colour sleep-screen illustration: a cat asleep in a
crescent moon (flat poster, no text).

1264x1680. Bold mid-dark colours so Kaleido 3 keeps them; the caption is added
afterwards by make-screensaver.py.
"""
import math
import sys

from PIL import Image, ImageDraw

W, H = 1264, 1680
PAPER = (251, 243, 230)
INK = (30, 33, 38)
TEAL = (0, 117, 104)
TEAL_SOFT = (126, 178, 164)
MINT = (183, 214, 196)
CORAL = (216, 52, 31)
AMBER = (201, 138, 27)
PLUM = (142, 58, 107)
SKY = (44, 111, 168)
PEACH = (243, 201, 166)
CREAM = (255, 246, 232)


def circle(d, cx, cy, r, fill, outline=None, w=0):
    d.ellipse((cx - r, cy - r, cx + r, cy + r), fill=fill, outline=outline, width=w)


def sparkle(d, cx, cy, r, fill):
    pts = []
    for i in range(8):
        a = -math.pi / 2 + i * math.pi / 4
        rad = r if i % 2 == 0 else r * 0.34
        pts.append((cx + math.cos(a) * rad, cy + math.sin(a) * rad))
    d.polygon(pts, fill=fill)


def cloud(d, cx, cy, s, fill):
    """A flat cloud made of three overlapping circles plus a base bar."""
    circle(d, cx - s * 0.55, cy + s * 0.08, s * 0.34, fill)
    circle(d, cx, cy - s * 0.18, s * 0.46, fill)
    circle(d, cx + s * 0.55, cy + s * 0.05, s * 0.30, fill)
    d.rounded_rectangle((cx - s * 0.85, cy + s * 0.02, cx + s * 0.85, cy + s * 0.34),
                        radius=s * 0.16, fill=fill)


def sleeping_cat(d, cx, cy, s=1.0):
    """Chubby cat curled up, seen from the side; cx/cy = centre of the body."""
    bw = 200 * s
    # tail curled around the right side
    d.arc((cx + bw * 0.02, cy + bw * 0.34, cx + bw * 0.80, cy + bw * 1.02),
          215, 40, fill=CORAL, width=int(26 * s))
    # body
    circle(d, cx, cy, 128 * s, PEACH, INK, int(6 * s))
    # stripes on the back
    for i in range(3):
        x = cx + (44 + i * 26) * s
        d.line((x, cy - 74 * s, x + 12 * s, cy - 24 * s), fill=AMBER, width=int(9 * s))
    # head
    hx, hy, hr = cx - 118 * s, cy - 44 * s, 84 * s
    d.polygon([(hx - hr * 0.80, hy - hr * 0.30), (hx - hr * 0.42, hy - hr * 1.72),
               (hx - hr * 0.04, hy - hr * 0.34)], fill=PEACH, outline=INK, width=int(6 * s))
    d.polygon([(hx + hr * 0.06, hy - hr * 1.72), (hx + hr * 0.46, hy - hr * 0.34),
               (hx + hr * 0.88, hy - hr * 0.24)], fill=PEACH, outline=INK, width=int(6 * s))
    circle(d, hx, hy, hr, PEACH, INK, int(6 * s))
    # closed eyes + nose + cheeks + whiskers
    d.arc((hx - 52 * s, hy - 26 * s, hx - 14 * s, hy + 6 * s), 20, 160, fill=INK, width=int(7 * s))
    d.arc((hx + 14 * s, hy - 26 * s, hx + 52 * s, hy + 6 * s), 20, 160, fill=INK, width=int(7 * s))
    circle(d, hx, hy + 22 * s, 7 * s, CORAL)
    circle(d, hx - 54 * s, hy + 26 * s, 15 * s, (238, 166, 156))
    circle(d, hx + 54 * s, hy + 26 * s, 15 * s, (238, 166, 156))
    for dy in (-6, 12):
        d.line((hx + 66 * s, hy + dy * s, hx + 132 * s, hy + (dy - 14) * s), fill=INK, width=int(4 * s))
        d.line((hx - 66 * s, hy + dy * s, hx - 132 * s, hy + (dy - 14) * s), fill=INK, width=int(4 * s))


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else "screensaver-new2.png"
    img = Image.new("RGB", (W, H), PAPER)
    d = ImageDraw.Draw(img)

    # --- soft background shapes -------------------------------------------
    circle(d, 1290, 110, 430, MINT)                  # mint sun, top right

    # plum blob bottom left
    d.ellipse((-260, 1400, 330, 1940), fill=PLUM)

    # --- clouds behind the moon ------------------------------------------
    cloud(d, 300, 420, 150, TEAL_SOFT)
    cloud(d, 980, 620, 120, CREAM)

    # --- crescent moon (bowl opening upwards) -----------------------------
    moon = Image.new("L", (W, H), 0)
    md = ImageDraw.Draw(moon)
    md.ellipse((330, 330, 930, 930), fill=255)
    md.ellipse((520, 240, 1080, 800), fill=0)
    img.paste(AMBER, (0, 0), moon)

    # tiny craters
    circle(d, 470, 760, 26, (176, 118, 22))
    circle(d, 560, 830, 16, (176, 118, 22))
    circle(d, 400, 690, 13, (176, 118, 22))

    # --- cat asleep in the bowl ------------------------------------------
    sleeping_cat(d, 560, 700, 1.0)

    # --- zzz ---------------------------------------------------------------
    for i, (zx, zy, zs) in enumerate(((760, 500, 34), (812, 436, 44), (872, 360, 56))):
        d.line((zx, zy, zx + zs * 0.62, zy), fill=PLUM, width=int(7 + i * 2))
        d.line((zx + zs * 0.62, zy, zx, zy + zs * 0.62), fill=PLUM, width=int(7 + i * 2))
        d.line((zx, zy + zs * 0.62, zx + zs * 0.62, zy + zs * 0.62), fill=PLUM, width=int(7 + i * 2))

    # --- stars and dots ----------------------------------------------------
    sparkle(d, 190, 250, 30, AMBER)
    sparkle(d, 980, 300, 24, CORAL)
    sparkle(d, 1080, 520, 30, SKY)
    sparkle(d, 250, 900, 22, PLUM)
    sparkle(d, 900, 980, 26, TEAL)

    # small accents around the lower corners (the caption sits in the middle)
    sparkle(d, 210, 1240, 22, AMBER)
    sparkle(d, 1090, 1180, 26, PLUM)
    sparkle(d, 150, 1010, 18, TEAL)
    for i in range(3):
        circle(d, 1010 + i * 54, 1010, 7, SKY)
    for i in range(3):
        circle(d, 200 + i * 54, 1120, 7, CORAL)

    img.save(out)
    print(out)


if __name__ == "__main__":
    main()
