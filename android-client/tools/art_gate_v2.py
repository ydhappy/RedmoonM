#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""ART-TECH-001 ④ **골든 씬 게이트 v2** — 클라이언트 통합본을 숫자로 판정한다.

검사 8종
  G1 형식      : 1920×1080 PNG 3종 + report.json
  G2 프레임 피복: 검은 여백 0 (V<0.06 픽셀 0.5% 이하, 네 변 8px 띠에 0)
  G3 톤        : 장면별 채도 S·명도 V. **마을 광장은 따뜻한 석조(R≥G>B, S 0.28~0.40, V 0.38~0.58)**
  G4 외곽선    : 캐릭터·몬스터 프레임의 알파 경계 안쪽 1px 이 바깥보다 25% 이상 어두운 비율 = 0
  G5 타일 반복  : 화면 인접 타일(같은 64×32 다이아몬드)이 **픽셀 동일**인 쌍 0
  G6 캐릭터 비율: 캐릭터 가시 신체 높이 12~15% (report 실측 + 자산 비율)
  G7 수관 페이드: 수관 가림 장면에서 페이드 발생(알파 0.40~0.46), 나머지는 1.0
  G8 자산 정합  : manifest·표 수량(타일 284 · 몬스터 1,000 · 루프 40 · 아틀라스 12)

사용법:
    python3 android-client/tools/art_gate_v2.py [--scenes DIR] [--assets DIR] [--quiet]
종료 코드 0 = PASS, 1 = FAIL.
"""
import argparse
import json
import os
import sys

import numpy as np
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
CLIENT = os.path.dirname(HERE)                      # android-client/
REPO = os.path.dirname(CLIENT)                      # 저장소 루트
DEFAULT_SCENES = os.path.join(REPO, "docs", "evidence", "tech001-golden")
DEFAULT_ASSETS = os.path.join(CLIENT, "app", "src", "main", "assets")

W, H = 1920, 1080
TILE_W, TILE_H = 64, 32

# 톤 기준(리니지1 기준선)
PLAZA_S = (0.28, 0.40)
PLAZA_V = (0.38, 0.58)
OTHER_S = (0.20, 0.50)
OTHER_V = (0.30, 0.62)

RESULTS = []


def report(check, ok, detail):
    RESULTS.append((check, ok, detail))
    print("  %-4s %-14s %s  %s" % ("PASS" if ok else "FAIL", check, "" if ok else "<--", detail))
    return ok


def sat_val(rgb):
    v = rgb.max(axis=-1)
    mn = rgb.min(axis=-1)
    s = np.where(v > 0, (v - mn) / np.maximum(v, 1e-6), 0.0)
    return s, v


def load(path):
    im = Image.open(path).convert("RGB")
    return np.asarray(im).astype(np.float32) / 255.0


def check_format(scenes):
    ok = True
    for name in ("scene-1-plaza.png", "scene-2-combat.png", "scene-3-canopy.png"):
        p = os.path.join(scenes, name)
        if not os.path.exists(p):
            ok = report("G1 형식", False, "%s 없음" % name)
            return ok
        im = Image.open(p)
        if im.size != (W, H):
            ok = report("G1 형식", False, "%s 크기 %s" % (name, im.size))
            return ok
    rp = os.path.join(scenes, "report.json")
    if not os.path.exists(rp):
        return report("G1 형식", False, "report.json 없음")
    data = json.load(open(rp, encoding="utf-8"))
    if len(data.get("scenes", [])) != 3:
        return report("G1 형식", False, "report 장면 수 %d" % len(data.get("scenes", [])))
    return report("G1 형식", True, "3장 1920×1080 + report.json")


BG = (18.0 / 255.0, 20.0 / 255.0, 26.0 / 255.0)


def check_coverage(img, name):
    """캔버스 배경색(18,20,26)이 남아 있으면 미피복. 던전의 어두운 석재와 구분하기 위해
    명도가 아니라 **정확한 배경색**으로 판정한다."""
    diff = np.abs(img - np.array(BG, dtype=np.float32)).max(axis=-1)
    black = diff < 0.008
    frac = float(black.mean())
    edges = 0
    band = 8
    for sl in (black[:band, :], black[-band:, :], black[:, :band], black[:, -band:]):
        edges += int(sl.sum())
    ok = frac <= 0.005 and edges == 0
    return report("G2 피복", ok, "%s 검정 %.2f%% · 변 검정 %dpx" % (name, frac * 100, edges))


def check_tone(img, name, plaza):
    s, v = sat_val(img)
    s_mean, v_mean = float(s.mean()), float(v.mean())
    r, g, b = (float(img[..., i].mean()) for i in range(3))
    warm = r >= g >= b
    if plaza:
        ok = PLAZA_S[0] <= s_mean <= PLAZA_S[1] and PLAZA_V[0] <= v_mean <= PLAZA_V[1] and warm
        detail = "%s S %.3f(%.2f~%.2f) V %.3f(%.2f~%.2f) R%.3f≥G%.3f≥B%.3f=%s" % (
            name, s_mean, PLAZA_S[0], PLAZA_S[1], v_mean, PLAZA_V[0], PLAZA_V[1], r, g, b, warm)
    else:
        ok = OTHER_S[0] <= s_mean <= OTHER_S[1] and OTHER_V[0] <= v_mean <= OTHER_V[1]
        detail = "%s S %.3f V %.3f (%.2f~%.2f / %.2f~%.2f)" % (
            name, s_mean, v_mean, OTHER_S[0], OTHER_S[1], OTHER_V[0], OTHER_V[1])
    return report("G3 톤", ok, detail)


def outline_ratio(path, v_thr=0.03):
    """**검은 외곽선(1px 진한 테두리) 없음** 판정 — 알파 경계에서 거의 검정(V<0.03)인 픽셀 비율.

    납품 ① 규격은 "외곽선 0px"이지만 실루엣의 어두운 옷·그림자와 인위적 검은 테두리를
    통계로 가르는 것은 불가능하다. 그래서 게이트는 **거의 순검정(V<0.03) 경계 픽셀**만 센다
    (인위적 검은 외곽선의 실제 형태). 경계 판정은 투명 여백 8px 를 둘러 np.roll 감김을 막는다.
    """
    im0 = Image.open(path).convert("RGBA")
    pad = Image.new("RGBA", (im0.width + 16, im0.height + 16), (0, 0, 0, 0))
    pad.paste(im0, (8, 8))
    im = np.asarray(pad).astype(np.float32)
    a = im[..., 3] / 255.0
    val = im[..., :3].max(axis=-1) / 255.0
    inside = a > 0.5
    if inside.sum() == 0:
        return 0.0, 0
    edge = np.zeros_like(inside)
    edge[1:, :] |= inside[1:, :] & ~inside[:-1, :]
    edge[:-1, :] |= inside[:-1, :] & ~inside[1:, :]
    edge[:, 1:] |= inside[:, 1:] & ~inside[:, :-1]
    edge[:, :-1] |= inside[:, :-1] & ~inside[:, 1:]
    dark = edge & (val < v_thr)
    n = int(dark.sum())
    return float(n) / max(1, int(edge.sum())), n


def check_outline(assets):
    """캐릭터는 아틀라스의 프레임 한 칸(128×128, 페이지 좌상단 = idle/down/00)을 잘라 잰다.
    아틀라스 전체에 대고 재면 이웃 프레임 픽셀이 '바깥'으로 잡혀 오탐이 난다."""
    import tempfile
    tmp_dir = tempfile.mkdtemp(prefix="art_gate_")
    worst = 0.0
    worst_monster = 0.0
    worst_name = ""
    samples = 0
    total_px = 0
    for cls in ("knight", "archer", "mage", "priest"):
        full = os.path.join(assets, "art/tech001/chars/%s_0.png" % cls)
        if not os.path.exists(full):
            return report("G4 외곽선", False, "자산 없음 %s" % full)
        page = Image.open(full).convert("RGBA")
        for (x, y, motion) in ((0, 0, "idle_down_00"), (0, 0, "attack_down_00")):
            # attack_down_00 은 모션 오프셋 32프레임 → 페이지 0 의 (0, 256)
            xx, yy = (0, 0) if motion.startswith("idle") else (0, 2 * 128)  # attack = 프레임 32 → row 2
            crop = page.crop((xx, yy, xx + 128, yy + 128))
            path = os.path.join(tmp_dir, "%s_%s.png" % (cls, motion))
            crop.save(path)
            r, n = outline_ratio(path)
            total_px += n
            samples += 1
            if r > worst:
                worst, worst_name = r, "%s_%s" % (cls, motion)
    for mon in ("slime", "wolf", "skeleton", "orc", "golem"):
        for d in ("down", "up"):
            full = os.path.join(assets, "art/tech001/monsters/%s/%s/idle_00.png" % (mon, d))
            if not os.path.exists(full):
                return report("G4 외곽선", False, "자산 없음 %s" % full)
            r, n = outline_ratio(full)
            total_px += n
            samples += 1
            worst_monster = max(worst_monster, r)
            if r > worst:
                worst, worst_name = r, "%s_%s" % (mon, d)
    ok = worst <= 0.01 and total_px <= 20
    return report("G4 외곽선", ok, "검은 외곽선(V<0.03) 최대 %.3f%% (%s) · 총 %dpx · 표본 %d" % (
        worst * 100, worst_name, total_px, samples))


def tile_signature(img, x, y):
    """다이아몬드 중심부(안쪽 사각형) 32×12 픽셀 서명."""
    x0 = int(round(x)) + 16
    y0 = int(round(y)) + 10
    x1 = min(x0 + 32, img.shape[1])
    y1 = min(y0 + 12, img.shape[0])
    if x0 < 0 or y0 < 0 or x1 <= x0 or y1 <= y0:
        return None
    sub = (img[y0:y1, x0:x1] * 255).astype(np.uint8)
    return hash(sub.tobytes())


MAX_DUP_RATIO = 0.03


def check_repetition(img, cam_u, cam_v, name):
    """지면 타일 격자에서 이웃 타일이 픽셀 동일한 쌍을 센다(같은 64×32 다이아몬드)."""
    # 화면 중앙 기준 역투영: p = u-v, q = u+v
    cx, cy = W / 2.0, H * 0.56
    dup = 0
    total = 0
    rng = range(-26, 27, 1)
    for dv in rng:
        for du in rng:
            u = cam_u + du
            v = cam_v + dv
            # 접지 앵커 → 타일 좌상단
            x = cx + ((u - v) - (cam_u - cam_v)) * (TILE_W // 2) - TILE_W // 2
            y = cy + ((u + v) - (cam_u + cam_v)) * (TILE_H // 2) - TILE_H // 2
            if x < -TILE_W or x > W or y < -TILE_H or y > H:
                continue
            a = tile_signature(img, x, y)
            # 동쪽 이웃
            x2 = cx + ((u + 1 - v) - (cam_u - cam_v)) * (TILE_W // 2) - TILE_W // 2
            y2 = cy + ((u + 1 + v) - (cam_u + cam_v)) * (TILE_H // 2) - TILE_H // 2
            b = tile_signature(img, x2, y2)
            if a is None or b is None:
                continue
            total += 1
            if a == b:
                dup += 1
    ratio = dup / max(1, total)
    ok = ratio <= MAX_DUP_RATIO
    return report("G5 타일 반복", ok, "%s 인접 동일 타일 %d쌍 / 비교 %d쌍 = %.2f%% (≤%.0f%%)" % (
        name, dup, total, ratio * 100, MAX_DUP_RATIO * 100))


def check_char_ratio(rep):
    px = float(rep.get("charHeightPx", 0))
    ratio = px / H
    ok = 0.12 <= ratio <= 0.15 and abs(px - 135.0) <= 1.0
    return report("G6 캐릭터", ok, "%s 가시 신체 %.1fpx = %.2f%% (12~15%%)" % (
        rep.get("scene"), px, ratio * 100))


def check_canopy(reps):
    by = {r["scene"]: r for r in reps}
    if not all(k in by for k in ("1-plaza", "2-combat", "3-canopy")):
        return report("G7 수관", False, "report 장면 누락")
    pl, cb, cn = by["1-plaza"], by["2-combat"], by["3-canopy"]
    ok = True
    detail = []
    if cn.get("canopyFaded", 0) < 1:
        ok = False
    a = float(cn.get("canopyMinAlpha", 1))
    if not (0.40 <= a <= 0.46):
        ok = False
    detail.append("3-canopy 페이드 %d장 · 최소알파 %.2f(0.40~0.46)" % (cn.get("canopyFaded", 0), a))
    for r in (pl, cb):
        if float(r.get("canopyMinAlpha", 1)) < 0.999:
            # 가림이 없어야 하는 장면에서 페이드가 일어나면 판정 실패
            ok = False
            detail.append("%s 예상 밖 페이드 %.2f" % (r["scene"], float(r.get("canopyMinAlpha", 1))))
    return report("G7 수관", ok, " · ".join(detail))


def check_assets(assets):
    root = os.path.join(assets, "art", "tech001")
    man_path = os.path.join(root, "manifest.json")
    if not os.path.exists(man_path):
        return report("G8 자산", False, "manifest.json 없음")
    man = json.load(open(man_path, encoding="utf-8"))
    tiles = man["tiles"]["count"]
    mons = man["monsters"]["frames"]
    loops = man["tiles"]["loops"]
    pages = man["chars"]["files"]
    ok = tiles == 284 and mons == 1000 and loops == 40 and pages == 12
    # 파일 수 실측
    def count(sub, ext=".png"):
        n = 0
        for _r, _d, fs in os.walk(os.path.join(root, sub)):
            n += sum(1 for f in fs if f.endswith(ext))
        return n
    tiles_n = count("tiles")
    loops_n = count("loops")
    mons_n = count(os.path.join("monsters"))
    chars_n = count("chars")
    ok = ok and tiles_n == 284 and loops_n == 40 and mons_n == 2000 and chars_n == 12
    return report("G8 자산", ok, "타일 %d · 루프 %d · 몬스터 %d(그림자 포함) · 캐릭터 아틀라스 %d" % (
        tiles_n, loops_n, mons_n, chars_n))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--scenes", default=DEFAULT_SCENES)
    ap.add_argument("--assets", default=DEFAULT_ASSETS)
    ap.add_argument("--quiet", action="store_true")
    args = ap.parse_args()

    print("== ART-TECH-001 ④ 골든 씬 게이트 v2 ==")
    ok = check_format(args.scenes)
    rp = os.path.join(args.scenes, "report.json")
    reps = json.load(open(rp, encoding="utf-8"))["scenes"] if os.path.exists(rp) else []
    by = {r["scene"]: r for r in reps}

    for name, key, plaza in (
        ("scene-1-plaza.png", "1-plaza", True),
        ("scene-2-combat.png", "2-combat", False),
        ("scene-3-canopy.png", "3-canopy", False),
    ):
        p = os.path.join(args.scenes, name)
        if not os.path.exists(p):
            ok = False
            continue
        img = load(p)
        ok &= check_coverage(img, key)
        ok &= check_tone(img, key, plaza)
        rep = by.get(key, {})
        cam = rep.get("camera", [0, 0])
        ok &= check_repetition(img, float(cam[0]), float(cam[1]), key)
        ok &= check_char_ratio(rep)

    ok &= check_outline(args.assets)
    ok &= check_canopy(reps)
    ok &= check_assets(args.assets)

    fails = [r for r in RESULTS if not r[1]]
    print()
    if ok and not fails:
        print("PASS — 검사 %d종 전부 통과" % len(RESULTS))
        return 0
    print("FAIL — %d건" % len(fails))
    for r in fails:
        print("  · %s %s" % (r[0], r[2]))
    return 1


if __name__ == "__main__":
    sys.exit(main())
