#!/usr/bin/env python3
"""1단계(S0~S2) 안드로이드 리소스 생성기.

브랜드 패키지 v1(패키지 B)과 UI 킷 v2(패키지 C)의 원본 PNG에서 안드로이드 리소스를 만든다.
원본은 저장소 밖(work/)에 있으므로, 이 스크립트는 원본이 있을 때만 재생성하고
결과물(res/)은 저장소에 커밋한다. 원본이 없으면 기존 결과물을 그대로 둔다.

    python3 android-client/tools/build_stage1_assets.py [--brand DIR] [--kit DIR]

산출물
  res/drawable-nodpi/eldarn_title.webp   S0 타이틀 배경(하단 안내 문구 제거, 2:1)
  res/drawable-nodpi/eldarn_splash.webp  S0 스플래시(어둡게 + 로고)
  res/drawable-nodpi/logo_eldarn.webp    가로 로고(투명)
  res/drawable-nodpi/panel_main.9.png    UI 킷 9-slice 패널(코너 리벳 유지)
  res/drawable-nodpi/panel_sub.9.png
  res/drawable-nodpi/sys_window.9.png
  res/drawable-nodpi/chat_panel.9.png
  res/drawable-nodpi/tooltip.9.png
  res/drawable-nodpi/btn_normal.9.png / btn_pressed.9.png / btn_disabled.9.png
  res/drawable-nodpi/bar_frame.9.png
  res/drawable-nodpi/ornament_dragon.png
  res/drawable-nodpi/ic_launcher_foreground.png / ic_launcher_background.png
  res/mipmap-{m,h,xh,xxh,xxxh}dpi/ic_launcher.png / ic_launcher_round.png
  assets/art/ui/*.png                    (Canvas 쪽에서 쓸 원본 9-slice/장식 사본)
"""
from __future__ import annotations

import argparse
import os
import shutil
from PIL import Image, ImageDraw, ImageEnhance, ImageFilter

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)  # android-client/
MAIN = os.path.join(ROOT, "app", "src", "main")
RES = os.path.join(MAIN, "res")
NODPI = os.path.join(RES, "drawable-nodpi")
ASSETS_UI = os.path.join(MAIN, "assets", "art", "ui")

DEFAULT_BRAND = "/workspace/work/eldarn-brand/out"
DEFAULT_KIT = "/workspace/work/oathbound-ui-kit-v2/assets"


def ensure_dirs() -> None:
    for d in (NODPI, ASSETS_UI):
        os.makedirs(d, exist_ok=True)


def crop_title(src: str) -> Image.Image:
    """타이틀 원화에서 바닥에 박힌 안내 문구('화면을 눌러…')를 잘라낸다.

    문구는 원본 높이의 약 89~97% 구간에 있어, 2:1 로 자르면 사라진다.
    안내 문구는 앱이 TextView 로 다시 그린다(화면 비율이 달라도 잘리지 않게).
    """
    image = Image.open(src).convert("RGB")
    w, h = image.size
    keep = int(h * 0.86)
    return image.crop((0, 0, w, keep))


def build_title(brand: str) -> None:
    src = os.path.join(brand, "title_1920x1080.png")
    if not os.path.exists(src):
        print(f"[skip] {src}")
        return
    image = crop_title(src)
    # 2:1 그대로 1600 폭으로 줄인다(원본 비율 유지).
    width = 1600
    height = round(image.height * width / image.width)
    image = image.resize((width, height), Image.LANCZOS)
    image.save(os.path.join(NODPI, "eldarn_title.webp"), "WEBP", quality=92, method=6)


def build_splash(brand: str) -> None:
    """스플래시: 성문 아래쪽만 배경으로 쓰고(박힌 로고 제거), 가로 로고를 얹는다."""
    src = os.path.join(brand, "title_1920x1080.png")
    logo = os.path.join(brand, "logo_horizontal.png")
    if not (os.path.exists(src) and os.path.exists(logo)):
        print("[skip] splash")
        return
    image = Image.open(src).convert("RGB")
    w, h = image.size
    # 상단의 박힌 로고/타이틀 영역(0~22%)을 잘라 낸다.
    base = image.crop((0, int(h * 0.30), w, int(h * 0.86)))
    # 16:9 로 가운데 크롭.
    target = (1600, 900)
    scale = max(target[0] / base.width, target[1] / base.height)
    base = base.resize((round(base.width * scale), round(base.height * scale)), Image.LANCZOS)
    left = (base.width - target[0]) // 2
    top = (base.height - target[1]) // 2
    base = base.crop((left, top, left + target[0], top + target[1]))
    base = base.filter(ImageFilter.GaussianBlur(2))
    base = ImageEnhance.Brightness(base).enhance(0.62)
    mark = Image.open(logo).convert("RGBA")
    size = 760
    mark = mark.resize((size, round(mark.height * size / mark.width)), Image.LANCZOS)
    base = base.convert("RGBA")
    base.alpha_composite(mark, ((1600 - mark.width) // 2, (900 - mark.height) // 2))
    # 위·아래 가장자리를 어둠으로 녹여 원화 경계선이 보이지 않게 한다.
    shade = Image.new("RGBA", (1600, 900), (0, 0, 0, 0))
    draw = ImageDraw.Draw(shade)
    for y in range(120):
        draw.rectangle((0, y, 1600, y), fill=(0, 0, 0, int(210 * (1 - y / 120))))
        draw.rectangle((0, 899 - y, 1600, 899 - y), fill=(0, 0, 0, int(190 * (1 - y / 120))))
    base = Image.alpha_composite(base, shade)
    # 가장자리를 어둡게 눌러 로고만 남기는 비네트.
    vignette = Image.new("L", (1600, 900), 0)
    draw = ImageDraw.Draw(vignette)
    draw.ellipse((-260, -180, 1860, 1080), fill=120)
    vignette = vignette.filter(ImageFilter.GaussianBlur(120))
    base.convert("RGB").save(os.path.join(NODPI, "eldarn_splash.webp"), "WEBP", quality=90, method=6)


def build_logo(brand: str) -> None:
    src = os.path.join(brand, "logo_horizontal.png")
    if not os.path.exists(src):
        print(f"[skip] {src}")
        return
    image = Image.open(src).convert("RGBA")
    width = 1200
    image = image.resize((width, round(image.height * width / image.width)), Image.LANCZOS)
    image.save(os.path.join(NODPI, "logo_eldarn.webp"), "WEBP", quality=92, method=6)


def nine_patch(src: str, dst: str, inset: tuple[int, int, int, int]) -> None:
    """1px 테두리에 신축 영역(검정)을 표시한 .9.png 를 만든다."""
    image = Image.open(src).convert("RGBA")
    w, h = image.size
    left, top, right, bottom = inset
    out = Image.new("RGBA", (w + 2, h + 2), (0, 0, 0, 0))
    out.paste(image, (1, 1))
    px = out.load()
    x0, x1 = 1 + left, 1 + w - right - 1
    y0, y1 = 1 + top, 1 + h - bottom - 1
    for x in range(x0, x1 + 1):
        px[x, 0] = (0, 0, 0, 255)
    for y in range(y0, y1 + 1):
        px[0, y] = (0, 0, 0, 255)
    # 내용 영역(오른쪽/아래 테두리)은 패딩을 0으로 둔다 — 레이아웃 padding 으로 조절한다.
    out.save(dst)


def build_panels(kit: str) -> None:
    specs = {
        "panel_main": (60, 60, 60, 60),
        "panel_sub": (44, 44, 44, 44),
        "sys_window": (48, 48, 48, 48),
        "chat_panel": (40, 40, 40, 40),
        "tooltip": (22, 22, 22, 22),
        "btn_normal": (20, 20, 20, 20),
        "btn_pressed": (20, 20, 20, 20),
        "btn_disabled": (20, 20, 20, 20),
        "bar_frame": (26, 16, 26, 16),
    }
    for name, inset in specs.items():
        src = os.path.join(kit, f"{name}.png")
        if not os.path.exists(src):
            print(f"[skip] {src}")
            continue
        nine_patch(src, os.path.join(NODPI, f"{name}.9.png"), inset)
        shutil.copyfile(src, os.path.join(ASSETS_UI, f"{name}.png"))

    for name in ("ornament_dragon.png", "quickslot_empty.png", "quickslot_active.png"):
        src = os.path.join(kit, name)
        if os.path.exists(src):
            shutil.copyfile(src, os.path.join(NODPI, name))
            shutil.copyfile(src, os.path.join(ASSETS_UI, name))

    # Canvas 쪽 참고용 색 토큰/메타도 같이 둔다.
    meta = os.path.join(os.path.dirname(kit), "ui-kit-v2.json")
    if os.path.exists(meta):
        shutil.copyfile(meta, os.path.join(ASSETS_UI, "ui-kit-v2.json"))


def build_icons(brand: str) -> None:
    src = os.path.join(brand, "app_icon_1024.png")
    if not os.path.exists(src):
        print(f"[skip] {src}")
        return
    icon = Image.open(src).convert("RGBA")
    densities = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
    for density, size in densities.items():
        folder = os.path.join(RES, f"mipmap-{density}")
        os.makedirs(folder, exist_ok=True)
        scaled = icon.resize((size, size), Image.LANCZOS)
        scaled.save(os.path.join(folder, "ic_launcher.png"), "PNG", optimize=True)
        # 원형 마스크(런처가 원형을 요구하는 경우).
        mask = Image.new("L", (size * 4, size * 4), 0)
        ImageDraw.Draw(mask).ellipse((0, 0, size * 4 - 1, size * 4 - 1), fill=255)
        mask = mask.resize((size, size), Image.LANCZOS)
        round_icon = Image.new("RGBA", (size, size), (0, 0, 0, 0))
        round_icon.paste(scaled, (0, 0), mask)
        round_icon.save(os.path.join(folder, "ic_launcher_round.png"), "PNG", optimize=True)

    fg = os.path.join(brand, "app_icon_adaptive_fg.png")
    bg = os.path.join(brand, "app_icon_adaptive_bg.png")
    if os.path.exists(fg):
        Image.open(fg).convert("RGBA").save(
            os.path.join(NODPI, "ic_launcher_foreground.png"), "PNG", optimize=True
        )
    if os.path.exists(bg):
        Image.open(bg).convert("RGB").save(
            os.path.join(NODPI, "ic_launcher_background.png"), "PNG", optimize=True
        )


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--brand", default=DEFAULT_BRAND)
    parser.add_argument("--kit", default=DEFAULT_KIT)
    args = parser.parse_args()

    ensure_dirs()
    build_title(args.brand)
    build_splash(args.brand)
    build_logo(args.brand)
    build_panels(args.kit)
    build_icons(args.brand)
    print("done:", NODPI)


if __name__ == "__main__":
    main()
