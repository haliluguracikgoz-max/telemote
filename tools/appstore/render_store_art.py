#!/usr/bin/env python3
"""Render the App Store artwork that is not a screenshot: the subscription image and the
product page header. Both reuse the app icon's remote (design/icon/render_icon.py, imported
read-only), so the store art matches the icon.

Usage (from the repository root):
    python tools/appstore/render_store_art.py           # final quality
    python tools/appstore/render_store_art.py --ss 1    # quick draft

Writes store/art/:
    subscription-1024.png   in-app purchase image of Premium Annual: 1024 x 1024, RGB, flat,
                            square corners (App Store Connect > Subscriptions > Image)
    header-3840x1646.png    product page header: 21:9, 3840 x 1646, RGB; the key art stays in
                            Apple's safe area, 1646 x 661 at (1097, 493)
                            (developer.apple.com/help/app-store-connect/reference/app-information/
                            creative-assets-specifications)

No text, no logos and no brand marks: the images are the same in every storefront. Only the
TV remote, a generic TV and abstract light. Pillow is the only dependency.
"""

from __future__ import annotations

import argparse
import math
import sys
from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "design" / "icon"))
import render_icon as ri  # noqa: E402  (the icon's geometry and paints, read-only)

OUT = ROOT / "store" / "art"

HEADER_SIZE = (3840, 1646)
HEADER_SAFE = (1097, 493, 1097 + 1646, 493 + 661)   # x0, y0, x1, y1
SUB_SIZE = 1024
SUB_SAFE_FRACTION = 0.78     # the subscription art stays in the central 78% (rounded corners)


class Board(ri.Canvas):
    """The icon's Canvas, but rectangular."""

    def __init__(self, w, h):
        self.size = max(w, h)
        self.w, self.h = w, h
        self.img = Image.new("RGBA", (w, h), (0, 0, 0, 0))

    def _box(self, pts, pad):
        xs = [p[0] for p in pts]
        ys = [p[1] for p in pts]
        return (max(0, int(math.floor(min(xs) - pad))), max(0, int(math.floor(min(ys) - pad))),
                min(self.w, int(math.ceil(max(xs) + pad))),
                min(self.h, int(math.ceil(max(ys) + pad))))

    def mask(self, shapes, blur=0.0):
        m = Image.new("L", (self.w, self.h), 0)
        d = ImageDraw.Draw(m)
        for pts, value in shapes:
            d.polygon(pts, fill=value)
        return m.filter(ri.ImageFilter.GaussianBlur(blur)) if blur else m

    def paint_all(self, paint, opacity=1.0):
        w, h = self.w, self.h
        self.fill([([(0, 0), (w, 0), (w, h), (0, h)], 255)], paint, opacity)

    def finish(self, size):
        img = self.img.convert("RGBa").resize(size, Image.Resampling.LANCZOS).convert("RGBA")
        flat = Image.new("RGBA", size, (0, 0, 0, 255))
        flat.alpha_composite(img)
        return flat.convert("RGB")


def ring(cx, cy, r, width):
    """A thin ring as (shape, value) pairs: the outer disc, then the inner disc cut out."""
    return [(ri.circle_pts(cx, cy, r + width / 2, 720), 255),
            (ri.circle_pts(cx, cy, r - width / 2, 720), 0)]


def place_remote(g, arcs, tilt, box, ss):
    """Scale and centre the remote (with arcs) inside box (output px); returns the transform."""
    x0, y0, x1, y1 = ri.remote_extent(g, arcs, tilt)
    bw, bh = box[2] - box[0], box[3] - box[1]
    scale = min(bw / (x1 - x0), bh / (y1 - y0))
    cx = (box[0] + box[2]) / 2 - scale * (x0 + x1) / 2
    cy = (box[1] + box[3]) / 2 - scale * (y0 + y1) / 2
    return ri.Xf(cx * ss, cy * ss, tilt, scale * ss), scale


# =============================================================================
# Subscription image
# =============================================================================

def render_subscription(ss):
    s = SUB_SIZE
    k = ss
    cv = Board(s * k, s * k)
    c = (0.5 * s * k, 0.5 * s * k)
    # Deep night blue, lit from the centre: darker than the icon, so the two never look alike.
    cv.paint_all(ri.Linear((0.15 * s * k, 0), (0.85 * s * k, s * k),
                           [(0.0, "#16308F"), (0.55, "#13206A"), (1.0, "#0A1140")]))
    cv.paint_all(ri.Radial(c, 0.62 * s * k, 0.62 * s * k,
                           [(0.0, "#2BB8F0", 0.55), (0.45, "#1E6FE0", 0.22), (1.0, "#1E6FE0", 0.0)]))
    # Halo: thin concentric rings around the remote.
    for r, a in ((0.255, 0.30), (0.335, 0.20), (0.415, 0.12)):
        cv.fill(ring(c[0], c[1], r * s * k, 0.006 * s * k), ri.Solid("#9FEFFF"), opacity=a)
    # The remote, upright and tilted the other way than in the icon.
    pal = dict(ri.PALETTE, bg=None, glow=None, vignette=None)
    arcs = dict(ri.ARCS, count=2)
    lo = s * (1 - SUB_SAFE_FRACTION) / 2
    box = (lo + 0.10 * s, lo + 0.02 * s, s - lo - 0.10 * s, s - lo - 0.02 * s)
    xf, _ = place_remote(ri.REMOTE, arcs, -14.0, box, k)
    ri.draw_remote(cv, xf, ri.REMOTE, pal, arcs)
    # Sparkles: premium, without words.
    for (fx, fy, fr, a) in ((0.765, 0.255, 0.052, 1.0), (0.235, 0.345, 0.034, 0.9),
                            (0.745, 0.705, 0.028, 0.8)):
        star = star_points(fx * s * k, fy * s * k, fr * s * k)
        cv.fill([(star, 255)], ri.Solid("#7FE9FF"), opacity=0.55 * a, blur=0.018 * s * k)
        cv.fill([(star, 255)], ri.Solid("#FFFFFF"), opacity=a)
    return cv.finish((s, s))


def star_points(cx, cy, r, pinch=0.09, n=40):
    """Four-pointed sparkle: sharp tips at distance r joined by concave quadratic curves whose
    control points sit `pinch * r` from the centre."""
    pts = []
    for q in range(4):
        a, b = math.radians(-90 + 90 * q), math.radians(90 * q)
        mid = (a + b) / 2
        ax, ay = cx + r * math.cos(a), cy + r * math.sin(a)
        bx, by = cx + r * math.cos(b), cy + r * math.sin(b)
        qx, qy = cx + pinch * r * math.cos(mid), cy + pinch * r * math.sin(mid)
        for i in range(n):
            t = i / n
            u = 1 - t
            pts.append((u * u * ax + 2 * u * t * qx + t * t * bx,
                        u * u * ay + 2 * u * t * qy + t * t * by))
    return pts


# =============================================================================
# Product page header
# =============================================================================

def tv_parts(cx, cy, w):
    """A generic flat TV on a slim stand, front view; returns geometry in output px."""
    h = w * 9 / 16
    bezel = 0.018 * w
    x0, y0, x1, y1 = cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2
    frame = ri.rrect(x0 - bezel, y0 - bezel, x1 + bezel, y1 + bezel, 0.022 * w)
    screen = ri.rrect(x0, y0, x1, y1, 0.010 * w)
    neck = ri.rrect(cx - 0.035 * w, y1 + bezel - 2, cx + 0.035 * w, y1 + bezel + 0.075 * w,
                    0.006 * w)
    foot = ri.rrect(cx - 0.20 * w, y1 + bezel + 0.068 * w, cx + 0.20 * w,
                    y1 + bezel + 0.088 * w, 0.010 * w)
    return dict(frame=frame, screen=screen, neck=neck, foot=foot, box=(x0, y0, x1, y1))


def render_header(ss):
    W, H = HEADER_SIZE
    k = ss
    cv = Board(W * k, H * k)

    def P(x, y):
        return (x * k, y * k)

    def pts(seq):
        return [P(x, y) for x, y in seq]

    sx0, sy0, sx1, sy1 = HEADER_SAFE
    # Room: the icon's teal-to-indigo gradient, deepened toward the right where the TV glows.
    cv.paint_all(ri.Linear(P(0, 0), P(W, H),
                           [(0.0, "#1FC6E6"), (0.30, "#1C7FE0"), (0.62, "#1B3FAF"),
                            (1.0, "#0D1652")]))
    # Light spill of the TV and a soft key light on the remote.
    tv_c = (2318.0, 770.0)
    cv.paint_all(ri.Radial(P(*tv_c), 1250 * k, 820 * k,
                           [(0.0, "#46E3FF", 0.42), (0.40, "#2A8EF0", 0.16), (1.0, "#2A8EF0", 0.0)]))
    cv.paint_all(ri.Radial(P(1420, 860), 760 * k, 640 * k,
                           [(0.0, "#FFFFFF", 0.16), (1.0, "#FFFFFF", 0.0)]))
    # Bokeh outside the key art: blurred discs, never essential.
    for (x, y, r, col, a) in ((360, 300, 150, "#8FF3FF", 0.16), (640, 1290, 210, "#5FD2FF", 0.12),
                              (230, 980, 90, "#FFFFFF", 0.10), (3350, 360, 190, "#6FA8FF", 0.14),
                              (3620, 1180, 240, "#4E7BFF", 0.12), (3080, 1430, 120, "#9FEFFF", 0.10),
                              (900, 220, 70, "#FFFFFF", 0.12), (3480, 820, 80, "#FFFFFF", 0.08)):
        cv.fill([(pts(ri.circle_pts(x, y, r, 160)), 255)], ri.Solid(col), opacity=a,
                blur=0.35 * r * k)
    # The remote's place in the key art (drawn last, over the TV's light).
    pal = dict(ri.PALETTE, bg=None, glow=None, vignette=None)
    arcs = dict(ri.ARCS, count=3, half_angle=36.0, alpha=(1.0, 0.66, 0.38))
    tilt = 56.0
    box = (sx0 + 40, sy0 + 10, sx0 + 760, sy1 - 10)
    xf, _ = place_remote(ri.REMOTE, arcs, tilt, box, k)

    # The TV.
    tv = tv_parts(tv_c[0], tv_c[1], 800.0)
    shadow = pts(ri.shift(tv["frame"], 0, 26))
    cv.fill([(shadow, 255)], ri.Solid("#050A2E"), opacity=0.45, blur=38 * k)
    cv.fill([(pts(tv["neck"]), 255)], ri.Linear(P(0, 1010), P(0, 1100),
                                                 [(0.0, "#1A2350"), (1.0, "#0B112E")]))
    cv.fill([(pts(tv["foot"]), 255)], ri.Linear(P(0, 1080), P(0, 1110),
                                                 [(0.0, "#2A3770"), (1.0, "#0D1436")]))
    cv.fill([(pts(tv["frame"]), 255)], ri.Linear(P(0, 520), P(0, 1020),
                                                  [(0.0, "#1B2457"), (1.0, "#080D2A")]))
    x0, y0, x1, y1 = tv["box"]
    screen = pts(tv["screen"])
    cv.fill([(screen, 255)], ri.Linear(P(x0, y0), P(x1, y1),
                                       [(0.0, "#0E2A7A"), (0.55, "#143C9E"), (1.0, "#0B1A55")]))
    clip = cv.mask([(screen, 255)])
    # Screen wallpaper: soft colour fields.
    for (fx, fy, r, col, a) in ((0.22, 0.30, 0.34, "#22D3EE", 0.55), (0.78, 0.22, 0.30, "#6366F1", 0.45),
                                (0.62, 0.78, 0.36, "#0EA5E9", 0.40)):
        cx, cy = x0 + fx * (x1 - x0), y0 + fy * (y1 - y0)
        rr = r * (x1 - x0)
        cv.fill([(pts(ri.circle_pts(cx, cy, rr, 160)), 255)], ri.Solid(col), opacity=a,
                blur=0.45 * rr * k, clip=clip)
    # A row of app tiles, one in focus: a smart TV's home screen, with nothing branded.
    tw, th, gap = 0.155 * (x1 - x0), 0.155 * (x1 - x0) * 0.62, 0.028 * (x1 - x0)
    row_y = y0 + 0.60 * (y1 - y0)
    tiles = ((0.0, "#22D3EE", "#0891B2"), (1.0, "#818CF8", "#4F46E5"), (2.0, "#38BDF8", "#1D4ED8"),
             (3.0, "#2DD4BF", "#0F766E"), (4.0, "#A5B4FC", "#6366F1"))
    start = x0 + 0.075 * (x1 - x0)
    focus = 1
    for i, top, bot in tiles:
        tx = start + i * (tw + gap)
        grow = 1.12 if int(i) == focus else 1.0
        cx, cy = tx + tw / 2, row_y + th / 2
        hw, hh = tw * grow / 2, th * grow / 2
        tile = pts(ri.rrect(cx - hw, cy - hh, cx + hw, cy + hh, 0.12 * th))
        if int(i) == focus:
            ring = pts(ri.rrect(cx - hw - 9, cy - hh - 9, cx + hw + 9, cy + hh + 9, 0.12 * th + 9))
            cv.fill([(ring, 255)], ri.Solid("#FFFFFF"), opacity=0.55, blur=10 * k, clip=clip)
            cv.fill([(ring, 255), (pts(ri.rrect(cx - hw - 3, cy - hh - 3, cx + hw + 3, cy + hh + 3,
                                                0.12 * th + 3)), 0)],
                    ri.Solid("#FFFFFF"), clip=clip)
        cv.fill([(tile, 255)], ri.Linear(P(cx, cy - hh), P(cx, cy + hh), [(0.0, top), (1.0, bot)]),
                opacity=0.96, clip=clip)
    # A hero banner above the row.
    hb = pts(ri.rrect(start, y0 + 0.13 * (y1 - y0), start + 0.50 * (x1 - x0),
                      y0 + 0.44 * (y1 - y0), 0.05 * th))
    cv.fill([(hb, 255)], ri.Linear(P(start, 0), P(start + 0.5 * (x1 - x0), 0),
                                   [(0.0, "#22D3EE", 0.85), (0.55, "#6366F1", 0.75),
                                    (1.0, "#A855F7", 0.55)]), clip=clip)
    for j, wfrac in enumerate((0.30, 0.20)):
        bar = pts(ri.capsule((start + 0.03 * (x1 - x0), y0 + (0.21 + 0.075 * j) * (y1 - y0)),
                             (start + (0.03 + wfrac) * (x1 - x0),
                              y0 + (0.21 + 0.075 * j) * (y1 - y0)), 0.012 * (y1 - y0), 32))
        cv.fill([(bar, 255)], ri.Solid("#FFFFFF"), opacity=0.55 if j == 0 else 0.32, clip=clip)
    # Glass reflection across the screen.
    sheen = pts([(x0, y0), (x0 + 0.42 * (x1 - x0), y0), (x0 + 0.16 * (x1 - x0), y1), (x0, y1)])
    cv.fill([(sheen, 255)], ri.Linear(P(x0, y0), P(x0 + 0.4 * (x1 - x0), y1),
                                      [(0.0, "#FFFFFF", 0.10), (1.0, "#FFFFFF", 0.0)]), clip=clip)
    edge = pts(tv["frame"])
    cv.fill([(edge, 255), (pts(ri.shift(tv["frame"], 0, 3)), 0)], ri.Solid("#FFFFFF"), opacity=0.18)

    # The remote, pointing its signal at the TV.
    ri.draw_remote(cv, xf, ri.REMOTE, pal, arcs)

    # Edge vignette keeps the eye in the middle.
    cv.paint_all(ri.Radial(P(W / 2, H / 2), 0.72 * W * k, 0.95 * H * k,
                           [(0.0, "#070C33", 0.0), (0.62, "#070C33", 0.0), (1.0, "#070C33", 0.40)]))
    return cv.finish((W, H))


def main():
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--ss", type=int, default=3, help="supersampling factor (default 3)")
    args = ap.parse_args()
    ss = max(1, args.ss)
    OUT.mkdir(parents=True, exist_ok=True)
    jobs = (("subscription-1024.png", lambda: render_subscription(max(ss, 2))),
            ("header-3840x1646.png", lambda: render_header(min(ss, 2))))
    for name, job in jobs:
        img = job()
        img.save(OUT / name, optimize=True, dpi=(72, 72))
        print(f"wrote store/art/{name} {img.size[0]}x{img.size[1]} {img.mode}")


if __name__ == "__main__":
    main()
