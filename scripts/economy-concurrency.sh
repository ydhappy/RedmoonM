#!/usr/bin/env bash
# 재화 동시성 실측 — 같은 requestId 4동시 / 다른 requestId 4동시 / 서버 두 인스턴스 / 두 세션 동시 처치.
# 표는 테스트가 [CONC] 줄로 출력한다(불변식이 깨지면 종료 코드 1).
# 사용법: bash scripts/economy-concurrency.sh [로그경로]
set -uo pipefail
cd "$(dirname "$0")/.." || exit 2
[ -f /workspace/env.sh ] && . /workspace/env.sh >/dev/null 2>&1

LOG=${1:-docs/evidence/economy-concurrency-$(date +%Y%m%d-%H%M%S).log}
mkdir -p "$(dirname "$LOG")"

if ! dotnet build -c Release -warnaserror -m:1 -p:UseSharedCompilation=false >/dev/null 2>&1; then
  echo "build 실패 — 재화 동시성 실측을 돌릴 수 없습니다"
  exit 2
fi

dotnet build-server shutdown >/dev/null 2>&1
dotnet test -c Release --no-build --logger "console;verbosity=normal" \
  --filter "FullyQualifiedName~Concurrency_MeasurementTable" > "$LOG" 2>&1
rc=$?

echo "== 재화 동시성 실측 =="
grep -E '\[CONC\]' "$LOG" | sed 's/^ *//'
if [ "$rc" -eq 0 ] && grep -q "Passed!" "$LOG"; then
  echo "결과: 통과 (로그 $LOG)"
else
  echo "결과: 실패 (로그 $LOG)"
fi
exit "$rc"
