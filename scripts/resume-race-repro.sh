#!/usr/bin/env bash
# 재접속(resume) 경합 재현 — 로컬 서버 + 두 클라이언트 E2E(--resume-delay-ms 0)에
# close 처리 지연(SQLite 쓰기 락)을 주입한다. 결함 5-1 재현/회귀용.
#
# 사용법: bash scripts/resume-race-repro.sh [로그경로] [락유지ms] [락해제ms] [반복]
#   기본: docs/evidence/resume-race-e2e-$(date +%Y%m%d-%H%M%S).log 300 100 30
#   예) 4초씩 4회: bash scripts/resume-race-repro.sh docs/evidence/x.log 2000 100 4
#
# 왜 락을 주는가: 결함의 창은 close 처리의 PersistBeforeLeaving(SQLite 동기 쓰기, 로컬 1ms 미만)이다.
# 로컬에서는 --resume-delay-ms 0 만으로는 그 창을 맞히지 못한다(그냥 돌리면 7/7 PASS 가 나온다).
# 쓰기 락을 잡아 두면 close 처리가 그 안에서 서고, 그 사이 즉시 재접속이 들어와 경합이 만들어진다.
# 수정 전: LoginResult 성공 뒤 [B] ERROR SessionExpired (related=Ping) / 서버 로그는
#        "session resumed ... inWorld=True" 직후 "transport closed ...".
set -uo pipefail
cd "$(dirname "$0")/.." || exit 2
[ -f /workspace/env.sh ] && . /workspace/env.sh >/dev/null 2>&1

OUT=${1:-docs/evidence/resume-race-e2e-$(date +%Y%m%d-%H%M%S).log}
HOLD_MS=${2:-300}
GAP_MS=${3:-100}
CYCLES=${4:-30}
PORT=${PORT:-5776}; LOGIN=${LOGIN:-5777}; HTTP=${HTTP:-5778}
SLOG=/tmp/resume-race-server.log
SOUT=/tmp/resume-race-sim.out
DB=/tmp/resume-race.db
mkdir -p "$(dirname "$OUT")"
rm -f "$DB" "$DB-wal" "$DB-shm" "$SOUT"

Game__SeedProfile=mvp Game__Port=$PORT Game__LoginPort=$LOGIN \
Game__DatabasePath=$DB Game__InternalKey=dev Game__StartingGold=0 \
Urls=http://127.0.0.1:$HTTP \
  ${DOTNET:-dotnet} src/RedmoonM.Host/bin/Release/net8.0/RedmoonM.Host.dll \
  --contentRoot "$PWD/src/RedmoonM.Host" > "$SLOG" 2>&1 &
PID=$!
trap 'kill $PID 2>/dev/null' EXIT
for _ in $(seq 1 60); do grep -q "TCP game listener" "$SLOG" 2>/dev/null && break; sleep 0.5; done
for _ in $(seq 1 40); do curl -sf "http://127.0.0.1:$HTTP/health" >/dev/null 2>&1 && break; sleep 0.5; done
sleep 1

{
  echo "=== 재접속 경합 재현 — 두 클라이언트 E2E + close 처리 지연 (--resume-delay-ms 0) ==="
  echo "startedAt: $(date '+%Y-%m-%d %H:%M:%S %z')"
  echo "server: local RedmoonM.Host ($(git rev-parse --short HEAD)) ws://127.0.0.1:$HTTP/ws seed=mvp"
  echo "지연 주입: 체크5 직후부터 sqlite 쓰기 락 ${HOLD_MS}ms / 해제 ${GAP_MS}ms × ${CYCLES}회"
  echo
  echo "--- simulator output ---"
} > "$OUT"

${DOTNET:-dotnet} tools/RedmoonM.ClientSim/bin/Release/net8.0/RedmoonM.ClientSim.dll \
  --url "ws://127.0.0.1:$HTTP/ws" --scenario two --prefix race \
  --seconds 120 --resume-delay-ms 0 > "$SOUT" 2>&1 &
SIMPID=$!

for _ in $(seq 1 600); do
  grep -q "CHECK 5" "$SOUT" && break
  sleep 0.05
done

python3 - "$DB" "$HOLD_MS" "$GAP_MS" "$CYCLES" <<'PY' >> "$OUT" 2>&1 &
import sqlite3, sys, time
db, hold, gap, cycles = sys.argv[1], float(sys.argv[2]) / 1000, float(sys.argv[3]) / 1000, int(sys.argv[4])
con = sqlite3.connect(db, timeout=10, isolation_level=None)
con.execute("PRAGMA busy_timeout=10000")
stamp = time.strftime('%H:%M:%S')
for _ in range(cycles):
    try:
        con.execute("BEGIN IMMEDIATE")
        time.sleep(hold)
        con.execute("COMMIT")
    except sqlite3.OperationalError as ex:
        print(f"[lock] {ex}")
    time.sleep(gap)
con.close()
print(f"[lock] cycles {stamp} ~ {time.strftime('%H:%M:%S')}")
PY
LOCKPID=$!

wait $SIMPID
CODE=$?
kill $LOCKPID 2>/dev/null
wait $LOCKPID 2>/dev/null

{
  cat "$SOUT"
  echo
  echo "--- sim exit=$CODE ---"
  echo "--- server /health (after) ---"
  curl -s -m 10 "http://127.0.0.1:$HTTP/health"
  echo
  echo "--- server log: session resumed / transport closed / enter world ---"
  grep -E "session resumed|transport closed|enter world|websocket disconnected" "$SLOG" | tail -30
  echo "finishedAt: $(date '+%Y-%m-%d %H:%M:%S %z')"
} >> "$OUT"

echo "log: $OUT (sim exit=$CODE)"
grep -E "CHECK 7|SessionExpired|RESULT" "$OUT" | tail -6
exit $CODE
