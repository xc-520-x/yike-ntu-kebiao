"""生成 PWA 图标（192 / 512 PNG），无需外部素材。"""
from PIL import Image, ImageDraw
import os

def rounded(size, radius_ratio=0.22):
    img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    r = int(size * radius_ratio)
    # 渐变背景（逐行插值）
    top = (0x25, 0x63, 0xEB)
    bottom = (0x7C, 0x3A, 0xED)
    grad = Image.new("RGB", (1, size))
    for y in range(size):
        t = y / max(1, size - 1)
        grad.putpixel((0, y), tuple(int(top[i] + (bottom[i] - top[i]) * t) for i in range(3)))
    grad = grad.resize((size, size))
    mask = Image.new("L", (size, size), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, size - 1, size - 1], radius=r, fill=255)
    img.paste(grad, (0, 0), mask)

    d = ImageDraw.Draw(img)
    s = size / 512.0
    def R(x, y, w, h, rr, a):
        d.rounded_rectangle([x * s, y * s, (x + w) * s, (y + h) * s], radius=int(rr * s),
                            fill=(255, 255, 255, int(a * 255)))
    R(96, 150, 320, 34, 10, .95)
    R(96, 150, 34, 266, 10, .55)
    R(150, 204, 80, 58, 12, .95)
    R(244, 204, 80, 58, 12, .55)
    R(338, 204, 78, 58, 12, .80)
    R(150, 278, 80, 58, 12, .55)
    R(244, 278, 80, 58, 12, .90)
    R(338, 278, 78, 58, 12, .50)
    R(150, 352, 80, 58, 12, .85)
    R(244, 352, 172, 58, 12, .60)
    return img

out = os.path.dirname(os.path.abspath(__file__))
for size in (192, 512):
    p = os.path.join(out, "..", "assets", f"icon-{size}.png")
    rounded(size).save(p)
    print("wrote", os.path.normpath(p))
