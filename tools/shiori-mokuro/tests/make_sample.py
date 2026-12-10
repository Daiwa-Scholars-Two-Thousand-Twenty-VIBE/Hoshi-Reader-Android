"""Draw a tiny fake manga volume for a real end-to-end run (needs Pillow and a CJK font).

    ~/.local/opt/mokuro-venv/bin/python tests/make_sample.py OUT_DIR

Writes OUT_DIR/sample-vol/page1.png ... page3.png (1200x1700) with white speech
bubbles holding vertical and horizontal Japanese text, and OUT_DIR/expected.json
with the text drawn on each page.
"""

import json
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

FONT_CANDIDATES = [
    "/usr/share/fonts/noto-cjk/NotoSansCJK-Bold.ttc",
    "/usr/share/fonts/noto-cjk/NotoSansCJK-Regular.ttc",
    "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
]
JP_INDEX = 0  # face 0 of NotoSansCJK*.ttc is the JP face

W, H = 1200, 1700

# Each bubble: (kind, (x, y) top-left, lines). Vertical columns run right to left.
PAGES = [
    [
        ("v", (850, 120), ["今日は学校に", "行きたくない"]),
        ("v", (250, 700), ["どうして", "そんなことを", "言うの？"]),
        ("h", (380, 1350), ["明日は雨が降るらしい。"]),
    ],
    [
        ("v", (900, 150), ["お腹が", "すいた"]),
        ("v", (150, 200), ["ちょっと", "待ってよ！"]),
        ("h", (300, 1100), ["電車に乗り遅れた。", "もう間に合わない。"]),
    ],
    [
        ("v", (820, 300), ["本当に", "ありがとう", "ございました"]),
        ("h", (200, 1300), ["また会いましょう。"]),
    ],
]

FONT_SIZE = 52
PAD = 40


def find_font():
    for path in FONT_CANDIDATES:
        if Path(path).is_file():
            return ImageFont.truetype(path, FONT_SIZE, index=JP_INDEX)
    sys.exit("no CJK font found; install noto-fonts-cjk")


def draw_bubble(draw, font, kind, origin, lines):
    x0, y0 = origin
    step = int(FONT_SIZE * 1.15)
    if kind == "v":
        cols = len(lines)
        longest = max(len(line) for line in lines)
        bw, bh = cols * step + 2 * PAD, longest * step + 2 * PAD
        draw.ellipse([x0 - PAD, y0 - PAD, x0 + bw + PAD, y0 + bh + PAD], fill="white", outline="black", width=5)
        for c, line in enumerate(lines):
            cx = x0 + PAD + (cols - 1 - c) * step  # first line on the right
            for r, ch in enumerate(line):
                cy = y0 + PAD + r * step
                if ch in "、。":
                    draw.text((cx + FONT_SIZE * 0.6, cy - FONT_SIZE * 0.5), ch, font=font, fill="black")
                elif ch in "ー":
                    draw.text((cx, cy), "｜", font=font, fill="black")
                else:
                    draw.text((cx, cy), ch, font=font, fill="black")
    else:
        longest = max(font.getlength(line) for line in lines)
        bw, bh = int(longest) + 2 * PAD, len(lines) * step + 2 * PAD
        draw.rounded_rectangle([x0, y0, x0 + bw, y0 + bh], radius=50, fill="white", outline="black", width=5)
        for r, line in enumerate(lines):
            draw.text((x0 + PAD, y0 + PAD + r * step), line, font=font, fill="black")


def main():
    out = Path(sys.argv[1] if len(sys.argv) > 1 else ".").resolve()
    vol = out / "sample-vol"
    vol.mkdir(parents=True, exist_ok=True)
    font = find_font()
    expected = {}
    for i, bubbles in enumerate(PAGES, start=1):
        img = Image.new("RGB", (W, H), (205, 205, 205))  # grey "screentone" background
        draw = ImageDraw.Draw(img)
        draw.rectangle([30, 30, W - 30, H - 30], outline="black", width=8)  # panel border
        for kind, origin, lines in bubbles:
            draw_bubble(draw, font, kind, origin, lines)
        name = f"page{i}.png"
        img.save(vol / name)
        expected[name] = ["".join(lines) for _, _, lines in bubbles]
    (out / "expected.json").write_text(json.dumps(expected, ensure_ascii=False, indent=1), encoding="utf-8")
    print(vol)


if __name__ == "__main__":
    main()
