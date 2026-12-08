#!/usr/bin/env bash
# AOI 적용 전/후 방송량 비교(표준 SV-05). 같은 부하(10 클라이언트 × 8초)를 두 반경으로 돌리고
# /metrics 의 AOI 계측값을 비교한다. 반경 200 = 사실상 전 영역 방송(AOI 이전 동작).
#
# 사용법: bash scripts/aoi-ab.sh
set -uo pipefail
cd "$(dirname "$0")/.." || exit 2
. /workspace/env.sh >/dev/null 2>&1

PORT=5955; LOGIN=5954; HTTP=5956
LOG=/tmp/redmoon-aoi-ab.log
EVIDENCE=${EVIDENCE:-docs/evidence/aoi-ab-$(date +%Y%m%d-%H%M%S).log}
HOST_DLL=src/RedmoonM.Host/bin/Release/net8.0/RedmoonM.Host.dll
SIM=tools/RedmoonM.ClientSim/bin/Release/net8.0/RedmoonM.ClientSim.dll
mkdir -p "$(dirname "$EVIDENCE")"
exec > >(tee "$EVIDENCE") 2>&1
echo "# AOI 방송량 A/B 시험 (${CLIENTS:-10} 클라이언트 × 8초, map-plaza 몬스터 10·NPC 3)"
echo "# 시각: $(date -Is)"

run_round() {
  local radius=$1
  local label=$2
  rm -f /tmp/aoi-ab.db /tmp/aoi-ab.db-wal /tmp/aoi-ab.db-shm
  : > "$LOG"
  Game__SeedProfile=mvp Game__Port=$PORT Game__LoginPort=$LOGIN \
  Game__DatabasePath=/tmp/aoi-ab.db Game__InternalKey=dev Game__StartingGold=0 \
  World__AoiRadius=$radius Urls=http://127.0.0.1:$HTTP \
    dotnet "$HOST_DLL" --contentRoot "$PWD/src/RedmoonM.Host" > "$LOG" 2>&1 &
  local pid=$!
  for _ in $(seq 1 40); do grep -q "TCP game listener" "$LOG" 2>/dev/null && break; sleep 0.5; done
  for _ in $(seq 1 40); do curl -sf "http://127.0.0.1:$HTTP/health" >/dev/null 2>&1 && break; sleep 0.5; done
  sleep 1
  grep -E "seed profile mvp" "$LOG" | sed 's/^ *//'

  dotnet "$SIM" --port $PORT --login-port $LOGIN --clients "${CLIENTS:-10}" --seconds 8 --prefix "ab${label}" --quiet \
    > "/tmp/aoi-sim-${label}.log" 2>&1
  local rc=$?
  for _ in $(seq 1 10); do
    curl -s "http://127.0.0.1:$HTTP/metrics" \
      | grep -E "^redmoon_aoi_(entities|snapshot_bytes|entered_total|left_total)" \
      | sort > "/tmp/aoi-metrics-${label}.txt"
    [ -s "/tmp/aoi-metrics-${label}.txt" ] && break
    sleep 0.5
  done
  echo "  sim rc=$rc"
  sed 's/^/  /' "/tmp/aoi-metrics-${label}.txt"
  kill -9 "$pid" 2>/dev/null; wait "$pid" 2>/dev/null
}

echo
echo "== A) AoiRadius=12 (관심 영역) =="
run_round 12 a
echo
echo "== B) AoiRadius=200 (전 영역, AOI 이전 동작) =="
run_round 200 b

echo
echo "== 비교 =="
python3 - /tmp/aoi-metrics-a.txt /tmp/aoi-metrics-b.txt <<'PY'
import sys
def parse(path):
    out = {}
    with open(path) as f:
        for line in f:
            parts = line.split()
            if len(parts) >= 2:
                out[parts[0]] = float(parts[1])
    return out
a, b = parse(sys.argv[1]), parse(sys.argv[2])
rows = [
    ("redmoon_aoi_entities", "마지막 스냅샷 엔티티 수"),
    ("redmoon_aoi_snapshot_bytes", "스냅샷 1건 바이트"),
    ("redmoon_aoi_entered_total", "누적 진입 델타 엔티티"),
    ("redmoon_aoi_left_total", "누적 이탈 델타 엔티티"),
]
print(f"  {'지표':28} {'A(AOI 12)':>12} {'B(전 영역)':>12} {'차이':>10}")
for key, label in rows:
    av, bv = a.get(key, 0), b.get(key, 0)
    diff = f"{(av - bv) / bv * 100:+.1f}%" if bv else "n/a"
    print(f"  {label:28} {av:12.0f} {bv:12.0f} {diff:>10}")
ok = a.get("redmoon_aoi_snapshot_bytes", 0) < b.get("redmoon_aoi_snapshot_bytes", 0)
print(f"  결과: {'PASS' if ok else 'FAIL'} — AOI 스냅샷이 전 영역보다 {b.get('redmoon_aoi_snapshot_bytes',0) - a.get('redmoon_aoi_snapshot_bytes',0):.0f}B 작음")
sys.exit(0 if ok else 1)
PY
echo "# 증거 파일: $EVIDENCE"
