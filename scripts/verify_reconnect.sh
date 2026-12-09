#!/bin/sh
# 재접속 회귀 검증: 서버 기동 → TCP/WSS 각각 10회 끊기/재접속
set -u
export DOTNET_SYSTEM_GLOBALIZATION_INVARIANT=1
RUN=/workspace/run; LOG=$RUN/logs-reconnect; rm -rf "$LOG"; mkdir -p "$LOG"
rm -f "$RUN/eldarn.db" "$RUN/eldarn.db-wal" "$RUN/eldarn.db-shm"
cd "$(dirname "$0")/.."
ROOT=$(pwd)
export Game__DatabasePath="$RUN/eldarn.db"
export Game__StartingGold=20000
export Game__BindAddress=127.0.0.1
export Game__InternalKey=dev-internal-key-change-me
export Game__HostBaseUrl=http://127.0.0.1:5556
export ASPNETCORE_ENVIRONMENT=Development
DOTNET=/workspace/.dotnet/dotnet
SIM="$DOTNET tools/Eldarn.ClientSim/bin/Release/net8.0/Eldarn.ClientSim.dll"
$DOTNET src/Eldarn.Host/bin/Release/net8.0/Eldarn.Host.dll --contentRoot "$ROOT/src/Eldarn.Host" --urls http://127.0.0.1:5556 > "$LOG/host.log" 2>&1 &
HOST_PID=$!
for i in $(seq 1 30); do curl -s --noproxy '*' http://127.0.0.1:5556/health >/dev/null 2>&1 && break; sleep 1; done

echo "=== TCP 10회 끊기/재접속 ==="
$SIM --host 127.0.0.1 --port 5555 --login-port 5554 --scenario reconnect --reconnects 10 --prefix rct 2>&1 | tail -16
echo
echo "=== WSS 10회 끊기/재접속 ==="
$SIM --host 127.0.0.1 --ws --ws-port 5556 --login-port 5554 --scenario reconnect --reconnects 10 --prefix rcw 2>&1 | tail -16
echo
echo "=== 서버 지표 ==="
curl -s --noproxy '*' http://127.0.0.1:5556/health; echo
kill $HOST_PID 2>/dev/null; wait $HOST_PID 2>/dev/null
