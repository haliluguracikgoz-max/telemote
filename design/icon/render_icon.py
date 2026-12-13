#!/usr/bin/env python3
"""Render the Telemote app icon, its iOS 18+ dark and tinted appearances, two alternative
concepts and a preview sheet, then copy the three appearances into the asset catalog.

Usage (from the repository root):
    python design/icon/render_icon.py            # final quality (4x supersampling)
    python design/icon/render_icon.py --ss 2     # quick draft

Outputs, in design/icon/:
    telemote-icon-1024.png          default appearance, RGB, no alpha
    telemote-icon-dark-1024.png     dark appearance, RGBA, transparent background
    telemote-icon-tinted-1024.png   tinted appearance, grayscale glyph, transparent background
    alt-1.png, alt-2.png            alternative concepts (not used by the app)
    preview.png                     review sheet (iOS mask, 1024/180/120/87/60/40 px)
and, in ios/App/Resources/Assets.xcassets/:
    Contents.json, AppIcon.appiconset/{Contents.json, the three appearance PNGs}

Everything is plain geometry drawn with Pillow at SUPERSAMPLE x the final size and reduced
with LANCZOS, so the output is deterministic for a given Pillow version. No fonts or bitmaps
are used in the icons (the preview sheet labels use Pillow's built-in font).
"""

from __future__ import annotations

import argparse
import json
import math
import shutil
from functools import lru_cache
from pathlib import Path

from PIL import Image, ImageChops, ImageDraw, ImageFilter, ImageFont

# =============================================================================
# Design parameters
# =============================================================================

ICON_SIZE = 1024            # final artwork size in px
SUPERSAMPLE = 4             # drawing scale; reduced to ICON_SIZE with LANCZOS

# Pose and fit of the main concept.
TILT_DEG = 18.0             # clockwise tilt of the remote
CONTENT_FRACTION = 0.80     # the remote + signal arcs fit in this share of the canvas
OPTICAL_OFFSET = (0.0, 0.0)  # nudge of the composition, as a fraction of the canvas

# Remote proportions, in "icon units" (px of the 1024 canvas before auto-fit).
# Positions along the remote are fractions of its length from the top tip; sizes of
# round parts are fractions of the top width.
REMOTE = {
    "length": 720.0,
    "width_top": 236.0,
    "width_bottom": 206.0,      # gentle taper toward the grip
    "corner_top": 0.44,         # corner radius / width
    "corner_bottom": 0.40,
    "thickness": 18.0,          # visible side depth (screen space, light from top-left)
    "rim": 5.0,                 # width of the edge highlight / shade
    "power_y": 0.108,
    "power_r": 0.125,
    "dpad_y": 0.338,
    "dpad_r": 0.40,
    "ok_r": 0.40,               # fraction of dpad_r
    "mark": "chevron",          # D-pad direction marks: chevron | triangle | dot | none
    "mark_r": 0.715,            # distance of the marks from the centre, fraction of dpad_r
    "mark_size": 0.24,          # width of a mark, fraction of dpad_r
    "mark_stroke": 0.11,        # chevron stroke, fraction of dpad_r
    "keys": 0,                  # round keys in a row under the D-pad: 0, 2 or 3
    "keys_y": 0.585,
    "keys_dx": 0.215,           # x offset, fraction of width_top
    "keys_r": 0.105,
    "rockers": True,            # volume / channel rockers near the bottom
    "rockers_y": (0.60, 0.85),
    "rockers_dx": 0.215,
    "rockers_w": 0.21,          # fraction of width_top
}

# Signal arcs above the remote tip (concentric with the rounded top end).
ARCS = {
    "enabled": True,
    "gap": 36.0,                # from the top edge to the first arc's centre line
    "spacing": 46.0,            # between arc centre lines
    "count": 2,
    "width": 24.0,              # stroke width
    "half_angle": 40.0,         # degrees each side of the remote's axis
    "alpha": (1.0, 0.62, 0.36),
    "end_fade": 0.40,           # opacity at the arc ends relative to the middle
}

# Palette of the default appearance. Gradient stops are (position, colour[, alpha]);
# gradients are interpolated in OKLab.
PALETTE = {
    "bg": [(0.0, "#25DCEB"), (0.46, "#1E8DEB"), (1.0, "#1D2C8E")],
    "bg_from": (0.12, 0.0),     # gradient direction, fractions of the canvas
    "bg_to": (0.88, 1.0),
    "glow": ("#FFFFFF", 0.20),  # soft light behind the remote
    "vignette": ("#0B154F", 0.28),
    "arc": "#FFFFFF",
    "shadow": "#08124A",
    "shadows": [(8, 26, 30, 0.42), (3, 10, 9, 0.25)],   # (dx, dy, blur, alpha) in icon units
    "side": [(0.0, "#A9BDDA"), (1.0, "#6A82AE")],
    "face": [(0.0, "#FFFFFF"), (0.55, "#F1F6FC"), (1.0, "#D9E5F3")],
    "face_shade": ("#4F6CA6", 0.13),    # soft shading toward the right edge (rounded top)
    "rim_light": ("#FFFFFF", 0.95),
    "rim_shade": ("#8EA5CB", 0.55),
    "well": ("#B6C7E0", 0.55),  # inset ring around the D-pad
    "power": [(0.0, "#3BE6F3"), (1.0, "#1A8FE6")],
    "power_glow": ("#22C8F0", 0.40),
    "power_glyph": "#FFFFFF",
    "dpad": [(0.0, "#22346F"), (1.0, "#0C1537")],
    "dpad_rim": ("#FFFFFF", 0.16),
    "mark": "#86ECF8",
    "ok": [(0.0, "#FFFFFF"), (1.0, "#D2DEEE")],
    "ok_shadow": ("#050B26", 0.45),
    "button": [(0.0, "#28396F"), (1.0, "#16214B")],
    "button_mark": "#9DB3DA",
}

# Dark appearance (iOS 18+): transparent background (the system draws its dark backdrop),
# the remote itself carries the brand gradient, details are lit in cyan.
PALETTE_DARK = dict(
    PALETTE,
    bg=None, glow=None, vignette=None,
    arc="#5DEBFF",
    shadow="#000000",
    shadows=[(6, 20, 26, 0.35)],
    side=[(0.0, "#123E95"), (1.0, "#0A1E57")],
    face=[(0.0, "#46E8F3"), (0.5, "#2AAEEB"), (1.0, "#1D6EDC")],
    face_shade=("#0B2C78", 0.18),
    rim_light=("#FFFFFF", 0.60),
    rim_shade=("#0B2C78", 0.45),
    well=("#0A2E7A", 0.40),
    power=[(0.0, "#0E1A40"), (1.0, "#060C22")],
    power_glow=None,
    power_glyph="#7FF4FF",
    dpad=[(0.0, "#0E1838"), (1.0, "#050A1D")],
    dpad_rim=("#5DEBFF", 0.22),
    mark="#8DF3FF",
    ok=[(0.0, "#EFFFFF"), (1.0, "#9DE9F7")],
    ok_shadow=("#000000", 0.50),
    button=[(0.0, "#0F1D4C"), (1.0, "#081232")],
    button_mark="#6FD8F0",
)

# Tinted appearance (iOS 18+): grayscale glyph on a transparent background; the system maps
# luminance to the user's tint colour, so the body is the brightest element.
PALETTE_TINTED = dict(
    PALETTE,
    bg=None, glow=None, vignette=None,
    arc="#E8E8E8",
    shadow="#000000",
    shadows=[],
    side=[(0.0, "#8C8C8C"), (1.0, "#5E5E5E")],
    face=[(0.0, "#FFFFFF"), (1.0, "#D4D4D4")],
    face_shade=("#5A5A5A", 0.12),
    rim_light=("#FFFFFF", 0.70),
    rim_shade=("#8F8F8F", 0.45),
    well=("#A8A8A8", 0.50),
    power=[(0.0, "#363636"), (1.0, "#1E1E1E")],
    power_glow=None,
    power_glyph="#F2F2F2",
    dpad=[(0.0, "#323232"), (1.0, "#181818")],
    dpad_rim=("#FFFFFF", 0.14),
    mark="#E0E0E0",
    ok=[(0.0, "#FFFFFF"), (1.0, "#CFCFCF")],
    ok_shadow=("#000000", 0.45),
    button=[(0.0, "#3C3C3C"), (1.0, "#242424")],
    button_mark="#BDBDBD",
)

# Alternative 1, "Graphite": an upright dark remote (the classic black remote) with a glowing
# cyan D-pad ring, on a bright aqua-to-azure background.
ALT1_TILT_DEG = 0.0
ALT1_REMOTE = dict(REMOTE, dpad_style="ring", mark_r=0.60, mark_size=0.20, mark_stroke=0.095)
ALT1_PALETTE = dict(
    PALETTE,
    bg=[(0.0, "#7FF3E6"), (0.5, "#2CC4F0"), (1.0, "#2A6FE6")],
    bg_from=(0.0, 0.0), bg_to=(0.75, 1.0),
    glow=("#FFFFFF", 0.26),
    vignette=("#0B3A8F", 0.20),
    shadow="#06306B",
    shadows=[(0, 28, 34, 0.40), (0, 10, 10, 0.25)],
    side=[(0.0, "#0E131F"), (1.0, "#05070D")],
    face=[(0.0, "#3A465E"), (0.5, "#262F43"), (1.0, "#151A28")],
    face_shade=("#000000", 0.20),
    rim_light=("#FFFFFF", 0.30),
    rim_shade=("#000000", 0.35),
    well=None,
    power=[(0.0, "#55F5FF"), (1.0, "#1BB8EE")],
    power_glow=("#43F0FF", 0.45),
    power_glyph="#0A1426",
    dpad=[(0.0, "#141A28"), (1.0, "#0A0E18")],
    dpad_ring="#43F0FF",
    dpad_rim=("#FFFFFF", 0.10),
    mark="#9FB8D8",
    ok=[(0.0, "#FFFFFF"), (1.0, "#CDEFFF")],
    ok_shadow=("#000000", 0.55),
    button=[(0.0, "#4A5670"), (1.0, "#2C3448")],
    button_mark="#C3CFE4",
)

# Alternative 2, "Screen": a TV with a glowing screen, the remote in front of it,
# on a midnight-indigo background.
ALT2_PALETTE = dict(
    PALETTE,
    bg=[(0.0, "#1A2C78"), (1.0, "#0A1236")],
    bg_from=(0.0, 0.0), bg_to=(0.35, 1.0),
    glow=("#3FD8FF", 0.16),
    vignette=("#050A24", 0.30),
    shadows=[(6, 22, 26, 0.55), (2, 8, 8, 0.30)],
    shadow="#020617",
)
ALT2_TV = {
    "centre": (-46.0, -128.0),   # icon units from the canvas centre
    "size": (700.0, 420.0),
    "radius": 44.0,
    "bezel": 21.0,
    "bezel_colour": [(0.0, "#1B2550"), (1.0, "#0A0F26")],
    "screen": [(0.0, "#31E2EF"), (0.5, "#1C86E6"), (1.0, "#2638A6")],
    "glare": ("#FFFFFF", 0.10),
    "stand": [(0.0, "#1B2550"), (1.0, "#0A0F26")],
    "neck": (68.0, 56.0),        # width, height below the TV
    "foot": (300.0, 22.0),       # width, height; its bottom is the stand's bottom
}
ALT2_REMOTE = dict(REMOTE, length=560.0, width_top=184.0, width_bottom=162.0, thickness=15.0)
# The remote sits in front of the TV's lower-right corner and points back at the screen.
ALT2_REMOTE_POSE = {"centre": (232.0, 118.0), "tilt": -20.0, "scale": 1.0}

# Preview sheet colours (not part of the icon).
IOS_DARK_BACKDROP = [(0.0, "#313131"), (1.0, "#141414")]   # approximation of the iOS 18 backdrop
TINT_PREVIEW = "#F5B94A"                                     # sample tint for the tinted mock-up

# Output names.
HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
CATALOG = ROOT / "ios" / "App" / "Resources" / "Assets.xcassets"
MAIN_PNG = "telemote-icon-1024.png"
DARK_PNG = "telemote-icon-dark-1024.png"
TINTED_PNG = "telemote-icon-tinted-1024.png"


# =============================================================================
# Colour helpers
# =============================================================================

def rgba(colour, alpha=None):
    """'#RRGGBB' | '#RRGGBBAA' | tuple -> (r, g, b, a) with 0-255 ints."""
    if isinstance(colour, str):
        h = colour.lstrip("#")
        r, g, b = int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16)
        a = int(h[6:8], 16) if len(h) == 8 else 255
    else:
        r, g, b = colour[:3]
        a = colour[3] if len(colour) > 3 else 255
    if alpha is not None:
        a = round(255 * alpha)
    return (r, g, b, a)


def _to_linear(v):
    return v / 12.92 if v <= 0.04045 else ((v + 0.055) / 1.055) ** 2.4


def _to_srgb(v):
    v = min(1.0, max(0.0, v))
    return 12.92 * v if v <= 0.0031308 else 1.055 * v ** (1 / 2.4) - 0.055


def to_oklab(c):
    r, g, b = (_to_linear(x / 255) for x in c[:3])
    l = 0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b
    m = 0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b
    s = 0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b
    l, m, s = (math.copysign(abs(x) ** (1 / 3), x) for x in (l, m, s))
    return (0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
            1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
            0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s)


def from_oklab(lab):
    L, a, b = lab
    l = (L + 0.3963377774 * a + 0.2158037573 * b) ** 3
    m = (L - 0.1055613458 * a - 0.0638541728 * b) ** 3
    s = (L - 0.0894841775 * a - 1.2914855480 * b) ** 3
    r = 4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s
    g = -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s
    bl = -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s
    return tuple(round(255 * _to_srgb(x)) for x in (r, g, bl))


def gradient_lut(stops):
    """Gradient stops -> four 256-entry lookup tables (R, G, B, A), OKLab interpolation."""
    pts = []
    for stop in stops:
        col = rgba(stop[1], stop[2] if len(stop) > 2 else None)
        pts.append((stop[0], to_oklab(col), col[3]))
    luts = ([], [], [], [])
    for i in range(256):
        t = i / 255
        if t <= pts[0][0]:
            lab, a = pts[0][1], pts[0][2]
        elif t >= pts[-1][0]:
            lab, a = pts[-1][1], pts[-1][2]
        else:
            for (t0, l0, a0), (t1, l1, a1) in zip(pts, pts[1:]):
                if t0 <= t <= t1:
                    u = 0.0 if t1 == t0 else (t - t0) / (t1 - t0)
                    lab = tuple(x + (y - x) * u for x, y in zip(l0, l1))
                    a = a0 + (a1 - a0) * u
                    break
        for lut, v in zip(luts, (*from_oklab(lab), round(a))):
            lut.append(v)
    return luts


# =============================================================================
# Paints: produce an RGBA tile for a box (x0, y0, x1, y1) of the canvas
# =============================================================================

class Solid:
    def __init__(self, colour, alpha=None):
        self.colour = rgba(colour, alpha)

    def render(self, box):
        return Image.new("RGBA", (box[2] - box[0], box[3] - box[1]), self.colour)


class _Gradient:
    def __init__(self, stops):
        self.luts = gradient_lut(stops)

    def render(self, box):
        t = self.tmask(box)
        return Image.merge("RGBA", [t.point(lut) for lut in self.luts])


class Linear(_Gradient):
    """Linear gradient from p0 (t = 0) to p1 (t = 1), canvas px."""

    RAMP = 16384

    def __init__(self, p0, p1, stops):
        super().__init__(stops)
        self.p0, self.p1 = p0, p1

    def tmask(self, box):
        x0, y0, x1, y1 = box
        w, h = x1 - x0, y1 - y0
        dx, dy = self.p1[0] - self.p0[0], self.p1[1] - self.p0[1]
        d2 = dx * dx + dy * dy
        a, b = dx / d2, dy / d2
        c = ((x0 - self.p0[0]) * dx + (y0 - self.p0[1]) * dy) / d2
        corners = (c, c + a * w, c + b * h, c + a * w + b * h)
        span = max(corners) - min(corners)
        tmin, tmax = min(corners) - 0.02 * span - 1e-6, max(corners) + 0.02 * span + 1e-6
        n = self.RAMP
        vals = []
        for i in range(n):
            t = min(1.0, max(0.0, tmin + (tmax - tmin) * i / (n - 1)))
            v = int(255 * t + 0.5)
            vals += (v, v)
        ramp = Image.new("L", (2, n))
        ramp.putdata(vals)
        k = (n - 1) / (tmax - tmin)
        return ramp.transform((w, h), Image.Transform.AFFINE,
                              (0, 0, 1.0, a * k, b * k, (c - tmin) * k + 0.5),
                              resample=Image.Resampling.BILINEAR)


@lru_cache(maxsize=1)
def _radial_base(m=512):
    """L image: 0 at the centre, 255 at radius m/2 - 2 and beyond."""
    r = m / 2 - 2
    c = m / 2
    data = bytearray(m * m)
    for y in range(m):
        dy2 = (y + 0.5 - c) ** 2
        row = y * m
        for x in range(m):
            d = math.sqrt((x + 0.5 - c) ** 2 + dy2) / r
            data[row + x] = 255 if d >= 1 else int(d * 255 + 0.5)
    return Image.frombytes("L", (m, m), bytes(data))


class Radial(_Gradient):
    """Elliptical radial gradient: t = 0 at the centre, 1 at the ellipse (rx, ry, angle)."""

    def __init__(self, centre, rx, ry, stops, angle=0.0):
        super().__init__(stops)
        self.c, self.rx, self.ry = centre, rx, ry
        self.angle = math.radians(angle)

    def tmask(self, box):
        base = _radial_base()
        m = base.size[0]
        r = m / 2 - 2
        x0, y0, x1, y1 = box
        ca, sa = math.cos(self.angle), math.sin(self.angle)
        ox, oy = x0 - self.c[0], y0 - self.c[1]
        data = (r * ca / self.rx, r * sa / self.rx, m / 2 + r * (ox * ca + oy * sa) / self.rx,
                -r * sa / self.ry, r * ca / self.ry, m / 2 + r * (-ox * sa + oy * ca) / self.ry)
        return base.transform((x1 - x0, y1 - y0), Image.Transform.AFFINE, data,
                              resample=Image.Resampling.BILINEAR, fillcolor=255)


# =============================================================================
# Canvas and geometry
# =============================================================================

class Canvas:
    """RGBA drawing surface. Shapes are polygons in canvas px; masks are built per element
    inside the element's bounding box, then the paint is composited through the mask."""

    def __init__(self, size):
        self.size = size
        self.img = Image.new("RGBA", (size, size), (0, 0, 0, 0))

    def _box(self, pts, pad):
        xs = [p[0] for p in pts]
        ys = [p[1] for p in pts]
        return (max(0, int(math.floor(min(xs) - pad))), max(0, int(math.floor(min(ys) - pad))),
                min(self.size, int(math.ceil(max(xs) + pad))),
                min(self.size, int(math.ceil(max(ys) + pad))))

    def mask(self, shapes, blur=0.0):
        """Full-canvas L mask of shapes [(points, 0|255), ...] drawn in order."""
        m = Image.new("L", (self.size, self.size), 0)
        d = ImageDraw.Draw(m)
        for pts, value in shapes:
            d.polygon(pts, fill=value)
        return m.filter(ImageFilter.GaussianBlur(blur)) if blur else m

    def fill(self, shapes, paint, opacity=1.0, blur=0.0, clip=None):
        """Composite `paint` through the mask of `shapes` (255 adds, 0 cuts)."""
        add = [p for pts, value in shapes if value for p in pts]
        if not add:
            return
        box = self._box(add, 3 * blur + 2)
        w, h = box[2] - box[0], box[3] - box[1]
        if w <= 0 or h <= 0:
            return
        m = Image.new("L", (w, h), 0)
        d = ImageDraw.Draw(m)
        for pts, value in shapes:
            d.polygon([(x - box[0], y - box[1]) for x, y in pts], fill=value)
        if blur:
            m = m.filter(ImageFilter.GaussianBlur(blur))
        if clip is not None:
            m = ImageChops.multiply(m, clip.crop(box))
        layer = paint.render(box)
        alpha = ImageChops.multiply(layer.getchannel("A"), m)
        if opacity < 1.0:
            alpha = alpha.point([int(v * opacity + 0.5) for v in range(256)])
        layer.putalpha(alpha)
        self.img.alpha_composite(layer, (box[0], box[1]))

    def paint_all(self, paint, opacity=1.0):
        s = self.size
        self.fill([([(0, 0), (s, 0), (s, s), (0, s)], 255)], paint, opacity)


class Xf:
    """Local units -> canvas px: rotate clockwise by angle, scale, translate."""

    def __init__(self, ox, oy, angle=0.0, scale=1.0):
        self.ox, self.oy, self.s = ox, oy, scale
        a = math.radians(angle)
        self.c, self.sn = math.cos(a), math.sin(a)

    def p(self, x, y):
        return (self.ox + self.s * (x * self.c - y * self.sn),
                self.oy + self.s * (x * self.sn + y * self.c))

    def pts(self, seq):
        return [self.p(x, y) for x, y in seq]


def circle_pts(cx, cy, r, n=200):
    return [(cx + r * math.cos(2 * math.pi * i / n), cy + r * math.sin(2 * math.pi * i / n))
            for i in range(n)]


def convex_hull(points):
    pts = sorted(set(points))
    if len(pts) <= 2:
        return pts

    def cross(o, a, b):
        return (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])

    lower, upper = [], []
    for p in pts:
        while len(lower) >= 2 and cross(lower[-2], lower[-1], p) <= 0:
            lower.pop()
        lower.append(p)
    for p in reversed(pts):
        while len(upper) >= 2 and cross(upper[-2], upper[-1], p) <= 0:
            upper.pop()
        upper.append(p)
    return lower[:-1] + upper[:-1]


def capsule(p0, p1, r, n=96):
    return convex_hull(circle_pts(p0[0], p0[1], r, n) + circle_pts(p1[0], p1[1], r, n))


def rrect(x0, y0, x1, y1, r, n=48):
    r = min(r, (x1 - x0) / 2, (y1 - y0) / 2)
    pts = []
    for cx, cy, a0 in ((x1 - r, y0 + r, -90), (x1 - r, y1 - r, 0), (x0 + r, y1 - r, 90),
                       (x0 + r, y0 + r, 180)):
        for i in range(n + 1):
            a = math.radians(a0 + 90 * i / n)
            pts.append((cx + r * math.cos(a), cy + r * math.sin(a)))
    return pts


def arc_band(cx, cy, r, width, a0, a1, n=240):
    """Annular arc (centre-line radius r) from angle a0 to a1 (degrees, y down, a1 > a0),
    with round caps."""
    ro, ri, rc = r + width / 2, r - width / 2, width / 2
    steps = max(12, int(n * (a1 - a0) / 360))
    cap = 24
    pts = []
    for i in range(steps + 1):
        a = math.radians(a0 + (a1 - a0) * i / steps)
        pts.append((cx + ro * math.cos(a), cy + ro * math.sin(a)))
    e = math.radians(a1)
    ex, ey = cx + r * math.cos(e), cy + r * math.sin(e)
    for i in range(1, cap):
        a = e + math.pi * i / cap
        pts.append((ex + rc * math.cos(a), ey + rc * math.sin(a)))
    for i in range(steps + 1):
        a = math.radians(a1 - (a1 - a0) * i / steps)
        pts.append((cx + ri * math.cos(a), cy + ri * math.sin(a)))
    s = math.radians(a0)
    sx, sy = cx + r * math.cos(s), cy + r * math.sin(s)
    for i in range(1, cap):
        a = s + math.pi + math.pi * i / cap
        pts.append((sx + rc * math.cos(a), sy + rc * math.sin(a)))
    return pts


def shift(pts, dx, dy):
    return [(x + dx, y + dy) for x, y in pts]


def bbox_of(pts):
    xs = [p[0] for p in pts]
    ys = [p[1] for p in pts]
    return min(xs), min(ys), max(xs), max(ys)


# =============================================================================
# The remote
# =============================================================================

def body_outline(g):
    length, wt, wb = g["length"], g["width_top"], g["width_bottom"]
    rt, rb = g["corner_top"] * wt, g["corner_bottom"] * wb
    top, bot = -length / 2, length / 2
    pts = []
    for cx, cy, r in ((-wt / 2 + rt, top + rt, rt), (wt / 2 - rt, top + rt, rt),
                      (-wb / 2 + rb, bot - rb, rb), (wb / 2 - rb, bot - rb, rb)):
        pts += circle_pts(cx, cy, r, 240)
    return convex_hull(pts)


def arcs_geometry(g, a):
    """Signal arcs as (points, alpha, end_left, end_right) in local units, concentric with
    the rounded top end."""
    if not a or not a.get("enabled"):
        return []
    wt = g["width_top"]
    cy = -g["length"] / 2 + wt / 2
    out = []
    for k in range(a["count"]):
        r = wt / 2 + a["gap"] + k * a["spacing"]
        a0, a1 = -90 - a["half_angle"], -90 + a["half_angle"]
        pts = arc_band(0.0, cy, r, a["width"], a0, a1)
        ends = [(r * math.cos(math.radians(x)), cy + r * math.sin(math.radians(x)))
                for x in (a0, a1)]
        out.append((pts, a["alpha"][k], ends[0], ends[1]))
    return out


def side_offset(g, scale):
    t = g["thickness"] * scale
    return (0.28 * t, t)


def chevron(cx, cy, direction, dist, size, stroke):
    """Two capsules forming a chevron pointing along `direction` (degrees, y down)."""
    d = math.radians(direction)
    ux, uy = math.cos(d), math.sin(d)
    px, py = -uy, ux
    depth = size * 0.5          # 90 degree opening
    apex = (cx + (dist + depth / 2) * ux, cy + (dist + depth / 2) * uy)
    base = (cx + (dist - depth / 2) * ux, cy + (dist - depth / 2) * uy)
    left = (base[0] + px * size / 2, base[1] + py * size / 2)
    right = (base[0] - px * size / 2, base[1] - py * size / 2)
    return [capsule(apex, left, stroke / 2, 48), capsule(apex, right, stroke / 2, 48)]


def triangle(cx, cy, direction, dist, size):
    d = math.radians(direction)
    ux, uy = math.cos(d), math.sin(d)
    px, py = -uy, ux
    depth = size * 0.62
    rr = size * 0.12
    apex = (cx + (dist + depth / 2 - rr) * ux, cy + (dist + depth / 2 - rr) * uy)
    base = (cx + (dist - depth / 2 + rr) * ux, cy + (dist - depth / 2 + rr) * uy)
    half = size / 2 - rr * 1.6
    pts = []
    for q in (apex, (base[0] + px * half, base[1] + py * half),
              (base[0] - px * half, base[1] - py * half)):
        pts += circle_pts(q[0], q[1], rr, 48)
    return [convex_hull(pts)]


def draw_remote(cv, xf, g, pal, arcs=None):
    u = xf.s
    length, wt = g["length"], g["width_top"]
    top = -length / 2

    def grad_v(cx, cy, r, stops):      # gradient across a round part, top to bottom on screen
        return Linear((xf.p(cx, cy)[0], xf.p(cx, cy)[1] - r * u),
                      (xf.p(cx, cy)[0], xf.p(cx, cy)[1] + r * u), stops)

    def disc(cx, cy, r):
        return xf.pts(circle_pts(cx, cy, r, 256))

    # Signal arcs, behind everything else; they fade toward their ends.
    for pts, alpha, end0, end1 in arcs_geometry(g, arcs):
        fade = arcs.get("end_fade", 1.0)
        stops = [(0.0, pal["arc"], fade), (0.5, pal["arc"], 1.0), (1.0, pal["arc"], fade)]
        cv.fill([(xf.pts(pts), 255)], Linear(xf.p(*end0), xf.p(*end1), stops), opacity=alpha)

    body = xf.pts(body_outline(g))

    # Drop shadows.
    for dx, dy, blur, alpha in pal.get("shadows") or ():
        cv.fill([(shift(body, dx * u, dy * u), 255)], Solid(pal["shadow"]), opacity=alpha,
                blur=blur * u)

    # Thickness (Minkowski sum of the convex body with the side offset).
    ox, oy = side_offset(g, u)
    side = convex_hull(body + shift(body, ox, oy))
    p_top, p_bot = xf.p(0, top), xf.p(0, -top)
    cv.fill([(side, 255)], Linear(p_top, (p_bot[0] + ox, p_bot[1] + oy), pal["side"]))

    # Face, soft cross shading (reads as a gently rounded top), edge light.
    cv.fill([(body, 255)], Linear(p_top, p_bot, pal["face"]))
    clip = cv.mask([(body, 255)])
    if pal.get("face_shade"):
        col, alpha = pal["face_shade"]
        ymid = top + 0.5 * length
        cv.fill([(body, 255)], Linear(xf.p(-wt / 2, ymid), xf.p(wt / 2, ymid),
                                      [(0.0, col, 0.0), (0.45, col, 0.0), (1.0, col, alpha)]))
    k = g["rim"] * u
    if pal.get("rim_light"):
        col, alpha = pal["rim_light"]
        cv.fill([(body, 255), (shift(body, 0.55 * k, 1.0 * k), 0)], Solid(col), opacity=alpha,
                blur=0.35 * k, clip=clip)
    if pal.get("rim_shade"):
        col, alpha = pal["rim_shade"]
        cv.fill([(body, 255), (shift(body, -0.55 * k, -1.0 * k), 0)], Solid(col), opacity=alpha,
                blur=0.5 * k, clip=clip)

    # Power key (with a soft "lit" halo when the palette asks for one).
    pr = g["power_r"] * wt
    pcx, pcy = 0.0, top + g["power_y"] * length
    if pal.get("power_glow"):
        col, alpha = pal["power_glow"]
        cv.fill([(disc(pcx, pcy, pr * 1.18), 255)], Solid(col), opacity=alpha,
                blur=0.30 * pr * u, clip=clip)
    elif pal.get("well"):
        col, alpha = pal["well"]
        cv.fill([(disc(pcx, pcy, pr * 1.16), 255)], Solid(col), opacity=alpha)
    cv.fill([(disc(pcx, pcy, pr), 255)], grad_v(pcx, pcy, pr, pal["power"]))
    gs = 0.16 * pr
    ring = arc_band(pcx, pcy, 0.47 * pr, gs, -90 + 44, 270 - 44, 160)
    bar = capsule((pcx, pcy - 0.66 * pr), (pcx, pcy - 0.16 * pr), gs / 2, 48)
    cv.fill([(xf.pts(ring), 255), (xf.pts(bar), 255)], Solid(pal["power_glyph"]))

    # D-pad.
    dr = g["dpad_r"] * wt
    dcx, dcy = 0.0, top + g["dpad_y"] * length
    if pal.get("well"):
        col, alpha = pal["well"]
        cv.fill([(disc(dcx, dcy, dr * 1.075), 255)], Solid(col), opacity=alpha)
    cv.fill([(disc(dcx, dcy, dr), 255)], grad_v(dcx, dcy, dr, pal["dpad"]))
    if g.get("dpad_style") == "ring" and pal.get("dpad_ring"):
        ring_w = 0.15 * dr
        band = (disc(dcx, dcy, dr * 0.93), 255), (disc(dcx, dcy, dr * 0.93 - ring_w), 0)
        cv.fill(list(band), Solid(pal["dpad_ring"]), opacity=0.55, blur=0.10 * dr * u)
        cv.fill(list(band), Solid(pal["dpad_ring"]))
    if pal.get("dpad_rim"):
        col, alpha = pal["dpad_rim"]
        d0 = disc(dcx, dcy, dr)
        cv.fill([(d0, 255), (shift(d0, 0, 0.05 * dr * u), 0)], Solid(col), opacity=alpha)
    style = g.get("mark", "chevron")
    for direction in (-90, 0, 90, 180):
        if style == "chevron":
            parts = chevron(dcx, dcy, direction, g["mark_r"] * dr, g["mark_size"] * dr,
                            g["mark_stroke"] * dr)
        elif style == "triangle":
            parts = triangle(dcx, dcy, direction, g["mark_r"] * dr, g["mark_size"] * dr)
        elif style == "dot":
            a = math.radians(direction)
            parts = [circle_pts(dcx + g["mark_r"] * dr * math.cos(a),
                                dcy + g["mark_r"] * dr * math.sin(a), g["mark_stroke"] * dr, 64)]
        else:
            parts = []
        if parts:
            cv.fill([(xf.pts(p), 255) for p in parts], Solid(pal["mark"]))
    orr = g["ok_r"] * dr
    col, alpha = pal["ok_shadow"]
    cv.fill([(shift(disc(dcx, dcy, orr), 0, 0.10 * orr * u), 255)], Solid(col), opacity=alpha,
            blur=0.14 * orr * u)
    cv.fill([(disc(dcx, dcy, orr), 255)], grad_v(dcx, dcy, orr, pal["ok"]))

    # Row of round keys.
    kr = g["keys_r"] * wt
    ky = top + g["keys_y"] * length
    columns = {0: (), 2: (-1, 1), 3: (-1, 0, 1)}[g.get("keys", 2)]
    for sx in columns:
        kx = sx * g["keys_dx"] * wt
        cv.fill([(disc(kx, ky, kr), 255)], grad_v(kx, ky, kr, pal["button"]))

    # Volume and channel rockers.
    if g.get("rockers"):
        rw = g["rockers_w"] * wt
        y0, y1 = (top + f * length for f in g["rockers_y"])
        for sx in (-1, 1):
            rx = sx * g["rockers_dx"] * wt
            pill = xf.pts(capsule((rx, y0 + rw / 2), (rx, y1 - rw / 2), rw / 2, 96))
            cv.fill([(pill, 255)], Linear(xf.p(rx, y0), xf.p(rx, y1), pal["button"]))
        ms = 0.085 * rw   # mark stroke
        ml = 0.30 * rw    # mark half length
        lx = -g["rockers_dx"] * wt
        ya, yb = y0 + 0.24 * (y1 - y0), y1 - 0.24 * (y1 - y0)
        marks = [capsule((lx - ml, ya), (lx + ml, ya), ms, 32),
                 capsule((lx, ya - ml), (lx, ya + ml), ms, 32),
                 capsule((lx - ml, yb), (lx + ml, yb), ms, 32)]
        rx = g["rockers_dx"] * wt
        marks += chevron(rx, ya + ml * 0.1, -90, 0, 2 * ml, 2 * ms)
        marks += chevron(rx, yb - ml * 0.1, 90, 0, 2 * ml, 2 * ms)
        cv.fill([(xf.pts(p), 255) for p in marks], Solid(pal["button_mark"]))


def remote_extent(g, arcs, tilt, scale=1.0):
    """Bounding box of the remote (+ thickness + arcs) in icon units, rotated, around (0, 0)."""
    xf = Xf(0, 0, tilt, scale)
    pts = xf.pts(body_outline(g))
    ox, oy = side_offset(g, scale)
    pts += shift(pts, ox, oy)
    for arc, *_ in arcs_geometry(g, arcs):
        pts += xf.pts(arc)
    return bbox_of(pts)


def check_safe_area(name, box):
    """Warn when important content leaves the central CONTENT_FRACTION of the canvas."""
    lo = ICON_SIZE * (1 - CONTENT_FRACTION) / 2 - 0.5
    hi = ICON_SIZE - lo
    if min(box[0], box[1]) < lo or max(box[2], box[3]) > hi:
        print(f"warning: {name} content {tuple(round(v) for v in box)} leaves the safe area "
              f"{lo:.0f}..{hi:.0f}")


# =============================================================================
# Compositions
# =============================================================================

def draw_background(cv, pal):
    s = cv.size
    if not pal.get("bg"):
        return
    (fx, fy), (tx, ty) = pal["bg_from"], pal["bg_to"]
    cv.paint_all(Linear((fx * s, fy * s), (tx * s, ty * s), pal["bg"]))
    if pal.get("glow"):
        col, alpha = pal["glow"]
        cv.paint_all(Radial((0.40 * s, 0.34 * s), 0.62 * s, 0.62 * s,
                            [(0.0, col, alpha), (0.55, col, alpha * 0.35), (1.0, col, 0.0)]))
    if pal.get("vignette"):
        col, alpha = pal["vignette"]
        cv.paint_all(Radial((0.50 * s, 0.46 * s), 0.78 * s, 0.78 * s,
                            [(0.0, col, 0.0), (0.6, col, 0.0), (1.0, col, alpha)]))


def finish(cv, opaque):
    """Reduce the supersampled canvas to ICON_SIZE (premultiplied, LANCZOS)."""
    img = cv.img.convert("RGBa").resize((ICON_SIZE, ICON_SIZE), Image.Resampling.LANCZOS)
    img = img.convert("RGBA")
    return img.convert("RGB") if opaque else img


def render_remote_icon(pal, g=REMOTE, arcs=ARCS, tilt=TILT_DEG, ss=SUPERSAMPLE):
    s = ICON_SIZE * ss
    cv = Canvas(s)
    draw_background(cv, pal)
    x0, y0, x1, y1 = remote_extent(g, arcs, tilt)
    scale = CONTENT_FRACTION * ICON_SIZE / max(x1 - x0, y1 - y0)
    cx = ICON_SIZE * (0.5 + OPTICAL_OFFSET[0]) - scale * (x0 + x1) / 2
    cy = ICON_SIZE * (0.5 + OPTICAL_OFFSET[1]) - scale * (y0 + y1) / 2
    check_safe_area("remote", (cx + scale * x0, cy + scale * y0, cx + scale * x1, cy + scale * y1))
    draw_remote(cv, Xf(cx * ss, cy * ss, tilt, scale * ss), g, pal, arcs)
    return finish(cv, opaque=bool(pal.get("bg")))


def render_alt2(ss=SUPERSAMPLE):
    """Alternative 2: TV with a glowing screen, the remote in front of it."""
    pal, tv = ALT2_PALETTE, ALT2_TV
    s = ICON_SIZE * ss
    cv = Canvas(s)
    draw_background(cv, pal)
    u = ss
    c0 = ICON_SIZE / 2
    xf = Xf((c0 + tv["centre"][0]) * u, (c0 + tv["centre"][1]) * u, 0.0, u)
    w, h = tv["size"]
    r, b = tv["radius"], tv["bezel"]
    outer = xf.pts(rrect(-w / 2, -h / 2, w / 2, h / 2, r))
    screen = xf.pts(rrect(-w / 2 + b, -h / 2 + b, w / 2 - b, h / 2 - b, r - b * 0.6))
    # Stand: a neck under the TV and a foot overlapping the neck's lower end.
    (nw, nh), (fw, fh) = tv["neck"], tv["foot"]
    stand_bottom = h / 2 + nh + fh * 0.5
    neck = xf.pts(rrect(-nw / 2, h / 2 - 4, nw / 2, h / 2 + nh, 6))
    foot = xf.pts(rrect(-fw / 2, stand_bottom - fh, fw / 2, stand_bottom, fh / 2))
    cv.fill([(shift(outer, 0, 18 * u), 255)], Solid(pal["shadow"]), opacity=0.55, blur=26 * u)
    cv.fill([(neck, 255), (foot, 255)], Linear(xf.p(0, h / 2), xf.p(0, stand_bottom),
                                               tv["stand"]))
    cv.fill([(outer, 255)], Linear(xf.p(0, -h / 2), xf.p(0, h / 2), tv["bezel_colour"]))
    cv.fill([(outer, 255), (shift(outer, 0, 3 * u), 0)], Solid("#FFFFFF"), opacity=0.22)
    cv.fill([(screen, 255)], Linear(xf.p(-w / 2, -h / 2), xf.p(w / 2, h / 2), tv["screen"]))
    clip = cv.mask([(screen, 255)])
    col, alpha = tv["glare"]
    glare = xf.pts([(-w / 2 + 40, -h / 2), (-w / 2 + 300, -h / 2), (-w / 2 + 60, h / 2),
                    (-w / 2 - 200, h / 2)])
    cv.fill([(glare, 255)], Solid(col), opacity=alpha, clip=clip)
    cv.fill([(screen, 255)], Radial(xf.p(-w / 2, -h / 2), w * 0.9, h * 1.2,
                                    [(0.0, "#FFFFFF", 0.16), (1.0, "#FFFFFF", 0.0)]), clip=clip)
    pose = ALT2_REMOTE_POSE
    rx, ry = c0 + pose["centre"][0], c0 + pose["centre"][1]
    draw_remote(cv, Xf(rx * u, ry * u, pose["tilt"], pose["scale"] * u), ALT2_REMOTE, pal)
    x0, y0, x1, y1 = remote_extent(ALT2_REMOTE, None, pose["tilt"], pose["scale"])
    tx, ty = c0 + tv["centre"][0], c0 + tv["centre"][1]
    check_safe_area("alt-2", (min(rx + x0, tx - w / 2), min(ry + y0, ty - h / 2),
                              max(rx + x1, tx + w / 2), max(ry + y1, ty + stand_bottom)))
    return finish(cv, opaque=True)


# =============================================================================
# Preview sheet
# =============================================================================

def squircle_mask(size, n=5.0, ss=4):
    big = size * ss
    a = big / 2
    pts = []
    for i in range(1440):
        t = 2 * math.pi * i / 1440
        c, s = math.cos(t), math.sin(t)
        pts.append((a + a * math.copysign(abs(c) ** (2 / n), c),
                    a + a * math.copysign(abs(s) ** (2 / n), s)))
    m = Image.new("L", (big, big), 0)
    ImageDraw.Draw(m).polygon(pts, fill=255)
    return m.resize((size, size), Image.Resampling.BOX)


def gradient_tile(size, stops, vertical=True):
    cv = Canvas(size)
    cv.paint_all(Linear((0, 0), (0, size) if vertical else (size, size), stops))
    return cv.img


def resize_icon(img, size):
    if img.mode == "RGBA":
        return img.convert("RGBa").resize((size, size), Image.Resampling.LANCZOS).convert("RGBA")
    return img.convert("RGBA").resize((size, size), Image.Resampling.LANCZOS)


def tile_default(img, size):
    tile = resize_icon(img, size)
    tile.putalpha(squircle_mask(size))
    return tile


def tile_dark(img, size):
    tile = gradient_tile(size, IOS_DARK_BACKDROP)
    tile.alpha_composite(resize_icon(img, size))
    tile.putalpha(squircle_mask(size))
    return tile


def tile_tinted(img, size):
    """Mock-up of the iOS tinted appearance: luminance of the glyph drives the tint."""
    glyph = resize_icon(img, size)
    lum = Image.new("RGBA", (size, size), (0, 0, 0, 255))
    lum.alpha_composite(glyph)
    lum = lum.convert("L")
    tint = rgba(TINT_PREVIEW)
    dark_top = tuple(int(c * 0.20) for c in tint[:3])
    dark_bot = tuple(int(c * 0.08) for c in tint[:3])
    back = gradient_tile(size, [(0.0, dark_top), (1.0, dark_bot)])
    front = Image.new("RGBA", (size, size), tint)
    tile = Image.composite(front, back, lum)
    tile.putalpha(squircle_mask(size))
    return tile


def wallpaper(w, h, dark):
    cv = Canvas(max(w, h))
    s = cv.size
    if dark:
        cv.paint_all(Linear((0, 0), (s, s), [(0.0, "#0B0F1C"), (1.0, "#1C2440")]))
        cv.paint_all(Radial((0.85 * s, 0.15 * s), 0.6 * s, 0.6 * s,
                            [(0.0, "#2A3F8F", 0.55), (1.0, "#2A3F8F", 0.0)]))
        cv.paint_all(Radial((0.1 * s, 0.9 * s), 0.5 * s, 0.5 * s,
                            [(0.0, "#3B1F5E", 0.35), (1.0, "#3B1F5E", 0.0)]))
    else:
        cv.paint_all(Linear((0, 0), (s, s), [(0.0, "#F3F6FB"), (1.0, "#C9D5E8")]))
        cv.paint_all(Radial((0.85 * s, 0.15 * s), 0.6 * s, 0.6 * s,
                            [(0.0, "#FFE2C6", 0.70), (1.0, "#FFE2C6", 0.0)]))
        cv.paint_all(Radial((0.1 * s, 0.9 * s), 0.5 * s, 0.5 * s,
                            [(0.0, "#BFE3FF", 0.60), (1.0, "#BFE3FF", 0.0)]))
    return cv.img.crop((0, 0, w, h))


def rounded_panel(sheet, box, dark, radius=36):
    x0, y0, x1, y1 = box
    wp = wallpaper(x1 - x0, y1 - y0, dark)
    m = Image.new("L", wp.size, 0)
    ImageDraw.Draw(m).rounded_rectangle((0, 0, wp.size[0] - 1, wp.size[1] - 1), radius, fill=255)
    sheet.paste(wp, (x0, y0), m)


def font(size):
    return ImageFont.load_default(size=size)


def text(sheet, xy, s, size, fill, anchor="la"):
    ImageDraw.Draw(sheet).text(xy, s, font=font(size), fill=fill, anchor=anchor)


PREVIEW_SIZES = (180, 120, 87, 60, 40)
PREVIEW_SWATCHES = [
    ("bg top-left", PALETTE["bg"][0][1]), ("bg middle", PALETTE["bg"][1][1]),
    ("bg bottom-right", PALETTE["bg"][2][1]), ("remote", PALETTE["face"][0][1]),
    ("remote shade", PALETTE["face"][2][1]), ("D-pad", PALETTE["dpad"][0][1]),
    ("D-pad deep", PALETTE["dpad"][1][1]), ("accent", PALETTE["power"][0][1]),
    ("accent deep", PALETTE["power"][1][1]),
]
ALT_NOTES = {
    "alt1": ("alt-1.png - Graphite", "Upright dark remote with a glowing cyan D-pad ring "
                                     "on a bright aqua-to-azure background."),
    "alt2": ("alt-2.png - Screen", "A TV with a glowing screen and the remote in front, "
                                   "pointing at it, on midnight indigo."),
}


def size_strip(sheet, box, title, tiles, dark):
    """Wallpaper panel with a title and icon tiles bottom-aligned, sizes labelled."""
    x0, y0, x1, y1 = box
    rounded_panel(sheet, box, dark)
    label = (232, 236, 245, 255) if dark else (40, 46, 66, 255)
    text(sheet, (x0 + 36, y0 + 20), title, 22, label)
    gap = (x1 - x0 - 72 - sum(t.size[0] for t in tiles)) / (len(tiles) - 1)
    x = x0 + 36
    base = y1 - 48
    for t in tiles:
        s = t.size[0]
        sheet.alpha_composite(t, (round(x), base - s))
        text(sheet, (round(x) + s // 2, base + 10), str(s), 18, label, "ma")
        x += s + gap


def make_preview(icons):
    margin, gutter = 64, 40
    big_panel = ICON_SIZE + 2 * 56
    row_w = sum(PREVIEW_SIZES) + 44 * (len(PREVIEW_SIZES) - 1) + 72
    row_h = 60 + max(PREVIEW_SIZES) + 56
    rows = [("Default - light wallpaper", "default", False),
            ("Default - dark wallpaper", "default", True),
            ("Dark appearance (iOS 18+), system backdrop", "dark", True),
            ("Tinted appearance (iOS 18+), sample tint", "tinted", True)]
    makers = {"default": tile_default, "dark": tile_dark, "tinted": tile_tinted}
    right_x = margin + big_panel + gutter
    W = right_x + row_w + margin
    top = 176
    rows_h = len(rows) * row_h + (len(rows) - 1) * 24
    main_h = max(big_panel + 210, rows_h)
    alt_row_h = 380
    lead = 300 + 2 * 28
    H = top + main_h + 70 + 60 + alt_row_h + lead + margin
    sheet = Image.new("RGBA", (W, H), (246, 247, 250, 255))
    ink, sub = (22, 27, 45, 255), (98, 106, 128, 255)

    text(sheet, (margin, 56), "Telemote - app icon", 50, ink)
    text(sheet, (margin, 120), "iOS rounded-corner mask applied, sizes in px. The full-bleed "
                               "1024 px artwork ships; iOS masks and scales it.", 24, sub)

    # Big 1024 tile on a light wallpaper, palette underneath.
    rounded_panel(sheet, (margin, top, margin + big_panel, top + big_panel), dark=False, radius=48)
    sheet.alpha_composite(tile_default(icons["default"], ICON_SIZE), (margin + 56, top + 56))
    text(sheet, (margin + big_panel // 2, top + big_panel + 14), "1024 px", 24, sub, "ma")
    sw_y = top + big_panel + 64
    step = big_panel // len(PREVIEW_SWATCHES)
    for i, (name, hexcol) in enumerate(PREVIEW_SWATCHES):
        sx = margin + i * step
        swatch = Image.new("RGBA", (step - 18, 64), rgba(hexcol))
        m = Image.new("L", swatch.size, 0)
        ImageDraw.Draw(m).rounded_rectangle((0, 0, swatch.size[0] - 1, 63), 14, fill=255)
        sheet.paste(swatch, (sx, sw_y), m)
        ImageDraw.Draw(sheet).rounded_rectangle((sx, sw_y, sx + swatch.size[0] - 1, sw_y + 63), 14,
                                                outline=(210, 214, 224, 255), width=2)
        text(sheet, (sx, sw_y + 74), hexcol.upper(), 18, ink)
        text(sheet, (sx, sw_y + 98), name, 16, sub)

    y = top
    for title, kind, dark in rows:
        tiles = [makers[kind](icons[kind], s) for s in PREVIEW_SIZES]
        size_strip(sheet, (right_x, y, right_x + row_w, y + row_h), title, tiles, dark)
        y += row_h + 24

    # Alternatives: a 300 px tile, then the size strip on light and dark wallpapers.
    ay = top + main_h + 70
    text(sheet, (margin, ay), "Alternative concepts (not in the asset catalog)", 32, ink)
    ay += 60
    for key in ("alt1", "alt2"):
        name, note = ALT_NOTES[key]
        rounded_panel(sheet, (margin, ay, margin + lead, ay + lead), dark=False)
        sheet.alpha_composite(tile_default(icons[key], 300), (margin + 28, ay + 28))
        sx = margin + lead + gutter
        text(sheet, (sx, ay + 4), name, 26, ink)
        text(sheet, (sx, ay + 40), note, 20, sub)
        strip_w = (W - margin - sx - gutter) // 2
        tiles = [tile_default(icons[key], s) for s in PREVIEW_SIZES]
        strip_top = ay + 76
        for j, dark in enumerate((False, True)):
            bx = sx + j * (strip_w + gutter)
            size_strip(sheet, (bx, strip_top, bx + strip_w, ay + lead),
                       "Dark wallpaper" if dark else "Light wallpaper", tiles, dark)
        ay += alt_row_h
    return sheet.convert("RGB")


# =============================================================================
# Asset catalog
# =============================================================================

def write_json(path, obj):
    data = json.dumps(obj, indent=2, separators=(",", " : "), sort_keys=True) + "\n"
    path.write_bytes(data.encode("utf-8"))


def write_catalog():
    appicon = CATALOG / "AppIcon.appiconset"
    appicon.mkdir(parents=True, exist_ok=True)
    write_json(CATALOG / "Contents.json", {"info": {"author": "xcode", "version": 1}})
    for name in (MAIN_PNG, DARK_PNG, TINTED_PNG):
        shutil.copyfile(HERE / name, appicon / name)

    def entry(name, luminosity=None):
        e = {"filename": name, "idiom": "universal", "platform": "ios", "size": "1024x1024"}
        if luminosity:
            e["appearances"] = [{"appearance": "luminosity", "value": luminosity}]
        return e

    write_json(appicon / "Contents.json", {
        "images": [entry(MAIN_PNG), entry(DARK_PNG, "dark"), entry(TINTED_PNG, "tinted")],
        "info": {"author": "xcode", "version": 1},
    })


# =============================================================================
# Main
# =============================================================================

def save_png(img, name):
    img.save(HERE / name, optimize=True)
    print(f"wrote design/icon/{name} ({img.mode} {img.size[0]}x{img.size[1]})")


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--ss", type=int, default=SUPERSAMPLE, help="supersampling factor")
    parser.add_argument("--no-catalog", action="store_true", help="skip the asset catalog copy")
    args = parser.parse_args()
    ss = max(1, args.ss)

    icons = {
        "default": render_remote_icon(PALETTE, ss=ss),
        "dark": render_remote_icon(PALETTE_DARK, ss=ss),
        "tinted": render_remote_icon(PALETTE_TINTED, ss=ss),
        "alt1": render_remote_icon(ALT1_PALETTE, g=ALT1_REMOTE, arcs=None, tilt=ALT1_TILT_DEG,
                                   ss=ss),
        "alt2": render_alt2(ss=ss),
    }
    # The tinted appearance is grayscale by construction; enforce it exactly.
    t = icons["tinted"]
    gray = t.convert("L")
    icons["tinted"] = Image.merge("RGBA", (gray, gray, gray, t.getchannel("A")))

    save_png(icons["default"], MAIN_PNG)
    save_png(icons["dark"], DARK_PNG)
    save_png(icons["tinted"], TINTED_PNG)
    save_png(icons["alt1"], "alt-1.png")
    save_png(icons["alt2"], "alt-2.png")
    save_png(make_preview(icons), "preview.png")
    if not args.no_catalog:
        write_catalog()
        print("wrote ios/App/Resources/Assets.xcassets (Contents.json, AppIcon.appiconset)")


if __name__ == "__main__":
    main()
