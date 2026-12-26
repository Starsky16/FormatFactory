#!/usr/bin/env python3
"""应用图标生成器（纯 Python，无第三方依赖）。

替代原 tool/generate_icons.dart（Flutter 渲染版）。运行：

    python3 tool/generate_icons.py      # 仓库根目录执行

设计（与原 Dart 版逐项一致，换脚本不换视觉）：
- 浅灰底 + "带烟囱的厂房 + 厂房内的换向箭头"
- 厂房＝所有处理都在本地这台"厂"里完成（不联网、不上传）；
  厂房内的 ⇄＝格式转换 / 音乐脱壳 / 双流合并这几件事都在厂内完成。
- 屋顶板与烟囱画成实心色块（不靠线宽留白），墙体用 6.5 单位描边，箭头实心。
- 图形按 108dp 画布坐标设计：自适应前景层按原始比例（外缘落在安全区内），
  legacy 圆角图不被系统遮罩裁切，再放大 legacy_scale 倍铺得更满。
- 输出直接覆盖 android/app/src/main/res 下的 mipmap 图标资源；不得手改 PNG。

纯标准库实现：4× 超采样 + 扫描线多边形填充 + 手写 PNG 编码。
"""

from __future__ import annotations

import math
import os
import struct
import zlib

# 中性灰阶：不绑定固定彩色，方便以后适配 Android 13+ 主题图标（莫奈取色）
INK = (0x1E, 0x2A, 0x38, 0xFF)
BG = (0xF1, 0xF3, 0xF7, 0xFF)
TRANSPARENT = (0, 0, 0, 0)

# 主题图标（monochrome）用的单色填充：系统只取 alpha 形状并按其主题着色
WHITE_FILL = (0xFF, 0xFF, 0xFF, 0xFF)

# legacy 圆角图可以铺满画布，比自适应前景层再放大一点
LEGACY_SCALE = 1.25

DPI_LEGACY = [
    ("mipmap-mdpi", 48),
    ("mipmap-hdpi", 72),
    ("mipmap-xhdpi", 96),
    ("mipmap-xxhdpi", 144),
    ("mipmap-xxxhdpi", 192),
]
DPI_FOREGROUND = [
    ("mipmap-mdpi", 108),
    ("mipmap-hdpi", 162),
    ("mipmap-xhdpi", 216),
    ("mipmap-xxhdpi", 324),
    ("mipmap-xxxhdpi", 432),
]

SS = 4  # 超采样倍数


class Canvas:
    def __init__(self, size: int):
        self.size = size
        self.w = size * SS
        self.h = size * SS
        self.buf = bytearray(self.w * self.h * 4)

    def fill_poly(self, pts, rgba):
        """用扫描线在像素中心采样填充多边形（坐标为设备像素，float）。"""
        n = len(pts)
        ys = [p[1] for p in pts]
        y0 = max(0, int(math.floor(min(ys))))
        y1 = min(self.h - 1, int(math.ceil(max(ys))))
        color = bytes(rgba)
        for y in range(y0, y1 + 1):
            cy = y + 0.5
            xs = []
            for i in range(n):
                x1, y1_ = pts[i]
                x2, y2_ = pts[(i + 1) % n]
                if y1_ == y2_:
                    continue
                if min(y1_, y2_) <= cy < max(y1_, y2_):
                    t = (cy - y1_) / (y2_ - y1_)
                    xs.append(x1 + t * (x2 - x1))
            xs.sort()
            for i in range(0, len(xs) - 1, 2):
                xa = max(0, int(math.ceil(xs[i] - 0.5)))
                xb = min(self.w - 1, int(math.ceil(xs[i + 1] - 0.5)) - 1)
                if xb >= xa:
                    start = (y * self.w + xa) * 4
                    self.buf[start : start + (xb - xa + 1) * 4] = color * (xb - xa + 1)

    def downsample(self):
        """4×4 盒式平均（alpha 预乘）输出 size×size RGBA。"""
        s = self.size
        w = self.w
        out = bytearray(s * s * 4)
        inv = 1.0 / (SS * SS)
        for y in range(s):
            for x in range(s):
                r = g = b = a = 0
                for dy in range(SS):
                    base = ((y * SS + dy) * w + x * SS) * 4
                    for dx in range(SS):
                        off = base + dx * 4
                        aa = self.buf[off + 3]
                        r += self.buf[off] * aa
                        g += self.buf[off + 1] * aa
                        b += self.buf[off + 2] * aa
                        a += aa
                if a == 0:
                    out[(y * s + x) * 4 : (y * s + x) * 4 + 4] = bytes(4)
                else:
                    idx = (y * s + x) * 4
                    out[idx] = min(255, round(r / a))
                    out[idx + 1] = min(255, round(g / a))
                    out[idx + 2] = min(255, round(b / a))
                    out[idx + 3] = min(255, round(a * inv))
        return out


def png_chunk(tag: bytes, data: bytes) -> bytes:
    return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)


def write_png(path: str, width: int, height: int, rgba: bytes) -> None:
    raw = bytearray()
    stride = width * 4
    for y in range(height):
        raw.append(0)  # filter type 0
        raw += rgba[y * stride : (y + 1) * stride]
    png = (
        b"\x89PNG\r\n\x1a\n"
        + png_chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0))
        + png_chunk(b"IDAT", zlib.compress(bytes(raw), 9))
        + png_chunk(b"IEND", b"")
    )
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(png)


def rounded_rect_poly(x0, y0, x1, y1, r, steps=12):
    """圆角矩形多边形（顺时针）。"""
    pts = []
    corners = [
        (x1 - r, y0 + r, -90, 0),  # 右上
        (x1 - r, y1 - r, 0, 90),  # 右下
        (x0 + r, y1 - r, 90, 180),  # 左下
        (x0 + r, y0 + r, 180, 270),  # 左上
    ]
    for cx, cy, a0, a1 in corners:
        for i in range(steps + 1):
            a = math.radians(a0 + (a1 - a0) * i / steps)
            pts.append((cx + r * math.cos(a), cy + r * math.sin(a)))
    return pts


def arc_points(cx, cy, r, a0_deg, a1_deg, steps=10):
    return [
        (
            cx + r * math.cos(math.radians(a0_deg + (a1_deg - a0_deg) * i / steps)),
            cy + r * math.sin(math.radians(a0_deg + (a1_deg - a0_deg) * i / steps)),
        )
        for i in range(steps + 1)
    ]


def factory_centerline():
    """108dp 坐标下的墙体中心线（闭合），点顺序与 Dart Path 一致。"""
    pts = [(30.0, 45.0), (78.0, 45.0), (78.0, 70.5)]
    pts += arc_points(71.0, 70.5, 7.0, 0.0, 90.0)[1:]  # 右下角弧
    pts += [(37.0, 77.5)]
    pts += arc_points(37.0, 70.5, 7.0, 90.0, 180.0)[1:]  # 左下角弧
    return pts


def offset_poly(pts, half_w, side):
    """闭合折线的偏移轮廓（斜接 join）。side=+1 外扩 / -1 内缩。"""
    n = len(pts)
    out = []
    for i in range(n):
        px, py = pts[i]
        ax, ay = pts[(i - 1) % n]
        bx, by = pts[(i + 1) % n]
        v1x, v1y = px - ax, py - ay
        v2x, v2y = bx - px, by - py
        l1 = math.hypot(v1x, v1y) or 1.0
        l2 = math.hypot(v2x, v2y) or 1.0
        # 左法线
        n1x, n1y = -v1y / l1, v1x / l1
        n2x, n2y = -v2y / l2, v2x / l2
        sx, sy = n1x + n2x, n1y + n2y
        sl = math.hypot(sx, sy)
        if sl < 1e-6:
            sx, sy, sl = n1x, n1y, 1.0
        sx, sy = sx / sl, sy / sl
        dot = max(-1.0, min(1.0, n1x * n2x + n1y * n2y))
        cos_half = math.sqrt((1.0 + dot) / 2.0)
        if cos_half < 1e-3:
            cos_half = 1e-3
        d = half_w / cos_half * side
        out.append((px + sx * d, py + sy * d))
    return out


def draw_factory(canvas: Canvas, size: int, k: float, bg_fill, ink=INK):
    """在 size×size 画布上按 108dp 坐标绘制厂房，k 为额外缩放系数。

    外缘范围 x 26.75~81.25、y 25~80.75（含 6.5 单位线宽），最远点在底部两角
    （距画面中心约 34），落在启动器圆形遮罩的安全区内。
    """

    def to_dev(px, py):
        x = size / 2.0 + (px - 54.0) * (size / 108.0) * k
        y = size / 2.0 + (py - 54.0) * (size / 108.0) * k
        return (x * SS, y * SS)

    stroke_w = 6.5
    half = stroke_w / 2.0

    # 墙体描边：外轮廓填墨、内轮廓填背景/透明。
    # 注意 factory_centerline 的点序是顺时针，偏移函数用的是左法线（朝向内部），
    # 因此 +1 得到的是**内**收缩轮廓、-1 才是外扩；写反会把墙体整块填掉。
    center = factory_centerline()
    outer = [to_dev(x, y) for x, y in offset_poly(center, half, -1)]
    inner = [to_dev(x, y) for x, y in offset_poly(center, half, +1)]
    canvas.fill_poly(outer, ink)
    canvas.fill_poly(inner, bg_fill)

    # 两根烟囱，实心（描边会把管腔堵死，必须实心）
    for x0, y0, x1, y1 in [(40, 25, 47.5, 48), (60.5, 31, 68, 48)]:
        poly = [to_dev(x0, y0), to_dev(x1, y0), to_dev(x1, y1), to_dev(x0, y1)]
        canvas.fill_poly(poly, ink)

    # 厂房内的实心 ⇄：上排向右、下排向左
    arrow_w = 6.5
    head_half = 4.75
    y_top = 54.75
    y_bottom = 67.25

    def horizontal_bar(x0, x1, yc):
        poly = [
            to_dev(x0, yc - arrow_w / 2),
            to_dev(x1, yc - arrow_w / 2),
            to_dev(x1, yc + arrow_w / 2),
            to_dev(x0, yc + arrow_w / 2),
        ]
        canvas.fill_poly(poly, ink)

    horizontal_bar(39.0, 58.5, y_top)
    canvas.fill_poly([to_dev(69, y_top), to_dev(58.5, y_top - head_half), to_dev(58.5, y_top + head_half)], ink)

    horizontal_bar(49.5, 69.0, y_bottom)
    canvas.fill_poly([to_dev(39, y_bottom), to_dev(49.5, y_bottom - head_half), to_dev(49.5, y_bottom + head_half)], ink)


def render_icon(size: int, legacy: bool, mono: bool = False) -> bytes:
    canvas = Canvas(size)
    if legacy:
        # 圆角浅灰底（legacy 图标不会被系统遮罩裁切）
        radius = size * 0.20
        poly = [((x * SS), (y * SS)) for x, y in rounded_rect_poly(0, 0, size, size, radius)]
        canvas.fill_poly(poly, BG)
        draw_factory(canvas, size, LEGACY_SCALE, BG)
    elif mono:
        # 主题图标：透明底上的白色单色剪影，系统按主题着色（只保留 alpha 形状）。
        draw_factory(canvas, size, 1.0, TRANSPARENT, ink=WHITE_FILL)
    else:
        # 自适应前景层：透明底，图形按 108dp 原始比例
        draw_factory(canvas, size, 1.0, TRANSPARENT)
    return bytes(canvas.downsample())


def main() -> None:
    root = os.path.join("android", "app", "src", "main", "res")
    for dpi, size in DPI_LEGACY:
        data = render_icon(size, legacy=True)
        write_png(os.path.join(root, dpi, "ic_launcher.png"), size, size, data)
    for dpi, size in DPI_FOREGROUND:
        data = render_icon(size, legacy=False)
        write_png(os.path.join(root, dpi, "ic_launcher_foreground.png"), size, size, data)
    # 主题图标（monochrome）复用前景层的透明底剪影，系统按用户主题着色。
    for dpi, size in DPI_FOREGROUND:
        data = render_icon(size, legacy=False, mono=True)
        write_png(os.path.join(root, dpi, "ic_launcher_monochrome.png"), size, size, data)

    # 自适应图标资源（values 颜色 + anydpi-v26 xml）
    colors = os.path.join(root, "values", "colors.xml")
    os.makedirs(os.path.dirname(colors), exist_ok=True)
    with open(colors, "w", encoding="utf-8") as f:
        f.write(
            '<?xml version="1.0" encoding="utf-8"?>\n'
            "<resources>\n"
            '    <color name="ic_launcher_background">#f1f3f7</color>\n'
            "</resources>\n"
        )
    anydpi = os.path.join(root, "mipmap-anydpi-v26")
    os.makedirs(anydpi, exist_ok=True)
    with open(os.path.join(anydpi, "ic_launcher.xml"), "w", encoding="utf-8") as f:
        f.write(
            '<?xml version="1.0" encoding="utf-8"?>\n'
            '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
            '    <background android:drawable="@color/ic_launcher_background"/>\n'
            '    <foreground android:drawable="@mipmap/ic_launcher_foreground"/>\n'
            '    <monochrome android:drawable="@mipmap/ic_launcher_monochrome"/>\n'
            "</adaptive-icon>\n"
        )
    print(f"图标已生成到 {root}")


if __name__ == "__main__":
    main()
