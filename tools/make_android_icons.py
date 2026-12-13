"""把 PWA 的 512 图标切成 Android 各密度 launcher 图标。"""
from PIL import Image
import os

base = os.path.dirname(os.path.abspath(__file__))
src = Image.open(os.path.join(base, "..", "assets", "icon-512.png")).convert("RGBA")
res = os.path.join(base, "..", "android", "res")

sizes = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
for dpi, size in sizes.items():
    d = os.path.join(res, "mipmap-" + dpi)
    os.makedirs(d, exist_ok=True)
    src.resize((size, size), Image.LANCZOS).save(os.path.join(d, "ic_launcher.png"))
    print("mipmap-%-8s ic_launcher.png %dx%d" % (dpi, size, size))

# 前景层（adaptive icon）：108dp 画布，内容缩到中间 72dp 安全区
fg_size = 432
fg = Image.new("RGBA", (fg_size, fg_size), (0, 0, 0, 0))
inner = int(fg_size * 0.66)
inner_img = src.resize((inner, inner), Image.LANCZOS)
# 只保留白线条，去掉渐变底
px = inner_img.load()
for y in range(inner):
    for x in range(inner):
        r, g, b, a = px[x, y]
        if not (r > 200 and g > 200 and b > 200):
            px[x, y] = (0, 0, 0, 0)
fg.paste(inner_img, ((fg_size - inner) // 2, (fg_size - inner) // 2), inner_img)
for dpi, size in {"mdpi": 108, "hdpi": 162, "xhdpi": 216, "xxhdpi": 324, "xxxhdpi": 432}.items():
    d = os.path.join(res, "mipmap-" + dpi)
    fg.resize((size, size), Image.LANCZOS).save(os.path.join(d, "ic_launcher_foreground.png"))
    print("mipmap-%-8s ic_launcher_foreground.png %dx%d" % (dpi, size, size))

print("done")
