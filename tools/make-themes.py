#!/usr/bin/env python3
"""Builds YourTube's themes into app/src/main/assets/themes/<id>/: theme.json, fonts, logo.png and background pictures.

Every picture is drawn here from shapes, gradients and noise (original art: no logos, characters or screenshots of the
games, shows or programs the themes are named after). To use your own art, put files into tools/themes-own/<id>/:
  logo.png, background.(png|jpg|webp) (landscape), background_portrait.(...), font.ttf|otf, bold.ttf|otf, theme.json
and they replace what this script makes (a theme.json there is merged into the generated one).
The output and tools/themes-own/ are in .gitignore: the theme names belong to their owners, so the themes stay out of the repository.

Needs Pillow (with WebP) and numpy.  Usage: python3 tools/make-themes.py [theme-id ...]
"""
import json
import math
import random
import shutil
import sys
from pathlib import Path

import numpy as np
from PIL import Image, ImageChops, ImageDraw, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "app/src/main/assets/themes"
OWN = ROOT / "tools/themes-own"
FONTS = ROOT / "tools/fonts"
SYS_SANS_BOLD = next((p for p in ["/usr/share/fonts/liberation/LiberationSans-Bold.ttf", "/usr/share/fonts/TTF/DejaVuSans-Bold.ttf"] if Path(p).exists()), None)
LAND, PORT = (1920, 1080), (1080, 1920)
LOGO_H = 132  # px; the top bar shows it 40 dp high


# ---------------------------------------------------------------- helpers

def rgb(h):
    h = h.lstrip("#")
    return tuple(int(h[i:i + 2], 16) for i in (0, 2, 4))


def vgrad(size, stops):
    """Vertical gradient through [(pos 0..1, '#rrggbb'), ...]."""
    w, h = size
    y = np.linspace(0, 1, h)[:, None]
    out = np.zeros((h, 1, 3))
    for c in range(3):
        out[:, 0, c] = np.interp(y[:, 0], [p for p, _ in stops], [rgb(col)[c] for _, col in stops])
    return Image.fromarray(np.repeat(out, w, axis=1).astype(np.uint8), "RGB")


def radial(size, center, radius, color, power=1.6):
    """An RGBA glow: color at the centre, fading to transparent at radius."""
    w, h = size
    yy, xx = np.mgrid[0:h, 0:w]
    d = np.sqrt((xx - center[0]) ** 2 + (yy - center[1]) ** 2) / radius
    a = np.clip(1 - d, 0, 1) ** power
    img = np.zeros((h, w, 4), np.uint8)
    img[..., :3] = rgb(color)
    img[..., 3] = (a * 255).astype(np.uint8)
    return Image.fromarray(img, "RGBA")


def noise(size, scale, seed):
    """Smooth value noise 0..1 (a few octaves)."""
    rng = np.random.default_rng(seed)
    w, h = size
    acc = np.zeros((h, w))
    amp, tot = 1.0, 0.0
    for o in range(5):
        s = max(2, int(scale / (2 ** o)))
        small = rng.random((h // s + 2, w // s + 2))
        img = Image.fromarray((small * 255).astype(np.uint8)).resize((w + s * 2, h + s * 2), Image.BICUBIC)
        acc += np.asarray(img, float)[:h, :w] / 255 * amp
        tot += amp
        amp *= 0.5
    return acc / tot


def font(name, size):
    return ImageFont.truetype(str(FONTS / name) if not name.startswith("/") else name, size)


def text_mask(txt, fnt, stroke=0, spacing=0):
    """L mask of the text (with an optional outline), cropped tight."""
    if spacing:
        widths = [fnt.getlength(ch) for ch in txt]
        w = int(sum(widths) + spacing * (len(txt) - 1) + stroke * 2 + 20)
    else:
        w = int(fnt.getlength(txt) + stroke * 2 + 20)
    asc, desc = fnt.getmetrics()
    m = Image.new("L", (w, asc + desc + stroke * 2 + 20), 0)
    d = ImageDraw.Draw(m)
    if spacing:
        x = 10 + stroke
        for ch, cw in zip(txt, widths):
            d.text((x, 10 + stroke), ch, font=fnt, fill=255, stroke_width=stroke, stroke_fill=255)
            x += cw + spacing
    else:
        d.text((10 + stroke, 10 + stroke), txt, font=fnt, fill=255, stroke_width=stroke, stroke_fill=255)
    return m


def fill(mask, paint):
    """RGBA: paint (an RGB image of the same size, or a colour) through mask."""
    if isinstance(paint, str):
        paint = Image.new("RGB", mask.size, rgb(paint))
    out = paint.convert("RGBA")
    out.putalpha(mask)
    return out


def crop_alpha(img, pad=6):
    box = img.getchannel("A").point(lambda v: 255 if v > 8 else 0).getbbox()
    if not box:
        return img
    l, t, r, b = box
    return img.crop((max(0, l - pad), max(0, t - pad), min(img.width, r + pad), min(img.height, b + pad)))


def fit_height(img, h=LOGO_H):
    return img.resize((max(1, round(img.width * h / img.height)), h), Image.LANCZOS)


def layered_text(txt, fnt, paint_stops, outlines, glow=None, spacing=0):
    """Text with a vertical gradient fill and outlines [(width, colour), ...] from the outside in; optional (radius, colour) glow."""
    widest = max([w for w, _ in outlines] + [0])
    base = text_mask(txt, fnt, 0, spacing)
    pad = widest + (glow[0] * 2 if glow else 0) + 10
    W, H = base.width + pad * 2, base.height + pad * 2
    canvas = Image.new("RGBA", (W, H), (0, 0, 0, 0))

    def placed(stroke):
        m = text_mask(txt, fnt, stroke, spacing)
        full = Image.new("L", (W, H), 0)
        full.paste(m, (pad - stroke, pad - stroke))
        return full

    if glow:
        g = placed(widest).filter(ImageFilter.GaussianBlur(glow[0]))
        canvas.alpha_composite(fill(g, glow[1]))
        canvas.alpha_composite(fill(g, glow[1]))
    for w, c in sorted(outlines, key=lambda o: -o[0]):
        canvas.alpha_composite(fill(placed(w), c))
    m = placed(0)
    box = m.getbbox()
    paint = Image.new("RGB", (W, H))
    if box:
        g = vgrad((W, box[3] - box[1]), paint_stops)
        paint.paste(g.crop((0, 0, W, box[3] - box[1])), (0, box[1]))
        paint.paste(g.crop((0, 0, W, 1)).resize((W, box[1] or 1)), (0, 0))
        paint.paste(g.crop((0, g.height - 1, W, g.height)).resize((W, max(1, H - box[3]))), (0, box[3]))
    canvas.alpha_composite(fill(m, paint))
    return canvas


def save_pic(img, path):
    img.convert("RGB").save(path, "WEBP", quality=80, method=6)


# ---------------------------------------------------------------- Diablo II: stone, gold and hellfire

def diablo_bg(size, seed=1):
    w, h = size
    rnd = random.Random(seed)
    n = noise(size, 90, seed)
    fine = noise(size, 6, seed + 1)
    base = (n * 0.7 + fine * 0.3)
    img = np.zeros((h, w, 3))
    img[...] = np.array([34, 30, 27]) * (0.55 + base[..., None] * 0.9)
    # blocks of a dungeon wall: dark mortar lines, each stone a little lighter or darker
    stone = Image.fromarray(img.clip(0, 255).astype(np.uint8))
    d = ImageDraw.Draw(stone, "RGBA")
    bh = int(min(w, h) / 9)
    y = 0
    row = 0
    while y < h:
        x = -rnd.randint(0, bh)
        while x < w:
            bw = int(bh * rnd.uniform(1.3, 2.2))
            shade = rnd.randint(-18, 14)
            d.rectangle([x + 3, y + 3, x + bw - 3, y + bh - 3], fill=(128 + shade, 110 + shade, 90 + shade, 18))
            d.rectangle([x, y, x + bw, y + bh], outline=(8, 6, 5, 210), width=5)
            d.line([x + 6, y + 6, x + bw - 6, y + 6], fill=(90, 80, 70, 60), width=2)
            x += bw
        y += bh
        row += 1
    stone = stone.filter(ImageFilter.GaussianBlur(1.2)).convert("RGBA")
    # hellfire from below: red and orange glows, flame tongues, embers
    fire = Image.new("RGBA", size, (0, 0, 0, 0))
    fire.alpha_composite(radial(size, (w * 0.5, h * 1.12), max(w, h) * 0.75, "#B3200E", 1.3))
    fire.alpha_composite(radial(size, (w * 0.5, h * 1.05), max(w, h) * 0.45, "#FF7A1A", 1.8))
    flames = Image.new("L", size, 0)
    fd = ImageDraw.Draw(flames)
    for i in range(70):
        fx = rnd.uniform(-0.05, 1.05) * w
        fh = rnd.uniform(0.12, 0.42) * h
        fw = rnd.uniform(0.03, 0.08) * w
        fd.polygon([(fx - fw, h), (fx + rnd.uniform(-fw, fw), h - fh), (fx + fw, h)], fill=rnd.randint(70, 160))
    flames = flames.filter(ImageFilter.GaussianBlur(min(w, h) / 60))
    fire.alpha_composite(fill(flames, vgrad(size, [(0, "#FFD36B"), (0.6, "#FF7A1A"), (1, "#C01A08")])))
    embers = Image.new("RGBA", size, (0, 0, 0, 0))
    ed = ImageDraw.Draw(embers)
    for i in range(160):
        ex, ey = rnd.uniform(0, w), h - abs(rnd.gauss(0, 0.35)) * h
        r = rnd.uniform(1.5, 4.5)
        ed.ellipse([ex - r, ey - r, ex + r, ey + r], fill=(255, rnd.randint(140, 220), 80, rnd.randint(120, 255)))
    glow = embers.filter(ImageFilter.GaussianBlur(5))
    out = stone
    out.alpha_composite(fire)
    out.alpha_composite(glow)
    out.alpha_composite(embers)
    # vignette
    out.alpha_composite(vignette(size, 0.85))
    return out


def vignette(size, strength):
    w, h = size
    yy, xx = np.mgrid[0:h, 0:w]
    d = np.sqrt(((xx - w / 2) / (w / 2)) ** 2 + ((yy - h / 2) / (h / 2)) ** 2) / math.sqrt(2)
    a = (np.clip(d, 0, 1) ** 2.2 * 255 * strength).astype(np.uint8)
    img = np.zeros((h, w, 4), np.uint8)
    img[..., 3] = a
    return Image.fromarray(img, "RGBA")


def diablo_logo():
    own = OWN / "diablo2" / "font.ttf"  # a licensed Exocet, when it is there
    f = font(str(own), 150) if own.exists() else font("imfellsc.ttf", 170)
    t = layered_text("YourTube", f, [(0, "#FFF3C4"), (0.45, "#E2B957"), (0.55, "#A8741F"), (1, "#F0CD72")],
                     [(9, "#120804"), (4, "#5C3A10")], glow=(18, "#FF5A12AA"), spacing=4)
    return fit_height(crop_alpha(t))


# ---------------------------------------------------------------- Winamp: brushed metal, LCD green, spectrum bars

def winamp_bg(size, seed=2):
    w, h = size
    rnd = random.Random(seed)
    rng = np.random.default_rng(seed)
    # brushed dark metal: horizontal streaks
    streak = rng.random((h, 1)) * 0.5 + rng.random((h, w)) * 0.08
    streak = np.asarray(Image.fromarray((streak / streak.max() * 255).astype(np.uint8)).filter(ImageFilter.BoxBlur(0)), float) / 255
    base = vgrad(size, [(0, "#2b2b3a"), (0.5, "#1c1c28"), (1, "#121219")])
    arr = np.asarray(base, float) * (0.82 + streak[..., None] * 0.35)
    img = Image.fromarray(arr.clip(0, 255).astype(np.uint8)).convert("RGBA")
    d = ImageDraw.Draw(img, "RGBA")
    # grooves like the old player's frame
    for y in range(0, h, 6):
        d.line([0, y, w, y], fill=(0, 0, 0, 40), width=1)
    # the classic main window's frame: a lighter bevelled band at the top with the gold title stripes, rivet dots
    band = int(h * 0.05)
    d.rectangle([0, 0, w, band], fill=(58, 58, 82, 255))
    d.line([0, band, w, band], fill=(20, 20, 30, 255), width=3)
    d.line([0, 1, w, 1], fill=(120, 120, 150, 255), width=2)
    for k in range(4):
        y = band * (0.3 + k * 0.13)
        d.line([w * 0.06, y, w * 0.94, y], fill=(176, 150, 72, 255) if k % 2 == 0 else (110, 92, 40, 255), width=2)
    img.alpha_composite(radial(size, (w * 0.5, h * 0.55), max(w, h) * 0.6, "#24243a", 1.4))
    return img


def winamp_logo():
    f = font("orbitron.ttf", 140)
    t = layered_text("YourTube", f, [(0, "#FFFFFF"), (0.5, "#C8CCD8"), (0.52, "#8C90A0"), (1, "#E6E8F0")],
                     [(8, "#05050a"), (3, "#3C3F55")], spacing=6)
    t = crop_alpha(t)
    # a lightning bolt in front of the name
    bh = t.height
    bolt = Image.new("RGBA", (int(bh * 0.7), bh), (0, 0, 0, 0))
    bd = ImageDraw.Draw(bolt)
    s = bh / 100
    poly = [(40, 0), (8, 55), (30, 55), (18, 100), (62, 38), (38, 38), (58, 0)]
    poly = [(x * s, y * s) for x, y in poly]
    m = Image.new("L", bolt.size, 0)
    ImageDraw.Draw(m).polygon(poly, fill=255)
    outline = m.filter(ImageFilter.MaxFilter(9))
    bolt.alpha_composite(fill(outline, "#1a0f00"))
    bolt.alpha_composite(fill(m, vgrad(bolt.size, [(0, "#FFF27A"), (0.5, "#FFB800"), (1, "#FF7A00")])))
    out = Image.new("RGBA", (bolt.width + t.width, bh), (0, 0, 0, 0))
    out.alpha_composite(bolt, (0, 0))
    out.alpha_composite(t, (bolt.width - int(bh * 0.05), 0))
    return fit_height(crop_alpha(out))


# ---------------------------------------------------------------- Windows 95: sky and clouds, silver raised cards, navy title bar

def win95_logo():
    """Like a Windows 95 title bar: a small 16-colour program icon and the name in white."""
    f = font("w95fa.otf", 104)
    label = "YourTube"
    H = 132
    ic = 104
    tw = int(f.getlength(label))
    img = Image.new("RGBA", (ic + 26 + tw + 12, H), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    # the icon, drawn on a 16x16 grid: a grey monitor with a navy screen and a red play sign
    g = ic / 16
    x0, y0 = 0, (H - ic) / 2
    def px(x, y, w, h, c): d.rectangle([x0 + x * g, y0 + y * g, x0 + (x + w) * g - 1, y0 + (y + h) * g - 1], fill=c)
    px(1, 2, 14, 10, "#C0C0C0"); px(1, 2, 14, 1, "#FFFFFF"); px(1, 2, 1, 10, "#FFFFFF"); px(14, 2, 1, 10, "#808080"); px(1, 11, 14, 1, "#000000")
    px(3, 4, 10, 6, "#000080")
    px(6, 5, 1, 4, "#FF0000"); px(7, 5.5, 1, 3, "#FF0000"); px(8, 6, 1, 2, "#FF0000"); px(9, 6.5, 1, 1, "#FF0000")   # play sign
    px(5, 12, 6, 1, "#808080"); px(3, 13, 10, 1, "#C0C0C0"); px(3, 14, 10, 1, "#000000")
    # the title, bold like Windows 95's caption font (the outline thickens the strokes)
    d.text((ic + 26, (H - f.getbbox(label)[3]) / 2), label, font=f, fill="#FFFFFF", stroke_width=2, stroke_fill="#FFFFFF")
    return fit_height(img)


# ---------------------------------------------------------------- One Piece: open sea, a pirate ship, gold and red

def pirate_bg(size, seed=4):
    w, h = size
    rnd = random.Random(seed)
    horizon = int(h * (0.58 if h > w else 0.6))
    img = vgrad(size, [(0, "#1d6fd1"), (horizon / h * 0.85, "#7cc4f2"), (horizon / h, "#d8f0ff"), (horizon / h + 0.001, "#0f5aa8"), (1, "#062a5c")]).convert("RGBA")
    img.alpha_composite(radial(size, (w * 0.78, h * 0.18), min(w, h) * 0.32, "#FFF6C8", 1.4))
    sun = Image.new("RGBA", size, (0, 0, 0, 0))
    r = min(w, h) * 0.06
    ImageDraw.Draw(sun).ellipse([w * 0.78 - r, h * 0.18 - r, w * 0.78 + r, h * 0.18 + r], fill="#FFF8D8")
    img.alpha_composite(sun)
    # puffy clouds
    clouds = Image.new("L", size, 0)
    cd = ImageDraw.Draw(clouds)
    for i in range(9):
        cx, cy = rnd.uniform(0, 1) * w, rnd.uniform(0.08, horizon / h * 0.8) * h
        s = rnd.uniform(0.06, 0.12) * max(w, h)
        for k in range(7):
            rr = s * rnd.uniform(0.35, 0.6)
            cd.ellipse([cx + (k - 3) * s * 0.3 - rr, cy - rr * 0.8 + abs(k - 3) * s * 0.06, cx + (k - 3) * s * 0.3 + rr, cy + rr * 0.5], fill=255)
    img.alpha_composite(fill(clouds.filter(ImageFilter.GaussianBlur(3)), "#ffffff"))
    # waves: light strokes on the water
    wd = ImageDraw.Draw(img, "RGBA")
    for i in range(140):
        y = rnd.uniform(horizon + 6, h)
        k = (y - horizon) / (h - horizon)
        x = rnd.uniform(0, w)
        ln = 20 + k * 120
        wd.arc([x - ln, y - ln * 0.12, x + ln, y + ln * 0.12], 200, 340, fill=(220, 240, 255, int(60 + 120 * k)), width=max(2, int(2 + k * 4)))
    # the ship on the horizon
    s = min(w, h) / 1080 * (1.15 if h > w else 1.0)
    sx, sy = w * (0.3 if w > h else 0.28), horizon + 30 * s
    ship = Image.new("RGBA", size, (0, 0, 0, 0))
    sd = ImageDraw.Draw(ship)
    hull = [(sx - 230 * s, sy - 60 * s), (sx + 250 * s, sy - 60 * s), (sx + 200 * s, sy + 30 * s), (sx - 180 * s, sy + 30 * s)]
    sd.polygon(hull, fill="#6b3d1f")
    sd.rectangle([sx - 230 * s, sy - 72 * s, sx + 250 * s, sy - 58 * s], fill="#8a5428")
    for mx, mh in [(-90, 330), (70, 390)]:
        sd.rectangle([sx + (mx - 6) * s, sy - (60 + mh) * s, sx + (mx + 6) * s, sy - 60 * s], fill="#4a2a14")
        top = sy - (60 + mh) * s
        sd.polygon([(sx + (mx - 120) * s, top + 40 * s), (sx + (mx + 120) * s, top + 40 * s), (sx + (mx + 135) * s, top + 210 * s), (sx + (mx - 135) * s, top + 210 * s)], fill="#F6EEDC")
        sd.line([sx + (mx - 120) * s, top + 40 * s, sx + (mx + 120) * s, top + 40 * s], fill="#4a2a14", width=max(2, int(6 * s)))
    # a black flag with a plain skull and crossed bones
    fx, fy = sx + 76 * s, sy - 450 * s - 60 * s
    sd.rectangle([fx, fy, fx + 120 * s, fy + 80 * s], fill="#111111")
    cx, cy = fx + 60 * s, fy + 38 * s
    sd.line([cx - 32 * s, cy + 26 * s, cx + 32 * s, cy - 12 * s], fill="#f2f2f2", width=max(2, int(9 * s)))
    sd.line([cx - 32 * s, cy - 12 * s, cx + 32 * s, cy + 26 * s], fill="#f2f2f2", width=max(2, int(9 * s)))
    sd.ellipse([cx - 20 * s, cy - 26 * s, cx + 20 * s, cy + 10 * s], fill="#f2f2f2")
    sd.ellipse([cx - 11 * s, cy - 14 * s, cx - 3 * s, cy - 5 * s], fill="#111111")
    sd.ellipse([cx + 3 * s, cy - 14 * s, cx + 11 * s, cy - 5 * s], fill="#111111")
    img.alpha_composite(ship)
    # seagulls
    gd = ImageDraw.Draw(img, "RGBA")
    for i in range(6):
        gx, gy, gs = rnd.uniform(0.45, 0.95) * w, rnd.uniform(0.1, 0.4) * h, rnd.uniform(12, 26) * s
        gd.arc([gx - gs, gy - gs / 2, gx, gy + gs / 2], 200, 340, fill=(30, 40, 60, 220), width=3)
        gd.arc([gx, gy - gs / 2, gx + gs, gy + gs / 2], 200, 340, fill=(30, 40, 60, 220), width=3)
    return img


def straw_hat(width):
    hgt = int(width * 0.55)
    img = Image.new("RGBA", (width, hgt), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    brim = [width * 0.02, hgt * 0.5, width * 0.98, hgt * 0.95]
    d.ellipse([brim[0] - 5, brim[1] - 5, brim[2] + 5, brim[3] + 5], fill="#3a2208")
    d.ellipse(brim, fill="#EBC860")
    crown = [width * 0.24, hgt * 0.04, width * 0.76, hgt * 0.86]
    d.chord([crown[0] - 5, crown[1] - 5, crown[2] + 5, crown[3] + 5], 180, 360, fill="#3a2208")
    d.chord(crown, 180, 360, fill="#F2D477")
    d.rectangle([crown[0], hgt * 0.37, crown[2], hgt * 0.47], fill="#D21F1F")
    for i in range(14):  # straw texture
        x = brim[0] + (brim[2] - brim[0]) * (i + 0.5) / 14
        d.line([x, hgt * 0.62, x + width * 0.02, hgt * 0.8], fill="#C9A443", width=2)
    return img


def pirate_logo():
    f = font("luckiestguy.ttf", 150)
    t = crop_alpha(layered_text("YourTube", f, [(0, "#FFF7C2"), (0.5, "#FFD23C"), (1, "#F28C00")],
                                [(14, "#0B2A57"), (7, "#D12020"), (3, "#3A1A00")], spacing=2))
    hat = crop_alpha(straw_hat(int(t.height * 0.8)).rotate(14, expand=True, resample=Image.BICUBIC), 0)
    # the hat sits on the first letter, covering only its top
    rise = int(hat.height * 0.78)
    out = Image.new("RGBA", (t.width + 10, t.height + rise), (0, 0, 0, 0))
    out.alpha_composite(t, (0, rise))
    out.alpha_composite(hat, (int(t.height * 0.02), 0))
    return fit_height(crop_alpha(out))


# ---------------------------------------------------------------- Dragon Ball Z: energy aura, speed lines, an orange orb

def aura_bg(size, seed=5):
    w, h = size
    rnd = random.Random(seed)
    img = vgrad(size, [(0, "#0a0f2e"), (0.5, "#1b2a78"), (1, "#3a1460")]).convert("RGBA")
    cx, cy = w * 0.5, h * (0.42 if h > w else 0.5)
    # speed lines from the centre
    lines = Image.new("L", size, 0)
    ld = ImageDraw.Draw(lines)
    for i in range(140):
        a = rnd.uniform(0, math.tau)
        r0, r1 = rnd.uniform(0.15, 0.35) * max(w, h), max(w, h)
        da = rnd.uniform(0.004, 0.018)
        ld.polygon([(cx + math.cos(a) * r0, cy + math.sin(a) * r0), (cx + math.cos(a - da) * r1, cy + math.sin(a - da) * r1),
                    (cx + math.cos(a + da) * r1, cy + math.sin(a + da) * r1)], fill=rnd.randint(40, 120))
    img.alpha_composite(fill(lines.filter(ImageFilter.GaussianBlur(2)), "#9fc4ff"))
    # the aura: layered flame-like glows
    img.alpha_composite(radial(size, (cx, cy), min(w, h) * 0.75, "#FF7A00", 1.2))
    aura = Image.new("L", size, 0)
    ad = ImageDraw.Draw(aura)
    for i in range(90):
        a = rnd.uniform(0, math.tau)
        r = min(w, h) * rnd.uniform(0.25, 0.5)
        tip = r * rnd.uniform(1.2, 1.9)
        da = rnd.uniform(0.08, 0.2)
        ad.polygon([(cx + math.cos(a - da) * r, cy + math.sin(a - da) * r), (cx + math.cos(a) * tip, cy + math.sin(a) * tip - tip * 0.25),
                    (cx + math.cos(a + da) * r, cy + math.sin(a + da) * r)], fill=rnd.randint(80, 200))
    aura = aura.filter(ImageFilter.GaussianBlur(min(w, h) / 70))
    img.alpha_composite(fill(aura, "#FFC21A"))
    img.alpha_composite(radial(size, (cx, cy), min(w, h) * 0.33, "#FFF6B0", 1.5))
    # lightning
    zd = ImageDraw.Draw(img, "RGBA")
    for k in range(5):
        x, y = rnd.uniform(0, w), 0
        pts = [(x, y)]
        while y < h * rnd.uniform(0.3, 0.6):
            x += rnd.uniform(-60, 60); y += rnd.uniform(30, 80); pts.append((x, y))
        zd.line(pts, fill=(200, 220, 255, 150), width=4)
    # the orange orb with red stars
    orb_r = min(w, h) * 0.13
    ox, oy = cx, cy
    orb = Image.new("RGBA", size, (0, 0, 0, 0))
    orb.alpha_composite(radial(size, (ox, oy), orb_r * 1.6, "#FFB000", 1.0))
    od = ImageDraw.Draw(orb)
    od.ellipse([ox - orb_r, oy - orb_r, ox + orb_r, oy + orb_r], fill="#FF9A1F", outline="#B35400", width=6)
    hl = radial(size, (ox - orb_r * 0.35, oy - orb_r * 0.4), orb_r * 0.7, "#FFF2C8", 1.4)
    orb.alpha_composite(hl)
    for sx, sy, sr in [(-0.32, 0.05, 0.22), (0.3, -0.12, 0.2), (0.05, 0.38, 0.2), (0.12, -0.02, 0.16)]:
        star(od, ox + sx * orb_r, oy + sy * orb_r, sr * orb_r, "#D81E1E")
    img.alpha_composite(orb)
    img.alpha_composite(vignette(size, 0.7))
    return img


def star(d, cx, cy, r, color):
    pts = []
    for i in range(10):
        a = -math.pi / 2 + i * math.pi / 5
        rr = r if i % 2 == 0 else r * 0.45
        pts.append((cx + math.cos(a) * rr, cy + math.sin(a) * rr))
    d.polygon(pts, fill=color)


def aura_logo():
    own = OWN / "dbz" / "bold.ttf"  # Saiyan Sans, when it is there
    f = font(str(own), 170) if own.exists() else font("bangers.ttf", 160)
    t = crop_alpha(layered_text("YOURTUBE", f, [(0, "#FFF56B"), (0.5, "#FFB800"), (1, "#FF5A00")],
                                [(14, "#0a0a14"), (8, "#C81A1A"), (3, "#2a0a00")], spacing=4))
    if own.exists():  # the font draws its own dragon-ball O
        return fit_height(t)
    r = int(t.height * 0.48)
    orb = Image.new("RGBA", (r * 2 + 16, r * 2 + 16), (0, 0, 0, 0))
    od = ImageDraw.Draw(orb)
    od.ellipse([0, 0, r * 2 + 14, r * 2 + 14], fill="#0a0a14")
    od.ellipse([6, 6, r * 2 + 8, r * 2 + 8], fill="#FF9A1F")
    orb.alpha_composite(radial(orb.size, (r * 0.75, r * 0.7), r * 0.8, "#FFF2C8", 1.3))
    star(od, r + 7, r + 9, r * 0.42, "#D81E1E")
    out = Image.new("RGBA", (t.width + orb.width - 20, t.height), (0, 0, 0, 0))
    out.alpha_composite(orb, (0, (t.height - orb.height) // 2))
    out.alpha_composite(t, (orb.width - 20, 0))
    return fit_height(crop_alpha(out))


# ---------------------------------------------------------------- the themes

THEMES = {
    "diablo2": dict(
        # Diablo II's own text colours: unique-item gold, magic blue, health red, grey for the rest
        json={"name": "Diablo II", "category": "Games", "corner": 0, "border": "#6E5A33", "scrim": "#8C000000",
              "bar": ["#160f0b", "#2d1d12", "#160f0b"], "bar_text": "#C7B377",
              "colors": {"bg": "#0c0907", "card": "#D9181310", "card_focus": "#E82e2416", "text": "#C7B377", "muted": "#9a9a9a",
                         "accent": "#B32B1E", "link": "#6969FF", "divider": "#3d3122"}},
        fonts={"font": "imfellsc.ttf"}, bg=diablo_bg, logo=diablo_logo),
    "winamp": dict(
        json={"name": "Winamp", "category": "Software", "corner": 0.15, "border": "#4A4A62", "scrim": "#66000000", "visualizer": "spectrum",
              "bar": ["#2a2a3c", "#4a4a68", "#2a2a3c"], "bar_text": "#E8E8F0",
              "colors": {"bg": "#0b0b10", "card": "#E6000000", "card_focus": "#F0101c50", "text": "#3CF03C", "muted": "#9cb89c",
                         "accent": "#F2B807", "link": "#7aa8ff", "divider": "#2c3a2c"}},
        fonts={"font": "sharetechmono.ttf"}, bg=winamp_bg, logo=winamp_logo),
    "win95": dict(
        # a maximised Windows 95 program: navy caption bar, grey window face, raised buttons, sunken white fields, the taskbar below
        json={"name": "Windows 95", "category": "Software", "corner": 0, "bevel": True,
              "bar": ["#000080"], "bar_text": "#FFFFFF",
              "colors": {"bg": "#C0C0C0", "card": "#C0C0C0", "card_focus": "#DFDFDF", "text": "#000000", "muted": "#404040",
                         "accent": "#000080", "link": "#0000FF", "divider": "#808080"}},
        fonts={"font": "w95fa.otf"}, bg=None, logo=win95_logo),
    "onepiece": dict(
        json={"name": "One Piece", "category": "Series", "corner": 1.3, "border": "#E8B33A", "scrim": "#8C04142C",
              "bar": ["#3b2414", "#5e3b20", "#3b2414"], "bar_text": "#FFF1D0",
              "colors": {"bg": "#071a33", "card": "#D90c2847", "card_focus": "#E8163a63", "text": "#FFF4DC", "muted": "#c4cfdd",
                         "accent": "#E02424", "link": "#FFC93C", "divider": "#24446b"}},
        fonts={"bold_font": "luckiestguy.ttf"}, bg=pirate_bg, logo=pirate_logo),
    "dbz": dict(
        json={"name": "Dragon Ball Z", "category": "Series", "corner": 1.0, "border": "#FF8A00", "scrim": "#8C060a24",
              "bar": ["#0b1640", "#1d2d7a", "#0b1640"], "bar_text": "#FFFFFF",
              "colors": {"bg": "#0a1030", "card": "#D914204A", "card_focus": "#E8243570", "text": "#FFFFFF", "muted": "#bcc6ea",
                         "accent": "#FF8A00", "link": "#FFD23F", "divider": "#2a3570"}},
        fonts={"bold_font": "bangers.ttf", "font": "system:sans-serif-condensed"}, bg=aura_bg, logo=aura_logo),
}


def own_file(tid, stem):
    d = OWN / tid
    for ext in ("png", "webp", "jpg", "jpeg"):
        if (d / f"{stem}.{ext}").exists():
            return d / f"{stem}.{ext}"
    return None


def build(tid, spec):
    out = OUT / tid
    shutil.rmtree(out, ignore_errors=True)
    out.mkdir(parents=True)
    j = json.loads(json.dumps(spec["json"]))
    # fonts: copied unmodified (their licences sit next to them in tools/fonts)
    for key, name in spec["fonts"].items():
        if name.startswith("system:"):
            j[key] = name
            continue
        stem = "font" if key == "font" else "bold"
        if any((OWN / tid / f"{stem}.{e}").exists() for e in ("ttf", "otf")):
            continue  # replaced by your own font below
        shutil.copy(FONTS / name, out / name)
        j[key] = name
    # your own fonts (e.g. a licensed copy of the original game font): font.ttf / font.otf, bold.ttf / bold.otf
    for key, stem in (("font", "font"), ("bold_font", "bold")):
        for ext in ("ttf", "otf"):
            mine = OWN / tid / f"{stem}.{ext}"
            if mine.exists():
                shutil.copy(mine, out / f"{stem}.{ext}")
                j[key] = f"{stem}.{ext}"
                break
    # logo
    mine = own_file(tid, "logo")
    logo = Image.open(mine).convert("RGBA") if mine else spec["logo"]()
    fit_height(crop_alpha(logo, 2) if mine else logo).save(out / "logo.png", optimize=True)
    j["logo"] = "logo.png"
    # background pictures (landscape for the car and tablets, portrait for phones)
    for key, stem, size in (("background", "background", LAND), ("background_portrait", "background_portrait", PORT)):
        mine = own_file(tid, stem) or (own_file(tid, "background") if stem == "background_portrait" else None)
        if not mine and not spec["bg"]:
            continue
        img = Image.open(mine) if mine else spec["bg"](size)
        if mine:  # centre crop to the size
            k = max(size[0] / img.width, size[1] / img.height)
            img = img.resize((math.ceil(img.width * k), math.ceil(img.height * k)), Image.LANCZOS)
            l, t = (img.width - size[0]) // 2, (img.height - size[1]) // 2
            img = img.crop((l, t, l + size[0], t + size[1]))
        save_pic(img, out / f"{stem}.webp")
        j[key] = f"{stem}.webp"
    if (OWN / tid / "theme.json").exists():
        mine = json.loads((OWN / tid / "theme.json").read_text())
        j.setdefault("colors", {}).update(mine.pop("colors", {}))
        j.update(mine)
    (out / "theme.json").write_text(json.dumps(j, indent=2, ensure_ascii=False) + "\n")
    size = sum(f.stat().st_size for f in out.iterdir())
    print(f"{tid:10} {j['name']:15} {size // 1024:5} KB")


if __name__ == "__main__":
    want = sys.argv[1:] or list(THEMES)
    for tid in want:
        build(tid, THEMES[tid])
