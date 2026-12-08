#!/usr/bin/env bash
# 서버 재시작 복원 시험 (표준 SV-30 / §13 "서버가 재시작되어도 승인된 영속 상태가 유지되어야 한다")
#
# 절차
#   1) 빈 DB 로 서버 기동 → MVP 스모크(캐릭터 생성·이동·상점 구매/판매·퀘스트 수락)
#   2) 클라이언트를 닫고 2초 대기(마지막 영속화) → DB 덤프(before)
#   3) 서버를 kill -9 로 강제 종료(정상 종료 훅 없음)
#   4) 같은 DB 로 재기동 → verify 시나리오로 로그인·입장 → DB 덤프(after)
#   5) before/after 를 필드 단위로 비교해 PASS/FAIL 출력
#
# 사용법: bash scripts/restore-test.sh   (저장소 루트에서)
set -uo pipefail
cd "$(dirname "$0")/.." || exit 2
. /workspace/env.sh >/dev/null 2>&1

PORT=5855
LOGIN_PORT=5854
HTTP_PORT=5856
DB=/tmp/redmoon-restore.db
LOG=/tmp/redmoon-restore-server.log
DUMP_BEFORE=/tmp/redmoon-restore-before.json
DUMP_AFTER=/tmp/redmoon-restore-after.json
EVIDENCE=${EVIDENCE:-docs/evidence/restore-$(date +%Y%m%d-%H%M%S).log}

HOST_DLL=src/RedmoonM.Host/bin/Release/net8.0/RedmoonM.Host.dll
SIM=tools/RedmoonM.ClientSim/bin/Release/net8.0/RedmoonM.ClientSim.dll
mkdir -p "$(dirname "$EVIDENCE")"

exec > >(tee "$EVIDENCE") 2>&1
echo "# 서버 재시작 복원 시험 (kill -9 → 재기동)"
echo "# 시각: $(date -Is), DB: $DB"

rm -f "$DB" "$DB-wal" "$DB-shm" "$DUMP_BEFORE" "$DUMP_AFTER"

start_server() {
  : > "$LOG"   # 이전 실행 로그를 비워 "리스너 준비" 대기가 새 기동을 기다리게 한다
  Game__SeedProfile=mvp Game__Port=$PORT Game__LoginPort=$LOGIN_PORT \
  Game__DatabasePath="$DB" Game__InternalKey=dev Game__StartingGold=1000 \
  Urls=http://127.0.0.1:$HTTP_PORT \
    dotnet "$HOST_DLL" --contentRoot "$PWD/src/RedmoonM.Host" >> "$LOG" 2>&1 &
  SRV_PID=$!
  for _ in $(seq 1 40); do
    grep -q "TCP game listener" "$LOG" 2>/dev/null && break
    sleep 0.5
  done
  sleep 1
}

stop_server_hard() {
  kill -9 "$SRV_PID" 2>/dev/null
  wait "$SRV_PID" 2>/dev/null
  sleep 1
}

cleanup() { kill -9 "${SRV_PID:-0}" 2>/dev/null; }
trap cleanup EXIT

dump_db() {
  python3 - "$DB" "$1" <<'PY'
import json, sqlite3, sys
db_path, out = sys.argv[1], sys.argv[2]
con = sqlite3.connect(db_path)
con.row_factory = sqlite3.Row
data = {"characters": [], "inventory": [], "quests": [], "idempotency": []}
for row in con.execute('SELECT Id, Name, Class, Level, Exp, Hp, MaxHp, Mp, MaxMp, Gold, X, Y FROM characters'):
    data["characters"].append(dict(row))
for row in con.execute('SELECT c.Name AS Character, i.Code AS ItemCode, inv.Quantity, inv.EquipSlot '
                       'FROM inventory inv JOIN characters c ON c.Id = inv.CharacterId '
                       'JOIN items i ON i.Id = inv.ItemId ORDER BY i.Code'):
    data["inventory"].append(dict(row))
for row in con.execute('SELECT c.Name AS Character, q.QuestId, q.Progress, q.State FROM quest_progress q '
                       'JOIN characters c ON c.Id = q.CharacterId ORDER BY q.QuestId'):
    data["quests"].append(dict(row))
for row in con.execute('SELECT CharacterId, RequestKey, Kind, ResultHash FROM economy_idempotency ORDER BY RequestKey'):
    data["idempotency"].append(dict(row))
json.dump(data, open(out, "w"), ensure_ascii=False, indent=2)
print(f"  dumped {len(data['characters'])} character(s), {len(data['inventory'])} inventory row(s), "
      f"{len(data['quests'])} quest row(s), {len(data['idempotency'])} idempotency key(s) -> {out}")
PY
}

echo
echo "== 1) 서버 기동(빈 DB) =="
start_server
grep -E "seed profile mvp|TCP game listener" "$LOG" | sed 's/^ *//'

echo
echo "== 2) MVP 스모크: 캐릭터 생성·이동·상점·퀘스트 =="
dotnet "$SIM" --port $PORT --login-port $LOGIN_PORT --scenario mvp --seconds 40 --prefix rst \
  | grep -E "CHARACTER created|ENTER_WORLD|bought|sold|quest 9001|MVP SCENARIO DONE|RESULT" | sed 's/^/  /'
SMOKE_RC=${PIPESTATUS[0]}
sleep 2

echo
echo "== 3) 강제 종료 전 DB 상태(before) =="
dump_db "$DUMP_BEFORE"

echo
echo "== 4) 서버 kill -9 =="
stop_server_hard
echo "  server pid=$SRV_PID killed -9"
grep -c "Application is shutting down" "$LOG" | sed 's/^/  graceful shutdown lines: /'

echo
echo "== 5) 같은 DB 로 재기동 =="
start_server
grep -E "schema upgrade applied|TCP game listener" "$LOG" | tail -2 | sed 's/^ *//'

echo
echo "== 6) 재기동 후 로그인·입장(verify) =="
dotnet "$SIM" --port $PORT --login-port $LOGIN_PORT --scenario verify --seconds 20 --prefix rst \
  | grep -E "VERIFY|RESULT" | sed 's/^/  /'
VERIFY_RC=${PIPESTATUS[0]}

echo
echo "== 7) 재기동 후 DB 상태(after) =="
dump_db "$DUMP_AFTER"

echo
echo "== 8) before/after 비교 =="
python3 - "$DUMP_BEFORE" "$DUMP_AFTER" <<'PY'
import json, sys
before = json.load(open(sys.argv[1]))
after = json.load(open(sys.argv[2]))
failures = 0

def check(label, b, a):
    global failures
    ok = b == a
    print(f"  [{'ok' if ok else 'FAIL'}] {label}: before={b} after={a}")
    if not ok:
        failures += 1

fields = ["Name", "Class", "Level", "Exp", "Gold", "X", "Y"]
bc = {c["Name"]: c for c in before["characters"]}
ac = {c["Name"]: c for c in after["characters"]}
check("캐릭터 목록", sorted(bc), sorted(ac))
for name in sorted(bc):
    if name not in ac:
        continue
    for f in fields:
        check(f"{name}.{f}", bc[name][f], ac[name][f])

check("소지품", before["inventory"], after["inventory"])
check("퀘스트 진행", before["quests"], after["quests"])
check("멱등성 키", [(i["RequestKey"], i["Kind"]) for i in before["idempotency"]],
      [(i["RequestKey"], i["Kind"]) for i in after["idempotency"]])

print(f"  결과: {'PASS' if failures == 0 else 'FAIL'} (불일치 {failures}건)")
sys.exit(0 if failures == 0 else 1)
PY
COMPARE_RC=$?

echo
echo "== 결과: smoke=$SMOKE_RC verify=$VERIFY_RC compare=$COMPARE_RC =="
echo "# 증거 파일: $EVIDENCE"
[ "$SMOKE_RC" -eq 0 ] && [ "$VERIFY_RC" -eq 0 ] && [ "$COMPARE_RC" -eq 0 ]
