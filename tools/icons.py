#!/usr/bin/env python3
"""Rebuild the icon font the panel uses from Font Awesome's official release.

The panel wears 70 icons out of the 2 000 Font Awesome ships, but a CDN link charged it for all of
them: 100 KB of CSS plus 156 KB of webfont on every cold load, blocking the first paint. This writes
a subset font and a CSS file that carry only the glyphs `admin.html` and `panel/*.js` actually name.

    python3 tools/icons.py            # rewrite panel/icons.css and the woff2 files
    python3 tools/icons.py --check    # fail if the committed files are stale

Run it whenever a new `fa-*` class is added; an unknown name is reported so a typo cannot ship as an
invisible box.
"""
import argparse
import glob
import os
import re
import subprocess
import sys
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT_CSS = os.path.join(ROOT, "panel", "icons.css")
SOURCES = [os.path.join(ROOT, "admin.html")] + sorted(glob.glob(os.path.join(ROOT, "panel", "*.js")))

VERSION = "6.5.0"
BASE = f"https://cdnjs.cloudflare.com/ajax/libs/font-awesome/{VERSION}"
CACHE = os.path.join("/tmp", "adon-icons")

FAMILIES = {
    "solid": ("fa-solid-900.woff2", "FA Solid", "fa-solid"),
    "regular": ("fa-regular-400.woff2", "FA Regular", "fa-regular"),
}

CONTENT = re.compile(r'content:"\\([0-9a-f]{1,6})"')
SELECTOR = re.compile(r'\.fa-([a-z0-9-]+)')
USE = re.compile(r"fa-[a-z0-9-]+")

# Style, size and animation modifiers: they carry no codepoint, so the subset never needs them.
UTILITIES = {
    "solid", "regular", "brands", "spin", "pulse", "fw", "ul", "li", "border", "inverse",
    "2x", "lg", "sm", "xs", "1x", "3x", "4x", "5x", "10x",
    "beat", "fade", "shake", "bounce", "flip-horizontal", "flip-vertical",
    "rotate-90", "rotate-180", "rotate-270", "stack", "stack-1x", "stack-2x",
    "pull-left", "pull-right",
}


def fetch(name, url):
    os.makedirs(CACHE, exist_ok=True)
    path = os.path.join(CACHE, name)
    if not os.path.exists(path):
        with urllib.request.urlopen(url, timeout=60) as r, open(path, "wb") as f:
            f.write(r.read())
    return path


def glyphs():
    css = open(fetch("all.min.css", f"{BASE}/css/all.min.css"), encoding="utf-8").read()
    table = {}
    # A codepoint may be shared by a list of aliases, so every name in the selector before the
    # declaration belongs to that content value.
    for block in css.split("}"):
        hit = CONTENT.search(block)
        if not hit:
            continue
        for name in SELECTOR.findall(block.split("{")[0]):
            table.setdefault(name, hit.group(1))
    return table


def used():
    names = set()
    for path in SOURCES:
        text = open(path, encoding="utf-8").read()
        if "fa-${" in text:
            print(f"peringatan: {os.path.basename(path)} menyusun nama ikon saat runtime; "
                  "tulis kelasnya utuh supaya ikut masuk subset")
        names.update(n[3:] for n in USE.findall(text))
    return sorted(names)


def verify(src, wanted):
    """A glyph Font Awesome Free keeps in another family renders as an empty box."""
    from fontTools.ttLib import TTFont

    cmap = set(TTFont(src).getBestCmap())
    missing = sorted(n for n, c in wanted.items() if int(c, 16) not in cmap)
    if missing:
        sys.exit("bukan ikon solid Font Awesome Free (mungkin brands/pro): " + ", ".join(missing))


def subset(src, codes, out):
    unicodes = ",".join("U+" + c.upper() for c in sorted(codes))
    subprocess.run(
        [
            sys.executable, "-m", "fontTools.subset", src,
            f"--unicodes={unicodes}",
            "--flavor=woff2",
            "--layout-features=*",
            "--no-hinting",
            f"--output-file={out}",
        ],
        check=True,
    )


def build():
    table = glyphs()
    names = used()
    unknown = [n for n in names if n not in table and n not in UTILITIES]
    wanted = {n: table[n] for n in names if n in table}
    if unknown:
        # A name Font Awesome Free does not ship renders as an empty box, so it must fail loudly.
        sys.exit("ikon tidak ada di Font Awesome Free: " + ", ".join(unknown))
    if not wanted:
        sys.exit("tidak ada ikon yang ditemukan")

    os.makedirs(os.path.dirname(OUT_CSS), exist_ok=True)
    css = [
        "/* Dibuat oleh tools/icons.py dari Font Awesome 6.5.0. Jangan diedit tangan. */",
    ]
    for kind, (file, family, cls) in FAMILIES.items():
        src = fetch(file, f"{BASE}/webfonts/{file}")
        if kind == "solid":
            verify(src, wanted)
        out = os.path.join(ROOT, "panel", f"icons-{kind}.woff2")
        subset(src, wanted.values(), out)
        css.append(
            f"@font-face{{font-family:'{family}';font-style:normal;font-weight:"
            f"{'900' if kind == 'solid' else '400'};font-display:block;"
            f"src:url(icons-{kind}.woff2) format('woff2')}}"
        )
    css.append(
        ".fa-solid,.fas{font-family:'FA Solid';font-weight:900}"
        ".fa-regular,.far{font-family:'FA Regular';font-weight:400}"
        ".fa-solid,.fa-regular,.fas,.far{display:inline-block;font-style:normal;"
        "font-variant:normal;line-height:1;text-rendering:auto;"
        "-webkit-font-smoothing:antialiased;-moz-osx-font-smoothing:grayscale}"
        ".fa-solid:before,.fa-regular:before,.fas:before,.far:before{content:var(--fa)}"
        ".fa-2x{font-size:2em}"
        ".fa-spin{animation:fa-spin 2s linear infinite}"
        "@keyframes fa-spin{to{transform:rotate(1turn)}}"
    )
    for name, code in sorted(wanted.items()):
        css.append(f'.fa-{name}{{--fa:"\\{code}"}}')
    text = "\n".join(css) + "\n"
    print(f"{len(wanted)} ikon, css {len(text)} B")
    return text


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true")
    args = ap.parse_args()
    text = build()
    if args.check:
        old = open(OUT_CSS, encoding="utf-8").read() if os.path.exists(OUT_CSS) else ""
        if old != text:
            sys.exit("panel/icons.css basi: jalankan python3 tools/icons.py")
        print("panel/icons.css sudah mutakhir")
        return
    open(OUT_CSS, "w", encoding="utf-8").write(text)


if __name__ == "__main__":
    main()
