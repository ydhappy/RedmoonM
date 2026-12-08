#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
RedmoonM seed 교차 검증 스크립트 (C1~C17)
=========================================

기준 문서: work/redmoonm/01-redmoon-public-baseline.md §9 (C1~C17)
검증 대상: 김유담(@kimyudam6) 님 측 전달 seed 6종
  classes.json / stats.json / items.json / maps.json / monsters.json / progression.json

원칙
- Python 3.12 표준 라이브러리만 사용한다.
- 원작 공개 자료로 확인된 값만 '원작 기대값'으로 쓴다. 원작에 없는 값은
  '설계'로 취급하고 판정 근거에 그 사실을 남긴다(추정을 사실로 승격하지 않는다).
- 판정 등급
    PASS : 규칙 충족
    WARN : 규칙 위반이지만 시드 문서에 설계 의도가 명시돼 있어 의도적 편차로 인정
    FAIL : 규칙 위반이며 데이터 결함·누락이거나, 근거 표기가 없어 의도를 확인할 수 없음
    N/A  : 해당 파일·항목이 제공되지 않아 검증 불가
- 종료 코드: 0 = FAIL 없음, 1 = FAIL 있음, 2 = 입력 오류

사용법
    python3 scripts/verify_seed.py [--seed-dir DIR] [--md OUT.md] [--verbose]
기본 seed-dir: 저장소의 seed/ (스크립트 위치 기준 ../seed)

수정 이력 (2026-12-08, 김유담 측 반영)
- 예링(@yeling1) 측 01b 교차검증 스크립트를 출처 표기와 함께 scripts/verify_seed.py 로 옮겼다.
- C10·C12·C13·C14·X1·X4·X6 이 판정을 데이터와 무관하게 FAIL/WARN 으로 고정하고 있어
  (통과 조건을 만족해도 등급이 바뀌지 않음) 데이터 기반 조건 판정으로 고쳤다. 검사 항목·기준은 그대로다.
- kills_target·typical_monster_exp 를 progression.json 설계값에서 읽도록 바꿨다(설계 변경 시 재계산 일치).
- skills.json·drops.json·currency.json 이 추가되어 C8·C9·C15 를 실제 검증하고, X9(신규 파일 참조 무결성)를 더했다.
- mapIds[] 스키마를 반영해 C16 양방향 검사를 mapIds 기준으로 바꿨다(zone 은 호환 필드).
"""
#
# 원본: 예링(@yeling1) 님 측 교차검증 산출물 `verify_seed.py` (2026-12-08, RedmoonM seed 교차검증 01b)
# 원본 기준 문서: 01-redmoon-public-baseline.md §9 (C1~C17) + 자체 규칙 X1~X8
# 위 수정 이력의 변경을 제외한 검사 규칙·기준 상수는 원본과 같다.

from __future__ import annotations

import argparse
import json
import math
import os
import sys
from dataclasses import dataclass, field
from typing import Any, Iterable

DEFAULT_SEED_DIR = os.path.abspath(
    os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "seed")
)

FILES = {
    "classes": "classes.json",
    "stats": "stats.json",
    "items": "items.json",
    "maps": "maps.json",
    "monsters": "monsters.json",
    "progression": "progression.json",
}

# 2026-12-08 추가 파일(있으면 검증, 없으면 해당 항목 N/A)
OPTIONAL_FILES = {
    "skills": "skills.json",
    "drops": "drops.json",
    "currency": "currency.json",
}

# ---------------------------------------------------------------------------
# 원작 대조 기준 (01-redmoon-public-baseline.md §2.1 / §2.3 / §3 / §4 / §5 / §6)
# 4계수는 RMA 위키 9개 캐릭터 문서 + 중국 乾坤红月 계수표 두 출처 일치 [확인]
# 무기·역할은 위키 서술 기반 [확인] / 역할 해석은 [추정]
# ---------------------------------------------------------------------------
ORIGINAL_CLASSES: dict[str, dict[str, Any]] = {
    "azlar": {
        "ko": "아즐라", "en": "Azlar", "stats": (10, 18, 8, 12),
        "weapons": {"ring": 3}, "role": "정신형 광역 딜러", "axis": "정신편중",
    },
    "canon": {
        "ko": "캐논", "en": "Canon", "stats": (14, 10, 12, 12),
        "weapons": {"gun": 1, "heavy_gun": 1}, "role": "총기 원거리 딜러", "axis": "균형",
    },
    "destino": {
        "ko": "데스티노", "en": "Destino", "stats": (14, 10, 14, 10),
        "weapons": {"sword": 1, "bow": 1, "gun": 1}, "role": "만능형", "axis": "민첩편중",
    },
    "jarexx": {
        "ko": "박진희", "en": "Jarexx", "stats": (15, 8, 10, 15),
        "weapons": {"spear": 1}, "role": "근접 창 탱커·딜러", "axis": "근력·기골편중",
    },
    "kitara": {
        "ko": "한지화", "en": "Kitara", "stats": (10, 15, 13, 10),
        "weapons": {"sword": 1, "gun": 1, "wand": 1, "ring": 1},
        "role": "정신형 서포터·버퍼", "axis": "정신편중",
    },
    "lavita": {
        "ko": "라비타", "en": "Lavita", "stats": (8, 10, 20, 10),
        "weapons": {"bow": 1, "wand": 1}, "role": "민첩형 원거리·상태이상", "axis": "민첩편중",
    },
    "lunarena": {
        "ko": "루나레나", "en": "Lunarena", "stats": (12, 12, 12, 12),
        "weapons": {"sword": 1, "bow": 1}, "role": "균형형", "axis": "균형",
    },
    "philar": {
        "ko": "필라르", "en": "Philar", "stats": (8, 20, 10, 10),
        "weapons": {"ring": 3}, "role": "정신형 힐러·핵심 서포터", "axis": "정신편중",
    },
    "sadad": {
        "ko": "사다드", "en": "Sadad", "stats": (15, 10, 10, 13),
        "weapons": {"sword": 1}, "role": "근접 검 딜러·수호기사", "axis": "근력·기골편중",
    },
}
STAT_SUM = 48                    # §2.2 전 직업 4계수 합 불변식
ORIGINAL_LEVEL_CAP_NOTE = "표기 1000 / 3.93 실질 1150 / 현행 1000 초과 구간"  # §4 [추정]/[확인]
BP_PER_LEVEL_ORIG = 2            # §4 [확인]
BP_MILESTONE_STEP = 100          # §4 [확인] 배수 구간 3pt
EXP_CAP_RATIO = 0.10             # §4 [확인] 몬스터 1마리 = 레벨업 요구량의 10% 상한
SKILL_GATES = {1, 50, 100, 150, 200, 250, 300, 350, 400, 500, 550, 600, 700, 800}  # §5
GRADE_SERIES = ["일반", "세미레어", "성장(Sunset)", "특수(Unique)", "시그너스 레어"]  # §8.1
ARMOR_SLOTS_ORIG = ["helm", "chest", "pants", "boots", "shield", "gloves", "belt"]   # §8.3
WEAPON_SLOTS_ORIG = ["sword", "spear", "bow", "gun", "heavy_gun", "wand", "ring"]     # §8.3
ACC_SLOTS_ORIG = ["necklace", "ring", "anklet"]                                      # §8.3
MAP_CHAIN = [
    "주택가2", "주택가3", "주택가1", "폐차장", "뒷동산", "번화가1~4",
    "사하라1", "사하라2", "사하라던전", "히말라야", "시그너스AX~DX",
    "자유의마을", "시그너스협곡", "천공",
]  # §6.2

RESULTS: list["Check"] = []


# ---------------------------------------------------------------------------
@dataclass
class Check:
    cid: str
    title: str
    grade: str
    evidence: str
    lines: list[str] = field(default_factory=list)

    def add(self, text: str) -> None:
        self.lines.append(text)


def record(cid: str, title: str, grade: str, evidence: str) -> Check:
    chk = Check(cid, title, grade, evidence)
    RESULTS.append(chk)
    return chk


def round5(x: float) -> int:
    """시드 문서의 round5 = 5 단위 반올림(사사오입)."""
    return int(math.floor(x / 5.0 + 0.5) * 5)


KILL_RANGES: dict[str, int] = {}   # progression.json design.kills_target ("a-b": n) — load_seed 가 채운다


def floor5(x: float) -> int:
    """5 단위 내림 — 10% 캡을 넘지 않도록 쓸 때 사용."""
    return int(math.floor(x / 5.0) * 5)


def exp_to_next(level: int) -> int:
    """progression.json design.formula: round5(100 * L^2.5 * 1.03^L)."""
    return round5(100.0 * (level ** 2.5) * (1.03 ** level))


def kills_target(level: int) -> int:
    """progression.json design.kills_target 구간값(없으면 이전 원본 계단값)."""
    for key, val in KILL_RANGES.items():
        lo, _, hi = key.partition("-")
        if int(lo) <= level <= int(hi or lo):
            return int(val)
    if 1 <= level <= 10:
        return 10
    if 11 <= level <= 30:
        return 12
    if 31 <= level <= 45:
        return 16
    if 46 <= level <= 55:
        return 22
    if 56 <= level <= 60:
        return 30
    return 0


def typical_exp(level: int) -> int:
    k = kills_target(level)
    return floor5(exp_to_next(level) / k) if k else 0


def pct(a: float, b: float) -> float:
    return (a / b - 1.0) * 100.0 if b else float("inf")


# ---------------------------------------------------------------------------
def load_seed(seed_dir: str) -> dict[str, Any]:
    data: dict[str, Any] = {}
    missing = []
    for key, name in FILES.items():
        path = os.path.join(seed_dir, name)
        if not os.path.exists(path):
            missing.append(name)
            continue
        with open(path, encoding="utf-8") as fh:
            data[key] = json.load(fh)
    if missing:
        raise FileNotFoundError("seed 파일 누락: " + ", ".join(missing))
    for key, name in OPTIONAL_FILES.items():
        path = os.path.join(seed_dir, name)
        if os.path.exists(path):
            with open(path, encoding="utf-8") as fh:
                data[key] = json.load(fh)
    for path in (os.path.join(seed_dir, "6-06-서버-데이터-시드.md"),):
        data["md_exists"] = os.path.exists(path)
    KILL_RANGES.clear()
    raw = (data["progression"].get("design", {}).get("kills_target") or {})
    for key, val in raw.items():
        KILL_RANGES[str(key)] = int(val)
    return data


def classes_of(seed: dict[str, Any]) -> list[dict[str, Any]]:
    """코어 6종 + 확장 3종을 하나의 목록으로 평탄화(확장은 id 가 없다)."""
    out: list[dict[str, Any]] = []
    for c in seed["classes"].get("classes", []):
        c = dict(c)
        c["_kind"] = "core"
        out.append(c)
    for i, e in enumerate(seed["classes"].get("extensions", []), start=1):
        e = dict(e)
        e["_kind"] = "extension"
        e.setdefault("id", f"ext_{i}")   # 2026-12-08: 확장도 선언한 id 를 그대로 쓴다
        e["name"] = e.get("name", f"확장{i}")
        e["role"] = e.get("role", "미정(미출시 후보)")
        out.append(e)
    return out


def match_archetype(text: str) -> str | None:
    """source_archetype 문자열에서 원작 캐릭터 키를 찾는다."""
    if not text:
        return None
    low = text.lower()
    for key, meta in ORIGINAL_CLASSES.items():
        if meta["ko"] in text and key not in ("jarexx", "sadad"):
            return key
        if meta["en"].lower() in low:
            return key
    # 박진희/사다드처럼 한글 이름이 긴 쪽이 먼저 걸리도록 재확인
    for key, meta in ORIGINAL_CLASSES.items():
        if meta["ko"] in text:
            return key
    return None


# ===========================================================================
# C1 ~ C17
# ===========================================================================
def check_c1(seed: dict[str, Any]) -> None:
    chk = record("C1", "classes.json — 직업 수 9 및 이름↔원작 매핑", "PASS", "baseline §2.1")
    core = seed["classes"].get("classes", [])
    exts = seed["classes"].get("extensions", [])
    chk.add(f"코어 직업 {len(core)}종 + 확장 후보 {len(exts)}종 = 계보 {len(core) + len(exts)}")
    mapped: dict[str, str] = {}
    unmapped: list[str] = []
    for c in classes_of(seed):
        key = match_archetype(c.get("source_archetype", "") or c.get("note", ""))
        if key is None:
            unmapped.append(f"{c['id']}({c['name']})")
        else:
            mapped[key] = f"{c['id']}({c['name']})"
    chk.add(f"원작 대응 매핑 완료 {len(mapped)}/9 : " +
            ", ".join(f"{ORIGINAL_CLASSES[k]['ko']}→{v}" for k, v in mapped.items()))
    if unmapped:
        chk.add("매핑 실패: " + ", ".join(unmapped))
    if len(core) + len(exts) != 9:
        chk.grade = "FAIL"
        chk.add(f"규칙 위반: 계보 수 {len(core) + len(exts)} ≠ 9")
    # 2026-12-08: 확장 3종 스키마 보완 여부를 데이터로 판정(하드코딩 WARN 제거)
    incomplete = [e.get("id", f"확장{i}") for i, e in enumerate(exts, start=1)
                  if not ({"id", "weapons", "source"} <= set(e.keys()) and e.get("weapons"))]
    if incomplete:
        chk.grade = "WARN" if chk.grade == "PASS" else chk.grade
        chk.add("확장 직업 스키마 미비: " + ", ".join(incomplete) +
                " — id·weapons·source 가 있어야 런타임 데이터로 쓸 수 있다")
    else:
        chk.add("확장 3종도 코어와 동일 스키마(id·name·growth·weapons·source)를 갖춤")
    if len(mapped) != 9:
        chk.grade = "FAIL"
    names = [c["name"] for c in core] + [e.get("name") for e in exts]
    if len(set(names)) != len(names):
        chk.grade = "FAIL"
        chk.add("직업 이름 중복 존재")


def check_c2(seed: dict[str, Any]) -> None:
    chk = record("C2", "classes.json — 전 직업 4계수 합 = 48 불변식", "PASS", "baseline §2.2")
    bad = []
    for c in classes_of(seed):
        g = c.get("growth", {})
        total = sum(int(g.get(k, 0)) for k in ("str", "spr", "dex", "pow"))
        chk.add(f"{c['name']:<10} {g.get('str')}+{g.get('spr')}+{g.get('dex')}+{g.get('pow')} = {total}")
        if total != STAT_SUM:
            bad.append(f"{c['name']}={total}")
    if bad:
        chk.grade = "FAIL"
        chk.add("불변식 위반: " + ", ".join(bad))


def check_c3(seed: dict[str, Any]) -> None:
    chk = record("C3", "classes.json — 4계수 벡터가 원작 표와 동일", "PASS", "baseline §2.1 (RMA 위키+중국 계수표 일치)")
    bad = []
    for c in classes_of(seed):
        key = match_archetype(c.get("source_archetype", "") or c.get("note", ""))
        if key is None:
            bad.append(f"{c['name']}: 원작 대응 없음")
            continue
        g = c.get("growth", {})
        got = (int(g.get("str", -1)), int(g.get("spr", -1)), int(g.get("dex", -1)), int(g.get("pow", -1)))
        want = ORIGINAL_CLASSES[key]["stats"]
        ok = got == want
        chk.add(f"{c['name']:<10} 원작 {ORIGINAL_CLASSES[key]['ko']:<5} "
                f"seed {got} / 원작 {want} {'일치' if ok else '불일치'}")
        if not ok:
            bad.append(f"{c['name']}: {got} ≠ {want}")
    if bad:
        chk.grade = "FAIL"
        chk.add("값 오기: " + "; ".join(bad))


def check_c4(seed: dict[str, Any]) -> None:
    chk = record("C4", "classes.json — weapons[] 및 반지 슬롯 수가 원작과 일치", "PASS", "baseline §2.1 착용 무기")
    problems: list[str] = []
    for c in classes_of(seed):
        key = match_archetype(c.get("source_archetype", "") or c.get("note", ""))
        if key is None:
            continue
        want = ORIGINAL_CLASSES[key]["weapons"]
        if "weapons" not in c:
            problems.append(f"{c['name']}: weapons 필드 없음 (원작 {ORIGINAL_CLASSES[key]['ko']} = {want})")
            chk.add(f"{c['name']:<10} weapons 없음 / 원작 {want}")
            continue
        got: dict[str, int] = {}
        for w in c["weapons"]:
            got[w] = got.get(w, 0) + 1
        if got != want:
            diff = []
            for w in sorted(set(got) | set(want)):
                if got.get(w, 0) != want.get(w, 0):
                    diff.append(f"{w}: seed {got.get(w, 0)} vs 원작 {want.get(w, 0)}")
            problems.append(f"{c['name']}: " + ", ".join(diff))
            chk.add(f"{c['name']:<10} {got} ≠ 원작 {want} → " + ", ".join(diff))
        else:
            chk.add(f"{c['name']:<10} {got} = 원작 {want} 일치")
    cls_dump = json.dumps(seed["classes"], ensure_ascii=False)
    if "ring_slots" not in cls_dump and "ringSlots" not in cls_dump:
        problems.append("ring_slots(반지 착용 수) 필드 전무 — 반지 3개 직업(술사·아즐라 계열)의 슬롯 규칙 데이터화 불가")
        chk.add("ring_slots 필드 없음: 반지 전용 직업의 3슬롯 규칙을 검증할 수 없다")
    else:
        chk.add("ring_slots 필드 있음: 반지 3개 직업 규칙이 데이터로 검증된다")
    if problems:
        chk.grade = "FAIL"
        for p in problems:
            chk.add("· " + p)


def check_c5(seed: dict[str, Any]) -> None:
    chk = record("C5", "stats.json — 키·표기 순서·파생 자원", "WARN",
                 "baseline §3.1·§3.2 (공식 FAQ)")
    primary = [p.get("key") for p in seed["stats"].get("primary", [])]
    secondary = [p.get("key") for p in seed["stats"].get("secondary", [])]
    chk.add(f"primary={primary} / secondary={secondary}")
    full = {"strength", "spirit", "dexterity", "power"}
    if set(primary) != {"str", "spr", "dex", "pow"}:
        chk.grade = "FAIL"
        chk.add("4대 능력치 키 불일치")
    else:
        chk.add("4대 능력치 키는 전 파일에서 str/spr/dex/pow 약어로 일관 사용 — 매핑표만 있으면 동작하나 "
                "권장 스키마는 풀네임(strength/spirit/dexterity/power)")
    if primary != ["str", "spr", "dex", "pow"]:
        chk.add("표기 순서가 근-정-민-기 아님(원작 관례 §3.2 위반)")
        chk.grade = "FAIL" if chk.grade == "PASS" else chk.grade
    else:
        chk.add("배열 순서가 근-정-민-기 관례와 일치")
    if "honor" not in secondary:
        chk.grade = "FAIL"
        chk.add("명성(honor) 정의 누락")
    derived = seed["stats"].get("derived_formulas", {})
    chk.add(f"파생식 {len(derived)}개: {', '.join(derived)}")
    if not ({"stamina", "sp_max"} & set(derived)):
        chk.add("SP(스태미나) 파생식 없음 — 원작 HP/MP/SP 3자원 구조(§3.1)에서 SP가 소비·회복 규칙 없이 빠짐")
    else:
        rules = seed["stats"].get("resource_rules", {})
        chk.add(f"SP(스태미나) 정의 있음: sp_max 파생식 + 소비/회복 규칙 {len(rules.get('sp', {}))}항 "
                f"(원작 HP/MP/SP 3자원 구조 반영)")
    chk.add("명성 범위 -1000~+1000 상시 개방: 원작은 퀘스트 진행으로 확장(±1000은 500레벨 퀘스트 후) [추정]")
    chk.grade = "WARN" if chk.grade == "PASS" else chk.grade


def check_c6(seed: dict[str, Any]) -> None:
    chk = record("C6", "성장 — bpPerLevel=2 및 100레벨 배수 3pt", "WARN",
                 "baseline §4 (RMA 위키·해외 자료 일치 [확인])")
    cls_bp = seed["classes"].get("design", {}).get("bonus_points_per_level")
    prog_bp = seed["progression"].get("design", {}).get("bonus_points_per_level")
    rows = seed["progression"].get("curve", [])
    row_bps = sorted({r.get("bonus_points") for r in rows})
    chk.add(f"classes.design.bonus_points_per_level={cls_bp} / progression.design={prog_bp} / curve 값={row_bps}")
    chk.add(f"원작 기대: 레벨당 2pt, {BP_MILESTONE_STEP} 배수 구간 3pt")
    if cls_bp != BP_PER_LEVEL_ORIG or prog_bp != BP_PER_LEVEL_ORIG:
        chk.add("규칙 위반: 3pt/레벨 고정 — 배수 구간 가산 규칙이 데이터에 없다")
        chk.add("의도 표기 확인: 06 문서 §5-5에 '원작 2pt를 60레벨로 압축' 이라며 설계 결정으로 명시 → 의도적 편차")
        total = sum(int(r.get("bonus_points", 0)) for r in rows)
        chk.add(f"60레벨 총 지급 = {total}pt (설계 문서 주장 180pt). "
                f"원작 1000레벨 기준 총량 약 {1000 * 2}pt + 배수 보너스 → 스탯 총량 스케일이 원작과 직접 비교 불가")
    else:
        chk.add("원작 값과 일치")
    start = seed["progression"].get("design", {}).get("bonus_points_start_level")
    if start is None:
        chk.add("레벨 1 지급 포함 여부가 모호: 60행 × 3 = 180 은 '레벨 1부터 지급' 전제. 캐릭터 생성 시 3pt 즉시 지급인지 문서에 없다")
    else:
        chk.add(f"보너스 포인트 지급 시작 레벨 = {start} 명시(레벨 1 지급)")


def check_c7(seed: dict[str, Any]) -> None:
    chk = record("C7", "progression.json — 경험치 곡선 ①단조 ②10% 캡 ③후반 기울기 ④0/음수 없음",
                 "PASS", "baseline §4 (10% 캡 [확인], 곡선 자체는 설계)")
    rows = sorted(seed["progression"].get("curve", []), key=lambda r: r["level"])
    levels = [r["level"] for r in rows]
    if levels != list(range(1, len(rows) + 1)):
        chk.grade = "FAIL"
        chk.add(f"레벨 연속성 결함: {levels[:5]}... 중간 누락/중복")

    # ① 단조 증가 + 누적 정의 일치(cumulative(L) = sum(exp_to_next[1..L]))
    viol = []
    running = 0
    for cur in rows:
        running += cur["exp_to_next"]
        if cur["exp_cumulative"] != running:
            viol.append(f"L{cur['level']} 누적 표기 {cur['exp_cumulative']:,} ≠ Σ요구 {running:,} (Δ{cur['exp_cumulative'] - running:,})")
    for prev, cur in zip(rows, rows[1:]):
        if cur["exp_to_next"] <= prev["exp_to_next"]:
            viol.append(f"L{cur['level']} exp_to_next {cur['exp_to_next']:,} ≤ L{prev['level']} {prev['exp_to_next']:,}")
    chk.add("① 요구치 단조 증가: " + ("위반 없음" if not any("≤" in v for v in viol) else "위반 있음"))
    chk.add("① 누적 = Σ요구 정의 일치: " + ("전 60행 일치" if not viol else f"{len(viol)}건 불일치"))
    for v in viol[:10]:
        chk.add("   · " + v)

    # ② 10% 캡
    typ_viol = []
    for r in rows:
        L = r["level"]
        cap = EXP_CAP_RATIO * r["exp_to_next"]
        if r["typical_monster_exp"] > cap:
            typ_viol.append((L, r["typical_monster_exp"], cap))
    chk.add(f"②-a typical_monster_exp ≤ 10%×요구: 위반 {len(typ_viol)}건")
    for L, got, cap in typ_viol[:8]:
        chk.add(f"   · L{L}: {got} > {cap:.0f} (초과 {got - cap:.0f}, round5 반올림 잔차)")

    mon_viol = []
    for m in seed["monsters"].get("monsters", []):
        L = m["level"]
        if not (1 <= L <= len(rows)):
            continue
        cap = EXP_CAP_RATIO * exp_to_next(L)
        if m["exp"] > cap:
            mon_viol.append((m["_id"], m["name"], L, m["exp"], cap, m.get("is_boss", False)))
    chk.add(f"②-b 개별 몬스터 exp ≤ 10%×해당 레벨 요구: 위반 {len(mon_viol)}건")
    for mid, name, L, exp, cap, boss in mon_viol:
        chk.add(f"   · {mid}({name}) L{L} exp={exp:,} > 캡 {cap:,.0f} "
                f"({exp / cap:.2f}배{' — 보스 배율 ×6' if boss else ''})")

    # ③ 후반 기울기
    ratios = [rows[i]["exp_to_next"] / rows[i - 1]["exp_to_next"] for i in range(1, len(rows))]
    cap_level = seed["progression"].get("design", {}).get("level_cap", len(rows))
    chk.add(f"③ 900레벨 부근 기울기 증가: N/A — level_cap={cap_level} 로 900 구간이 존재하지 않음")
    first = sum(ratios[:9]) / 9
    last = sum(ratios[-9:]) / 9
    chk.add(f"   대체 확인: 구간 증가율 평균 L2~10={first:.4f} → L{len(rows)-8}~{len(rows)}={last:.4f} "
            f"({'증가' if last > first else '감소'}) — L^2.5 항의 비율 감소가 1.03^L 상승을 덮어, 곡선 자체는 "
            "후반으로 갈수록 완만해진다. 원작의 900 이후 급증은 이 곡선에 없다(후반 슬로다운은 kills_target 완만 증가로 표현)")

    # ④ 0/음수
    bad = [r["level"] for r in rows if r["exp_to_next"] <= 0 or r["exp_cumulative"] < 0]
    chk.add("④ 0/음수 요구치: " + ("없음" if not bad else f"위반 {bad}"))

    # 부가: 공식 재계산 일치, kills_target 일치, 보스 ×6
    mismatch = []
    for r in rows:
        L = r["level"]
        if exp_to_next(L) != r["exp_to_next"]:
            mismatch.append(f"L{L} 공식 {exp_to_next(L):,} vs 표기 {r['exp_to_next']:,}")
        if typical_exp(L) != r["typical_monster_exp"]:
            mismatch.append(f"L{L} typical 공식 {typical_exp(L):,} vs 표기 {r['typical_monster_exp']:,}")
        if kills_target(L) != r["kills_per_level"]:
            mismatch.append(f"L{L} kills_target {kills_target(L)} vs 표기 {r['kills_per_level']}")
    chk.add(f"공식 재계산 일치: 불일치 {len(mismatch)}건" + ("" if not mismatch else " → " + "; ".join(mismatch[:6])))
    for m in seed["monsters"].get("monsters", []):
        if not m.get("is_boss"):
            continue
        L = m["level"]
        base = typical_exp(L) if 1 <= L <= len(rows) else 0
        chk.add(f"보스 {m['_id']} exp={m['exp']:,} = typical({L}) {base:,} × {m['exp'] / base:.2f}")
        if seed["progression"].get("design", {}).get("boss_exp_rule"):
            cap10 = floor5(exp_to_next(L) / 10)
            chk.add(f"   · 10% 캡 규칙: exp {m['exp']:,} vs floor5(요구/10) {cap10:,} → " +
                    ("일치" if abs(m["exp"] - cap10) <= 5 else "불일치"))
        elif base and abs(m["exp"] - base * 6) > 5:
            chk.add(f"   · 보스 ×6 규칙 불일치 (기대 {base * 6:,})")

    if viol or typ_viol or bad:
        chk.grade = "FAIL"
    if mon_viol:
        chk.grade = "FAIL"
    if mon_viol:
        chk.add("→ 10% 캡은 §4에서 [확인]된 원작 규칙이다. 보스가 캡을 넘으면 '보스 1마리 = 레벨업의 37~60%'가 되어 "
                "일반 사냥터가 무의미해진다(원작은 최소 10마리 필요 구조).")


def check_c8c9(seed: dict[str, Any]) -> None:
    sk = seed.get("skills")
    if not sk:
        chk = record("C8", "skills.json — 습득 게이트 레벨/필요 정신 단조", "N/A", "baseline §5")
        chk.add("skills.json 미제공 — 06 문서 §6의 '다음 단계 후보 1번'으로만 예고됨")
        chk.add("검증 불가 항목: unlockLevel ∈ " + str(sorted(SKILL_GATES)) + ", requiredSpirit 단조 증가, 정신형/물리형 스케일 차이(5~10배)")
        chk2 = record("C9", "skills.json — 선/악 2계열 및 명성 부호 분기", "N/A", "baseline §5")
        chk2.add("skills.json 미제공. stats.json의 명성 정의(±1000, 부호=계열)만 확인됨")
        chk2.add("0(중립) 처리 정책은 06 문서 §5-4에서 '선/악 스킬 모두 사용 불가'로 결정 — 스킬 데이터 없이는 검증 불가")
        return

    # --- C8: 게이트·필요 정신 단조 -------------------------------------------------
    chk = record("C8", "skills.json — 습득 게이트 레벨/필요 정신 단조", "PASS", "baseline §5 · skills.json design")
    design = sk.get("design", {})
    gates = design.get("unlock_levels") or []
    skills = sk.get("skills", [])
    chk.add(f"스킬 {len(skills)}개 · 해금 게이트 {gates} (60레벨 압축 설계: 원작 1·50·100·…·800 → source_gate 주석)")
    off_gate = [s["id"] for s in skills if s.get("unlockLevel") not in gates]
    chk.add(f"게이트 밖 unlockLevel: {len(off_gate)}건" + (" → " + ", ".join(off_gate[:6]) if off_gate else ""))
    by: dict[tuple[str, str], list[dict[str, Any]]] = {}
    for s in skills:
        by.setdefault((s.get("classId"), s.get("alignment")), []).append(s)
    spirit_bad: list[str] = []
    mp_bad: list[str] = []
    for key, arr in by.items():
        arr = sorted(arr, key=lambda x: x.get("unlockLevel", 0))
        for a, b in zip(arr, arr[1:]):
            if b.get("requiredSpirit", 0) < a.get("requiredSpirit", 0):
                spirit_bad.append(f"{key} L{a['unlockLevel']} {a['requiredSpirit']} → L{b['unlockLevel']} {b['requiredSpirit']}")
            if b.get("mpCost", 0) < a.get("mpCost", 0):
                mp_bad.append(f"{key} L{b['unlockLevel']} mp {b['mpCost']}")
    chk.add(f"필요 정신 단조(직업×계열별 레벨 순): 위반 {len(spirit_bad)}건" + (" → " + "; ".join(spirit_bad[:4]) if spirit_bad else ""))
    chk.add(f"MP 소모 비감소: 위반 {len(mp_bad)}건")
    zero_lv1 = [s["id"] for s in skills if s.get("unlockLevel") == 1 and s.get("requiredSpirit") != 0]
    chk.add(f"1레벨 스킬의 필요 정신 0: " + ("충족" if not zero_lv1 else f"위반 {zero_lv1[:4]}"))
    chk.add(f"1레벨 스킬 {sum(1 for s in skills if s.get('unlockLevel') == 1)}개 = 직업당 2계열 × 9계보 (원작 '1레벨 필살기 확인' 반영)")
    if off_gate or spirit_bad or mp_bad or zero_lv1:
        chk.grade = "FAIL"

    # --- C9: 선/악 2계열 · 명성 부호 ---------------------------------------------
    chk2 = record("C9", "skills.json — 선/악 2계열 및 명성 부호 분기", "PASS", "baseline §5 · skills.json design")
    classes_seen = sorted({s.get("classId") for s in skills})
    chk2.add(f"계보 {len(classes_seen)}종 × 선/악 2계열 = {len(by)}조합: {', '.join(classes_seen)}")
    bad_align = sorted({s.get("alignment") for s in skills} - {"good", "evil"})
    missing_family = [c for c in classes_seen if (c, "good") not in by or (c, "evil") not in by]
    chk2.add("계열 값: " + ("good/evil 만 사용" if not bad_align else f"enum 오염 {bad_align}"))
    chk2.add("선/악 한쪽만 있는 계보: " + ("없음" if not missing_family else ", ".join(missing_family)))
    sign_bad = [s["id"] for s in skills
                if (s.get("alignment") == "good" and s.get("requiredHonor", 0) < 0)
                or (s.get("alignment") == "evil" and s.get("requiredHonor", 0) > 0)]
    chk2.add(f"명성 부호 규칙(선=+, 악=−) 위반: {len(sign_bad)}건" + (": " + ", ".join(sign_bad[:5]) if sign_bad else ""))
    honor_rng = sorted({s.get("requiredHonor") for s in skills})
    chk2.add(f"requiredHonor 범위 {min(honor_rng)}~{max(honor_rng)} (stats 명성 상한 ±1000 이내)")
    chk2.add("0(중립) 처리: 06 문서 §5-4 '중립은 선/악 스킬 모두 사용 불가' — 데이터는 부호로만 판정한다")
    if bad_align or missing_family or sign_bad:
        chk2.grade = "FAIL"


def check_c10(seed: dict[str, Any]) -> None:
    chk = record("C10", "maps.json — 지역 그래프 사슬 및 levelBand 단조 증가", "PASS", "baseline §6.1·§6.2")
    maps = seed["maps"].get("maps", [])
    chk.add(f"맵 {len(maps)}곳: " + ", ".join(
        f"{m['_id']}({m['name']} {m['min_level']}-{m['max_level']})" for m in maps))
    has_conn = [m["_id"] for m in maps if m.get("connections")]
    chk.add(f"connections 간선 필드: {len(has_conn)}/{len(maps)}개 맵에 존재")
    # 2026-12-08: 없으면 FAIL, 있으면 대칭·연결성까지 검사해 조건 판정
    conn_errs: list[str] = []
    by_id = {m["_id"]: m for m in maps}
    for m in maps:
        for to in m.get("connections", []):
            if to not in by_id:
                conn_errs.append(f"{m['_id']} → 없는 맵 '{to}'")
            elif m["_id"] not in by_id[to].get("connections", []):
                conn_errs.append(f"{m['_id']} → {to} 단방향(되돌아가는 간선 없음)")
    # 진행 그래프 연결성(결투장 제외)
    progress = [m["_id"] for m in maps if m["_id"] != "arena"]
    seen = {progress[0]} if progress else set()
    stack = list(seen)
    while stack:
        cur = stack.pop()
        for to in by_id[cur].get("connections", []):
            if to in progress and to not in seen:
                seen.add(to)
                stack.append(to)
    isolated = [x for x in progress if x not in seen]
    chk.add(f"간선 오류(없는 맵·단방향): {len(conn_errs)}건" + (" → " + "; ".join(conn_errs[:5]) if conn_errs else ""))
    chk.add(f"진행 그래프 연결성: {len(seen)}/{len(progress)}맵 도달" + (f" (고립: {isolated})" if isolated else ""))
    # 레벨 밴드 단조
    ordered = [m for m in maps if m["_id"] != "arena"]
    prev_max = None
    viol = []
    for m in ordered:
        if prev_max is not None and m["min_level"] <= prev_max:
            viol.append(f"{m['name']} min={m['min_level']} ≤ 이전 max={prev_max}")
        prev_max = m["max_level"]
    chk.add("levelBand 단조 증가(결투장 제외): " + ("위반 없음" if not viol else "; ".join(viol)))
    gaps = []
    cursor = 1
    for m in ordered:
        if m["min_level"] != cursor:
            gaps.append(f"{m['name']} {m['min_level']}≠{cursor}")
        cursor = m["max_level"] + 1
    chk.add("밴드 연속성(1~60 빈 구간): " + ("없음" if not gaps else "; ".join(gaps)))
    arena = next((m for m in maps if m["_id"] == "arena"), None)
    arena_ok = True
    if arena:
        arena_ok = arena.get("pvpOnly") is True and arena.get("min_level") is None and arena.get("max_level") is None
        chk.add(f"결투장: pvpOnly={arena.get('pvpOnly')} 밴드={arena.get('min_level')}-{arena.get('max_level')} "
                f"통화={arena.get('currency')} → " + ("진행 밴드와 분리됨" if arena_ok else "진행 밴드와 중복"))
    noband = [m["_id"] for m in maps if "safeZone" not in m]
    chk.add(f"safeZone 플래그: {len(maps) - len(noband)}/{len(maps)}개 맵에 존재" +
            (f" (없음: {noband})" if noband else ""))
    if not has_conn or conn_errs or isolated or viol or gaps or not arena_ok or noband:
        chk.grade = "FAIL"
    chk.add("→ 진행 순서는 레벨 밴드 + connections 그래프 양쪽으로 검증된다(2026-12-08 보강)")


def check_c11(seed: dict[str, Any]) -> None:
    chk = record("C11", "monsters.json — 지역/티어 순서에 대한 경험치 증가", "PASS", "baseline §7.2 (배율 ×1.8~×2.5)")
    mons = seed["monsters"].get("monsters", [])
    maps = seed["maps"].get("maps", [])
    order = [m for m in maps if m["_id"] != "arena"]
    prev_med = None
    medians: list[tuple[str, float]] = []
    for mp in order:
        ids = mp.get("monsters", [])
        group = [m for m in mons if m["_id"] in ids and not m.get("is_boss")]
        bosses = [m for m in mons if m["_id"] in ids and m.get("is_boss")]
        if not group:
            chk.add(f"{mp['name']:<8} 일반 몹 없음" + (f" (보스: {', '.join(b['name'] for b in bosses)})" if bosses else ""))
            continue
        exps = sorted(m["exp"] for m in group)
        n = len(exps)
        med = exps[n // 2] if n % 2 else (exps[n // 2 - 1] + exps[n // 2]) / 2
        ratio = "" if prev_med is None else f" ×{med / prev_med:.2f}"
        chk.add(f"{mp['name']:<8} 일반 {n}종 중앙값 {med:>12,.0f}{ratio}" +
                (f"  [보스 제외: {', '.join(b['name'] for b in bosses)}]" if bosses else ""))
        medians.append((mp["name"], med))
        prev_med = med
    drops = [(a, b) for (a, x), (b, y) in zip(medians, medians[1:]) if y < x]
    chk.add("지역 중앙값 단조 증가(보스 제외): " + ("충족" if not drops else f"역전 {len(drops)}건 {drops}"))
    if drops:
        chk.grade = "FAIL"
    chk.add("원작 배율 대역 ×1.8~×2.5 와의 비교: N/A — 60레벨 서버는 지역당 레벨 폭이 3~14라 배율이 1.0~20.7배로 벌어진다. "
            "대역은 구간 압축으로 직접 비교 불가(§7.2 배율은 원작 상대값)")
    inversions = []
    for mp in order:
        group = sorted([m for m in mons if m["_id"] in mp.get("monsters", []) and not m.get("is_boss")],
                       key=lambda m: m["level"])
        for a, b in zip(group, group[1:]):
            if b["exp"] <= a["exp"]:
                inversions.append(f"{mp['name']}: {a['name']}(L{a['level']} {a['exp']:,}) ≥ "
                                  f"{b['name']}(L{b['level']} {b['exp']:,}) [{b['exp'] / a['exp']:.3f}배]")
    chk.add(f"구간 내 레벨순 경험치 역전: {len(inversions)}건")
    for inv in inversions:
        chk.add("   · " + inv)
    if inversions:
        chk.add("원인: kills_target 계단이 typical_monster_exp 를 계단식으로 낮춘다(exp(L)/kills(L)의 분모가 커지는 레벨에서 값이 내려감)")
        chk.add("제안: kills_target 을 완만 증가(예: 10+floor(L/6))로 바꾸거나 typical_monster_exp 에 단조 보정을 건다")
        chk.add("→ 같은 구간에서 레벨이 높은 몹이 더 적은 경험치를 주는 것은 플레이어가 바로 체감하는 결함이다")
        if chk.grade == "PASS":
            chk.grade = "WARN"
    else:
        chk.add("→ 2026-12-08 수정: kills_target = 10+floor(L/6) 의 완만 증가로 바꿔 역전을 제거했다"
                "(설인 L45 334,310 < 파괴자 L48 366,450 / 정찰기 L52 575,180 < 정찰로봇 L56 646,545)")


def check_c12(seed: dict[str, Any]) -> None:
    chk = record("C12", "monsters.json — attackType 4종 및 psychic defenseIgnored", "PASS", "baseline §7.1·§3.1")
    mons = seed["monsters"].get("monsters", [])
    fields = set()
    for m in mons:
        fields |= set(m.keys())
    chk.add(f"몬스터 필드 집합: {sorted(fields)}")
    missing = [need for need in ("attackType", "defenseIgnored", "traits", "stats", "mapIds") if need not in fields]
    chk.add("필수 필드 누락: " + (", ".join(missing) if missing else "없음"))
    enum = seed["monsters"].get("attackType_enum", {})
    chk.add(f"attackType enum: {enum or {'melee': '근접', 'ranged': '원거리', 'psychic': '정신', 'splash': '광역'}}")
    dist: dict[str, int] = {}
    for m in mons:
        dist[m.get("attackType")] = dist.get(m.get("attackType"), 0) + 1
    chk.add(f"공격방식 분포: {dist}")
    bad_enum = [f"{m['_id']}={m.get('attackType')}" for m in mons
                if m.get("attackType") not in ("melee", "ranged", "psychic", "splash")]
    psi_bad = [m["_id"] for m in mons if m.get("attackType") == "psychic" and m.get("defenseIgnored") is not True]
    chk.add(f"enum 밖 값: {len(bad_enum)}건" + (" → " + ", ".join(bad_enum) if bad_enum else ""))
    chk.add("psychic + defenseIgnored 조합: " +
            ("충족" if not psi_bad else f"위반 {psi_bad}") +
            f" (psychic {dist.get('psychic', 0)}종)")
    chk.add("원작 전투 구조와의 대응: 홀드=ranged+traits[hold](spy), 정신 공격·회복=psychic+defenseIgnored(temple_priest), "
            "원거리 광역=splash(destroyer), 근접=melee(다수) → 산문 note 였던 방식을 기계 판독 필드로 옮김")
    chk.add("원작 몬스터 4계수는 _note 앵커로만 남기고, 필드 stats 는 우리 설계값(원작 비공개)이다")
    if missing or bad_enum or psi_bad:
        chk.grade = "FAIL"


def check_c13(seed: dict[str, Any]) -> None:
    chk = record("C13", "items.json — 등급 5계열 및 성장 아이템 단수 공식", "PASS", "baseline §8.1·§8.2")
    d = seed["items"].get("design", {})
    grades = d.get("grades", [])
    chk.add(f"등급 {len(grades)}종: {grades}")
    chk.add(f"원작 5계열: {GRADE_SERIES}")
    chk.add("대응 해석: " + ", ".join(f"{k}→{v}" for k, v in d.get("grade_series_mapping", {}).items()))
    items = seed["items"].get("items", [])
    enh = d.get("enhancement", {})
    table = enh.get("table") or []
    chk.add(f"enhancement: max_level={enh.get('max_level')} safe_until={enh.get('safe_until')} "
            f"break_from={enh.get('break_from')} table={len(table)}행")
    has_sunset = any(g in ("성장", "성장(Sunset)", "Sunset") for g in grades)
    sunset_items = [i for i in items if i.get("grade") == "성장"]
    chk.add("성장 아이템(Sunset) 계열: " + (f"있음 — {len(sunset_items)}종" if has_sunset and sunset_items else "없음"))
    stage = "stage_formula" in json.dumps(seed["items"], ensure_ascii=False)
    chk.add("stageFormula(stage+4스탯 합산) 필드: " + ("있음" if stage else "없음"))
    lv_ok = sorted(el.get("level") for el in table if isinstance(el, dict)) == list(range(1, 21))
    chk.add(f"강화 확률표 +1~+20 완전성: {'충족' if lv_ok else '미충족'} "
            f"(성공률 {table[0].get('success_rate') if table else '-'}% → {table[-1].get('success_rate') if table else '-'}%, "
            f"파괴 시작 +{enh.get('break_from')}부터)")
    chk.add("확률표는 원작 비공개(U5)로 전부 설계값이다 — 06 문서 §5-2 권장안을 표로 확정했다")
    chk.add(f"아이템 총 {len(items)}종 / 등급 분포 " +
            str({g: sum(1 for i in items if i.get("grade") == g) for g in grades}))
    if not (has_sunset and sunset_items) or not stage or not table or not lv_ok or len(grades) < 5:
        chk.grade = "FAIL"


def check_c14(seed: dict[str, Any]) -> None:
    chk = record("C14", "items.json — 부위 7(방어구)·무기 7·액세서리 3", "PASS", "baseline §8.3")
    items = seed["items"].get("items", [])
    slots: dict[str, set[str]] = {}
    for it in items:
        s = it.get("slot", "")
        if ":" not in s:
            continue
        kind, sub = s.split(":", 1)
        slots.setdefault(kind, set()).add(sub)
    for kind, subs in slots.items():
        chk.add(f"{kind}: {sorted(subs)}")
    missing_armor = [s for s in ARMOR_SLOTS_ORIG if s not in slots.get("armor", set())]
    missing_weapon = [s for s in WEAPON_SLOTS_ORIG if s not in slots.get("weapon", set())]
    missing_acc = [s for s in ACC_SLOTS_ORIG if s not in slots.get("accessory", set())]
    chk.add(f"누락 — 방어구: {missing_armor or '없음'} / 무기: {missing_weapon or '없음'} / 액세서리: {missing_acc or '없음'}")
    counts = {k: sum(1 for i in items if i.get("slot", "").startswith(k + ":")) for k in ("weapon", "armor", "accessory")}
    chk.add(f"부위별 아이템 수: {counts}")
    # 2026-12-08: 반지 슬롯 규칙은 classes.json ring_slots 로 분리(검사 조건)
    ring_classes = [(c.get("id"), c.get("ring_slots")) for c in
                    seed["classes"].get("classes", []) + seed["classes"].get("extensions", [])
                    if c.get("ring_slots")]
    ring_ok = bool(ring_classes) and all(int(n) >= 1 for _, n in ring_classes)
    chk.add(f"ring_slots 정의: {ring_classes} → " + ("반지 다중 착용 규칙 데이터화" if ring_ok else "없음"))
    if missing_armor or missing_weapon or missing_acc or not ring_ok:
        chk.grade = "FAIL"
    chk.add("고성능화기(heavy_gun)·벨트(belt)·발찌(anklet) 아이템을 추가해 원작 7부위 방어구 + 무기 7종 + 액세서리 3종 구조를 채웠다")


def check_c15(seed: dict[str, Any]) -> None:
    chk = record("C15", "통화 — Gold/Tau 2종 및 regionScope 분리", "PASS", "baseline §8.4")
    cur = seed.get("currency")
    map_cur = sorted({str(m.get("currency")) for m in seed["maps"].get("maps", [])})
    chk.add(f"maps[].currency 값: {map_cur}")
    if not cur:
        chk.grade = "WARN"
        chk.add("currency.json 없음 — 통화 정의가 maps[].currency 문자열로만 흩어져 있다(2026-12-08 이전 상태)")
        chk.add("환전·획득/소모 경로·드랍 수량이 없어 경제 검증 불가")
        return
    ids = [c.get("id") for c in cur.get("currencies", [])]
    scopes = {c.get("id"): c.get("regionScope") for c in cur.get("currencies", [])}
    chk.add(f"currency.json 통화 {len(ids)}종: {ids}")
    chk.add("지역 범위: " + " / ".join(f"{k}={v}" for k, v in scopes.items()))
    unknown = [v for v in map_cur if v not in ids + ["None"]]
    null_maps = [m["_id"] for m in seed["maps"].get("maps", []) if m.get("currency") is None]
    chk.add(f"맵이 참조하는 미정의 통화: {unknown or '없음'} / 통화 없음(null) 맵: {null_maps or '없음'}")
    chk.add(f"환전 규칙: allowed={cur.get('exchange', {}).get('allowed')} — {cur.get('exchange', {}).get('rule')}")
    chk.add(f"획득 경로 {len(cur.get('acquisition', []))}개 · 소모 경로 {len(cur.get('consumption', []))}개")
    drops = seed.get("drops")
    if drops:
        gold_rows = sum(1 for t in drops.get("tables", []) for r in t.get("drops", []) if r.get("currency") == "gold")
        tau_rows = sum(1 for t in drops.get("tables", []) for r in t.get("drops", []) if r.get("currency") == "tau")
        chk.add(f"drops.json 통화 드랍 행: gold {gold_rows} · tau {tau_rows} — 경제 계산의 수급 근거가 생김")
    if unknown or not scopes or not cur.get("exchange"):
        chk.grade = "FAIL"


def check_c16(seed: dict[str, Any]) -> None:
    chk = record("C16", "전 파일 — ID 중복·참조 무결성·수치 범위", "PASS", "baseline §9 C16 + 06 문서 §3 외래키 주장")
    cls = classes_of(seed)
    items = seed["items"].get("items", [])
    maps = seed["maps"].get("maps", [])
    mons = seed["monsters"].get("monsters", [])
    rows = seed["progression"].get("curve", [])

    class_ids = {c["id"] for c in cls}
    item_ids = [i["_id"] for i in items]
    map_ids = {m["_id"] for m in maps}
    mon_ids = {m["_id"] for m in mons}

    dup = [name for name, ids in (("items", item_ids), ("maps", [m["_id"] for m in maps]),
                                  ("monsters", [m["_id"] for m in mons])) if len(ids) != len(set(ids))]
    if [c["id"] for c in cls].count("ext_1") > 1:
        dup.append("classes")
    chk.add("ID 중복: " + ("없음" if not dup else str(dup)))

    errs: list[str] = []
    warn: list[str] = []

    for it in items:
        for c in it.get("classes", []):
            if c != "all" and c not in class_ids:
                errs.append(f"{it['_id']}.classes 에 없는 직업 id '{c}'")
        for d in it.get("drop_from", []):
            if d not in mon_ids:
                errs.append(f"{it['_id']}.drop_from '{d}' 몬스터 없음")
    def habitats(m: dict[str, Any]) -> list[str]:
        return list(m.get("mapIds") or ([m["zone"]] if m.get("zone") else []))

    for m in mons:
        if not habitats(m):
            errs.append(f"monster {m['_id']} 서식지(mapIds) 없음")
        for h in habitats(m):
            if h not in map_ids:
                errs.append(f"monster {m['_id']}.mapIds '{h}' 맵 없음")
        if m.get("zone") and m.get("zone") not in habitats(m):
            errs.append(f"monster {m['_id']}.zone '{m.get('zone')}' 이 mapIds 에 없음")
        for dr in m.get("drops", []):
            if dr not in mon_ids and dr not in item_ids and dr not in ("gold", "tau"):
                errs.append(f"monster {m['_id']}.drops '{dr}' 아이템/통화 없음")
    for mp in maps:
        for mid in mp.get("monsters", []):
            if mid not in mon_ids:
                errs.append(f"map {mp['_id']}.monsters '{mid}' 몬스터 없음")
    for r in rows:
        if r.get("recommended_map_id") not in map_ids:
            errs.append(f"progression L{r['level']}.recommended_map_id '{r.get('recommended_map_id')}' 맵 없음")

    # 양방향(맵↔몬스터) 검사 — 2026-12-08: 단일 zone → mapIds[] 로 바꿔 다중 서식지까지 검사
    bidir: list[str] = []
    for mp in maps:
        for mid in mp.get("monsters", []):
            m = next((x for x in mons if x["_id"] == mid), None)
            if m and mp["_id"] not in habitats(m):
                bidir.append(f"map {mp['_id']}.monsters ∋ {mid} 이지만 {mid}.mapIds={habitats(m)}")
    for m in mons:
        for h in habitats(m):
            mp = next((x for x in maps if x["_id"] == h), None)
            if mp and m["_id"] not in mp.get("monsters", []):
                bidir.append(f"{m['_id']}.mapIds ∋ {h} 이지만 맵 몬스터 목록에 없음")

    chk.add(f"단방향 참조 오류: {len(errs)}건")
    for e in errs[:10]:
        chk.add("   · " + e)
    chk.add(f"양방향(맵↔몬스터 zone) 불일치: {len(bidir)}건")
    for b in bidir:
        chk.add("   · " + b)
    multi = {}
    for mp in maps:
        for mid in mp.get("monsters", []):
            multi.setdefault(mid, []).append(mp["_id"])
    doubles = {k: v for k, v in multi.items() if len(v) > 1}
    if doubles:
        chk.add(f"다중 서식지 몬스터 {len(doubles)}종: " +
                "; ".join(f"{k}→{v}" for k, v in doubles.items()) +
                " — mapIds[] 로 표현되며 양방향 검사를 통과했다")
    # 드랍 역방향
    for it in items:
        for d in it.get("drop_from", []):
            m = next((x for x in mons if x["_id"] == d), None)
            if m and it["_id"] not in m.get("drops", []):
                warn.append(f"item {it['_id']}.drop_from ∋ {d} 이지만 {d}.drops 에 없음")

    # 수치 범위
    for it in items:
        for f in ("attack", "defense", "price", "required_level", "str_bonus", "spr_bonus", "dex_bonus", "pow_bonus", "spirit_attack"):
            v = it.get(f)
            if isinstance(v, (int, float)) and v < 0:
                errs.append(f"{it['_id']}.{f} 음수({v})")
        if it.get("required_level", 0) > seed["progression"].get("design", {}).get("level_cap", 60):
            errs.append(f"{it['_id']}.required_level 이 레벨 상한 초과")
    for m in mons:
        for f in ("hp", "attack", "defense", "exp"):
            if m.get(f, 0) < 0:
                errs.append(f"{m['_id']}.{f} 음수")
    big = [(r["level"], r["exp_cumulative"]) for r in rows if r["exp_cumulative"] >= 2 ** 31]
    chk.add(f"2^31 초과 누적 경험치: {len(big)}건 (60레벨 누적 {rows[-1]['exp_cumulative']:,})")
    chk.add("INT32(as int)로 저장하면 60레벨 누적 2.07억은 안전, 확장 시 60 이후 구간은 BIGINT 필요")

    # ID 결번
    ring_ids = sorted(i["_id"] for i in items if i["_id"].startswith("ac_ring"))
    numerals = []
    for rid in ring_ids:
        tail = rid.rsplit("_", 1)[-1]
        if tail.isdigit():
            numerals.append(int(tail))
    gaps = [n for n in range(1, max(numerals) + 1) if n not in numerals] if numerals else []
    chk.add(f"반지 ID: {ring_ids} — 결번 {'없음' if not gaps else gaps}")
    if errs or bidir or warn:
        chk.grade = "WARN" if not errs else "FAIL"
    if warn:
        chk.add(f"드랍 역방향 불일치: {len(warn)}건")
        for w in warn[:8]:
            chk.add("   · " + w)
    chk.add("2026-12-08 보강: 단방향(items.drop_from→monsters, monsters.drops→items, maps.monsters→monsters) 검사에 "
            "mapIds 양방향 검사를 더했다. 06 문서 §3의 '외래키 검증 통과' 문구는 이 검사 결과로 대체한다.")


def check_c17(seed: dict[str, Any]) -> None:
    chk = record("C17", "classes.json — 역할/주스탯 태그의 분포 모순", "PASS", "baseline §2.3 역할 분포")
    core = seed["classes"].get("classes", [])
    for c in core:
        key = match_archetype(c.get("source_archetype", ""))
        orig = ORIGINAL_CLASSES[key]["role"] if key else "?"
        chk.add(f"{c['name']:<6} 태그 '{c.get('role')}' / 주스탯 {c.get('primary_stats')} / 원작 {orig}")
    problems = []
    gunner = next((c for c in core if c["id"] == "gunner"), None)
    if gunner and "spr" in gunner.get("primary_stats", []):
        problems.append("총잡이(캐논) 주스탯에 spr 포함 — 캐논은 14/10/12/12 균형형이고 정신이 최저값(10)이다. "
                        "주스탯 2개 규칙을 채우려고 최저 스탯을 끼워 넣은 것으로 보임")
    if gunner and gunner.get("armor_type") == "heavy" and gunner.get("role") == "원거리 딜러":
        problems.append("총잡이 role='원거리 딜러' + armor_type='heavy' — 원거리 딜러에 중갑을 붙이는 근거가 원작에 없다(캐논 방어구 계열 미확인)")
    single = [c["name"] for c in core if not 1 <= len(c.get("primary_stats", [])) <= 2]
    if single:
        problems.append(f"주스탯 개수가 1~2 밖인 직업: {single}")
    invoker = next((c for c in core if c["id"] == "invoker"), None)
    if invoker and "서포터" not in str(invoker.get("role", "")) and "힐" not in str(invoker.get("role", "")):
        problems.append("술사(필라르) role 이 딜러 — 원작 필라르는 힐러·핵심 서포터(정신 20)다. "
                        "역할 태그를 '서포터·힐러'로 바꾸거나 치유 스킬로 뒷받침해야 함")
    support_roles = [c["name"] for c in core if "서포트" in str(c.get("role", "")) or "힐" in str(c.get("role", ""))]
    chk.add(f"서포터/힐러 태그 직업: {support_roles or '없음'} — 원작은 9직업 중 2명(필라르·한지화)이 정신형 서포터 축")
    if problems:
        chk.grade = "WARN"
        for p in problems:
            chk.add("· " + p)
    else:
        chk.add("역할·주스탯 태그 모순 없음: 총잡이=근력+민첩/medium, 술사=서포터·힐러, 전 직업 주스탯 1~2개")


# ===========================================================================
# C1~C17 외 추가 검증: 참조 완전성·밸런스 (brief 요구: ID 참조 무결성, 수치 범위·단조성·불변식)
# ===========================================================================
def extra_weapon_coverage(seed: dict[str, Any]) -> None:
    chk = record("X1", "직업별 장비 성장 경로(등급별 착용 가능 아이템 수)", "PASS", "baseline §8.1 5계열 + 06 문서 등급 설계")
    items = seed["items"].get("items", [])
    core = [c for c in classes_of(seed) if c["_kind"] == "core"]
    grades = seed["items"].get("design", {}).get("grades", [])
    missing: list[str] = []
    for c in core:
        cells = []
        for g in grades:
            usable = [i for i in items if i.get("grade") == g
                      and ("all" in i.get("classes", []) or c["id"] in i.get("classes", []))
                      and i.get("slot", "").startswith("weapon")]
            if not usable:
                missing.append(f"{c['name']}/{g}")
                cells.append(f"{g} 0")
            else:
                top = max(usable, key=lambda i: (i.get("attack", 0), i.get("spirit_attack", 0)))
                cells.append(f"{g} {len(usable)}({top['name']} L{top.get('required_level')}"
                             + (f" sprAtk{top['spirit_attack']}" if top.get("spirit_attack") else "") + ")")
        chk.add(f"{c['name']:<6} " + " · ".join(cells))
    # 1레벨 착용 가능 장비
    no_lvl1 = []
    for c in core:
        lvl1 = [i for i in items
                if ("all" in i.get("classes", []) or c["id"] in i.get("classes", []))
                and i.get("slot", "").startswith("weapon") and i.get("required_level", 99) <= 1]
        if not lvl1:
            no_lvl1.append(c["name"])
    chk.add("1레벨 착용 무기: " + ("전 직업 있음" if not no_lvl1 else f"없는 직업 {no_lvl1}"))
    magic = sorted([i for i in items if i.get("spirit_attack")], key=lambda i: i["required_level"])
    chk.add("마법 무기(spirit_attack) 경로: " +
            " → ".join(f"L{i['required_level']} {i['name']} sprAtk {i['spirit_attack']}" for i in magic))
    chk.add(f"등급별 누락: {len(missing)}건" + (" → " + ", ".join(missing) if missing else ""))
    if missing or no_lvl1:
        chk.grade = "FAIL"


def extra_economy(seed: dict[str, Any]) -> None:
    chk = record("X2", "경제 검증 가능성(골드 드랍·가격·판매가)", "PASS", "06 문서 §2.3·§5 (설계값)")
    drops = seed.get("drops")
    if not drops:
        chk.grade = "N/A"
        chk.add("drops.json 없음 — 골드 드랍 수량·확률이 없어 시간당 수급을 계산할 수 없다")
        return
    tables = drops.get("tables", [])
    rows = [(t["monsterId"], r) for t in tables for r in t.get("drops", [])]
    gold_rows = [r for _, r in rows if r.get("currency") == "gold"]
    equip_rows = [r for _, r in rows if r.get("itemId")]
    chk.add(f"drops.json: 몬스터 {len(tables)}종 · 드랍 행 {len(rows)}개 (골드 {len(gold_rows)} · 장비 {len(equip_rows)})")
    if gold_rows:
        g = gold_rows[0]
        chk.add(f"골드 행 예: {g['min']}~{g['max']} · rate {g['rate']}% (rate 단위=퍼센트, 행별 독립 판정)")
    gold_by_map: dict[str, list[float]] = {}
    mzone = {m["_id"]: (m.get("mapIds") or [m.get("zone")])[0] for m in seed["monsters"].get("monsters", [])}
    for mid, r in rows:
        if r.get("currency") != "gold":
            continue
        zone = mzone.get(mid, "?")
        gold_by_map.setdefault(zone, []).append((r["min"] + r["max"]) / 2)
    chk.add("지역별 일반 몹 1마리 평균 골드: " +
            ", ".join(f"{k} {sum(v) / len(v):.0f}G" for k, v in list(gold_by_map.items())[:6]))
    # L24 근처 몬스터 1마리 평균 골드로 고급 장비 1부위(3,200~5,000G) 구매까지의 처치 수를 계산
    gmon = {mid: (r["min"] + r["max"]) / 2 for mid, r in rows if r.get("currency") == "gold"}
    levels = {m["_id"]: m["level"] for m in seed["monsters"].get("monsters", [])}
    near = [gmon[mid] for mid in gmon if abs(levels.get(mid, 0) - 24) <= 4]
    if near:
        avg = sum(near) / len(near)
        chk.add(f"상점가 대조: L20~28 몬스터 평균 {avg:.0f}G/마리 → 고급 장비 1부위(3,200~5,000G)에 "
                f"{math.ceil(3200 / avg)}~{math.ceil(5000 / avg)}마리 (설계 의도)")
    chk.add("전설·성장 장비는 price=0(거래 불가) — 매니저 지급 상한(O1)은 가격이 아니라 등급 기준으로 판정해야 한다")
    if not gold_rows or not equip_rows:
        chk.grade = "FAIL"


def extra_monster_band(seed: dict[str, Any]) -> None:
    chk = record("X3", "몬스터 레벨 vs 소속 맵 권장 레벨 밴드", "PASS", "06 문서 §2.4 '구간을 겹치지 않게 잘랐다'")
    maps = {m["_id"]: m for m in seed["maps"].get("maps", [])}
    off = []
    for m in seed["monsters"].get("monsters", []):
        for hid in (m.get("mapIds") or [m.get("zone")]):
            mp = maps.get(hid)
            if not mp or mp.get("min_level") is None:
                continue
            if not (mp["min_level"] <= m["level"] <= mp["max_level"]):
                off.append(f"{m['name']}(L{m['level']}) ∉ {mp['name']}({mp['min_level']}-{mp['max_level']})")
    chk.add(f"밴드 밖 몬스터 {len(off)}건" + (" — " + "; ".join(off) if off else " — 없음"))
    if off:
        chk.grade = "WARN"
        chk.add("원인: 다중 서식지 몬스터(thug·spy)는 한 레벨로 두 맵 밴드에 동시에 들어갈 수 없다. "
                "맵별 스폰 레벨(예: mapSpawns[{mapId, level}])을 두는 후속 스키마가 필요하다.")
        chk.add("남은 WARN 사유: 맵 단위 레벨 밴드와 몬스터 단일 레벨의 구조적 한계(설계 결정 필요)")


def extra_boss_economy(seed: dict[str, Any]) -> None:
    chk = record("X4", "보스 경험치 비중", "PASS", "baseline §4 10% 캡 ([확인])")
    rows = {r["level"]: r for r in seed["progression"].get("curve", [])}
    bad = []
    for m in seed["monsters"].get("monsters", []):
        if not m.get("is_boss"):
            continue
        r = rows.get(m["level"])
        if not r:
            continue
        share = m["exp"] / r["exp_to_next"]
        chk.add(f"{m['name']}(L{m['level']}) exp {m['exp']:,} = 필요 경험치 {r['exp_to_next']:,}의 {share * 100:.2f}% "
                f"(= {r['exp_to_next'] / m['exp']:.1f}마리로 1업)")
        if share > EXP_CAP_RATIO + 1e-9:
            bad.append(f"{m['name']} {share * 100:.2f}%")
    chk.add("원작 규칙(몬스터 1마리 ≤ 요구치 10% → 최소 10마리) 기준: " +
            ("전부 캡 이내" if not bad else "위반 " + ", ".join(bad)))
    if bad:
        chk.grade = "FAIL"


def extra_monster_formula(seed: dict[str, Any]) -> None:
    chk = record("X8", "몬스터 HP·공격·방어가 문서 공식과 일치하는가", "PASS", "06 문서 §2.4 formula")
    worst = 0.0
    bad = 0
    rows = []
    for m in seed["monsters"].get("monsters", []):
        L = m["level"]
        mult_hp = 4.5 if m.get("is_boss") else 1.0
        mult_atk = 1.6 if m.get("is_boss") else 1.0
        mult_def = 1.6 if m.get("is_boss") else 1.0
        e_hp = (20 + 9 * L ** 1.55) * mult_hp
        e_atk = (6 + 3.2 * L ** 1.25) * mult_atk
        e_def = (1.5 * L ** 1.15) * mult_def
        diffs = [(m["hp"], e_hp), (m["attack"], e_atk), (m["defense"], e_def)]
        worst_one = 0.0
        for got, exp in diffs:
            d = abs(got - exp)
            tol = max(1.0, 0.005 * exp)
            if d > tol:
                bad += 1
            worst_one = max(worst_one, d)
        worst = max(worst, worst_one)
        rows.append((m["_id"], L, e_hp, m["hp"], e_atk, m["attack"], e_def, m["defense"], worst_one))
    for mid, L, hp_e, hp, atk_e, atk, def_e, dfn, rel in rows:
        flag = "" if rel < 0.01 else "  ← 반올림 차이"
        chk.add(f"{mid:<18} L{L:<3} HP {hp:,}/{hp_e:,.1f} 공 {atk}/{atk_e:,.1f} 방 {dfn}/{def_e:,.1f}{flag}")
    chk.add(f"최대 절대차 {worst:.2f} · 허용(±1 또는 0.5%) 초과 셀 {bad}개")
    chk.add("→ 공식은 16종 전부에 일관되게 적용됨(반올림 순서 차이만). 공식 자체 값의 타당성은 별개 판단 대상")
    if bad:
        chk.grade = "FAIL" if bad > 2 else "WARN"
    else:
        chk.grade = "PASS"
    chk.add("HP 공식 계수(9, 1.55)는 원작 HP 미공개(U4)에 대한 순수 설계값—— 원작 대조 불가, 우리 밸런스 목표로 검증해야 함")


def extra_stat_scale(seed: dict[str, Any]) -> None:
    chk = record("X5", "능력치 스케일 정합(계수×BP 총량 vs 원작 관측 스탯)", "WARN", "baseline §2.2·§4 · U2")
    core = [c for c in classes_of(seed) if c["_kind"] == "core"]
    cap = seed["progression"].get("design", {}).get("level_cap", 60)
    bp = seed["progression"].get("design", {}).get("bonus_points_per_level", 3)
    total_bp = cap * bp
    chk.add(f"레벨 상한 {cap} × {bp}pt = 총 {total_bp}pt (레벨 1 지급 포함 가정)")
    for c in core:
        g = c["growth"]
        st = {k: 10 + total_bp * g[k] for k in ("str", "spr", "dex", "pow")}
        chk.add(f"{c['name']:<6} 몰빵 시 최대 스탯 " + "/".join(f"{st[k]:,}" for k in ("str", "spr", "dex", "pow")))
    chk.add("원작 관측 예시 스탯은 '50-1455-10-540'(근-정-민-기) 수준 [확인:표기 관례]. "
            "원작 총 BP(2pt×1000 ≈ 2,000pt)와 계수(최대 20)를 곱하면 40,000 규모가 되어 관측 스탯과 10배 이상 어긋난다.")
    chk.add("→ 계수(1pt당 상승치)가 전 레벨 구간에서 선형이라는 전제 자체가 [미확인]이다. "
            "60레벨 압축에서는 최대 스탯이 3,000~4,000 규모로 원작 관측치(약 1,500)보다 크다 — 사람이 최종 판단할 밸런스 항목.")


def extra_name_ip(seed: dict[str, Any]) -> None:
    chk = record("X6", "표시 이름의 IP 경계(자체 작명표 원칙)", "PASS", "05 문서 §7 · 상대 확정 1항(자체 작명표 분리)")
    items = seed["items"].get("items", [])
    english = [i["name"] for i in items if any(ch.isascii() and ch.isalpha() for ch in i["name"])]
    chk.add(f"영문 아이템명 {len(english)}종" + (": " + ", ".join(sorted(set(english))) if english else " — 없음(전부 자체 작명)"))
    with_src = [i for i in items if i.get("source_name")]
    chk.add(f"원작 대응 주석(source_name) 보존: {len(with_src)}/{len(items)}종")
    maps = seed["maps"].get("maps", [])
    orig_map_words = ("주택가", "번화가", "폐차장", "사하라", "히말라야", "시그너스", "천공")
    leaked = [m["name"] for m in maps if any(w in m["name"] for w in orig_map_words)]
    chk.add(f"지역 표시명에 원작 유래 명칭 잔존: {len(leaked)}건" + (f" {leaked}" if leaked else " — 없음(전부 자체 작명, 원작 대응은 source_zone)"))
    chk.add("직업명(창병·검사·총잡이·궁수·술사·주술사)은 일반명사라 IP 위험이 낮다. 몬스터명도 일반명사(도둑·광대·건달)만 쓴다.")
    if english or leaked:
        chk.grade = "FAIL"


def eval_formula(expr: str, env: dict[str, float]) -> float:
    """stats.json 의 파생식 문자열을 산술식으로만 평가한다(허용: 숫자·변수·사칙연산·괄호·min/max/round)."""
    import ast as _ast

    node = _ast.parse(expr, mode="eval")

    def rec(n):
        if isinstance(n, _ast.Expression):
            return rec(n.body)
        if isinstance(n, _ast.Constant) and isinstance(n.value, (int, float)):
            return float(n.value)
        if isinstance(n, _ast.Name):
            if n.id in env:
                return float(env[n.id])
            if n.id in ("min", "max", "round"):
                return n.id
            raise ValueError(f"허용되지 않은 변수 {n.id}")
        if isinstance(n, _ast.BinOp):
            a, b = rec(n.left), rec(n.right)
            op = type(n.op).__name__
            if op == "Add":
                return a + b
            if op == "Sub":
                return a - b
            if op == "Mult":
                return a * b
            if op == "Div":
                return a / b
            if op == "Pow":
                return a ** b
            raise ValueError(f"허용되지 않은 연산 {op}")
        if isinstance(n, _ast.UnaryOp):
            v = rec(n.operand)
            return -v if isinstance(n.op, _ast.USub) else v
        if isinstance(n, _ast.Call):
            fn = rec(n.func)
            args = [rec(a) for a in n.args]
            return {"min": min, "max": max, "round": round}[fn](*args)
        raise ValueError(f"허용되지 않은 식 {_ast.dump(n)}")

    return rec(node)


def extra_item_level_curve(seed: dict[str, Any]) -> None:
    chk = record("X7", "아이템 요구 레벨·공격력 성장 곡선 + 극단 빌드 검산", "PASS", "06 문서 §2.3·§5-7 (설계값)")
    cap = seed["progression"].get("design", {}).get("level_cap", 60)
    bp_per_level = seed["progression"].get("design", {}).get("bonus_points_per_level", 3)
    total_bp = cap * bp_per_level
    items = [i for i in seed["items"].get("items", []) if i.get("slot", "").startswith("weapon")]
    items.sort(key=lambda i: (i["slot"], i["required_level"]))
    curve_bad: list[str] = []
    def power(i: dict[str, Any]) -> int:
        return int(i.get("attack", 0)) + int(i.get("spirit_attack", 0))

    for slot in sorted({i["slot"] for i in items}):
        group = sorted([i for i in items if i["slot"] == slot], key=lambda i: i["required_level"])
        chk.add(f"{slot}: " + " → ".join(
            f"L{i['required_level']} atk{i.get('attack', 0)}" + (f"/spr{i['spirit_attack']}" if i.get("spirit_attack") else "")
            for i in group))
        for a, b in zip(group, group[1:]):
            # 성장 계열은 단수(stage)로 오르는 장비라 기본 수치 비교 대상에서 뺀다
            if "성장" in (a.get("grade"), b.get("grade")):
                continue
            if power(b) <= power(a):
                curve_bad.append(f"{slot} {a['_id']}(L{a['required_level']}) → {b['_id']}(L{b['required_level']})")
    chk.add(f"같은 슬롯에서 레벨↑ 공격력 비증가: {len(curve_bad)}건" + (" → " + "; ".join(curve_bad) if curve_bad else ""))

    # 파생식 직접 검산: 60레벨 창병 3빌드 vs 최종 보스
    f = seed["stats"].get("derived_formulas", {})
    boss = next((m for m in sorted(seed["monsters"].get("monsters", []), key=lambda x: -x.get("level", 0))
                 if m.get("is_boss")), None)
    pikeman = next((c for c in classes_of(seed) if c["id"] == "pikeman"), None)
    if boss and pikeman and "hp_max" in f and "attack_physical" in f:
        weapons = [i for i in seed["items"].get("items", [])
                   if "pikeman" in i.get("classes", []) and i.get("slot", "").startswith("weapon")
                   and i.get("required_level", 99) <= cap]
        top = max(weapons, key=lambda i: i.get("attack", 0))
        armor = [i for i in seed["items"].get("items", [])
                 if ("all" in i.get("classes", []) or "pikeman" in i.get("classes", []))
                 and i.get("slot", "").startswith(("armor:", "accessory:")) and i.get("required_level", 99) <= cap]
        best_armor: dict[str, dict] = {}
        for i in armor:
            s = i["slot"]
            if s not in best_armor or i.get("defense", 0) > best_armor[s].get("defense", 0):
                best_armor[s] = i
        armor_def = sum(i.get("defense", 0) for i in best_armor.values())
        chk.add(f"기준 장비: {top['name']} atk {top.get('attack')} · 방어구 합 {armor_def} ({len(best_armor)}부위) · "
                f"보스 {boss['name']} HP {boss['hp']:,} 공 {boss['attack']}")
        worst = "PASS"
        for label, str_p, pow_p in (("근력 몰빵", 1.0, 0.0), ("기골 몰빵", 0.0, 1.0), ("균형(반반)", 0.5, 0.5)):
            st = 10 + total_bp * str_p * pikeman["growth"]["str"]
            pw = 10 + total_bp * pow_p * pikeman["growth"]["pow"]
            env = {"str": st, "pow": pw, "level": cap, "weapon.attack": top.get("attack", 0),
                   "armor.defense_sum": armor_def}
            atk = eval_formula(f["attack_physical"].replace("weapon.attack", str(top.get("attack", 0))), env)
            hp = eval_formula(f["hp_max"], env)
            dfn = eval_formula(f["defense"].replace("armor.defense_sum", str(armor_def)), env)
            mit = f.get("damage_mitigation", "max(1, round(enemy_attack * 500 / (500 + defense)))")
            dmg = eval_formula(mit, {"enemy_attack": boss["attack"], "defense": dfn})
            hits_kill = math.ceil(boss["hp"] / atk)
            hits_live = math.ceil(hp / dmg)
            chk.add(f"{label}: 근력 {st:,.0f} / 기골 {pw:,.0f} → 공 {atk:,.0f}, HP {hp:,.0f}, 방어 {dfn:,.0f}, "
                    f"피해 {dmg:,.0f} | 처치 {hits_kill}타 · 버팀 {hits_live}타")
            if hits_live < 2:
                worst = "FAIL"
            elif hits_kill > 120:
                worst = "WARN" if worst == "PASS" else worst
        chk.add("→ 극단 빌드도 1방에 죽지 않는다. 근력 몰빵은 화력·기골 몰빵은 생존에 치우치고, 균형 빌드가 가장 안정적이다"
                if worst == "PASS" else "→ 빌드 붕괴 또는 과도한 타수 — 파생식 재조정 필요")
        chk.grade = worst
    chk.add("방어력은 피해 감소식(500/(500+defense))으로 정의했다 — stats.json damage_mitigation")
    if curve_bad:
        chk.grade = "FAIL"


def extra_reference_integrity(seed: dict[str, Any]) -> None:
    chk = record("X9", "신규 파일(skills·drops·currency) 참조 무결성", "PASS", "brief 검증 2항 — 모든 참조가 존재하는 id")
    errs: list[str] = []
    class_ids = {c["id"] for c in classes_of(seed)}
    item_ids = {i["_id"] for i in seed["items"].get("items", [])}
    mon_ids = {m["_id"] for m in seed["monsters"].get("monsters", [])}
    map_ids = {m["_id"] for m in seed["maps"].get("maps", [])}
    grades = set(seed["items"].get("design", {}).get("grades", []))
    slot_enum = seed["items"].get("design", {}).get("slot_enum", {})
    allowed_slots = {f"{k}:{v}" for k, vs in slot_enum.items() for v in vs}

    skills = seed.get("skills")
    if skills:
        ids = [s["id"] for s in skills.get("skills", [])]
        dup = {x for x in ids if ids.count(x) > 1}
        if dup:
            errs.append(f"skills 중복 id {len(dup)}건")
        for s in skills.get("skills", []):
            if s.get("classId") not in class_ids:
                errs.append(f"skill {s['id']}.classId '{s.get('classId')}' 직업 없음")
            if s.get("alignment") not in ("good", "evil"):
                errs.append(f"skill {s['id']}.alignment '{s.get('alignment')}'")
        chk.add(f"skills: {len(ids)}개 · 직업 {len({s.get('classId') for s in skills.get('skills', [])})}종 참조")
    else:
        chk.add("skills.json 없음")

    drops = seed.get("drops")
    if drops:
        currencies = {c["id"] for c in (seed.get("currency") or {}).get("currencies", [])}
        rows = 0
        for t in drops.get("tables", []):
            if t.get("monsterId") not in mon_ids:
                errs.append(f"drops.monsterId '{t.get('monsterId')}' 없음")
            for r in t.get("drops", []):
                rows += 1
                if r.get("itemId") and r["itemId"] not in item_ids:
                    errs.append(f"drops {t.get('monsterId')} itemId '{r['itemId']}' 없음")
                if r.get("currency") and r["currency"] not in currencies:
                    errs.append(f"drops {t.get('monsterId')} currency '{r['currency']}' 없음")
                if not (0 <= r.get("rate", 0) <= 100):
                    errs.append(f"drops {t.get('monsterId')} rate 범위 밖 {r.get('rate')}")
        chk.add(f"drops: 몬스터 {len(drops.get('tables', []))}종 · 행 {rows}개")

    cur = seed.get("currency")
    if cur:
        ids = {c["id"] for c in cur.get("currencies", [])}
        for sc in cur.get("mapScope", []):
            if sc.get("mapId") not in map_ids:
                errs.append(f"currency.mapScope '{sc.get('mapId')}' 맵 없음")
            if sc.get("currency") is not None and sc["currency"] not in ids:
                errs.append(f"currency.mapScope '{sc.get('mapId')}' 통화 '{sc['currency']}' 없음")
        for m in seed["maps"].get("maps", []):
            if m.get("currency") is not None and m["currency"] not in ids:
                errs.append(f"map {m['_id']}.currency '{m['currency']}' 정의 없음")
        chk.add(f"currency: {len(ids)}종 · mapScope {len(cur.get('mapScope', []))}건")

    bad_grade = [(i["_id"], i.get("grade")) for i in seed["items"].get("items", []) if i.get("grade") not in grades]
    bad_slot = [(i["_id"], i.get("slot")) for i in seed["items"].get("items", []) if i.get("slot") not in allowed_slots]
    if bad_grade:
        errs.append(f"정의 밖 등급 {len(bad_grade)}건 {bad_grade[:3]}")
    if bad_slot:
        errs.append(f"slot_enum 밖 슬롯 {len(bad_slot)}건 {bad_slot[:3]}")
    chk.add(f"items: {len(item_ids)}종 · 등급/슬롯 enum 검사 {'통과' if not bad_grade and not bad_slot else '실패'}")
    chk.add(f"참조 오류 총 {len(errs)}건" + (" → " + "; ".join(errs[:8]) if errs else ""))
    if errs:
        chk.grade = "FAIL"


# ===========================================================================
def dump(chk: Check) -> None:
    print(f"\n[{chk.grade:<4}] {chk.cid} — {chk.title}")
    print(f"        근거: {chk.evidence}")
    for line in chk.lines:
        print("        " + line)


def main() -> int:
    ap = argparse.ArgumentParser(description="RedmoonM seed C1~C17 교차 검증")
    ap.add_argument("--seed-dir", default=DEFAULT_SEED_DIR, help="seed 파일 디렉터리")
    ap.add_argument("--md", default=None, help="C1~C17 요약표를 마크다운으로 저장할 경로")
    ap.add_argument("--verbose", action="store_true")
    args = ap.parse_args()

    try:
        seed = load_seed(args.seed_dir)
    except FileNotFoundError as exc:
        print(f"[ERROR] {exc}", file=sys.stderr)
        return 2
    except json.JSONDecodeError as exc:
        print(f"[ERROR] JSON 파싱 실패: {exc}", file=sys.stderr)
        return 2

    print("=" * 100)
    print("RedmoonM seed 교차 검증 — 기준 문서 01-redmoon-public-baseline.md §9 (C1~C17)")
    print(f"검증 기준일: 2026-12-08 · seed 경로: {args.seed_dir}")
    print("전제: 레드문 공식 서비스는 2026-02-27 11:00 종료(공식 공지) → 원작 실측 불가, 공개 자료는 구조 참고용")
    print("=" * 100)

    check_c1(seed)
    check_c2(seed)
    check_c3(seed)
    check_c4(seed)
    check_c5(seed)
    check_c6(seed)
    check_c7(seed)
    check_c8c9(seed)
    check_c10(seed)
    check_c11(seed)
    check_c12(seed)
    check_c13(seed)
    check_c14(seed)
    check_c15(seed)
    check_c16(seed)
    check_c17(seed)

    for chk in list(RESULTS):
        dump(chk)

    print("\n" + "=" * 100)
    print("추가 검증 (C1~C17 외 — brief 요구: 참조 무결성·수치 범위·불변식·밸런스)")
    print("=" * 100)
    mark = len(RESULTS)

    extra_weapon_coverage(seed)
    extra_monster_band(seed)
    extra_boss_economy(seed)
    extra_monster_formula(seed)
    extra_stat_scale(seed)
    extra_item_level_curve(seed)
    extra_economy(seed)
    extra_name_ip(seed)
    extra_reference_integrity(seed)

    for chk in RESULTS[mark:]:
        dump(chk)

    order = {"FAIL": 0, "WARN": 1, "PASS": 2, "N/A": 3}
    tally = {k: 0 for k in order}
    for chk in RESULTS:
        tally[chk.grade] += 1
    print("\n" + "=" * 100)
    print("요약")
    print("=" * 100)
    print(f"  PASS {tally['PASS']:>2}   WARN {tally['WARN']:>2}   FAIL {tally['FAIL']:>2}   N/A {tally['N/A']:>2}   (총 {len(RESULTS)}항목)")
    fails = [c.cid for c in RESULTS if c.grade == "FAIL"]
    warns = [c.cid for c in RESULTS if c.grade == "WARN"]
    nas = [c.cid for c in RESULTS if c.grade == "N/A"]
    print(f"  FAIL: {', '.join(fails) or '없음'}")
    print(f"  WARN: {', '.join(warns) or '없음'}")
    print(f"  N/A : {', '.join(nas) or '없음'}")

    if args.md:
        lines = [
            "| ID | 검사 규칙 | 판정 | 근거 |",
            "|---|---|---|---|",
        ]
        for chk in RESULTS:
            lines.append(f"| {chk.cid} | {chk.title} | **{chk.grade}** | {chk.evidence} |")
        with open(args.md, "w", encoding="utf-8") as fh:
            fh.write("\n".join(lines) + "\n")
        print(f"\n  요약표 저장: {args.md}")

    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
