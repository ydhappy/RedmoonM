#!/usr/bin/env bash
# RedmoonM 출고 게이트 — AI를 부르지 않고 로컬에서 결정론적으로 검사한다.
# 사용법: bash scripts/gate.sh [--quick]
#   --quick : 빌드/테스트 생략, 시드·비밀·매칭 검사만
# 종료 코드 0 = 통과. 실패 항목은 [FAIL] 로만 출력한다(로그를 길게 붙이지 않는다).
#
# 2026-12-08 MVP 슬라이스: 3) 시드↔서버 매칭을 seed-mvp ↔ 서버 카탈로그(--dump-catalog) 로
# 바꾸고, 아트 아틀라스 개수(chars/monsters/npc/items/skills)를 함께 대조한다.
set -uo pipefail
cd "$(dirname "$0")/.." || exit 2
[ -f /workspace/env.sh ] && . /workspace/env.sh >/dev/null 2>&1

QUICK=0
[ "${1:-}" = "--quick" ] && QUICK=1
FAILED=0
say() { printf '%s\n' "$*"; }
fail() { printf '[FAIL] %s\n' "$*"; FAILED=1; }
ok() { printf '[ok]   %s\n' "$*"; }

say "== RedmoonM gate (quick=$QUICK) =="

# 1) 시드 검증 (Python 표준 라이브러리만 사용)
if [ -f scripts/verify_seed.py ]; then
  out=$(python3 scripts/verify_seed.py 2>&1)
  summary=$(printf '%s\n' "$out" | grep -E '^  PASS' | tail -1)
  if printf '%s\n' "$out" | grep -q 'FAIL  0'; then
    ok "seed: ${summary:-PASS}"
  else
    fail "seed 검증 실패 — 아래 요약 확인"
    printf '%s\n' "$out" | grep -E '^\[FAIL\]' | head -20
  fi
else
  fail "scripts/verify_seed.py 없음"
fi

# 1-1) seed/mvp 7종 파일 + 정본 값 대조
#   정본은 저장소 밖(work/redmoon/seed-mvp)에 있다. 게이트가 혼자 돌아도 어긋남을 잡도록
#   seed/mvp/CANONICAL.sha256(7파일 해시)을 잠금으로 두고, 옆에 정본 사본이 있으면 바이트까지 맞춘다.
#   그 위에 경제 핵심 값(골드·드롭률·스킬 위력·물약가·퀘스트 보상·직업 기본 스탯·월드 크기/걷기)을
#   리터럴로 고정한다 — 시드를 다시 생성해 해시만 갱신해도 값이 달라지면 [FAIL] 이다.
if [ -d seed/mvp ]; then
  mvp_files=$(ls seed/mvp/*.json 2>/dev/null | wc -l | tr -d ' ')
  if [ "$mvp_files" -eq 7 ]; then
    canon=$(python3 - <<'PY'
import hashlib, json, os, sys

D = "seed/mvp"
FILES = ["classes.json", "items.json", "monsters.json", "npcs.json", "skills.json", "map-plaza.json", "world.json"]
problems = []
values = 0

def load(name):
    return json.load(open(os.path.join(D, name)))

def check(label, actual, expected):
    global values
    values += 1
    if actual != expected:
        problems.append(f"{label}: {actual!r} != {expected!r}")

# 잠금 해시
lock_path = os.path.join(D, "CANONICAL.sha256")
locked = {}
if os.path.exists(lock_path):
    for line in open(lock_path):
        line = line.strip()
        if line and not line.startswith("#"):
            h, n = line.split(None, 1)
            locked[n.strip()] = h
else:
    problems.append("seed/mvp/CANONICAL.sha256 없음")
for f in FILES:
    sha = hashlib.sha256(open(os.path.join(D, f), "rb").read()).hexdigest()
    if locked.get(f) != sha:
        problems.append(f"해시 불일치: {f} (정본으로 다시 복사하고 CANONICAL.sha256 갱신)")

# 옆에 정본 사본이 있으면 바이트 동일까지
canon_dir = "../seed-mvp"
copy_state = "없음(건너뜀)"
if os.path.isdir(canon_dir):
    copy_state = "일치"
    for f in FILES:
        a = open(os.path.join(D, f), "rb").read()
        b = open(os.path.join(canon_dir, f), "rb").read()
        if a != b:
            copy_state = "불일치"
            problems.append(f"정본 사본과 다름: {f}")

# 몬스터 골드·드롭률
monsters = {m["id"]: m for m in load("monsters.json")["monsters"]}
for mid, gold in {5001: 2, 5002: 3, 5003: 2, 5004: 4, 5005: 7}.items():
    check(f"monsters[{mid}].gold", monsters[mid]["gold"], gold)
for mid, rate in {5001: 0.15, 5002: 0.01, 5003: 0.21, 5004: 0.01, 5005: 0.03}.items():
    check(f"monsters[{mid}].dropRate", monsters[mid]["dropRate"], rate)

# 스킬 위력(공격 9종 + heal)
power = {s["id"]: s["power"] for s in load("skills.json")["skills"]}
for sid, p in {10001: 600, 10002: 1200, 10003: 1656, 10011: 863, 10012: 2222,
               10021: 405, 10022: 810, 10023: 2025, 10031: 180, 10033: 998}.items():
    check(f"skills[{sid}].power", power[sid], p)

# 물약·금화 주머니 가격
price = {i["id"]: i["price"] for i in load("items.json")["items"]}
for iid, p in {2001: 10, 2002: 12, 3001: 60}.items():
    check(f"items[{iid}].price", price[iid], p)

# 퀘스트 보상·상인 재고
npcs = {n["id"]: n for n in load("npcs.json")["npcs"]}
reward = npcs[7002]["quest"]["reward"]
check("quest[9001].reward.gold", reward["gold"], 180)
check("quest[9001].reward.exp", reward["exp"], 260)
check("npc[7001].sell", npcs[7001]["sell"], [2001, 2002, 1003, 1001, 1004, 1005, 1002])

# 직업 기본 스탯·성장
classes = {c["id"]: c for c in load("classes.json")["classes"]}
for cid, atk, matk, df, mdf, gmatk in [
    (0, 22, 6, 18, 10, 2.48),
    (1, 24, 8, 11, 6, 2.72),
    (2, 12, 26, 9, 5, 3.36),
    (3, 15, 22, 12, 7, 2.08),
]:
    base = classes[cid]["base"]
    check(f"classes[{cid}].base.atk", base["atk"], atk)
    check(f"classes[{cid}].base.matk", base["matk"], matk)
    check(f"classes[{cid}].base.def", base["def"], df)
    check(f"classes[{cid}].base.mdef", base["mdef"], mdf)
    check(f"classes[{cid}].growth.matk", classes[cid]["growth"]["matk"], gmatk)

# 플라자 시작 타일·월드 격자
map_plaza = load("map-plaza.json")["map"]
check("map-plaza player", [map_plaza["spawns"]["player"]["x"], map_plaza["spawns"]["player"]["y"]], [7, 5])
world = load("world.json")
check("world.size", [world["size"]["w"], world["size"]["h"]], [256, 192])
check("world.grid rows", len(world["grid"]), 192)
walk = set(world["walkable"])
for portal in world["portals"]:
    for side in ("from", "to"):
        x, y = portal[side]["x"], portal[side]["y"]
        values += 1
        if world["grid"][y][x] not in walk:
            problems.append(f"portal {portal['id']}.{side} ({x},{y}) 타일 {world['grid'][y][x]} not walkable")
for spawn in world["spawns"]:
    x, y = spawn["x"], spawn["y"]
    values += 1
    if world["grid"][y][x] not in walk:
        problems.append(f"spawn {spawn['region']} ({x},{y}) 타일 {world['grid'][y][x]} not walkable")

if problems:
    for p in problems[:12]:
        print(f"  {p}")
    sys.exit(1)
print(f"값 {values}개 · 잠금 {len(FILES)}/{len(FILES)} · 정본 사본 {copy_state}")
PY
)
    if [ $? -eq 0 ]; then
      ok "seed-mvp: 7개 파일(classes·items·monsters·npcs·skills·map-plaza·world) · ${canon}"
    else
      fail "seed-mvp 값이 정본과 다름"
      printf '%s\n' "$canon" | head -12
    fi
  else
    fail "seed-mvp 파일이 7개가 아닙니다: ${mvp_files}개"
  fi
else
  fail "seed/mvp 없음"
fi

# 2) 비밀·키 유출 검사 (gitleaks 있으면 그걸로, 없으면 grep 폴백)
if command -v gitleaks >/dev/null 2>&1 || [ -x /workspace/tools/bin/gitleaks ]; then
  GL=$(command -v gitleaks || echo /workspace/tools/bin/gitleaks)
  tmp=$(mktemp)
  "$GL" dir . --no-banner --redact --exit-code 0 --max-target-megabytes 1 \
    --report-format json --report-path "$tmp" \
    --log-opts "" >/dev/null 2>&1
  n=$(python3 -c "import json,os;p='$tmp';print(0 if (not os.path.exists(p) or os.path.getsize(p)==0) else len(json.load(open(p))))" 2>/dev/null || echo "?")
  if [ "$n" = "0" ]; then
    ok "비밀 스캔(gitleaks): 0건"
  else
    fail "비밀 스캔(gitleaks): ${n}건 의심"
    python3 - "$tmp" <<'PY'
import json, sys
for f in json.load(open(sys.argv[1]))[:10]:
    print(f"  {f.get('File')}:{f.get('StartLine')} {f.get('RuleID')}")
PY
  fi
  rm -f "$tmp"
elif git rev-parse --git-dir >/dev/null 2>&1; then
  hits=$(git ls-files -z | grep -zvE '\.md$' | xargs -0 grep -InE 'BEGIN (RSA |EC |OPENSSH )?PRIVATE KEY|ghp_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|railway-token|AKIA[0-9A-Z]{16}' 2>/dev/null | grep -v '^scripts/gate.sh' | head -20)
  if [ -n "$hits" ]; then
    fail "비밀 의심 파일이 커밋 대상에 있음"
    printf '%s\n' "$hits"
  else
    ok "비밀 스캔: 없음"
  fi
else
  say "[skip] git 저장소 아님 / gitleaks 없음"
fi

# 3) 시드↔서버 카탈로그 매칭 (--dump-catalog JSON vs seed-mvp ID 집합 + 아트 개수)
HOST_DLL=src/RedmoonM.Host/bin/Release/net8.0/RedmoonM.Host.dll
ART_ATLAS=${REDMOON_ART_ATLAS:-../art/atlas.json}
DUMP=$(mktemp)
DUMP_OK=0

if [ ! -f "$HOST_DLL" ] && command -v dotnet >/dev/null 2>&1; then
  [ -f /workspace/env.sh ] && . /workspace/env.sh >/dev/null 2>&1
  dotnet build -c Release -v quiet --nologo >/dev/null 2>&1
fi

if [ -f "$HOST_DLL" ] && command -v dotnet >/dev/null 2>&1; then
  [ -f /workspace/env.sh ] && . /workspace/env.sh >/dev/null 2>&1
  if Game__SeedProfile=mvp dotnet "$HOST_DLL" --dump-catalog "$DUMP" >/dev/null 2>&1 && [ -s "$DUMP" ]; then
    DUMP_OK=1
  else
    fail "카탈로그 덤프 실패: dotnet $HOST_DLL --dump-catalog"
  fi
else
  fail "카탈로그 덤프 불가: $HOST_DLL 이 없습니다(build 후 재실행)"
fi

if [ "$DUMP_OK" -eq 1 ]; then
  detail=$(python3 - "$DUMP" "$ART_ATLAS" <<'PY'
import json, sys

dump_path, atlas_path = sys.argv[1], sys.argv[2]
dump = json.load(open(dump_path))

def seed_file(name):
    return json.load(open(f"seed/mvp/{name}.json"))

seed = {
    "classes": [c["id"] for c in seed_file("classes")["classes"]],
    "items": [i["id"] for i in seed_file("items")["items"]],
    "monsters": [m["id"] for m in seed_file("monsters")["monsters"]],
    "npcs": [n["id"] for n in seed_file("npcs")["npcs"]],
    "skills": [s["id"] for s in seed_file("skills")["skills"]],
    "maps": [seed_file("map-plaza")["map"]["id"]],
}

problems = []
counts = {}
for key, expected in seed.items():
    actual = [e["id"] for e in dump[key]]
    counts[key] = len(actual)
    if sorted(actual) != sorted(expected):
        missing = sorted(set(expected) - set(actual))
        extra = sorted(set(actual) - set(expected))
        problems.append(f"{key}: seed={len(expected)} server={len(actual)} missing={missing} extra={extra}")

# 클라이언트 아트 아틀라스 개수 대조 (chars·monsters·npc·items·skills)
art_map = {"classes": "chars", "monsters": "monsters", "npcs": "npc", "items": "items", "skills": "skills"}
try:
    atlas = {e["sheet"]: len(e.get("cells", [])) for e in json.load(open(atlas_path))}
except FileNotFoundError:
    atlas = None
    problems.append(f"아트 아틀라스 없음: {atlas_path}")

if atlas is not None:
    for server_key, sheet in art_map.items():
        art = atlas.get(sheet, -1)
        if art != counts[server_key]:
            problems.append(f"{server_key}: server={counts[server_key]} art({sheet})={art}")
    if atlas.get("tiles", 0) < 16:
        problems.append(f"tiles: art={atlas.get('tiles')} (범례 16종 미만)")

summary = " ".join(f"{k}={v}" for k, v in counts.items())
if problems:
    for p in problems:
        print(f"  {p}")
    sys.exit(1)
print(f"ID 완전 일치 — {summary} · 아트 chars/monsters/npc/items/skills={atlas['chars']}/{atlas['monsters']}/{atlas['npc']}/{atlas['items']}/{atlas['skills']}")
PY
)
  if [ $? -eq 0 ]; then
    ok "매칭: $(printf '%s\n' "$detail" | tail -1)"
  else
    fail "시드↔서버 카탈로그 불일치"
    printf '%s\n' "$detail" | head -20
  fi
fi
rm -f "$DUMP"

# 3-1) 월드 매칭 — 몬스터·NPC·맵이 시드 로더로 연결됐는지
if [ -f seed/mvp/map-plaza.json ]; then
  w=$(python3 - <<'PY'
import json, sys
m = json.load(open("seed/mvp/map-plaza.json"))["map"]
spawns = m["spawns"]
monsters = sum(s["count"] for s in spawns["monsters"])
npcs = len(spawns["npcs"])
legend = len(m["legend"])
rows = len(m["rows"])
width = m["width"]
ok = legend >= 11 and max(m["legend"].values()) < 16 and rows == m["height"] and all(len(r) == width for r in m["rows"])
print(f"map={m['code']} {width}x{rows} legend={legend}종(타일 16) monsterSpawns={monsters} npcs={npcs} player={spawns['player']['x']},{spawns['player']['y']}")
sys.exit(0 if ok else 1)
PY
)
  if [ $? -eq 0 ]; then ok "월드: $w"; else fail "월드 맵 데이터 불일치: $w"; fi
else
  fail "seed/mvp/map-plaza.json 없음"
fi

if [ "$QUICK" -eq 1 ]; then
  say "== quick 종료 =="
  exit $FAILED
fi

# 4) 빌드 (경고를 오류로 — 경고 0을 게이트로 고정)
if command -v dotnet >/dev/null 2>&1; then
  [ -f /workspace/env.sh ] && . /workspace/env.sh >/dev/null 2>&1
  if out=$(dotnet build -c Release -warnaserror 2>&1); then
    ok "build: warnings-as-errors 통과"
  else
    fail "build 실패 — 마지막 오류만 표시"
    printf '%s\n' "$out" | grep -E 'error [A-Z]+[0-9]+' | sort -u | head -15
  fi

  # 5) 테스트 (조용히 — 실패 요약만)
  # 이 컨테이너는 RAM 4GB 라, 빌드가 남긴 MSBuild·Roslyn 서버가 메모리를 잡고 있으면
  # testhost 가 OOM 으로 죽는다(Unhandled exception: Out of memory). 테스트 전에 서버를 내린다.
  dotnet build-server shutdown >/dev/null 2>&1
  if out=$(dotnet test -c Release --no-build --logger "console;verbosity=quiet" 2>&1); then
    passed=$(printf '%s\n' "$out" | grep -oE 'Passed!\s*-?\s*Failed:\s*[0-9]+,\s*Passed:\s*[0-9]+' | tail -1)
    ok "test: ${passed:-통과}"
  else
    fail "test 실패"
    printf '%s\n' "$out" | grep -E '\[FAIL\]|Failed!|error' | head -15
  fi
else
  fail "dotnet 없음 (env.sh 확인)"
fi

say "== 결과: $([ $FAILED -eq 0 ] && echo PASS || echo FAIL) =="
exit $FAILED
