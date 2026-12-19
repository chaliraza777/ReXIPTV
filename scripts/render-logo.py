#!/usr/bin/env python3
"""Render legacy PNG launcher icons + logo previews from ic_launcher.xml.

The vector is the source of truth: design-only golden R+play mark on a
dark grid disc, NO ring/border line. Paths use only M/L/Z plus the disc
arc, so a small PIL rasterizer at 4096px supersample stays crisp.
"""
import pathlib
import re
import xml.etree.ElementTree as ET

from PIL import Image, ImageDraw

APP = pathlib.Path(__file__).resolve().parent.parent
NS = "{http://schemas.android.com/apk/res/android}"
MASTER = 4096
SCALE = MASTER / 108.0


def argb(value):
    v = value.lstrip("#")
    if len(v) == 6:
        v = "FF" + v
    return tuple(int(v[i:i + 2], 16) for i in (2, 4, 6, 0))  # RGBA


def points(path_data):
    tokens = re.findall(r"[MLZmlz]|-?\d*\.?\d+", path_data)
    pts, cmd, i, cur = [], None, 0, (0.0, 0.0)
    while i < len(tokens):
        if tokens[i].isalpha():
            cmd = tokens[i]
            i += 1
            if cmd in "Zz":
                continue
        x, y = float(tokens[i]), float(tokens[i + 1])
        i += 2
        if cmd == "m":
            cur = (cur[0] + x, cur[1] + y)
        else:
            cur = (x, y)
        pts.append((cur[0] * SCALE, cur[1] * SCALE))
        if cmd in "Mm":
            cmd = "L"
    return pts


def render_master():
    tree = ET.parse(APP / "app/src/main/res/drawable/ic_launcher.xml")
    img = Image.new("RGBA", (MASTER, MASTER), (0, 0, 0, 0))
    for path in tree.getroot().iter("path"):
        data = path.get(NS + "pathData")
        fill = path.get(NS + "fillColor")
        stroke = path.get(NS + "strokeColor")
        if "a51,51" in data:  # dark disc, no ring stroke anymore
            r = 51 * SCALE
            c = 54 * SCALE
            ImageDraw.Draw(img).ellipse([c - r, c - r, c + r, c + r],
                                        fill=argb(fill))
        elif stroke:  # grid chord
            w = max(1, round(float(path.get(NS + "strokeWidth")) * SCALE))
            ImageDraw.Draw(img).line(points(data), fill=argb(stroke), width=w)
        elif fill and argb(fill)[3]:
            layer = Image.new("RGBA", (MASTER, MASTER), (0, 0, 0, 0))
            ImageDraw.Draw(layer).polygon(points(data), fill=argb(fill))
            img.alpha_composite(layer)
    return img


def main():
    master = render_master()
    # Guard: no gold ring pixels on the top arc (away from the mark).
    px = master.load()
    for x in range(int(40 * SCALE), int(68 * SCALE), 17):
        for y in range(int(2 * SCALE), int(14 * SCALE), 17):
            r, g, b, a = px[x, y]
            assert not (a > 40 and r > 150 and g > 90 and b < 90), \
                f"gold ring pixel left at {x},{y}: {px[x, y]}"
    master.resize((1024, 1024), Image.LANCZOS).save(APP / "assets/logo-1024.png")
    for density, size in [("mdpi", 48), ("hdpi", 72), ("xhdpi", 96),
                          ("xxhdpi", 144), ("xxxhdpi", 192)]:
        d = APP / f"app/src/main/res/mipmap-{density}"
        icon = master.resize((size, size), Image.LANCZOS)
        icon.save(d / "ic_launcher.png")
        icon.save(d / "ic_launcher_round.png")
        fg_size = size * 108 // 48
        fg = Image.new("RGBA", (fg_size, fg_size), (0, 0, 0, 0))
        badge = master.resize((round(fg_size * 0.64),) * 2, Image.LANCZOS)
        off = (fg_size - badge.width) // 2
        fg.alpha_composite(badge, (off, off))
        fg.save(d / "ic_launcher_foreground.png")
    # Preview sheet: sizes + adaptive round-mask simulation.
    sheet = Image.new("RGB", (1600, 700), (20, 24, 31))
    x = 40
    for size in (512, 256, 128, 64, 48):
        sheet.paste(master.resize((size, size), Image.LANCZOS), (x, 60),
                    master.resize((size, size), Image.LANCZOS))
        x += size + 36
    mask = Image.new("L", (512, 512), 0)
    ImageDraw.Draw(mask).ellipse([0, 0, 512, 512], fill=255)
    fg = Image.new("RGBA", (512, 512), (10, 15, 24, 255))
    badge = master.resize((round(512 * 0.64),) * 2, Image.LANCZOS)
    fg.alpha_composite(badge, ((512 - badge.width) // 2,) * 2)
    sheet.paste(fg, (1040, 60), mask)
    sheet.save(APP / "assets/logo-preview.png")
    print("rendered logo PNGs, no gold ring on top arc")


if __name__ == "__main__":
    main()
