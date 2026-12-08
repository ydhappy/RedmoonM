#!/bin/sh
# 부하 검증: 100 클라이언트 × 30초 (TCP, 로컬)
set -u
export DOTNET_SYSTEM_GLOBALIZATION_INVARIANT=1
RUN=/workspace/run; LOG=$RUN/logs-load; rm -rf "$LOG"; mkdir -p "$LOG"
rm -f "$RUN/load.db" "$RUN/load.db-wal" "$RUN/load.db-shm"
cd /workspace/work/redmoon/repo
export Game__DatabasePath="$RUN/load.db"
export Game__BindAddress=127.0.0.1
export Game__InternalKey=dev-internal-key-change-me
export Game__HostBaseUrl=http://127.0.0.1:5556
DOTNET=/workspace/.dotnet/dotnet
SIM="$DOTNET tools/RedmoonM.ClientSim/bin/Release/net8.0/RedmoonM.ClientSim.dll"
$DOTNET src/RedmoonM.Host/bin/Release/net8.0/RedmoonM.Host.dll --contentRoot /workspace/work/redmoon/repo/src/RedmoonM.Host --urls http://127.0.0.1:5556 > "$LOG/host.log" 2>&1 &
HOST_PID=$!
for i in $(seq 1 40); do curl -s --noproxy '*' http://127.0.0.1:5556/health >/dev/null 2>&1 && break; sleep 1; done
BEFORE=$(curl -s --noproxy '*' http://127.0.0.1:5556/metrics | grep -E "^redmoon_frames_(in|out)_total" | tr '\n' ' ')
echo "before: $BEFORE"
$SIM --host 127.0.0.1 --port 5555 --clients 100 --seconds 30 --prefix load --quiet > "$LOG/sim.log" 2>&1
echo "sim_exit=$?"
tail -6 "$LOG/sim.log"
AFTER=$(curl -s --noproxy '*' http://127.0.0.1:5556/metrics | grep -E "^redmoon_(frames|errors|tps|players)" | tr '\n' ' ')
echo "after: $AFTER"
curl -s --noproxy '*' http://127.0.0.1:5556/health; echo
kill $HOST_PID 2>/dev/null; wait $HOST_PID 2>/dev/null
