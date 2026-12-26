# -*- coding: utf-8 -*-
"""从导出报告里随机抽样本图片，拉取并拼成带标注的 contact sheet 供人工目检。
用法: python make_sheet.py <report.csv> <类别> <数量> <随机种子> <输出jpg> [--all]
"""
import sys, os, re, csv, random, subprocess
from PIL import Image, ImageDraw, ImageFont, ImageOps

Image.MAX_IMAGE_PIXELS = None
os.environ["MSYS_NO_PATHCONV"] = "1"
HERE = os.path.dirname(os.path.abspath(__file__))
SAMPLES = os.path.join(HERE, "samples")
os.makedirs(SAMPLES, exist_ok=True)

report, cat, n, seed, out = sys.argv[1], sys.argv[2], int(sys.argv[3]), int(sys.argv[4]), sys.argv[5]
rows = [r for r in csv.DictReader(open(report, encoding="utf-8-sig")) if r["machineCategory"] == cat]
random.Random(seed).shuffle(rows)
picked = rows[:n]

ids = ",".join(r["mediaId"] for r in picked)
q = subprocess.run(["adb", "shell", f'content query --uri content://media/external/images/media --projection _id:_data --where "_id IN ({ids})"'],
                   capture_output=True, text=True, encoding="utf-8", errors="ignore").stdout
paths = {}
for line in q.splitlines():
    m = re.search(r"_id=(\d+), _data=(.+)$", line.strip())
    if m:
        paths[m.group(1)] = m.group(2).strip()

got = []
for r in picked:
    mid = r["mediaId"]
    if mid not in paths:
        print("no path", mid); continue
    dst = os.path.join(SAMPLES, f"{mid}.img")
    if not os.path.exists(dst):
        subprocess.run(["adb", "pull", paths[mid], dst], capture_output=True)
    if os.path.exists(dst):
        got.append(r)

cell_w, cell_h, cols, img_h = 260, 330, 6, 250
try:
    font = ImageFont.truetype("C:/Windows/Fonts/msyh.ttc", 15)
except Exception:
    font = ImageFont.load_default()
rows_n = (len(got) + cols - 1) // cols
canvas = Image.new("RGB", (cols * cell_w, max(1, rows_n) * cell_h), (30, 30, 30))
d = ImageDraw.Draw(canvas)
for i, r in enumerate(got):
    mid = r["mediaId"]
    try:
        im = Image.open(os.path.join(SAMPLES, f"{mid}.img"))
        im = ImageOps.exif_transpose(im).convert("RGB")
        im.thumbnail((cell_w - 10, img_h))
    except Exception as e:
        im = Image.new("RGB", (100, 100), (120, 0, 0)); print("decode fail", mid, e)
    x = (i % cols) * cell_w + 5
    y = (i // cols) * cell_h + 5
    canvas.paste(im, (x + (cell_w - 10 - im.width) // 2, y + (img_h - im.height) // 2))
    d.text((x, y + img_h + 2), f"#{i} id{mid} conf={float(r['confidence']):.2f} f={r['faceCount']}", fill=(255, 255, 120), font=font)
    d.text((x, y + img_h + 22), r["displayName"][:26], fill=(200, 200, 200), font=font)
    d.text((x, y + img_h + 42), f"{r['width']}x{r['height']} {r['bucket'][:10]}", fill=(160, 160, 160), font=font)
canvas.save(out, quality=88)
print("saved", out, "picked", len(got), "of", len(rows))
