# Copyright (C) 2026 Evilgodxu. Licensed under AGPL-3.0 (see repository LICENSE).
"""给真机纯界面截图套上设备外壳，并合成 README 首屏宣传图。

原始截图须为不带系统栏的纯界面截图。脚本不依赖固定文件名，输入路径与输出目录全部
通过参数传入；依赖 Pillow（未随仓库安装时执行 `python -m pip install pillow`）。
"""

import argparse
from pathlib import Path

try:
    from PIL import Image, ImageDraw, ImageFilter
except ImportError:
    Image = ImageDraw = ImageFilter = None

# 机身几何:比例以屏幕短边为基准
BEZEL_RATIO = 0.021
RADIUS_RATIO = 0.112
BUTTON_EXTENT = 16

# 机身配色:钛灰渐变,两端略亮以勾出金属边
BODY_STOPS = [(0.0, (96, 101, 112)), (0.42, (48, 52, 60)), (1.0, (78, 83, 93))]
# 屏幕内缘的玻璃反光
SHEEN_MAX_ALPHA = 30
SHEEN_SWEEP = 0.58

HERO_CANVAS = (2800, 1500)
HERO_STOPS = [(0.0, (18, 24, 40)), (0.45, (29, 60, 106)), (1.0, (52, 74, 104))]
HERO_PORTRAIT_HEIGHT = 1240
HERO_LANDSCAPE_WIDTH = 1420
HERO_COLUMN_GAP = 46
HERO_DEVICE_GAP = 150

SHADOW_BLUR = 34
SHADOW_ALPHA = 118
SHADOW_OFFSET = (0, 16)
SHADOW_PAD = 46


def linear_gradient(size, stops, vertical):
    """在 size 画布上铺线性渐变;vertical 为假时沿水平方向。"""
    width, height = size
    canvas = Image.new("RGB", size)
    pixels = canvas.load()
    span = (height if vertical else width) - 1
    for i in range(span + 1):
        t = i / span
        for j in range(len(stops) - 1):
            t0, c0 = stops[j]
            t1, c1 = stops[j + 1]
            if t0 <= t <= t1:
                k = (t - t0) / (t1 - t0)
                color = tuple(round(c0[n] + (c1[n] - c0[n]) * k) for n in range(3))
                break
        else:
            color = stops[-1][1]
        if vertical:
            for x in range(width):
                pixels[x, i] = color
        else:
            for y in range(height):
                pixels[i, y] = color
    return canvas


def rounded_mask(size, radius):
    mask = Image.new("L", size, 0)
    ImageDraw.Draw(mask).rounded_rectangle(
        (0, 0, size[0] - 1, size[1] - 1), radius=radius, fill=255
    )
    return mask


def diagonal_gradient(size, stops):
    """按主对角线方向铺渐变:沿 (x + y) 归一化取值,四角过渡自然。"""
    width, height = size
    canvas = Image.new("RGB", size)
    pixels = canvas.load()
    total = width + height - 2
    for y in range(height):
        for x in range(width):
            t = (x + y) / total
            for i in range(len(stops) - 1):
                t0, c0 = stops[i]
                t1, c1 = stops[i + 1]
                if t0 <= t <= t1:
                    k = (t - t0) / (t1 - t0)
                    pixels[x, y] = tuple(
                        round(c0[n] + (c1[n] - c0[n]) * k) for n in range(3)
                    )
                    break
            else:
                pixels[x, y] = stops[-1][1]
    return canvas


def draw_buttons(canvas, body_box, short, landscape):
    """画外凸侧键。竖屏时电源在右、音量在左;横屏相当于机身顺时针旋转 90°,
    于是电源落到上缘、音量落到下缘。"""
    x0, y0, x1, y1 = body_box
    draw = ImageDraw.Draw(canvas)
    key = (72, 76, 86, 255)
    edge = (255, 255, 255, 38)
    power_len = round(short * 0.075)
    volume_len = round(short * 0.055)
    volume_gap = round(short * 0.014)
    thickness = BUTTON_EXTENT - 4

    if not landscape:
        power_top = y0 + round((y1 - y0) * 0.40)
        draw.rounded_rectangle(
            (x1 - 2, power_top, x1 + thickness, power_top + power_len),
            radius=4,
            fill=key,
            outline=edge,
        )
        volume_top = y0 + round((y1 - y0) * 0.27)
        for i in range(2):
            top = volume_top + i * (volume_len + volume_gap)
            draw.rounded_rectangle(
                (x0 - thickness, top, x0 + 2, top + volume_len),
                radius=4,
                fill=key,
                outline=edge,
            )
    else:
        power_left = x0 + round((x1 - x0) * 0.40)
        draw.rounded_rectangle(
            (power_left, y0 - thickness, power_left + power_len, y0 + 2),
            radius=4,
            fill=key,
            outline=edge,
        )
        volume_left = x0 + round((x1 - x0) * 0.27)
        for i in range(2):
            left = volume_left + i * (volume_len + volume_gap)
            draw.rounded_rectangle(
                (left, y1 - 2, left + volume_len, y1 + thickness),
                radius=4,
                fill=key,
                outline=edge,
            )


def apply_sheen(canvas, screen_box, screen_radius, landscape):
    """屏幕内缘的斜向玻璃反光:自受光角起随距离快速衰减,只落在屏幕范围内。"""
    x0, y0, x1, y1 = screen_box
    width, height = x1 - x0 + 1, y1 - y0 + 1
    sweep = max(width, height) * SHEEN_SWEEP
    sheen = Image.new("RGBA", (width, height), (255, 255, 255, 0))
    pixels = sheen.load()
    for y in range(height):
        for x in range(width):
            d = (x if landscape else (x * 0.45 + y)) / sweep
            if d < 1:
                pixels[x, y] = (255, 255, 255, round(SHEEN_MAX_ALPHA * (1 - d) ** 2))
    sheen.putalpha(
        Image.composite(
            sheen.getchannel("A"),
            Image.new("L", (width, height), 0),
            rounded_mask((width, height), screen_radius),
        )
    )
    canvas.alpha_composite(sheen, (x0, y0))


def build_device(screen, landscape):
    """返回紧贴机身的带壳截图(已含外凸侧键占位),机身之外透明。"""
    shot = screen.convert("RGB")
    width, height = shot.size
    short = min(width, height)
    bezel = round(short * BEZEL_RATIO)
    radius = round(short * RADIUS_RATIO)
    screen_radius = radius - bezel

    body_size = (width + 2 * bezel, height + 2 * bezel)
    canvas = Image.new(
        "RGBA",
        (body_size[0] + 2 * BUTTON_EXTENT, body_size[1] + 2 * BUTTON_EXTENT),
        (0, 0, 0, 0),
    )
    origin = (BUTTON_EXTENT, BUTTON_EXTENT)
    body_box = (
        origin[0],
        origin[1],
        origin[0] + body_size[0] - 1,
        origin[1] + body_size[1] - 1,
    )

    body = linear_gradient(body_size, BODY_STOPS, vertical=not landscape).convert("RGBA")
    canvas.paste(body, origin, rounded_mask(body_size, radius))
    ImageDraw.Draw(canvas).rounded_rectangle(
        body_box, radius=radius, outline=(255, 255, 255, 66), width=2
    )

    screen_box = (
        origin[0] + bezel,
        origin[1] + bezel,
        origin[0] + bezel + width - 1,
        origin[1] + bezel + height - 1,
    )
    screen_layer = shot.convert("RGBA")
    screen_layer.putalpha(rounded_mask((width, height), screen_radius))
    canvas.alpha_composite(screen_layer, (screen_box[0], screen_box[1]))
    # 屏幕外缘补一圈极淡亮线:深色界面与深色边框相邻时靠它划清屏幕范围
    ImageDraw.Draw(canvas).rounded_rectangle(
        screen_box, radius=screen_radius, outline=(255, 255, 255, 28), width=1
    )

    apply_sheen(canvas, screen_box, screen_radius, landscape)

    # 屏幕与机身之间压一圈暗线,让边框读出厚度
    ImageDraw.Draw(canvas).rounded_rectangle(
        screen_box, radius=screen_radius, outline=(0, 0, 0, 190), width=2
    )

    draw_buttons(canvas, body_box, short, landscape)
    return canvas


def with_shadow(device):
    """给机身加投影并留出留白;投影随图一起导出,单图与合成图共用同一份结果。"""
    width, height = device.size
    canvas = Image.new(
        "RGBA", (width + 2 * SHADOW_PAD, height + 2 * SHADOW_PAD), (0, 0, 0, 0)
    )
    shadow = Image.new("RGBA", canvas.size, (0, 0, 0, 0))
    shadow.paste(
        (0, 0, 0, SHADOW_ALPHA),
        (SHADOW_PAD + SHADOW_OFFSET[0], SHADOW_PAD + SHADOW_OFFSET[1]),
        device.getchannel("A"),
    )
    canvas = Image.alpha_composite(
        canvas, shadow.filter(ImageFilter.GaussianBlur(SHADOW_BLUR))
    )
    canvas.alpha_composite(device, (SHADOW_PAD, SHADOW_PAD))
    return canvas


def scaled(image, *, height=None, width=None):
    if height is not None:
        width = round(image.width * height / image.height)
    else:
        height = round(image.height * width / image.width)
    return image.resize((width, height), Image.LANCZOS)


def glow(size, center, radius):
    """设备组背后的柔光,把机身的暗色边缘从背景里托出来。"""
    layer = Image.new("L", size, 0)
    ImageDraw.Draw(layer).ellipse(
        (
            center[0] - radius,
            center[1] - radius * 0.62,
            center[0] + radius,
            center[1] + radius * 0.62,
        ),
        fill=52,
    )
    out = Image.new("RGBA", size, (255, 255, 255, 0))
    out.putalpha(layer.filter(ImageFilter.GaussianBlur(radius * 0.35)))
    return out


def main():
    repo_root = Path(__file__).resolve().parents[1]
    parser = argparse.ArgumentParser(description="合成带设备外壳的宣传图")
    parser.add_argument("--portrait", type=Path, required=True, help="竖屏纯界面原始截图")
    parser.add_argument("--landscape", type=Path, required=True, help="横屏纯界面原始截图")
    parser.add_argument("--carousel", type=Path, required=True, help="横屏轮播原始截图")
    parser.add_argument("--out-dir", type=Path, default=repo_root / "docs" / "Screenshot")
    args = parser.parse_args()

    if Image is None:
        raise SystemExit("缺少 Pillow，请先执行：python -m pip install pillow")

    out_dir = args.out_dir.expanduser().resolve()
    out_dir.mkdir(parents=True, exist_ok=True)
    for label, path in (("--portrait", args.portrait), ("--landscape", args.landscape), ("--carousel", args.carousel)):
        if not path.expanduser().is_file():
            raise SystemExit(f"{label} 截图不存在：{path}")

    hero_out = out_dir / "promo-hero.webp"
    devices = {
        "device-portrait.webp": with_shadow(
            build_device(Image.open(args.portrait.expanduser()), landscape=False)
        ),
        "device-landscape.webp": with_shadow(
            build_device(Image.open(args.landscape.expanduser()), landscape=True)
        ),
        "device-carousel.webp": with_shadow(
            build_device(Image.open(args.carousel.expanduser()), landscape=True)
        ),
    }
    for name, image in devices.items():
        image.save(out_dir / name, "WEBP", quality=90, method=6)

    canvas = diagonal_gradient(HERO_CANVAS, HERO_STOPS).convert("RGBA")
    side = scaled(devices["device-portrait.webp"], height=HERO_PORTRAIT_HEIGHT)
    top = scaled(devices["device-landscape.webp"], width=HERO_LANDSCAPE_WIDTH)
    bottom = scaled(devices["device-carousel.webp"], width=HERO_LANDSCAPE_WIDTH)

    column_height = top.height + HERO_COLUMN_GAP + bottom.height
    group_width = side.width + HERO_DEVICE_GAP + HERO_LANDSCAPE_WIDTH
    left = (HERO_CANVAS[0] - group_width) // 2
    column_top = (HERO_CANVAS[1] - column_height) // 2

    canvas = Image.alpha_composite(
        canvas,
        glow(HERO_CANVAS, (left + group_width // 2, HERO_CANVAS[1] // 2), group_width // 2),
    )
    canvas.alpha_composite(side, (left, (HERO_CANVAS[1] - side.height) // 2))
    canvas.alpha_composite(top, (left + side.width + HERO_DEVICE_GAP, column_top))
    canvas.alpha_composite(
        bottom,
        (left + side.width + HERO_DEVICE_GAP, column_top + top.height + HERO_COLUMN_GAP),
    )
    canvas.convert("RGB").save(hero_out, "WEBP", quality=88, method=6)
    print("written", hero_out, canvas.size, "| devices:", list(devices))


if __name__ == "__main__":
    main()
