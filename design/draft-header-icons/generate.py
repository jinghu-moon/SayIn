from __future__ import annotations

import io
from pathlib import Path

import cairosvg
from PIL import Image, ImageDraw, ImageFont

OUT = Path(__file__).resolve().parent
OUT.mkdir(parents=True, exist_ok=True)

HEADER = (
    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" '
    'fill="none" stroke="#111111" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">'
)

SVGS: dict[str, str] = {
    # Application icon concepts
    "app-shell-diamond": """
        <rect x="3" y="3" width="18" height="18" rx="5"/>
        <path d="M12 7.5 16.5 12 12 16.5 7.5 12Z"/>
    """,
    "apps-grid": """
        <rect x="3.5" y="3.5" width="7" height="7" rx="2"/>
        <rect x="13.5" y="3.5" width="7" height="7" rx="2"/>
        <rect x="3.5" y="13.5" width="7" height="7" rx="2"/>
        <rect x="13.5" y="13.5" width="7" height="7" rx="2"/>
    """,
    "app-shell-dot": """
        <rect x="3" y="3" width="18" height="18" rx="5"/>
        <circle cx="12" cy="12" r="3.5"/>
    """,
    # Application name concepts
    "name-plate": """
        <rect x="3" y="7" width="18" height="10" rx="3"/>
        <circle cx="7" cy="12" r="1.3" fill="#111111" stroke="none"/>
        <path d="M11 12h7"/>
    """,
    "name-card": """
        <rect x="3" y="4" width="18" height="16" rx="3"/>
        <rect x="6" y="7" width="5" height="5" rx="1.5"/>
        <path d="M14 9h4 M14 13h3"/>
    """,
    "name-tag": """
        <path d="M4 6h12l4 6-4 6H4a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2Z"/>
        <circle cx="6.5" cy="12" r="1.2"/>
        <path d="M10 12h7"/>
    """,
    "name-tag-diagonal": """
        <path d="M7.5 7.5m-1 0a1 1 0 1 0 2 0a1 1 0 1 0 -2 0" fill="#111111" stroke="none"/>
        <path d="M3 6v5.172a2 2 0 0 0 .586 1.414l7.71 7.71a2.41 2.41 0 0 0 3.408 0l5.592 -5.592a2.41 2.41 0 0 0 0 -3.408l-7.71 -7.71a2 2 0 0 0 -1.414 -.586h-5.172a3 3 0 0 0 -3 3z"/>
    """,
    "name-capsule": """
        <rect x="2.5" y="8" width="19" height="8" rx="4"/>
        <path d="M8 12h8"/>
    """,
    "name-text": """
        <path d="M5 6h8 M9 6v12"/>
        <path d="M15 9h5 M15 13h4 M15 17h5"/>
    """,
    "window-title": """
        <rect x="3" y="4" width="18" height="16" rx="3"/>
        <path d="M3 9h18"/>
        <path d="M6.5 6.5h5"/>
    """,
}

for name, body in SVGS.items():
    (OUT / f"{name}.svg").write_text(
        HEADER + body + "</svg>\n",
        encoding="utf-8",
    )


def render(name: str, size: int) -> Image.Image:
    svg = HEADER + SVGS[name] + "</svg>"
    png = cairosvg.svg2png(
        bytestring=svg.encode("utf-8"),
        output_width=size,
        output_height=size,
        background_color="transparent",
    )
    return Image.open(io.BytesIO(png)).convert("RGBA")


regular = "C:/Windows/Fonts/simhei.ttf"
bold = "C:/Windows/Fonts/simhei.ttf"
font_title = ImageFont.truetype(bold, 24)
font_body = ImageFont.truetype(regular, 16)
font_section = ImageFont.truetype(bold, 30)
font_section_body = ImageFont.truetype(regular, 16)
font_size = ImageFont.truetype(regular, 13)
font_badge = ImageFont.truetype(bold, 14)

A = [
    ("app-shell-diamond", "A1 应用外壳 + 菱形", "单个应用轮廓，和真实应用图标同构", True),
    ("apps-grid", "A2 四宫格应用", "通用应用集合，但容易和工具栏网格混淆", False),
    ("app-shell-dot", "A3 应用外壳 + 圆点", "更简洁，但核心标识不够明确", False),
]
N = [
    ("name-plate", "N1 顶栏铭牌", "圆点 + 名称线；22px 缩小后容易读成开关", False),
    ("name-card", "N2 应用铭牌", "应用图标 + 双行；轮廓和 A1 应用外壳相近", False),
    ("name-tag", "N3 横向吊牌", "横向标签清楚，但和横平竖直的图标同向", False),
    ("name-tag-diagonal", "N7 斜向标签", "Tabler 原生斜向吊牌；斜向轮廓区分度最高", True),
    ("name-capsule", "N4 胶囊铭牌", "圆角胶囊 + 居中线；会与发送方式胶囊撞形", False),
    ("name-text", "N5 T + 文本行", "直接表达文本，但更像文字格式/字体设置", False),
    ("window-title", "N6 窗口标题栏", "窗口分栏 + 标题线，像窗口而不是应用名", False),
]

BG = "#F4F4F6"
CARD = "#FFFFFF"
INK = "#111111"
MUTED = "#6B6B70"
LINE = "#E3E3E8"
ACCENT = "#1F75DB"

CARD_W, CARD_H = 520, 330
GAP = 24
MARGIN = 40
WIDTH = MARGIN * 2 + CARD_W * 3 + GAP * 2


def draw_card(draw: ImageDraw.ImageDraw, x: int, y: int, item, index: int) -> None:
    name, title, note, recommended = item
    draw.rounded_rectangle(
        (x, y, x + CARD_W, y + CARD_H), radius=22, fill=CARD, outline=LINE, width=1
    )
    large = render(name, 96)
    image.paste(large, (x + 28, y + 28), large)
    draw.text((x + 148, y + 34), title, font=font_title, fill=INK)
    draw.text((x + 148, y + 70), f"{name}.svg", font=font_body, fill=MUTED)
    # Actual-size previews
    small22 = render(name, 22)
    small32 = render(name, 32)
    draw.rounded_rectangle(
        (x + 148, y + 112, x + 148 + 118, y + 112 + 68), radius=12, fill="#F7F7F9"
    )
    image.paste(small22, (x + 158, y + 122), small22)
    draw.text((x + 158, y + 150), "22px", font=font_size, fill=MUTED)
    image.paste(small32, (x + 204, y + 117), small32)
    draw.text((x + 204, y + 155), "32px", font=font_size, fill=MUTED)
    # Size comparison line
    draw.text((x + 28, y + 196), note, font=font_body, fill=MUTED)
    draw.text((x + 28, y + 232), f"#{index:02d} · 24×24 · 2px stroke", font=font_size, fill=MUTED)
    if recommended:
        bx, by = x + CARD_W - 96, y + 28
        draw.rounded_rectangle((bx, by, bx + 68, by + 28), radius=14, fill=ACCENT)
        draw.text((bx + 34, by + 6), "推荐", font=font_badge, fill="#FFFFFF", anchor="ma")


def section(draw: ImageDraw.ImageDraw, y: int, title: str, note: str) -> None:
    draw.text((MARGIN, y), title, font=font_section, fill=INK)
    draw.text((MARGIN + 160, y + 10), note, font=font_section_body, fill=MUTED)


HEIGHT = 1600
image = Image.new("RGB", (WIDTH, HEIGHT), BG)
draw = ImageDraw.Draw(image)

section(draw, 28, "应用图标", "app-icon · 卡片左上角的应用 logo 轮廓")
for col, item in enumerate(A):
    draw_card(draw, MARGIN + col * (CARD_W + GAP), 86, item, col + 1)

section(draw, 452, "应用名称", "app-name · 顶部栏中应用名称的标签")
for idx, item in enumerate(N):
    row, col = divmod(idx, 3)
    draw_card(
        draw,
        MARGIN + col * (CARD_W + GAP),
        510 + row * (CARD_H + GAP),
        item,
        idx + 1,
    )

image.save(OUT / "preview.png")
print(OUT / "preview.png")
print(f"{WIDTH}x{HEIGHT}")
