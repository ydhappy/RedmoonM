#!/bin/sh
# 두 클라이언트 동시접속 E2E(개발표준 v1.1 §13) — ClientSim `--scenario two` 를 지정한 서버에 돌리고
# 서버 /health 스냅샷과 함께 한 파일로 남긴다.
#
# 사용법: scripts/verify_two_client.sh [ws-url] [account-prefix] [out-log] [seconds]
#   예) scripts/verify_two_client.sh wss://game-production-fce22038.up.railway.app/ws e2etwo \
#         docs/evidence/e2e-two-client-20261209.log 240
#   예) scripts/verify_two_client.sh ws://127.0.0.1:5556/ws twolocal /tmp/two-local.log 120
set -u

DOTNET=${DOTNET:-/workspace/.dotnet/dotnet}
SIM=${SIM:-tools/RedmoonM.ClientSim/bin/Release/net8.0/RedmoonM.ClientSim.dll}
export DOTNET_SYSTEM_GLOBALIZATION_INVARIANT=1

URL=${1:-wss://game-production-fce22038.up.railway.app/ws}
PREFIX=${2:-e2etwo}
OUT=${3:-docs/evidence/e2e-two-client-$(date +%Y%m%d).log}
BUDGET=${4:-240}

# ws(s)://host/ws → http(s)://host (health 확인용)
HTTP=$(printf '%s' "$URL" | sed -e 's#^wss://#https://#' -e 's#^ws://#http://#' -e 's#/ws$##')

{
  echo "=== 두 클라이언트 동시접속 E2E (개발표준 v1.1 §13) ==="
  echo "startedAt: $(date '+%Y-%m-%d %H:%M:%S %z')"
  echo "url: $URL"
  echo "accountPrefix: $PREFIX"
  echo "simulator: $SIM"
  echo
  echo "--- server /health (before) ---"
  curl -s -m 20 "$HTTP/health"
  echo
  echo
  echo "--- simulator output ---"
} > "$OUT"

"$DOTNET" "$SIM" --url "$URL" --scenario two --prefix "$PREFIX" --seconds "$BUDGET" >> "$OUT" 2>&1
CODE=$?

{
  echo
  echo "---"
  echo "sim exit=$CODE"
  echo "--- server /health (after) ---"
  curl -s -m 20 "$HTTP/health"
  echo
  echo "finishedAt: $(date '+%Y-%m-%d %H:%M:%S %z')"
} >> "$OUT"

echo "log: $OUT (exit=$CODE)"
exit $CODE
