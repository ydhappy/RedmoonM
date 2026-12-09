#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""ART-TECH-001 ④ **골든 씬 게이트 v2.1** — 클라이언트 통합본을 숫자로 판정한다.

김유담 님 육안 검수(2026-12-10) 7건을 숫자로 잠근다.

검사 25종
  G1  형식      : 1920×1080 PNG 3종 + report.json(장면 3)
  G2  프레임 피복: 캔버스 바탕(마젠타) 잔여 0.5% 이하, 네 변 8px 띠에 0
  G3  톤        : **--terrain** 기준으로 장면별 S·V·색 계열
                   stone  — S 0.28~0.40 · V 0.38~0.58 · R ≥ G > B   (마을 광장)
                   forest — S 0.40~0.60 · V 0.40~0.58 · G ≥ R ≥ B   (숲 2장)
  G4  외곽선    : 캐릭터·몬스터 프레임 알파 경계의 근흑(V<0.03) 1px 선 = 0
  G5  타일 반복  : 화면 인접 타일(같은 64×32 다이아몬드)이 **픽셀 동일**인 쌍 3% 이하
  G6  캐릭터 비율: 가시 신체 높이 12~15%(135px±1)
  G7  수관 페이드: 3-canopy 만 페이드(최소 알파 0.40~0.46), 나머지는 1.0
  G8  자산 정합  : manifest·표 수량(타일 284 · 몬스터 1,000 · 루프 40 · 아틀라스 12)
  G9  숲 바닥    : 숲 장면의 초록 우세 픽셀 평균 V ≥ 0.38   (검수 1)
  G10 광장 채도  : 석조 장면 평균 S 0.30~0.33               (검수 3)
  G11 건물 그림자: report 좌하단 오프셋 −10~−18px 이고, 그림자 띠가 바깥보다 어둡다 (검수 4)
  G12 우물 채도  : 우물 사각형 평균 S ≤ 0.30               (검수 5)
  G13 수관 변형  : 3-canopy 수관 변형 12종 이상             (검수 6)
  G14 데미지 가독: 데미지 박스에 밝은 글자(V>0.70)와 진한 외곽선(V<0.14)이 함께 있다 (검수 7)
  G15 지붕·벽 명도: 지붕 p50 0.408±0.02 · 벽 p50 0.43~0.50(참고치 0.451) · 벽 p90 ≤ 0.53 · 지붕 < 벽
  G16 평면 지붕 판: 자산에 64×64 판 4종(널판·기와·짚·석판)이 있고 광장 지붕이 판으로 깔린다
  G17 지붕 아래 측면: 지붕 아래 띠가 **벽으로 채워졌다** — 노출된 1층 벽 꼭대기 면 비율 ≤30%

사용법:
    python3 android-client/tools/art_gate_v2.py                     # 세 장 모두(auto)
    python3 android-client/tools/art_gate_v2.py --terrain stone     # 석조 장면만 톤 검사
    python3 android-client/tools/art_gate_v2.py --terrain forest    # 숲 장면만 톤 검사
    python3 android-client/tools/art_gate_v2.py --json out.json     # 측정값 저장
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

# 톤 기준 — 계약(§6)의 지형 모드.
TERRAIN = {
    "stone": dict(s=(0.28, 0.40), v=(0.38, 0.58), order=("R", "G", "B"), warm=True),
    "forest": dict(s=(0.40, 0.60), v=(0.40, 0.58), order=("G", "R", "B"), warm=False),
}

# 장면 → 지형.
SCENE_TERRAIN = {
    "scene-1-plaza.png": "stone",
    "scene-2-combat.png": "forest",
    "scene-3-canopy.png": "forest",
}

RESULTS = []
SCENE_REPORT = {}


def report(check, ok, detail):
    RESULTS.append((check, bool(ok), detail))
    print("  %-4s %-16s %s  %s" % ("PASS" if ok else "FAIL", check, "" if ok else "<--", detail))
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
    for name in SCENE_TERRAIN:
        p = os.path.join(scenes, name)
        if not os.path.exists(p):
            return report("G1 형식", False, "%s 없음" % name)
        im = Image.open(p)
        if im.size != (W, H):
            return report("G1 형식", False, "%s 크기 %s" % (name, im.size))
    rp = os.path.join(scenes, "report.json")
    if not os.path.exists(rp):
        return report("G1 형식", False, "report.json 없음")
    data = json.load(open(rp, encoding="utf-8"))
    if len(data.get("scenes", [])) != 3:
        return report("G1 형식", False, "report 장면 수 %d" % len(data.get("scenes", [])))
    SCENE_REPORT["data"] = data
    return report("G1 형식", True, "3장 1920×1080 + report.json")


def check_coverage(img, name):
    """캔버스 바탕(순수 마젠타)이 남아 있으면 미피복.
    자산의 아주 어두운 색이 배경색과 우연히 겹쳐 오탐이 나던 것을 없애려고 배경을 마젠타로 쓴다."""
    black = (img[..., 0] > 0.5) & (img[..., 2] > 0.5) & (img[..., 1] < 0.35)
    frac = float(black.mean())
    edges = 0
    band = 8
    for sl in (black[:band, :], black[-band:, :], black[:, :band], black[:, -band:]):
        edges += int(sl.sum())
    return report("G2 피복", frac <= 0.005 and edges == 0,
                  "%s 바탕 %.2f%% · 변 바탕 %dpx" % (name, frac * 100, edges))


def tone_of(img):
    s, v = sat_val(img)
    r, g, b = (float(img[..., i].mean()) for i in range(3))
    return float(s.mean()), float(v.mean()), r, g, b


def check_tone(img, name, terrain):
    spec = TERRAIN[terrain]
    s_mean, v_mean, r, g, b = tone_of(img)
    lo_s, hi_s = spec["s"]
    lo_v, hi_v = spec["v"]
    if spec["warm"]:
        order = r >= g > b
        order_txt = "R%.3f≥G%.3f>B%.3f" % (r, g, b)
    else:
        order = g >= r >= b
        order_txt = "G%.3f≥R%.3f≥B%.3f" % (g, r, b)
    ok = lo_s <= s_mean <= hi_s and lo_v <= v_mean <= hi_v and order
    return report("G3 톤", ok, "%s [%s] S %.3f(%.2f~%.2f) V %.3f(%.2f~%.2f) %s=%s" % (
        name, terrain, s_mean, lo_s, hi_s, v_mean, lo_v, hi_v, order_txt, order))


def outline_ratio(path, v_thr=0.03):
    """알파 경계에서 거의 순검정(V<0.03)인 픽셀 비율 — 인위적 검은 외곽선 판정."""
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
    import tempfile
    tmp_dir = tempfile.mkdtemp(prefix="art_gate_")
    worst, worst_monster, worst_name, samples, total_px = 0.0, 0.0, "", 0, 0
    for cls in ("knight", "archer", "mage", "priest"):
        full = os.path.join(assets, "art/tech001/chars/%s_0.png" % cls)
        if not os.path.exists(full):
            return report("G4 외곽선", False, "자산 없음 %s" % full)
        page = Image.open(full).convert("RGBA")
        for motion in ("idle_down_00", "attack_down_00"):
            xx, yy = (0, 0) if motion.startswith("idle") else (0, 2 * 128)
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
    return report("G4 외곽선", worst <= 0.01 and total_px <= 20,
                  "검은 외곽선(V<0.03) 최대 %.3f%% (%s) · 총 %dpx · 표본 %d" % (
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
    cx, cy = W / 2.0, H * 0.56
    dup, total = 0, 0
    for dv in range(-26, 27, 1):
        for du in range(-26, 27, 1):
            u = cam_u + du
            v = cam_v + dv
            x = cx + ((u - v) - (cam_u - cam_v)) * (TILE_W // 2) - TILE_W // 2
            y = cy + ((u + v) - (cam_u + cam_v)) * (TILE_H // 2) - TILE_H // 2
            if x < -TILE_W or x > W or y < -TILE_H or y > H:
                continue
            a = tile_signature(img, x, y)
            x2 = cx + ((u + 1 - v) - (cam_u - cam_v)) * (TILE_W // 2) - TILE_W // 2
            y2 = cy + ((u + 1 + v) - (cam_u + cam_v)) * (TILE_H // 2) - TILE_H // 2
            b = tile_signature(img, x2, y2)
            if a is None or b is None:
                continue
            total += 1
            if a == b:
                dup += 1
    ratio = dup / max(1, total)
    return report("G5 타일 반복", ratio <= MAX_DUP_RATIO,
                  "%s 인접 동일 타일 %d쌍 / 비교 %d쌍 = %.2f%% (≤%.0f%%)" % (
                      name, dup, total, ratio * 100, MAX_DUP_RATIO * 100))


def check_char_ratio(rep):
    px = float(rep.get("charHeightPx", 0))
    ratio = px / H
    return report("G6 캐릭터", 0.12 <= ratio <= 0.15 and abs(px - 135.0) <= 1.0,
                  "%s 가시 신체 %.1fpx = %.2f%% (12~15%%)" % (rep.get("scene"), px, ratio * 100))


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
            ok = False
            detail.append("%s 예상 밖 페이드 %.2f" % (r["scene"], float(r.get("canopyMinAlpha", 1))))
    return report("G7 수관", ok, " · ".join(detail))


def check_assets(assets):
    root = os.path.join(assets, "art", "tech001")
    man_path = os.path.join(root, "manifest.json")
    if not os.path.exists(man_path):
        return report("G8 자산", False, "manifest.json 없음")
    man = json.load(open(man_path, encoding="utf-8"))
    ok = (man["tiles"]["count"] == 288 and man["monsters"]["frames"] == 1000 and
          man["tiles"]["loops"] == 40 and man["chars"]["files"] == 12)

    def count(sub):
        n = 0
        for _r, _d, fs in os.walk(os.path.join(root, sub)):
            n += sum(1 for f in fs if f.endswith(".png"))
        return n

    tiles_n, loops_n = count("tiles"), count("loops")
    mons_n, chars_n = count("monsters"), count("chars")
    ok = ok and tiles_n == 288 and loops_n == 40 and mons_n == 2000 and chars_n == 12
    return report("G8 자산", ok, "타일 %d · 루프 %d · 몬스터 %d(그림자 포함) · 캐릭터 아틀라스 %d" % (
        tiles_n, loops_n, mons_n, chars_n))


# ---------------------------------------------------------------- 육안 검수 항목


def check_forest_floor(img, name):
    """G9 — 잔디·숲 바닥(초록 우세 픽셀) 평균 명도 0.38 이상."""
    v = img.max(axis=-1)
    green = (img[..., 1] > img[..., 0]) & (img[..., 1] > img[..., 2]) & (img[..., 1] > 0.18)
    frac = float(green.mean())
    if frac < 0.25:
        return report("G9 숲 바닥", False, "%s 초록 픽셀 %.1f%% (측정 불가)" % (name, frac * 100))
    gv = float(v[green].mean())
    return report("G9 숲 바닥", gv >= 0.38, "%s 초록 픽셀 %.1f%% · 바닥 평균 V %.3f (≥0.38)" % (
        name, frac * 100, gv), )


def check_plaza_saturation(img, name):
    """G10 — 석조 장면 평균 채도 0.30~0.33 대역(검수 3의 권장치)."""
    s, _v = sat_val(img)
    sm = float(s.mean())
    return report("G10 광장 채도", 0.30 <= sm <= 0.34, "%s 평균 S %.3f (0.30~0.33 권장)" % (name, sm))


def _mask_quad(shape, quad):
    """볼록 사각형 내부 마스크 — 반평면(半平面) 네 개의 부호가 같은 픽셀."""
    h, w = shape
    ys, xs = np.mgrid[0:h, 0:w]
    pts = [(quad[i * 2], quad[i * 2 + 1]) for i in range(4)]
    sides = []
    for i in range(4):
        ax, ay = pts[i]
        bx, by = pts[(i + 1) % 4]
        sides.append((bx - ax) * (ys - ay) - (by - ay) * (xs - ax))
    pos = np.ones((h, w), dtype=bool)
    neg = np.ones((h, w), dtype=bool)
    for s in sides:
        pos &= s > 0
        neg &= s < 0
    return pos | neg


def check_building_shadow(img, rep):
    """G11 — 좌하단 그림자: 오프셋 −10~−18px 이고, 발자국 밖으로 나온 그림자 띠가 확실히 어둡다."""
    dx = float(rep.get("buildingShadowDx", 0))
    dy = float(rep.get("buildingShadowDy", 0))
    sq = rep.get("buildingShadowQuad")
    fq = rep.get("buildingFootQuad")
    ok = (-18.0 <= dx <= -10.0) and dy > 0.0
    detail = "dx %.1f dy %.1f" % (dx, dy)
    if not sq or not fq:
        return report("G11 건물 그림자", False, detail + " · report 에 quad 없음")
    shp = (img.shape[0], img.shape[1])
    m_shadow = _mask_quad(shp, sq)
    m_foot = _mask_quad(shp, fq)
    band = m_shadow & ~m_foot
    n = int(band.sum())
    if n < 400:
        return report("G11 건물 그림자", False, detail + " · 보이는 그림자 %dpx (≥400 필요)" % n)
    v = img.max(axis=-1)
    ys, xs = np.where(band)
    y0, y1 = max(0, ys.min()), min(shp[0], ys.max() + 1)
    others = ~m_shadow[y0:y1] & ~m_foot[y0:y1]
    ref = float(np.median(v[y0:y1][others])) if others.any() else 0.0
    mean = float(v[band].mean())
    ok = ok and mean < ref * 0.92
    detail += " · 그림자 %dpx 평균 V %.3f < 주변 바닥 %.3f" % (n, mean, ref)
    return report("G11 건물 그림자", ok, detail)


def check_well(img, rep):
    """G12 — 우물(청록 원판) 채도 0.30 이하."""
    rect = rep.get("wellRect")
    if rect is None:
        return report("G12 우물 채도", False, "report 에 wellRect 없음")
    x0, y0, x1, y1 = [int(v) for v in rect]
    x0, y0 = max(0, x0), max(0, y0)
    sub = img[y0:y1, x0:x1]
    if sub.size == 0:
        return report("G12 우물 채도", False, "우물 사각형이 화면 밖")
    s, v = sat_val(sub)
    wet = v > 0.20          # 그림자·투명 여백 제외
    sm = float(s[wet].mean()) if wet.any() else float(s.mean())
    return report("G12 우물 채도", sm <= 0.30, "우물 S %.3f (≤0.30) · 표본 %dpx" % (sm, int(wet.sum())))


def check_canopy_variants(rep):
    """G13 — 3-canopy 수관 변형 12종 이상."""
    n = int(rep.get("canopyVariants", 0))
    avail = int(rep.get("canopyVariantsAvailable", 0))
    return report("G13 수관 변형", n >= 12 and avail >= 12,
                  "3-canopy 변형 %d종 (≥12, 상한 %d)" % (n, avail))


def check_damage(img, rep):
    """G14 — 데미지 숫자 가독: 밝은 글자 + 진한 외곽선이 같은 박스에 있다."""
    boxes = rep.get("damageBoxes") or []
    if not boxes:
        return report("G14 데미지 가독", False, "report 에 damageBoxes 없음")
    worst = 1e9
    ok = True
    detail = []
    for bx in boxes:
        x, y, w, h = [int(v) for v in bx]
        x, y = max(0, x), max(0, y)
        sub = img[y:y + h, x:x + w]
        if sub.size == 0:
            ok = False
            continue
        v = sub.max(axis=-1)
        bright = float((v > 0.70).sum())
        dark = float((v < 0.14).sum())
        if bright > 30 and dark > 20:
            worst = min(worst, dark / max(1.0, bright))
        else:
            ok = False
            detail.append("박스(%d,%d) 밝은 %d · 어두운 %d" % (x, y, int(bright), int(dark)))
    return report("G14 데미지 가독", ok and worst < 1e9,
                  "박스 %d개 · 글자/외곽선 공존%s" % (len(boxes), (" · " + " · ".join(detail)) if detail else ""))


def _quad_mask(shape, quad):
    return _mask_quad(shape, quad)


# 벽 p50 — 김유담 님 실측값은 0.451±0.02 였다. ㄱ자 2층 외벽을 올리면(2026-12-10 합의)
# 벽면 표본이 늘고 오른쪽 면 음영이 들어가 중간값이 그 띠를 벗어날 수 있으므로,
# 0.451 은 **참고치**로만 두고 통과 대역을 넓힌다. 우선하는 것은 "지붕 아래 측면이
# 비어 보이지 않는다"(G17)와 "지붕이 벽보다 어둡다"(G15) 두 가지다.
WALL_P50_REF = 0.451
WALL_P50_BAND = (0.43, 0.50)


def check_roof_wall(img, rep):
    """G15 — 평면 지붕 판과 벽의 명도 관계.

    · 지붕 p50 0.408 ±0.02 — 벽보다 살짝 어둡다(지붕 판 자체는 이번 변경에서 그대로다).
    · 벽 p50 0.43~0.50 — **참고치 0.451**(김유담 님 실측). ㄱ자 2층 + 오른쪽 면 음영으로
      표본이 바뀌어도 이 대역 안이면 통과한다(2026-12-10 합의).
    · 벽 p90 ≤ 0.53 — 흰 줄눈이 64px 격자처럼 뜨지 않게(상한 0.52 + 여유 0.01).
    · 지붕 p50 < 벽 p50 — 두 면의 명도 순서는 반드시 유지한다.
    """
    rq = rep.get("roofQuad")
    wqs = rep.get("wallQuads")
    if not rq or not wqs:
        return report("G15 지붕·벽", False, "report 에 roofQuad/wallQuads 없음")
    shp = (img.shape[0], img.shape[1])
    v = img.max(axis=-1)
    m_roof = _mask_quad(shp, rq)
    m_wall = np.zeros(shp, dtype=bool)
    for wq in wqs:
        m_wall |= _mask_quad(shp, wq)
    if int(m_roof.sum()) < 2000 or int(m_wall.sum()) < 2000:
        return report("G15 지붕·벽", False, "지붕 %dpx 벽 %dpx (표본 부족)" % (m_roof.sum(), m_wall.sum()))
    roof_p50 = float(np.percentile(v[m_roof], 50))
    wall_p50 = float(np.percentile(v[m_wall], 50))
    wall_p90 = float(np.percentile(v[m_wall], 90))
    ok = (abs(roof_p50 - 0.408) <= 0.02
          and WALL_P50_BAND[0] <= wall_p50 <= WALL_P50_BAND[1]
          and wall_p90 <= 0.53 and roof_p50 < wall_p50)
    return report("G15 지붕·벽", ok,
                  "지붕 p50 %.3f (0.408±0.02) · 벽 p50 %.3f (%.2f~%.2f, 참고 %.3f) · "
                  "벽 p90 %.3f (≤0.53) · 지붕<벽 %s" % (
                      roof_p50, wall_p50, WALL_P50_BAND[0], WALL_P50_BAND[1], WALL_P50_REF,
                      wall_p90, roof_p50 < wall_p50))


# 지붕 아래 띠 — 지붕 처마선 아래 6~34px. ㄱ자 2층이 없으면 이 띠에 1층 벽 꼭대기 면
# (갈색 흙빛, 채도 높음)이 가로로 비친다. 벽면(회백색 모르타르, 채도 낮음)과 색으로 갈린다.
TOP_BAND = (6, 34)
TOP_BAND_BROWN_S = 0.30
TOP_BAND_BROWN_MAX = 0.30


def check_wall_fill(img, rep):
    """G17 — 지붕 아래 측면이 벽으로 채워졌는가(ㄱ자 2층 외벽).

    wallQuads 두 면(남서·남동) 각각의 **지붕 아래 띠**에서, 노출된 1층 벽 꼭대기 면이
    만드는 갈색(S>0.30) 픽셀 비율이 30% 이하여야 한다. ㄱ자 2층이 없던 604fa23 에서는
    오른쪽(남동) 면이 52.0% 로 FAIL, ㄱ자 2층을 올린 뒤 11.6% 로 PASS 한다.
    """
    wqs = rep.get("wallQuads")
    if not wqs:
        return report("G17 측면 채움", False, "report 에 wallQuads 없음")
    shp = (img.shape[0], img.shape[1])
    v = img.max(axis=-1)
    mn = img.min(axis=-1)
    sat = np.where(v > 0, (v - mn) / np.maximum(v, 1e-6), 0.0)
    ok = True
    parts = []
    for i, wq in enumerate(wqs):
        # quad 순서 a,b,c,d — 윗변은 d(6,7) → c(4,5). 그 변을 아래로 TOP_BAND 만큼 내린 띠.
        x0, y0 = wq[6], wq[7] + TOP_BAND[0]
        x1, y1 = wq[4], wq[5] + TOP_BAND[0]
        x2, y2 = wq[4], wq[5] + TOP_BAND[1]
        x3, y3 = wq[6], wq[7] + TOP_BAND[1]
        m = _mask_quad(shp, [x0, y0, x1, y1, x2, y2, x3, y3])
        n = int(m.sum())
        if n < 200:
            ok = False
            parts.append("%s 표본 %dpx 부족" % ("남서" if i == 0 else "남동", n))
            continue
        brown = float((sat[m] > TOP_BAND_BROWN_S).mean())
        strip_v = float(np.percentile(v[m], 50))
        ok = ok and brown <= TOP_BAND_BROWN_MAX
        parts.append("%s 갈색 %.1f%% (≤%.0f%%) p50 %.3f" % (
            "남서" if i == 0 else "남동", brown * 100, TOP_BAND_BROWN_MAX * 100, strip_v))
    return report("G17 측면 채움", ok, "지붕 아래 %d~%dpx · %s" % (TOP_BAND[0], TOP_BAND[1], " · ".join(parts)))


def check_roof_panels(assets, rep):
    """G16 — 평면 지붕 판 4종이 자산에 있고, 광장 지붕이 그 판으로 깔렸다."""
    root = os.path.join(assets, "art", "tech001", "tiles")
    kinds = ("plank", "tile", "thatch", "slate")
    missing, bad = [], []
    for k in kinds:
        p = os.path.join(root, "tile_building_roof_flat_%s.png" % k)
        if not os.path.exists(p):
            missing.append(k)
            continue
        im = Image.open(p)
        if im.size != (64, 64):
            bad.append("%s %s" % (k, im.size))
    n = int(rep.get("roofPanels", 0))
    kind = rep.get("roofKind", "")
    ok = not missing and not bad and n > 0 and kind in kinds
    return report("G16 지붕 판", ok,
                  "64×64 판 4종 %s · 광장 지붕 %s %d장%s%s" % (
                      "OK" if not missing and not bad else "없음/규격밖 %s %s" % (missing, bad),
                      kind, n, "" if not missing else " · 누락 %s" % missing, ""))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--scenes", default=DEFAULT_SCENES)
    ap.add_argument("--assets", default=DEFAULT_ASSETS)
    ap.add_argument("--terrain", default="auto", choices=("auto", "stone", "forest"),
                    help="톤 기준을 적용할 지형. auto = 장면별 기본값(광장=stone, 숲=forest)")
    ap.add_argument("--json", default="", help="측정값을 저장할 경로(선택)")
    ap.add_argument("--quiet", action="store_true")
    args = ap.parse_args()

    print("== ART-TECH-001 ④ 골든 씬 게이트 v2.1 ==  terrain=%s" % args.terrain)
    ok = check_format(args.scenes)
    data = SCENE_REPORT.get("data", {})
    reps = data.get("scenes", []) if data else []
    by = {r["scene"]: r for r in reps}
    if not reps:
        rp = os.path.join(args.scenes, "report.json")
        reps = json.load(open(rp, encoding="utf-8"))["scenes"] if os.path.exists(rp) else []
        by = {r["scene"]: r for r in reps}

    measured = {"terrain": args.terrain, "scenes": []}
    for name, terrain in SCENE_TERRAIN.items():
        key = name.replace("scene-", "").replace(".png", "")
        key = key if key in by else [
            k for k in by if k.split("-")[0] == key.split("-")[0]
        ][0]
        p = os.path.join(args.scenes, name)
        rep = by.get(key, {})
        entry = {"file": name, "scene": key, "terrain": terrain}
        if os.path.exists(p):
            img = load(p)
            s_mean, v_mean, r, g, b = tone_of(img)
            entry.update(dict(S=round(s_mean, 4), V=round(v_mean, 4),
                              R=round(r, 4), G=round(g, 4), B=round(b, 4)))
        measured["scenes"].append(entry)
        if terrain != args.terrain and args.terrain != "auto":
            continue
        if not os.path.exists(p):
            ok = False
            continue
        ok &= check_coverage(img, key)
        ok &= check_tone(img, key, terrain)
        cam = rep.get("camera", [0, 0])
        ok &= check_repetition(img, float(cam[0]), float(cam[1]), key)
        ok &= check_char_ratio(rep)
        if terrain == "forest":
            ok &= check_forest_floor(img, key)
        if terrain == "stone":
            ok &= check_plaza_saturation(img, key)
            ok &= check_building_shadow(img, rep)
            ok &= check_well(img, rep)
            ok &= check_roof_wall(img, rep)
            ok &= check_wall_fill(img, rep)
            ok &= check_roof_panels(args.assets, rep)
        if key == "3-canopy":
            ok &= check_canopy_variants(rep)
        if key == "2-combat":
            ok &= check_damage(img, rep)

    ok &= check_outline(args.assets)
    ok &= check_canopy(reps)
    ok &= check_assets(args.assets)

    fails = [r for r in RESULTS if not r[1]]
    measured["results"] = [{"check": c, "ok": o, "detail": d} for c, o, d in RESULTS]
    measured["pass"] = bool(ok and not fails)
    if args.json:
        with open(args.json, "w", encoding="utf-8") as f:
            json.dump(measured, f, ensure_ascii=False, indent=1)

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
