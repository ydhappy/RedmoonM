#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""ART-TECH-001 ①②③ 납품 자산을 안드로이드 클라이언트 assets 로 편입하고
`Tech001Tables.kt`(순수 Kotlin 표)를 생성한다.

이 스크립트가 클라이언트와 납품 팩 사이의 **유일한 편입 경로**다.
  · assets/art/tech001/chars/     아틀라스 8장 + 그림자 4장 (2048×2048, 128×128 셀)
  · assets/art/tech001/monsters/  5종 × 8방향 × 5모션 PNG 1,000장 + 그림자 1,000장
  · assets/art/tech001/tiles/     아이소 타일 272장 + 수관 12장
  · assets/art/tech001/loops/     물·횃불·화로 8프레임 루프 40장
  · assets/art/tech001/manifest.json  편입 목록·해시·규격(검증용)
  · app/src/main/java/m/eldarn/client/iso/Tech001Tables.kt  런타임 표(생성 코드)

사용법:
    python3 android-client/tools/build_tech001_assets.py            # 편입 + 표 생성
    python3 android-client/tools/build_tech001_assets.py --check    # 편입 결과만 검사(쓰기 없음)

소스 기본 경로(없으면 --chars/--monsters/--tiles 로 지정):
    /workspace/work/eldarn-art-tech-001-chars
    /workspace/work/eldarn-art-tech001-monsters
    /workspace/work/eldarn-art-tech001-tiles
"""
import argparse
import hashlib
import json
import os
import re
import shutil
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
CLIENT = os.path.dirname(HERE)                       # android-client/
APP = os.path.join(CLIENT, "app", "src", "main")
ASSETS = os.path.join(APP, "assets", "art", "tech001")
TABLES = os.path.join(APP, "java", "m", "eldarn", "client", "iso", "Tech001Tables.kt")

DEFAULT_CHARS = "/workspace/work/eldarn-art-tech-001-chars"
DEFAULT_MONSTERS = "/workspace/work/eldarn-art-tech001-monsters"
DEFAULT_TILES = "/workspace/work/eldarn-art-tech001-tiles"

LAYERS = ["ground", "transition", "water", "object", "canopy", "decal"]
LAYER_CODE = {name: i for i, name in enumerate(LAYERS)}
MATERIALS = ["grass", "dirt", "gravel", "flagstone", "sand", "forest", "mud", "water"]
MAT_CODE = {name: i for i, name in enumerate(MATERIALS)}
MONSTERS = ["slime", "wolf", "skeleton", "orc", "golem"]
POSES = ["idle", "move", "attack", "hit", "death"]
DIRS = ["down", "down_left", "left", "up_left", "up", "up_right", "right", "down_right"]
DRAW_LAYERS = ["cape", "body", "shield", "weapon"]


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def safe(name):
    """에셋 파일명은 소문자·숫자·밑줄만 쓴다(§10.3)."""
    return re.sub(r"[^a-z0-9_]+", "_", name.lower()).strip("_")


def copy(src, dst):
    os.makedirs(os.path.dirname(dst), exist_ok=True)
    shutil.copyfile(src, dst)
    return os.path.getsize(dst)


# ------------------------------------------------------------------ 캐릭터
def char_tables(chars_dir, manifest):
    atlas = json.load(open(os.path.join(chars_dir, "atlas-chars-10motions.json"), encoding="utf-8"))
    draw_order = json.load(open(os.path.join(chars_dir, "draw-order.json"), encoding="utf-8"))
    canvas = atlas["canvas"]
    pivot = atlas["pivot"]
    motions = atlas["motionTable"]
    classes = [a["class_"] for a in atlas["atlases"] if a.get("kind") != "shadow"]
    # 중복 제거(직업당 2페이지)
    seen, class_list = set(), []
    for c in classes:
        if c not in seen:
            seen.add(c)
            class_list.append(c)
    if class_list != ["knight", "archer", "mage", "priest"]:
        raise SystemExit("직업 순서가 예상과 다릅니다: %s" % class_list)

    pages = {c: [] for c in class_list}
    shadows = {}
    for a in atlas["atlases"]:
        name = os.path.basename(a["file"])
        if a.get("kind") == "shadow":
            dst = os.path.join(ASSETS, "chars", "shadow_%s.png" % a["class_"])
            copy(os.path.join(chars_dir, a["file"]), dst)
            shadows[a["class_"]] = "art/tech001/chars/shadow_%s.png" % a["class_"]
            if sha256(dst) != a["sha256"]:
                raise SystemExit("해시 불일치 %s" % dst)
            continue
        dst = os.path.join(ASSETS, "chars", name)
        copy(os.path.join(chars_dir, a["file"]), dst)
        if sha256(dst) != a["sha256"]:
            raise SystemExit("해시 불일치 %s" % dst)
        pages[a["class_"]].append("art/tech001/chars/" + name)

    # 프레임 순서 = 모션표 순서 × 방향 × 프레임. 아틀라스 좌표를 전수 검산한다.
    motion_keys = list(motions.keys())
    offsets, acc = {}, 0
    for k in motion_keys:
        offsets[k] = acc
        acc += motions[k]["framesPerClass"]
    FPC = acc
    per_class = sum(1 for f in atlas["frames"] if f["class_"] == "knight")
    if per_class != FPC:
        raise SystemExit("직업당 프레임 수 불일치: %d != %d" % (per_class, FPC))
    page_size = atlas["atlases"][0]["w"]
    cols = page_size // canvas[0]
    bad = 0
    for f in atlas["frames"]:
        # 아틀라스 page 번호는 전 직업 통틀은 전역 번호다(직업당 3장: 본문 2 + 그림자 1).
        class_base = class_list.index(f["class_"]) * 3
        idx = offsets[f["motion"]] + DIRS.index(f["direction"]) * motions[f["motion"]]["frames"] + f["frame"]
        rel_page, within = idx // (cols * cols), idx % (cols * cols)
        x, y = (within % cols) * canvas[0], (within // cols) * canvas[1]
        if (class_base + rel_page, x, y) != (f["atlas"]["page"], f["atlas"]["x"], f["atlas"]["y"]):
            bad += 1
    if bad:
        raise SystemExit("아틀라스 좌표 검산 실패 %d건 — 순서 가정이 틀렸다" % bad)

    # draw-order: 뒤→앞. 레이어를 숫자 문자열로 압축한다(cape0 body1 shield2 weapon3).
    # 납품 표는 idle/attack/cast 세 포즈만 준다(10모션 전개는 클라 규칙).
    #   걷기·달리기·방어·회피·상호작용 → idle 포즈, 피격·사망 → attack 포즈(무기 든 자세).
    ORDER_POSE = {"idle": "idle", "walk": "idle", "run": "idle", "block": "idle",
                  "dodge": "idle", "interact": "idle", "attack": "attack", "hit": "attack",
                  "death": "attack", "cast": "cast"}
    order_rows = []
    order_depth = []
    for c in class_list:
        poses = draw_order["classes"][c]["poses"]
        for m in motion_keys:
            pose = poses[ORDER_POSE[m]]
            for d in DIRS:
                names = pose[d]["order"]
                if not set(names) <= set(DRAW_LAYERS):
                    raise SystemExit("draw-order 레이어 이름 이상: %s %s %s %s" % (c, m, d, names))
                if "body" not in names:
                    raise SystemExit("draw-order 에 body 가 없다: %s %s %s" % (c, m, d))
                order_rows.append("".join(str(DRAW_LAYERS.index(n)) for n in names))
                order_depth.append(round(float(pose[d]["depth"]["body"]), 2))

    body_mid = [round((atlas["bodyHeightByClass"][c][0] + atlas["bodyHeightByClass"][c][1]) / 2.0, 2) for c in class_list]
    sh = atlas["frames"][0]["shadow"]
    data = dict(
        canvas=canvas, pivot=pivot, motions=motion_keys, classes=class_list,
        pages=[pages[c] for c in class_list], shadows=[shadows[c] for c in class_list],
        order=order_rows, depth=order_depth, body_mid=body_mid, fpc=FPC, page_size=page_size,
        shadow_wh=[sh["w"], sh["h"]], shadow_first=[sh["x"], sh["y"]],
        frames=[(motions[k]["frames"], motions[k]["fps"], bool(motions[k]["loop"])) for k in motion_keys],
    )
    manifest["chars"] = dict(
        atlas="%dx%d" % (canvas[0], canvas[1]), pivot=pivot, classes=class_list,
        frames_per_class=FPC, pages={c: len(pages[c]) for c in class_list}, order_rows=len(order_rows),
        order_poses=["idle", "attack", "cast"], order_pose_of={k: ORDER_POSE[k] for k in motion_keys},
        shadow_size=[sh["w"], sh["h"]], files=sum(len(v) for v in pages.values()) + len(shadows),
    )
    return data


# ------------------------------------------------------------------ 몬스터
def monster_tables(mon_dir, manifest):
    d = json.load(open(os.path.join(mon_dir, "atlas-monsters-8dir.json"), encoding="utf-8"))
    per = {}
    for f in d["frames"]:
        per.setdefault(f["monster"], []).append(f)
    meta = {}
    copied = 0
    for name in MONSTERS:
        frames = per[name]
        info = d["pivot"]["perMonster"][name]
        poses = {}
        for f in frames:
            poses.setdefault(f["pose"], [0, f["fps"], bool(f["loop"]), 0])
            poses[f["pose"]][0] = max(poses[f["pose"]][0], f["frame"] + 1)
        for f in frames:
            dst = os.path.join(ASSETS, "monsters", name, f["dir"], "%s_%02d.png" % (f["pose"], f["frame"]))
            copy(os.path.join(mon_dir, f["file"]), dst)
            ds = os.path.join(ASSETS, "monsters", "shadow", name, f["dir"], "%s_%02d.png" % (f["pose"], f["frame"]))
            copy(os.path.join(mon_dir, f["shadow"]), ds)
            copied += 2
        if sorted(poses.keys()) != sorted(POSES):
            raise SystemExit("%s 모션 집합이 다릅니다: %s" % (name, sorted(poses)))
        meta[name] = dict(
            ko=info["ko"], canvas=info["canvas"], pivot=info["pivot"], body=info["body_target_h"],
            poses=[(POSES[i], poses[p][0], poses[p][1], poses[p][2]) for i, p in enumerate(POSES)],
            shadow_offset=frames[0]["shadow_offset_px"],
        )
        if len(frames) != 200:
            raise SystemExit("%s 프레임 수 %d != 200" % (name, len(frames)))
        if len({(f["dir"], f["pose"], f["frame"]) for f in frames}) != 200:
            raise SystemExit("%s 프레임 중복" % name)
    manifest["monsters"] = dict(count=len(MONSTERS), frames=copied // 2, files=copied,
                                poses=POSES, dirs=DIRS, detail={k: v["ko"] for k, v in meta.items()})
    return meta


# ------------------------------------------------------------------ 타일
def tile_tables(tiles_dir, manifest):
    a = json.load(open(os.path.join(tiles_dir, "atlas-tiles-280.json"), encoding="utf-8"))
    rows = []
    for t in a["files"]:
        base = os.path.basename(t["file"])
        if t.get("canopy"):
            dst = os.path.join(ASSETS, "tiles", base)
        else:
            dst = os.path.join(ASSETS, "tiles", base)
        copy(os.path.join(tiles_dir, t["file"]), dst)
        flags = 0
        if t.get("canopy"):
            flags |= 1
        loop = t.get("loop") or {}
        if loop:
            flags |= 2
        if t["layer"] == "water" and "water" in (t.get("tags") or []):
            flags |= 4
        rows.append(dict(
            id=t["id"], file="art/tech001/tiles/" + base, w=t["w"], h=t["h"],
            ax=t["anchor"][0], ay=t["anchor"][1], layer=LAYER_CODE[t["layer"]],
            cat=t["category"], flags=flags, group=loop.get("group", ""), index=loop.get("index", -1),
            tags=t.get("tags") or [],
        ))
    loops = []
    for lp in a["loops"]:
        base = os.path.basename(lp["file"])
        dst = os.path.join(ASSETS, "loops", base)
        copy(os.path.join(tiles_dir, lp["file"]), dst)
        loops.append(dict(id=lp["id"], file="art/tech001/loops/" + base, w=lp["w"], h=lp["h"],
                          ax=lp["anchor"][0], ay=lp["anchor"][1], group=lp["loop"]["group"],
                          index=lp["loop"]["index"], fps=lp["loop"]["fps"]))
    groups = {}
    for lp in loops:
        groups.setdefault(lp["group"], []).append(lp)
    for g in groups:
        groups[g].sort(key=lambda x: x["index"])
        if len(groups[g]) != 8:
            raise SystemExit("루프 %s 프레임 %d != 8" % (g, len(groups[g])))

    # 재질 팔레트: terrain_basis 태그 → 기본 변형, 전이 타일은 마스크 0..15
    mats = {}
    for r in rows:
        if r["cat"] == "terrain_basis":
            for tag in r["tags"]:
                if tag in MAT_CODE:
                    mats.setdefault(tag, []).append(r["id"])
    for k in mats:
        mats[k].sort()
    pairs = {}
    for r in rows:
        if r["cat"] == "terrain_transition":
            tags = [x for x in r["tags"] if x in MAT_CODE]
            mask = [x for x in r["tags"] if x.startswith("mask")]
            if len(tags) != 2 or not mask:
                raise SystemExit("전이 타일 태그 이상: %s %s" % (r["id"], r["tags"]))
            pairs.setdefault(tuple(tags), {})[int(mask[0][4:])] = r["id"]
    for p, m in pairs.items():
        if sorted(m.keys()) != list(range(16)):
            raise SystemExit("전이 %s 마스크 누락: %s" % (p, sorted(m.keys())))
    shore = {}
    for r in rows:
        if r["cat"] == "water_shore":
            mask = [x for x in r["tags"] if x.startswith("mask")][0]
            shore[int(mask[4:])] = r["id"]
    water_frames = sorted(r["id"] for r in rows if r["cat"] == "water")
    if len(shore) != 16 or len(water_frames) != 8:
        raise SystemExit("물 타일 수 이상 shore=%d water=%d" % (len(shore), len(water_frames)))

    manifest["tiles"] = dict(count=len(rows), loops=len(loops), loop_groups={g: len(v) for g, v in groups.items()},
                            materials={k: len(v) for k, v in mats.items()},
                            transitions=["|".join(p) for p in pairs], shore=len(shore))
    return dict(rows=rows, loops=groups, mats=mats, pairs=pairs, shore=shore, water=water_frames)


# ------------------------------------------------------------------ Kotlin 표 생성
def kt_array(name, values, typ="int", per_line=16):
    if typ == "str":
        body = ", ".join(json.dumps(v, ensure_ascii=False) for v in values)
    elif typ == "float":
        body = ", ".join("%.4ff" % v for v in values)
    else:
        body = ", ".join(str(v) for v in values)
    return "    val %s = arrayOf(%s)" % (name, body) if typ == "str" else \
        "    val %s = %s(%s)" % (name, "floatArrayOf" if typ == "float" else "intArrayOf", body)


def gen_kotlin(chars, mons, tiles):
    L = []
    add = L.append
    add("package m.eldarn.client.iso")
    add("")
    add("/**")
    add(" * ART-TECH-001 ①②③ 납품 자산의 런타임 표(생성 코드).")
    add(" *")
    add(" * `android-client/tools/build_tech001_assets.py` 가 만든다. 손으로 고치지 않는다.")
    add(" * 이 파일은 안드로이드 의존이 없어 JVM 단위 시험과 골든 씬 렌더러가 같은 표를 쓴다.")
    add(" */")
    add("object Tech001Tables {")
    add("    const val SCHEMA = 1")
    add("")
    add("    // ---------------------------------------------------------- 캐릭터 ①")
    add("    const val CHAR_CANVAS_W = %d" % chars["canvas"][0])
    add("    const val CHAR_CANVAS_H = %d" % chars["canvas"][1])
    add("    const val CHAR_PIVOT_X = %df" % chars["pivot"][0])
    add("    const val CHAR_PIVOT_Y = %df" % chars["pivot"][1])
    add("    const val CHAR_FRAMES_PER_CLASS = %d" % chars["fpc"])
    add("    const val CHAR_PAGE_SIZE = %d" % chars["page_size"])
    add("    const val CHAR_COLS = %d" % (chars["page_size"] // chars["canvas"][0]))
    add("    val CHAR_CLASSES = arrayOf(%s)" % ", ".join('"%s"' % c for c in chars["classes"]))
    add("    val CHAR_PAGES = arrayOf(")
    for pages in chars["pages"]:
        add("        arrayOf(%s)," % ", ".join('"%s"' % p for p in pages))
    add("    )")
    add("    val CHAR_SHADOWS = arrayOf(%s)" % ", ".join('"%s"' % s for s in chars["shadows"]))
    add("    const val CHAR_SHADOW_W = %d" % chars["shadow_wh"][0])
    add("    const val CHAR_SHADOW_H = %d" % chars["shadow_wh"][1])
    add("    const val CHAR_SHADOW_PIVOT_X = %df" % (chars["shadow_wh"][0] / 2.0))
    add("    const val CHAR_SHADOW_PIVOT_Y = %df" % 6.0)
    add("    /** 직업별 가시 신체 높이(캔버스 px) 중앙값 — 표시 높이 12.5%(135px)의 기준. */")
    add(kt_array("CHAR_BODY_H", chars["body_mid"], "float"))
    add("")
    add("    // ---------------------------------------------------------- 모션(캐릭터)")
    add("    val MOTION_KEYS = arrayOf(%s)" % ", ".join('"%s"' % m for m in chars["motions"]))
    add(kt_array("MOTION_FRAMES", [f[0] for f in chars["frames"]]))
    add(kt_array("MOTION_FPS", [float(f[1]) for f in chars["frames"]], "float"))
    add("    val MOTION_LOOP = booleanArrayOf(%s)" % ", ".join("true" if f[2] else "false" for f in chars["frames"]))
    add("")
    add("    /** 방향 인덱스 순서(8방향). */")
    add("    val DIR_KEYS = arrayOf(%s)" % ", ".join('"%s"' % d for d in DIRS))
    add("")
    add("    /** draw-order.json: 직업 × 모션 × 방향, 뒤→앞 레이어(cape0 body1 shield2 weapon3). */")
    add("    const val DRAW_ORDER_STRIDE = %d" % (len(chars["motions"]) * 8))
    add("    /** 포즈 원본 표는 idle/attack/cast 3개이고, 나머지 모션은 이 포즈를 물려받는다. */")
    add("    val DRAW_ORDER_POSE = arrayOf(%s)" % ", ".join('"%s"' % p for p in
        [{"idle": "idle", "walk": "idle", "run": "idle", "block": "idle", "dodge": "idle",
          "interact": "idle", "attack": "attack", "hit": "attack", "death": "attack",
          "cast": "cast"}[m] for m in chars["motions"]]))
    add("    val DRAW_ORDER = arrayOf(")
    row = chars["order"]
    for c in range(len(chars["classes"])):
        seg = row[c * len(chars["motions"]) * 8:(c + 1) * len(chars["motions"]) * 8]
        add("        %s," % ", ".join('"%s"' % s for s in seg))
    add("    )")
    add("")
    add("    // ---------------------------------------------------------- 몬스터 ②")
    add("    val MON_KEYS = arrayOf(%s)" % ", ".join('"%s"' % m for m in MONSTERS))
    add("    val MON_KO = arrayOf(%s)" % ", ".join('"%s"' % mons[m]["ko"] for m in MONSTERS))
    add(kt_array("MON_CANVAS_W", [mons[m]["canvas"][0] for m in MONSTERS]))
    add(kt_array("MON_CANVAS_H", [mons[m]["canvas"][1] for m in MONSTERS]))
    add(kt_array("MON_PIVOT_X", [float(mons[m]["pivot"][0]) for m in MONSTERS], "float"))
    add(kt_array("MON_PIVOT_Y", [float(mons[m]["pivot"][1]) for m in MONSTERS], "float"))
    add("    /** 가시 신체 높이(캔버스 px) — 표시 배율표(4.5~18%)의 기준. */")
    add(kt_array("MON_BODY_H", [float(mons[m]["body"]) for m in MONSTERS], "float"))
    add(kt_array("MON_SHADOW_OFFSET", [float(mons[m]["shadow_offset"]) for m in MONSTERS], "float"))
    add("    val MON_POSES = arrayOf(%s)" % ", ".join('"%s"' % p for p in POSES))
    add(kt_array("MON_POSE_FRAMES", [mons[MONSTERS[0]]["poses"][i][1] for i in range(len(POSES))]))
    add(kt_array("MON_POSE_FPS", [float(mons[MONSTERS[0]]["poses"][i][2]) for i in range(len(POSES))], "float"))
    add("")
    add("    // ---------------------------------------------------------- 타일 ③")
    add("    const val TILE_COUNT = %d" % len(tiles["rows"]))
    add("    val TILE_IDS = arrayOf(")
    ids = [r["id"] for r in tiles["rows"]]
    for i in range(0, len(ids), 4):
        add("        %s," % ", ".join('"%s"' % x for x in ids[i:i + 4]))
    add("    )")
    add("    val TILE_FILES = arrayOf(")
    files = [r["file"] for r in tiles["rows"]]
    for i in range(0, len(files), 3):
        add("        %s," % ", ".join('"%s"' % x for x in files[i:i + 3]))
    add("    )")
    add(kt_array("TILE_W", [r["w"] for r in tiles["rows"]]))
    add(kt_array("TILE_H", [r["h"] for r in tiles["rows"]]))
    add(kt_array("TILE_AX", [r["ax"] for r in tiles["rows"]]))
    add(kt_array("TILE_AY", [r["ay"] for r in tiles["rows"]]))
    add(kt_array("TILE_LAYER", [r["layer"] for r in tiles["rows"]]))
    add(kt_array("TILE_FLAGS", [r["flags"] for r in tiles["rows"]]))
    add("")
    add("    /** 재질 → 기본 변형 타일 인덱스. */")
    for mat in MATERIALS:
        if mat in tiles["mats"]:
            add(kt_array("MAT_" + mat.upper(), [ids.index(x) for x in tiles["mats"][mat]]))
        else:
            add("    val MAT_%s = intArrayOf()" % mat.upper())
    add("")
    add("    /** 물 타일 8프레임(레거시 정적 물) + 물가 호안 16종(육지 이웃 마스크). */")
    add(kt_array("WATER_FRAMES", [ids.index(x) for x in tiles["water"]]))
    add(kt_array("WATER_SHORE", [ids.index(tiles["shore"][i]) for i in range(16)]))
    add("")
    add("    /** 전이쌍: 재질 코드 두 개 → 마스크 16종 타일 인덱스. */")
    pair_list = list(tiles["pairs"].items())
    add("    val TRANS_A = intArrayOf(%s)" % ", ".join(str(MAT_CODE[p[0]]) for p, _ in pair_list))
    add("    val TRANS_B = intArrayOf(%s)" % ", ".join(str(MAT_CODE[p[1]]) for p, _ in pair_list))
    add("    val TRANS_TILES = arrayOf(")
    for p, m in pair_list:
        add("        intArrayOf(%s)," % ", ".join(str(ids.index(m[i])) for i in range(16)))
    add("    )")
    add("")
    add("    /** 루프 그룹(물·벽걸이 횃불·횃불 글로우·지주 화로·화로 글로우) 8프레임. */")
    add("    val LOOP_GROUPS = arrayOf(%s)" % ", ".join('"%s"' % g for g in tiles["loops"]))
    add("    val LOOP_FPS = floatArrayOf(%s)" % ", ".join("%.1ff" % (tiles["loops"][g][0]["fps"]) for g in tiles["loops"]))
    add("    val LOOP_FILES = arrayOf(")
    for g in tiles["loops"]:
        add("        arrayOf(%s)," % ", ".join('"%s"' % lp["file"] for lp in tiles["loops"][g]))
    add("    )")
    flat = [lp for g0 in tiles["loops"] for lp in tiles["loops"][g0]]
    add("    val LOOP_AX = intArrayOf(%s)" % ", ".join(str(lp["ax"]) for lp in flat))
    add("    val LOOP_AY = intArrayOf(%s)" % ", ".join(str(lp["ay"]) for lp in flat))
    add("")
    add("    // ---------------------------------------------------------- 조회")
    add("    private val TILE_INDEX: HashMap<String, Int> = HashMap<String, Int>(TILE_COUNT * 2).apply {")
    add("        for (i in TILE_IDS.indices) put(TILE_IDS[i], i)")
    add("    }")
    add("")
    add("    fun tileIndex(id: String): Int = TILE_INDEX[id] ?: -1")
    add("")
    add("    /** 캐릭터 프레임 → (페이지, x, y). 모션 순서·방향·프레임이 표 순서대로 쌓여 있다. */")
    add("    fun charFrame(classIndex: Int, motionIndex: Int, dirIndex: Int, frame: Int): IntArray {")
    add("        val offset = motionOffset(motionIndex)")
    add("        // 모션 블록은 프레임 × 8방향으로 쌓인다(직업당 512프레임).")
    add("        val idx = offset + dirIndex * MOTION_FRAMES[motionIndex] + frame")
    add("        val perPage = CHAR_COLS * CHAR_COLS")
    add("        val page = (idx / perPage).coerceIn(0, CHAR_PAGES[0].size - 1)")
    add("        val within = idx % perPage")
    add("        return intArrayOf(page, (within % CHAR_COLS) * CHAR_CANVAS_W, (within / CHAR_COLS) * CHAR_CANVAS_H)")
    add("    }")
    add("")
    add("    /** 모션 블록의 시작 프레임 인덱스(모션 앞선 블록 = 프레임 × 8방향 합). */")
    add("    fun motionOffset(motionIndex: Int): Int {")
    add("        var offset = 0")
    add("        for (i in 0 until motionIndex) offset += MOTION_FRAMES[i] * 8")
    add("        return offset")
    add("    }")
    add("")
    add("    /** 접지 그림자 프레임 좌표(캐릭터와 같은 순서). */")
    add("    fun charShadow(motionIndex: Int, dirIndex: Int, frame: Int): IntArray {")
    add("        val offset = motionOffset(motionIndex)")
    add("        val idx = offset + dirIndex * MOTION_FRAMES[motionIndex] + frame")
    add("        val perPage = CHAR_COLS * CHAR_COLS")
    add("        val within = idx % perPage")
    add("        return intArrayOf((within % CHAR_COLS) * CHAR_SHADOW_W, (within / CHAR_COLS) * CHAR_SHADOW_H)")
    add("    }")
    add("")
    add("    private fun pad2(v: Int): String = if (v < 10) \"0\" + v else v.toString()")
    add("")
    add("    fun monsterFrame(monster: Int, dirIndex: Int, poseIndex: Int, frame: Int): String =")
    add("        \"art/tech001/monsters/\" + MON_KEYS[monster] + \"/\" + DIR_KEYS[dirIndex] + \"/\" + MON_POSES[poseIndex] + \"_\" + pad2(frame) + \".png\"")
    add("")
    add("    fun monsterShadow(monster: Int, dirIndex: Int, poseIndex: Int, frame: Int): String =")
    add("        \"art/tech001/monsters/shadow/\" + MON_KEYS[monster] + \"/\" + DIR_KEYS[dirIndex] + \"/\" + MON_POSES[poseIndex] + \"_\" + pad2(frame) + \".png\"")
    add("}")
    return "\n".join(L) + "\n"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--chars", default=DEFAULT_CHARS)
    ap.add_argument("--monsters", default=DEFAULT_MONSTERS)
    ap.add_argument("--tiles", default=DEFAULT_TILES)
    ap.add_argument("--check", action="store_true")
    args = ap.parse_args()

    for d in (args.chars, args.monsters, args.tiles):
        if not os.path.isdir(d):
            raise SystemExit("소스 폴더가 없습니다: %s" % d)
    manifest = {"check": {}}
    if args.check:
        # 이미 편입된 자산만 검사한다(쓰기 없음).
        print("--check: 편입 자산 검사")
        ok = True
        for sub in ("chars", "monsters", "tiles", "loops"):
            p = os.path.join(ASSETS, sub)
            n = sum(len(f) for _r, _d, f in os.walk(p)) if os.path.isdir(p) else 0
            print("  %-9s %d files" % (sub, n))
            ok = ok and n > 0
        print("RESULT", "PASS" if ok else "FAIL")
        return 0 if ok else 1

    if os.path.isdir(ASSETS):
        shutil.rmtree(ASSETS)
    os.makedirs(ASSETS, exist_ok=True)
    chars = char_tables(args.chars, manifest)
    mons = monster_tables(args.monsters, manifest)
    tiles = tile_tables(args.tiles, manifest)

    total = sum(len(f) for _r, _d, f in os.walk(ASSETS))
    size = sum(os.path.getsize(os.path.join(r, f)) for r, _d, fs in os.walk(ASSETS) for f in fs)
    manifest["inventory"] = dict(files=total, bytes=size, mb=round(size / 1048576.0, 2))
    manifest.pop("check", None)
    with open(os.path.join(ASSETS, "manifest.json"), "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=1, sort_keys=True)

    os.makedirs(os.path.dirname(TABLES), exist_ok=True)
    with open(TABLES, "w", encoding="utf-8") as f:
        f.write(gen_kotlin(chars, mons, tiles))
    mpath = os.path.join(ASSETS, "manifest.json")
    manifest["inventory"]["files"] += 1
    manifest["inventory"]["bytes"] += os.path.getsize(mpath)
    with open(mpath, "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=1, sort_keys=True)

    print("편입 완료: %s" % ASSETS)
    print("  파일 %d개 · %.2f MB" % (manifest["inventory"]["files"], manifest["inventory"]["bytes"] / 1048576.0))
    print("  캐릭터 %s · 프레임/직업 %d · draw-order %d행" % (manifest["chars"]["classes"], chars["fpc"], len(chars["order"])))
    print("  몬스터 %d종 %d프레임(+그림자)" % (len(MONSTERS), manifest["monsters"]["frames"]))
    print("  타일 %d종 · 루프 %d · 전이 %s" % (len(tiles["rows"]), manifest["tiles"]["loops"], manifest["tiles"]["transitions"]))
    print("  표: %s" % TABLES)
    return 0


if __name__ == "__main__":
    sys.exit(main())
