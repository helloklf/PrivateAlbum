# -*- coding: utf-8 -*-
"""按与 vector drawable 相同的坐标(108x108)渲染图标预览，用于目检造型和配色。"""
import numpy as np
from PIL import Image, ImageDraw

S = 4  # 缩放
N = 108 * S


def lerp_color(c1, c2, t):
    return tuple(int(round(c1[i] + (c2[i] - c1[i]) * t)) for i in range(3))


def add_gradient(base, c1, c2, start, end):
    """在 base(RGBA) 上加线性渐变（按投影参数 t 在 start->end 上）"""
    h, w = base.shape[:2]
    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
    dx, dy = end[0] - start[0], end[1] - start[1]
    t = ((xx - start[0]) * dx + (yy - start[1]) * dy) / (dx * dx + dy * dy)
    t = np.clip(t, 0, 1)[..., None]
    col = (np.array(c1, np.float32) * (1 - t) + np.array(c2, np.float32) * t)
    return col


def rrect_path(x, y, w, h, r):
    return [(x, y, w, h, r)]


def draw_rrect(draw, x, y, w, h, r, **kw):
    draw.rounded_rectangle([x * S, y * S, (x + w) * S, (y + h) * S], radius=r * S, **kw)


def make_icon():
    # --- background ---
    bg = add_gradient(np.zeros((N, N, 3), np.float32), (94, 109, 255), (58, 42, 160), (0, 0), (108 * S, 108 * S))
    img = Image.fromarray(bg.clip(0, 255).astype(np.uint8), "RGB").convert("RGBA")

    overlay = Image.new("RGBA", (N, N), (0, 0, 0, 0))
    od = ImageDraw.Draw(overlay)
    # 装饰光斑
    od.ellipse([(78 - 26) * S, (26 - 26) * S, (78 + 26) * S, (26 + 26) * S], fill=(255, 255, 255, 18))
    od.ellipse([(24 - 30) * S, (86 - 30) * S, (24 + 30) * S, (86 + 30) * S], fill=(0, 0, 0, 28))
    od.ellipse([(88 - 12) * S, (80 - 12) * S, (88 + 12) * S, (80 + 12) * S], fill=(255, 255, 255, 12))
    img = Image.alpha_composite(img, overlay)

    d = ImageDraw.Draw(img, "RGBA")
    # --- 卡片投影 ---
    draw_rrect(d, 34, 34, 42, 36, 7, fill=(11, 11, 59, 72))
    # --- 卡片本体：白色渐变 ---
    card = Image.new("RGBA", (N, N), (0, 0, 0, 0))
    cd = ImageDraw.Draw(card)
    draw_rrect(cd, 33, 30, 42, 36, 6.5, fill=(255, 255, 255, 255))
    grad = add_gradient(np.zeros((N, N, 3), np.float32), (255, 255, 255), (232, 235, 255), (0, 30 * S), (0, 66 * S))
    mask = card.split()[3]
    img.paste(Image.fromarray(grad.clip(0, 255).astype(np.uint8), "RGB"), (0, 0), mask)
    d = ImageDraw.Draw(img, "RGBA")

    # --- 卡片内的照片区域（圆角裁剪） ---
    px, py, pw, ph, pr = 36.5, 33.5, 35, 22.5, 2.5
    photo_mask = Image.new("L", (N, N), 0)
    ImageDraw.Draw(photo_mask).rounded_rectangle([px * S, py * S, (px + pw) * S, (py + ph) * S], radius=pr * S, fill=255)
    photo = Image.new("RGBA", (N, N), (0, 0, 0, 0))
    sky = add_gradient(np.zeros((N, N, 3), np.float32), (123, 134, 255), (195, 155, 255), (px * S, py * S), ((px + pw) * S, (py + ph) * S))
    photo = Image.fromarray(sky.clip(0, 255).astype(np.uint8), "RGB").convert("RGBA")
    pd = ImageDraw.Draw(photo)
    # 太阳
    pd.ellipse([(44.5 - 4.2) * S, (41.5 - 4.2) * S, (44.5 + 4.2) * S, (41.5 + 4.2) * S], fill=(255, 209, 102, 255))
    # 远山
    pd.polygon([(36 * S, 58 * S), (48 * S, 43.5 * S), (56 * S, 51 * S), (62 * S, 45.5 * S), (72 * S, 58 * S)], fill=(76, 63, 196, 255))
    # 近山
    pd.polygon([(36 * S, 58 * S), (45 * S, 47.5 * S), (52 * S, 54 * S), (57 * S, 49.5 * S), (66 * S, 58 * S)], fill=(46, 35, 145, 255))
    img.paste(photo, (0, 0), photo_mask)
    d = ImageDraw.Draw(img, "RGBA")

    # --- 锁徽章的白色描边圆 ---
    d.ellipse([(54 - 13.8) * S, (71 - 13.8) * S, (54 + 13.8) * S, (71 + 13.8) * S], fill=(255, 255, 255, 255))

    # --- 锁徽章：暖色渐变圆 ---
    badge_mask = Image.new("L", (N, N), 0)
    ImageDraw.Draw(badge_mask).ellipse([(54 - 11.5) * S, (71 - 11.5) * S, (54 + 11.5) * S, (71 + 11.5) * S], fill=255)
    bgrad = add_gradient(np.zeros((N, N, 3), np.float32), (255, 194, 75), (255, 122, 69), (0, 59.5 * S), (0, 82.5 * S))
    img.paste(Image.fromarray(bgrad.clip(0, 255).astype(np.uint8), "RGB"), (0, 0), badge_mask)
    d = ImageDraw.Draw(img, "RGBA")

    # --- 挂锁（白色） ---
    w = (255, 255, 255, 255)
    # 锁梁：半圆 + 两条竖线
    d.arc([(54 - 4.2) * S, (66.8 - 4.2) * S, (54 + 4.2) * S, (66.8 + 4.2) * S], 180, 360, fill=w, width=int(2.4 * S))
    d.rectangle([(49.8 - 1.2) * S, 66.8 * S, (49.8 + 1.2) * S, 69.6 * S], fill=w)
    d.rectangle([(58.2 - 1.2) * S, 66.8 * S, (58.2 + 1.2) * S, 69.6 * S], fill=w)
    # 锁体
    draw_rrect(d, 47.2, 69.3, 13.6, 8.9, 2.6, fill=w)
    # 锁孔（徽章底色）
    hole = (255, 138, 61, 255)
    d.ellipse([(54 - 1.5) * S, (72.8 - 1.5) * S, (54 + 1.5) * S, (72.8 + 1.5) * S], fill=hole)
    d.polygon([(53.2 * S, 73.2 * S), (54.8 * S, 73.2 * S), (55.3 * S, 75.9 * S), (52.7 * S, 75.9 * S)], fill=hole)
    return img


def mask_preview(img, kind):
    N = img.size[0]
    m = Image.new("L", (N, N), 0)
    md = ImageDraw.Draw(m)
    if kind == "circle":
        md.ellipse([0, 0, N - 1, N - 1], fill=255)
    else:  # 圆角方形（近似 squircle）
        r = int(N * 0.22)
        md.rounded_rectangle([0, 0, N - 1, N - 1], radius=r, fill=255)
    out = Image.new("RGB", (N, N), (245, 245, 245))
    out.paste(img.convert("RGB"), (0, 0), m)
    return out


if __name__ == "__main__":
    icon = make_icon()
    import os
    out_dir = os.path.dirname(os.path.abspath(__file__))
    icon.convert("RGB").save(os.path.join(out_dir, "icon_full.png"))
    # 组合预览：完整 / 圆角方 / 圆形 / 小尺寸 48px
    canvas = Image.new("RGB", (N * 3 + 40, N + 40), (245, 245, 245))
    canvas.paste(icon.convert("RGB"), (10, 20))
    canvas.paste(mask_preview(icon, "squircle"), (N + 20, 20))
    circle = mask_preview(icon, "circle")
    canvas.paste(circle, (N * 2 + 30, 20))
    canvas.save(os.path.join(out_dir, "icon_preview.png"))
    small = mask_preview(icon, "squircle").resize((56, 56), Image.LANCZOS)
    small2 = mask_preview(icon, "circle").resize((56, 56), Image.LANCZOS)
    strip = Image.new("RGB", (200, 80), (245, 245, 245))
    strip.paste(small, (10, 12)); strip.paste(small2, (90, 12))
    strip.save(os.path.join(out_dir, "icon_small.png"))
    print("done")
