#!/usr/bin/env bash
# RedmoonM 출고 게이트 — AI를 부르지 않고 로컬에서 결정론적으로 검사한다.
# 사용법: bash scripts/gate.sh [--quick]
#   --quick : 빌드/테스트 생략, 시드·비밀·매칭 검사만
# 종료 코드 0 = 통과. 실패 항목은 [FAIL] 로만 출력한다(로그를 길게 붙이지 않는다).
set -uo pipefail
cd "$(dirname "$0")/.." || exit 2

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

# 3) 시드↔서버 매칭 (생성 카탈로그가 seed와 같은 개수인지)
if [ -f seed/items.json ] && [ -f src/RedmoonM.Server/Catalogs/CatalogData.g.cs ]; then
  m=$(python3 - <<'PY'
import json, re, sys
seed_items = json.load(open('seed/items.json'))
seed_skills = json.load(open('seed/skills.json'))
def count(d):
    for k, v in d.items():
        if isinstance(v, list):
            return len(v)
    return 0
src = open('src/RedmoonM.Server/Catalogs/CatalogData.g.cs').read()
def rows(name):
    m = re.search(re.escape(name) + r'\s*=\s*\{(.*?)\n    \};', src, re.S)
    return len(re.findall(r'\n\s+new\(', m.group(1))) if m else -1
i, s = rows('ItemDefinition[] Items'), rows('SkillDefinition[] Skills')
print(f"items seed={count(seed_items)} server={i} skills seed={count(seed_skills)} server={s}")
sys.exit(0 if (count(seed_items) == i and count(seed_skills) == s) else 1)
PY
)
  if [ $? -eq 0 ]; then ok "매칭: $m"; else fail "시드↔카탈로그 불일치: $m (tools/gen_catalogs.py 재실행 필요)"; fi
else
  fail "seed 또는 CatalogData.g.cs 없음"
fi

# 3-1) 월드 매칭 — 몬스터·맵이 시드 로더로 연결됐는지 (미적용이면 WARN)
if [ -f seed/monsters.json ] && [ -f seed/maps.json ]; then
  w=$(python3 - <<'PY'
import glob, json, sys
def n(path):
    d = json.load(open(path))
    for k, v in d.items():
        if isinstance(v, list):
            return len(v)
    return 0
sm, smap = n('seed/monsters.json'), n('seed/maps.json')
loader = bool(glob.glob('src/RedmoonM.Server/Seeding/*.cs')) or any(
    'monsters.json' in open(p, encoding='utf-8', errors='ignore').read()
    for p in glob.glob('src/RedmoonM.Server/**/*.cs', recursive=True))
print(f"monsters seed={sm} loader={'yes' if loader else 'no'} maps seed={smap}")
sys.exit(0 if loader else 1)
PY
)
  if [ $? -eq 0 ]; then ok "월드: $w"; else say "[warn] 월드 미연결: $w (몬스터·맵 시드 로더 적용 전)"; fi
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
