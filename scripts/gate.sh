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

# 1-1) seed-mvp 6종 파일 존재 + 버전 일치
if [ -d seed/mvp ]; then
  mvp_files=$(ls seed/mvp/*.json 2>/dev/null | wc -l | tr -d ' ')
  if [ "$mvp_files" -eq 6 ]; then
    ok "seed-mvp: 6개 파일 (classes·items·monsters·npcs·skills·map-plaza)"
  else
    fail "seed-mvp 파일이 6개가 아닙니다: ${mvp_files}개"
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
