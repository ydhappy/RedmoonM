#!/bin/sh
# 통합 검증 2/3: GM 명령(//) 실제 실행 + 매니저 신규 화면 API + 감사 체인 검증
set -u
export DOTNET_SYSTEM_GLOBALIZATION_INVARIANT=1
RUN=/workspace/run; LOG=$RUN/logs-gm; rm -rf "$LOG"; mkdir -p "$LOG"
rm -f "$RUN/redmoon.db" "$RUN/redmoon.db-wal" "$RUN/redmoon.db-shm"
cd /workspace/work/redmoon/repo
export Game__DatabasePath="$RUN/redmoon.db"
export Game__StartingGold=20000
export Game__BindAddress=127.0.0.1
export Game__InternalKey=dev-internal-key-change-me
export Game__HostBaseUrl=http://127.0.0.1:5556
export Game__GmAccountNames__0=gmsim01
export ASPNETCORE_ENVIRONMENT=Development
DOTNET=/workspace/.dotnet/dotnet
SIM="$DOTNET tools/RedmoonM.ClientSim/bin/Release/net8.0/RedmoonM.ClientSim.dll"
$DOTNET src/RedmoonM.Host/bin/Release/net8.0/RedmoonM.Host.dll --contentRoot /workspace/work/redmoon/repo/src/RedmoonM.Host --urls http://127.0.0.1:5556 > "$LOG/host.log" 2>&1 &
HOST_PID=$!
$DOTNET src/RedmoonM.Manager/bin/Release/net8.0/RedmoonM.Manager.dll --contentRoot /workspace/work/redmoon/repo/src/RedmoonM.Manager --urls http://127.0.0.1:8080 > "$LOG/manager.log" 2>&1 &
MANAGER_PID=$!
for i in $(seq 1 30); do
  curl -s --noproxy '*' http://127.0.0.1:5556/health >/dev/null 2>&1 && curl -s --noproxy '*' http://127.0.0.1:8080/health >/dev/null 2>&1 && break
  sleep 1
done

echo "=== GM 계정으로 명령 실행 (ClientSim --gm) ==="
$SIM --host 127.0.0.1 --port 5555 --login-port 5554 --login-server --seconds 20 --prefix gmsim \
  --gm "//stat" \
  --gm "//give gmsimch01 ash_dust 5 GM검증 지급" \
  --gm "//gold gmsimch01 1234 GM검증 골드" \
  --gm "//spawn 1 2" \
  --gm "//char gmsimch01" \
  --gm "//reload seed" \
  --gm "//ban gmsimch01 0 자기차단시도" \
  --gm "//unknown" 2>&1 | grep -E "GM>|GM<|RESULT|SUMMARY" | head -30

echo
echo "=== 매니저: 로그인 + 온라인/카탈로그/몬스터/점검/운영자/감사체인 ==="
TOKEN=$(curl -s --noproxy '*' -X POST http://127.0.0.1:8080/api/login -H 'Content-Type: application/json' \
  -d '{"name":"admin","password":"redmoon-admin"}' | python3 -c 'import sys,json;print(json.load(sys.stdin).get("token",""))')
echo "token_ok=$([ -n "$TOKEN" ] && echo yes || echo no)"

echo "--- /api/online ---"
curl -s --noproxy '*' "http://127.0.0.1:8080/api/online" -H "Authorization: Bearer $TOKEN" | head -c 500; echo
echo "--- /api/catalog/items?q=spear ---"
curl -s --noproxy '*' "http://127.0.0.1:8080/api/catalog/items?q=spear" -H "Authorization: Bearer $TOKEN" | head -c 400; echo
echo "--- /api/catalog/items/wp_spear_01 (강화표/드랍) ---"
curl -s --noproxy '*' "http://127.0.0.1:8080/api/catalog/items/wp_spear_01" -H "Authorization: Bearer $TOKEN" | head -c 500; echo
echo "--- /api/monsters ---"
curl -s --noproxy '*' "http://127.0.0.1:8080/api/monsters" -H "Authorization: Bearer $TOKEN" | head -c 400; echo
echo "--- /api/operators ---"
curl -s --noproxy '*' "http://127.0.0.1:8080/api/operators" -H "Authorization: Bearer $TOKEN" | head -c 400; echo
echo "--- /api/audit/verify ---"
curl -s --noproxy '*' "http://127.0.0.1:8080/api/audit/verify" -H "Authorization: Bearer $TOKEN"; echo
echo "--- 감사 로그(GM 명령) ---"
curl -s --noproxy '*' "http://127.0.0.1:8080/api/audit?limit=6" -H "Authorization: Bearer $TOKEN" | head -c 900; echo

echo "--- 점검 상태 전환: DRAINING ---"
curl -s --noproxy '*' -X POST http://127.0.0.1:8080/api/phase -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{"phase":"Draining"}'; echo
echo "--- DRAINING 중 신규 로그인(거부되어야 함) ---"
$SIM --host 127.0.0.1 --port 5555 --login-port 5554 --login-server --seconds 3 --prefix drainsim 2>&1 | grep -E "LOGIN_SERVER fail|LOGIN fail|RESULT" | head -4
echo "--- ONLINE 복귀 ---"
curl -s --noproxy '*' -X POST http://127.0.0.1:8080/api/phase -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{"phase":"Online"}'; echo

kill $MANAGER_PID $HOST_PID 2>/dev/null; wait $MANAGER_PID $HOST_PID 2>/dev/null
