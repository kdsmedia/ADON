#!/usr/bin/env python3
"""Draws the PWA icons for the admin panel: a green shield carrying an A on a deep purple field.

The colours follow the panel theme, and the maskable variant keeps the shield inside the safe zone
so Android can crop it to a circle or a squircle without cutting the mark.
"""
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "icons"
FONT_BOLD = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"

PURPLE_TOP = (78, 12, 134)
PURPLE_BOTTOM = (16, 0, 28)
GREEN_TOP = (126, 232, 126)
GREEN_BOTTOM = (26, 108, 44)
GREEN_EDGE = (14, 68, 28)


def vertical_gradient(size: int, top: tuple, bottom: tuple) -> Image.Image:
    img = Image.new("RGB", (size, size))
    draw = ImageDraw.Draw(img)
    for y in range(size):
        t = y / max(size - 1, 1)
        draw.line([(0, y), (size, y)], fill=tuple(round(a + (b - a) * t) for a, b in zip(top, bottom)))
    return img.convert("RGBA")


def shield_points(cx: float, cy: float, w: float, h: float) -> list:
    top = cy - h / 2
    bottom = cy + h / 2
    left = cx - w / 2
    right = cx + w / 2
    shoulder = top + h * 0.40
    return [
        (cx, top),
        (right, top + h * 0.15),
        (right, shoulder),
        (cx, bottom),
        (left, shoulder),
        (left, top + h * 0.15),
    ]


def draw_icon(size: int, padding: float, rounded: bool) -> Image.Image:
    base = vertical_gradient(size, PURPLE_TOP, PURPLE_BOTTOM)
    if rounded:
        mask = Image.new("L", (size, size), 0)
        ImageDraw.Draw(mask).rounded_rectangle([0, 0, size - 1, size - 1], radius=int(size * 0.22), fill=255)
        base.putalpha(mask)

    inner = size * (1 - padding * 2)
    cx = cy = size / 2

    glow = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    ImageDraw.Draw(glow).ellipse(
        [cx - inner * 0.70, cy - inner * 0.70, cx + inner * 0.70, cy + inner * 0.70],
        fill=(126, 232, 126, 30),
    )
    base = Image.alpha_composite(base, glow)

    sw = inner * 0.84
    sh = inner * 0.92
    points = shield_points(cx, cy, sw, sh)

    shield_mask = Image.new("L", (size, size), 0)
    ImageDraw.Draw(shield_mask).polygon(points, fill=255)
    base.paste(vertical_gradient(size, GREEN_TOP, GREEN_BOTTOM), (0, 0), shield_mask)

    d = ImageDraw.Draw(base)
    d.line(points + [points[0]], fill=GREEN_EDGE, width=max(2, int(size * 0.016)), joint="curve")

    # Light falling from the top of the shield, fading out before the point.
    fade = Image.new("L", (size, size), 0)
    fd = ImageDraw.Draw(fade)
    top = int(cy - sh / 2)
    span = sh * 0.62
    for y in range(top, int(cy + sh * 0.18)):
        fd.line([(0, y), (size, y)], fill=round(58 * max(0.0, 1 - (y - top) / span)))
    sheen_mask = Image.composite(fade, Image.new("L", (size, size), 0), shield_mask)
    sheen = Image.new("RGBA", (size, size), (255, 255, 255, 255))
    sheen.putalpha(sheen_mask)
    base = Image.alpha_composite(base, sheen)

    d = ImageDraw.Draw(base)
    font = ImageFont.truetype(FONT_BOLD, int(inner * 0.50))
    box = d.textbbox((0, 0), "A", font=font)
    tx = cx - (box[2] - box[0]) / 2 - box[0]
    ty = cy - (box[3] - box[1]) / 2 - box[1] + inner * 0.02
    d.text((tx + inner * 0.014, ty + inner * 0.016), "A", font=font, fill=(10, 48, 20, 110))
    d.text((tx, ty), "A", font=font, fill=(255, 255, 255, 255))

    return base


def main() -> int:
    OUT.mkdir(exist_ok=True)
    targets = [
        ("icon-192.png", 192, 0.15, True),
        ("icon-512.png", 512, 0.15, True),
        ("icon-maskable-512.png", 512, 0.27, False),
        ("apple-touch-icon.png", 180, 0.15, False),
        ("favicon-32.png", 32, 0.11, True),
    ]
    for name, size, padding, rounded in targets:
        draw_icon(size, padding, rounded).save(OUT / name, "PNG")
        print("ditulis", OUT / name)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
