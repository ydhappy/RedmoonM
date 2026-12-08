#!/bin/sh
# 통합 검증 1/2: 로그인(5554)·게임(5555)·매니저(8080)를 띄우고
# TCP/WebSocket 전체 시나리오와 매니저 밴 흐름을 확인한다. 결과는 /workspace/run/logs 에 남는다.
set -u
export DOTNET_SYSTEM_GLOBALIZATION_INVARIANT=1
RUN=/workspace/run
LOG=$RUN/logs
rm -rf "$LOG"; mkdir -p "$LOG"
rm -f "$RUN/redmoon.db" "$RUN/redmoon.db-wal" "$RUN/redmoon.db-shm"

cd /workspace/work/redmoon/repo
export Game__DatabasePath="$RUN/redmoon.db"
export Game__StartingGold=20000
export Game__BindAddress=127.0.0.1
export Game__InternalKey=dev-internal-key-change-me
export Manager__BackupDirectory="$RUN/backups"
export Game__HostBaseUrl=http://127.0.0.1:5556
export ASPNETCORE_ENVIRONMENT=Development
DOTNET=/workspace/.dotnet/dotnet
SIM="$DOTNET tools/RedmoonM.ClientSim/bin/Release/net8.0/RedmoonM.ClientSim.dll"

$DOTNET src/RedmoonM.Host/bin/Release/net8.0/RedmoonM.Host.dll --contentRoot /workspace/work/redmoon/repo/src/RedmoonM.Host --urls http://127.0.0.1:5556 > "$LOG/host.log" 2>&1 &
HOST_PID=$!
$DOTNET src/RedmoonM.Manager/bin/Release/net8.0/RedmoonM.Manager.dll --contentRoot /workspace/work/redmoon/repo/src/RedmoonM.Manager --urls http://127.0.0.1:8080 > "$LOG/manager.log" 2>&1 &
MANAGER_PID=$!

for i in $(seq 1 40); do
  if curl -s --noproxy '*' http://127.0.0.1:5556/health >/dev/null 2>&1 && curl -s --noproxy '*' http://127.0.0.1:8080/health >/dev/null 2>&1; then break; fi
  sleep 1
done

echo "=== 1. TCP 전체 시나리오 (로그인서버 5554 → 게임 5555) ==="
$SIM --host 127.0.0.1 --port 5555 --login-port 5554 --scenario full --seconds 40 > "$LOG/sim-tcp.log" 2>&1
echo "exit=$?"
tail -45 "$LOG/sim-tcp.log"

echo
echo "=== 2. WebSocket 전체 시나리오 (로그인서버 5554 → ws://127.0.0.1:5556/ws) ==="
$SIM --host 127.0.0.1 --ws --ws-port 5556 --login-port 5554 --scenario full --seconds 40 --prefix wss > "$LOG/sim-ws.log" 2>&1
echo "exit=$?"
tail -45 "$LOG/sim-ws.log"

echo
echo "=== 3. 매니저: 로그인 → 지급 → 감사로그 → 밴 → 접속거부 ==="
TOKEN=$(curl -s --noproxy '*' -X POST http://127.0.0.1:8080/api/login -H 'Content-Type: application/json' \
  -d '{"name":"admin","password":"redmoon-admin"}' | python3 -c 'import sys,json;print(json.load(sys.stdin).get("token",""))')
echo "token_ok=$([ -n "$TOKEN" ] && echo yes || echo no)"

echo "--- 지급 전 캐릭터 ---"
curl -s --noproxy '*' "http://127.0.0.1:8080/api/characters?q=simch01" -H "Authorization: Bearer $TOKEN" | head -c 400; echo

echo "--- 지급 (골드 12345 + ash_dust 2) ---"
curl -s --noproxy '*' -X POST http://127.0.0.1:8080/api/grant -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"characterName":"simch01","itemCode":"ash_dust","quantity":2,"gold":12345,"reason":"통합검증 지급"}'; echo

echo "--- 감사 로그 ---"
curl -s --noproxy '*' "http://127.0.0.1:8080/api/audit?limit=5" -H "Authorization: Bearer $TOKEN" | head -c 900; echo

echo "--- 밴 ---"
ACCOUNT_ID=$(curl -s --noproxy '*' "http://127.0.0.1:8080/api/accounts?q=sim01" -H "Authorization: Bearer $TOKEN" \
  | python3 -c 'import sys,json;rows=json.load(sys.stdin);print(rows[0]["id"] if rows else 0)')
echo "account_id=$ACCOUNT_ID"
curl -s --noproxy '*' -X POST "http://127.0.0.1:8080/api/accounts/$ACCOUNT_ID/ban" -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"reason":"통합검증 차단"}'; echo

echo "--- 밴 후 재접속 시도 (거부되어야 함) ---"
$SIM --host 127.0.0.1 --port 5555 --login-port 5554 --login-server --seconds 3 --prefix sim > "$LOG/sim-banned.log" 2>&1
grep -E "LOGIN|LOGIN_SERVER|SUMMARY" "$LOG/sim-banned.log" | head -8

echo
echo "--- 감사 로그 개수/체인 ---"
curl -s --noproxy '*' "http://127.0.0.1:8080/api/audit?limit=3" -H "Authorization: Bearer $TOKEN" | head -c 600; echo

kill $MANAGER_PID $HOST_PID 2>/dev/null
wait $MANAGER_PID $HOST_PID 2>/dev/null
echo
echo "=== 호스트 로그 (마지막 25줄) ==="
tail -25 "$LOG/host.log"
