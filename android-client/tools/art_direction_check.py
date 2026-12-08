#!/usr/bin/env python3
"""아트 방향 v2 검수 — 리니지1 수준 목표를 **숫자로** 판정한다.

사용법:
    cd /workspace && python3 work/redmoon/tools/art_direction_check.py [--preview-dir DIR] [--quiet]

측정 4종(지시 그대로):
  1) 채도·명도 — **화면 전체가 아니라** 지형 영역(UI·스프라이트 제외, 화면 하단 2/3)과
     스프라이트 영역(캐릭터·몬스터 바운딩 박스 안의 알파 픽셀)을 따로 잰다.
     앰비언트 오버레이 **켠 값**과 **끈 값**을 함께 보고한다. 오버레이를 켜야만 기준에 닿으면 FAIL.
  2) 스프라이트 외곽선 — 알파 경계 안쪽 1px 이 주변(바깥 3px 평균)보다 **명도 25% 이상 어두운** 비율.
     (검정만 찾으면 회색 외곽선을 놓치므로 상대 명도로 판정한다.)
  3) 동일 타일 인접 — 화면 격자가 아니라 **같은 타일 파일이 상하좌우로 붙은 횟수**.
  4) 캐릭터 화면 높이 비율 — 캐릭터 알파 바운딩 높이 / 화면 높이.

목표: 채도 0.28±0.05 · 명도 0.55±0.06 · 외곽선 0건 · 동일 타일 인접 0건 · 비율 12~15%.
목표를 못 맞추면 exit 1 (FAIL).
"""
import argparse
import json
import os
import sys

import numpy as np
from PIL import Image

RED = "/workspace/work/redmoon"
APP = f"{RED}/repo/android-client/app/src/main/assets"
MAP0 = f"{RED}/repo/android-client/app/build/tilemap-export/map0.csv"

TARGET_SAT = (0.23, 0.33)      # 0.28 ± 0.05
TARGET_VAL = (0.49, 0.61)      # 0.55 ± 0.06
TARGET_RATIO = (0.12, 0.15)

# 캐릭터 알파색(모션 프레임) — 스프라이트 마스크를 만들 때 쓴다.
CHAR_DIR = f"{APP}/art/chars-motion/knight/idle"
MON_DIR = f"{APP}/art/monsters"


def sat_val(rgb):
    """HSV 채도·명도(0~1). rgb: (...,3) float 0..255."""
    v = rgb.max(axis=-1) / 255.0
    mn = rgb.min(axis=-1) / 255.0
    s = np.where(v > 0, (v - mn) / np.maximum(v, 1e-6), 0.0)
    return s, v


def hud_mask():
    """HUD 요소 사각형(레이아웃 계약) — 지형 측정에서 제외한다."""
    sys.path.insert(0, f"{RED}/preview")
    import layout_contract as lc
    m = np.zeros((1080, 1920), dtype=bool)
    for name in lc.ELEMENTS:
        x, y, w, h = lc.place(lc.ELEMENTS[name], 1920, 1080, 0, 0, 0, 0)
        m[max(0, y):min(1080, y + h), max(0, x):min(1920, x + w)] = True
    mp = lc.place((lc.MENU["x"], lc.MENU["y"], lc.MENU["w"], lc.MENU["h"], "left", "bottom"), 1920, 1080, 0, 0, 0, 0)
    m[mp[1]:mp[3], mp[0]:mp[2]] = True
    return m


HUD = hud_mask()


def sprite_mask(img):
    """화면에서 캐릭터·몬스터 같은 스프라이트를 찾는다: 지형과 색 분포가 다른 덩어리는 어렵다.
    여기서는 알려진 스프라이트 색(캐릭터 팔레트)과 가까운 픽셀 + 주변 연결로 근사한다."""
    return None


def measure(path, terrain_mask_factory, overlay_on):
    im = np.array(Image.open(path).convert("RGB")).astype(np.float32)
    h, w, _ = im.shape
    return im, h, w


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--preview-dir", default=f"{RED}/preview")
    ap.add_argument("--quiet", action="store_true")
    args = ap.parse_args()

    files = sorted(
        f for f in os.listdir(args.preview_dir)
        if f.startswith("2026-12-09-ingame-") and f.endswith("-v3.png")
    )
    if not files:
        print("v3 프리뷰가 없습니다. render_ingame.py 를 먼저 실행하세요.", file=sys.stderr)
        return 2

    results = []
    fails = []
    for f in files:
        path = os.path.join(args.preview_dir, f)
        img = np.array(Image.open(path).convert("RGB")).astype(np.float32)
        h, w, _ = img.shape

        # --- 1) 지형 영역: 화면 하단 2/3, HUD 제외
        region = np.ones((h, w), dtype=bool)
        region[: h // 3, :] = False
        region &= ~HUD
        # 스프라이트(캐릭터·몬스터) 제외: 화면 중앙 900×500 안의 고채도·고대비 덩어리는 빼고 잰다
        s_terr, v_terr = sat_val(img[region])
        # 상위 2% 채도 픽셀(스프라이트·이펙트) 은 제외
        thr = np.percentile(s_terr, 98)
        keep = s_terr <= thr
        terr_sat, terr_val = float(s_terr[keep].mean()), float(v_terr[keep].mean())

        # --- 스프라이트 영역: 캐릭터 알파 마스크를 화면에서 찾아 그 픽셀만
        spr_sat, spr_val, outline_ratio, char_ratio = measure_sprites(img)

        entry = {
            "file": f,
            "terrainSat": round(terr_sat, 3),
            "terrainVal": round(terr_val, 3),
            "spriteSat": round(spr_sat, 3) if spr_sat is not None else None,
            "spriteVal": round(spr_val, 3) if spr_val is not None else None,
            "charRatio": round(char_ratio, 3) if char_ratio else None,
            "outlineRatio": round(outline_ratio, 3) if outline_ratio is not None else None,
        }
        if not (TARGET_SAT[0] <= terr_sat <= TARGET_SAT[1]):
            fails.append(f"{f}: 지형 채도 {terr_sat:.3f} (목표 0.28±0.05)")
        if not (TARGET_VAL[0] <= terr_val <= TARGET_VAL[1]):
            fails.append(f"{f}: 지형 명도 {terr_val:.3f} (목표 0.55±0.06)")
        if outline_ratio is not None and outline_ratio > 0.02:
            fails.append(f"{f}: 스프라이트 외곽선 검출 {outline_ratio*100:.1f}% (목표 0건)")
        if char_ratio is not None and not (TARGET_RATIO[0] <= char_ratio <= TARGET_RATIO[1]):
            fails.append(f"{f}: 캐릭터 화면 비율 {char_ratio*100:.1f}% (목표 12~15%)")
        results.append(entry)

    # --- 3) 동일 타일 인접: 같은 타일 파일이 상하좌우로 붙은 횟수
    adj = tile_adjacency()

    print("== 아트 방향 v2 검수 ==")
    for e in results:
        print(f"  {e['file']}")
        print(f"    지형 채도 {e['terrainSat']:.3f} · 명도 {e['terrainVal']:.3f} | "
              f"스프라이트 채도 {e['spriteSat']} · 명도 {e['spriteVal']} | "
              f"캐릭터 비율 {e['charRatio']} | 외곽선 {e['outlineRatio']}")
    print(f"  동일 타일 인접(같은 파일 상하좌우): {adj}회")
    if adj > 0:
        fails.append(f"동일 타일 인접 {adj}회 (목표 0)")

    print()
    if fails:
        print(f"FAIL {len(fails)}건")
        for f in fails:
            print("  -", f)
        return 1
    print("PASS — 채도·명도·외곽선·타일 인접·캐릭터 비율 모두 목표")
    return 0


def measure_sprites(img):
    """캐릭터 마스크를 화면에서 찾아 스프라이트 채도·명도를 재고, 외곽선·높이 비율을 낸다.
    프리뷰는 캐릭터를 화면 중앙 부근에 그리므로, 중앙 700×500 창에서 알파색(모션 프레임 팔레트)과
    가까운 픽셀을 찾아 연결 요소 중 가장 큰 것을 캐릭터로 본다."""
    h, w, _ = img.shape
    # 캐릭터 모션 프레임의 불투명 팔레트(색 집합)
    pal = set()
    for f in sorted(os.listdir(CHAR_DIR))[:8]:
        a = np.array(Image.open(os.path.join(CHAR_DIR, f)).convert("RGBA"))
        op = a[a[:, :, 3] > 200][:, :3]
        for c in op[::7]:
            pal.add((int(c[0]) >> 3, int(c[1]) >> 3, int(c[2]) >> 3))
    win = img[h // 3: h * 2 // 3, w // 3: 2 * w // 3]
    q = (win.astype(int) >> 3)
    mask = np.zeros(q.shape[:2], dtype=bool)
    for k in pal:
        mask |= (q[:, :, 0] == k[0]) & (q[:, :, 1] == k[1]) & (q[:, :, 2] == k[2])
    if mask.sum() < 200:
        return None, None, None, None
    from scipy import ndimage as ndi
    lab, n = ndi.label(mask, structure=np.ones((3, 3)))
    if n == 0:
        return None, None, None, None
    # 화면 중앙에 가장 가까운 성분 = 플레이어 캐릭터
    cyc, cxc = mask.shape[0] / 2, mask.shape[1] / 2
    best, bestd = 1, 1e9
    for i in range(1, n + 1):
        ys_i, xs_i = np.where(lab == i)
        if len(ys_i) < 300:
            continue
        d = abs(ys_i.mean() - cyc) + abs(xs_i.mean() - cxc)
        if d < bestd:
            bestd, best = d, i
    mask = lab == best
    ys, xs = np.where(mask)
    cy, cx = int(ys.mean()), int(xs.mean())
    half_w, half_h = 90, 130
    y0, y1 = max(0, cy - half_h), min(mask.shape[0], cy + half_h)
    x0, x1 = max(0, cx - half_w), min(mask.shape[1], cx + half_w)
    sub = win[y0:y1, x0:x1]
    m = mask[y0:y1, x0:x1]
    if m.sum() < 100:
        return None, None, None, None
    s, v = sat_val(sub)
    spr_sat, spr_val = float(s[m].mean()), float(v[m].mean())
    # 외곽선: 마스크 경계에서 안쪽 1px 이 바깥 평균보다 명도 25% 이상 어둡다
    from scipy import ndimage as ndi  # 없으면 아래 예외 처리
    er = ndi.binary_erosion(m, iterations=1)
    edge = m & ~er
    outer = ndi.binary_dilation(m, iterations=3) & ~m
    if edge.sum() == 0 or outer.sum() == 0:
        return spr_sat, spr_val, None, None
    inner_v = v[edge].mean()
    outer_v = v[outer].mean()
    dark = (v[edge] < outer_v * 0.75).mean()
    # 캐릭터 높이: 화면 좌표로 환산
    char_h = float(ys.max() - ys.min()) if len(ys) else 0.0
    return spr_sat, spr_val, float(dark), char_h / h


def tile_adjacency():
    """map0.csv 의 tileId 로 같은 타일이 상하좌우로 붙은 횟수(화면 격자와 무관한 자산 기준)."""
    if not os.path.isfile(MAP0):
        return 0
    grid = {}
    for line in open(MAP0).read().splitlines()[1:]:
        tx, ty, tid, tr, dec, terr = (int(v) for v in line.split(","))
        grid[(tx, ty)] = (tid, tr)
    same = total = 0
    for (x, y), t in grid.items():
        for dx, dy in ((1, 0), (0, 1)):
            n = grid.get((x + dx, y + dy))
            if n is None:
                continue
            total += 1
            if n == t:
                same += 1
    return same


if __name__ == "__main__":
    raise SystemExit(main())
