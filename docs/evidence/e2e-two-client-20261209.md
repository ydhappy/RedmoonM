# 두 클라이언트 동시접속 E2E 검증 — 2026-12-09

개발표준 v1.1 §13 필수 시험 "두 실제 클라이언트의 동일 월드 상호작용" 중 지금까지 비어 있던
**두 클라이언트 동시 접속** 항목을 운영 서버(WSS 443)에 대해 수행한 결과다.
7개 검증 항목 전부 **PASS**(운영 2회 연속), 결함 후보 1건은 고치지 않고 아래에 재현 절차와 함께 보고한다.

## 1. 결론

| 항목 | 결과 | 실측 요약 (운영 1차 / 2차) |
|---|---|---|
| 1. A·B 로그인→캐릭터→월드 진입 | **PASS** | A entity=131 pos=134,128 · B entity=132 pos=128,128 / A entity=134 pos=137,128 · B entity=135 pos=136,128 |
| 2. A 화면에 B, B 화면에 A(entityId·좌표) | **PASS** | A가 B(id=132, 128,128)와 B가 A(id=131, 134,128)를 각각 엔티티로 수신 / id=135·id=134 |
| 3. A 이동 → B 스냅샷 좌표 변경 | **PASS** | 134,128→137,128 · A 자기 스냅샷 96ms, B 스냅샷 96ms / 137,128→140,128 · 96ms·96ms |
| 4. A 공격 → B 화면 몬스터 HP 감소 | **PASS** | 들늑대#107 HP 19→1, A CombatEvent 96ms, B 감지 191ms / HP 1→0(처치), 97ms·97ms |
| 5. A 채팅 → B 수신 | **PASS** | 채널 채팅 96ms / 99ms |
| 6. B 접속 끊김 → A 스냅샷에서 B 사라짐(EntityLeave) | **PASS** | 194ms 만에 사라짐, EntityLeave +201ms / 197ms, +201ms |
| 7. B resumeToken 재접속 → 같은 좌표 복귀·A에게 재가시 | **PASS** | enter 136,128 = 끊기 전 136,128, entity 132→133, A 재가시 확인 / 136,128 그대로, 135→136 |

- 실행: 2026-12-09 08:01:17~08:01:21, 08:01:24~08:01:28 (KST), 계정 `e2etwoa`/`e2etwob`, 채널 0
- 로그: `docs/evidence/e2e-two-client-20261209.log`, `docs/evidence/e2e-two-client-20261209-rerun.log`
- 서버 카운터(`/health`): 스냅샷 +49건, 재접속 +1건, packetErrors **0**, aoiEntered +21, aoiLeft +7

## 2. 환경

| 구분 | 값 |
|---|---|
| 게임 서버 | `wss://game-production-fce22038.up.railway.app/ws` (WSS 443, Railway) |
| 서버 버전 | `/health` → `version=0.2.0`, `phase=Online`, `aoiRadius=12`, `tickRate` 20 Hz, 스냅샷 10 Hz(`SnapshotEveryTicks=2`) |
| 배포 커밋 | **미확인** — 서버가 커밋 해시를 노출하지 않는다(`/health`는 version만 보고). 로컬 대조 서버는 `2ccff70` |
| 매니저 | `https://manager-production-2a35f30a.up.railway.app` (이번 시험에서는 사용하지 않음) |
| 검증 도구 | `tools/RedmoonM.ClientSim` (C#), 신규 시나리오 `--scenario two` |
| 시뮬레이터 소스 | 이 워크트리 `server-mvp` + 신규 `TwoClient.cs`, `Program.cs`의 `--url`/`--resume-delay-ms` 옵션 |
| 계정 | `e2etwoa` / `e2etwob` (자동 등록), 캐릭터 `e2etwochA` / `e2etwochB` |
| 실행 명령 | `scripts/verify_two_client.sh wss://game-production-fce22038.up.railway.app/ws e2etwo docs/evidence/e2e-two-client-20261209.log 240` |
| 검증 환경 특이사항 | 이 작업 환경에는 `/etc/passwd`가 없어 `dotnet build`가 NuGet 사용자 조회에서 실패한다. 같은 LangVersion(12)·ImplicitUsings 규칙으로 Roslyn `csc`로 `src/RedmoonM.Protocol` + `tools/RedmoonM.ClientSim`을 직접 컴파일해 실행했다(소스는 표준 `dotnet build` 대상과 동일). |

## 3. 시나리오 (`--scenario two`)

A와 B를 각각 별도 계정으로 접속시키고 아래 순서로 **순차 조율**하며 각 항목을 실측한다. 각 항목은
"무효 조건"(A가 그사이 사망/부활, AOI 밖으로 이동 등)이면 FAIL로 적지 않고 최대 4회 재측정한다.

1. **진입** — A 로그인→캐릭터 생성/선택→`EnterWorld`, 이어서 B. 첫 스냅샷 수신까지 확인.
2. **상호 가시성** — A 스냅샷에서 B의 entityId·좌표, B 스냅샷에서 A의 entityId·좌표. 서로 AOI(반경 12) 밖이면 A를 B 쪽으로 8타일씩 이동시켜 만나게 하고 그 사실을 기록.
3. **이동 전파** — A가 3타일 이동 요청 → A 자기 스냅샷 반영 시간과 B 스냅샷 반영 시간을 **보낸 시각 기준으로 동시에** 측정. 막힌 칸이면 8방향 재시도.
4. **전투 가시성** — A·B 두 화면에 모두 보이는 몬스터를 골라(둘 다 AOI 안) A가 사거리(3)까지 접근 후 1회 공격. A의 `CombatEvent`(데미지·남은 HP)와 B 스냅샷의 같은 몬스터 HP 감소를 대조. 몬스터가 없는 지점(부활 직후 등)이면 A가 최근 목격 위치로 이동, B가 따라간다.
5. **채팅** — A가 채널 채팅(scope=1) 전송 → B의 `ChatBroadcast` 수신(발신자 이름 일치 포함).
6. **이탈** — B 소켓 종료 → A 스냅샷에서 B의 entityId가 사라지는 시간과 `EntityLeave` 수신 여부. A가 그 사이 이동·사망하면 AOI 이탈과 구분되지 않으므로 무효 처리 후 재시도(재시도 시 B를 되붙인다).
7. **재접속(resume)** — B가 `resumeToken`으로 로그인 → (서버가 요구하면) 같은 캐릭터 `EnterWorld` → 복귀 좌표가 끊기 전 좌표와 같은지, entityId가 새로 발급되는지, A 스냅샷에 다시 나타나는지.

## 4. 운영 서버 실측 상세

### 1차 (`e2e-two-client-20261209.log`)
계정·캐릭터는 08:01 실행 전(07:54) 같은 시나리오의 예비 실행에서 이미 만들어졌고, 본 실행은 재사용했다
(`chars=1 created=False`).
```
[TWO] A LOGIN ok account=e2etwoa chars=1 created=False
[TWO] B LOGIN ok account=e2etwob chars=1 created=False
[TWO] A ENTER_WORLD entity=131 character=5 map=1 ch=0 pos=134,128 hp=85/120
[TWO] B ENTER_WORLD entity=132 character=6 map=1 ch=0 pos=128,128 hp=110/120
CHECK 1 PASS  online(ch) A=1 B=2
CHECK 2 PASS  A sees B: id=132 kind=0 name=e2etwochB pos=128,128 hp=111/120
              B sees A: id=131 kind=0 name=e2etwochA pos=134,128 hp=58/120
              A엔티티수=7  B엔티티수=10  A_snapshotBytes=337  B_snapshotBytes=459
CHECK 3 PASS  A 134,128→137,128; A 자기 스냅샷 96ms; B 스냅샷 96ms (총 97ms)
CHECK 4 PASS  monster=들늑대#107 at 134,128; dmg=18; hp 19→1; A CombatEvent 96ms; B 감지 191ms
CHECK 5 PASS  B 수신 e2etwochA(scope=1):"TWO-CHAT-080119-A2B" 96ms
CHECK 6 PASS  A(137,128)~B(136,128) 거리=1; 사라짐 194ms; EntityLeave +201ms; A 사망 0회
CHECK 7 PASS  resume login=True(캐릭터 재진입); enter 136,128 = 끊기 전 136,128
              entityId 132→133; A 재가시 확인; B hp 114
```

### 2차 (`e2e-two-client-20261209-rerun.log`, 같은 계정 재사용)
```
CHECK 1 PASS  A entity=134 pos=137,128 / B entity=135 pos=136,128
CHECK 2 PASS  A sees B id=135 / B sees A id=134
CHECK 3 PASS  137,128→140,128; 96ms / 96ms; B_snapshotBytes=337
CHECK 4 PASS  들늑대#107 hp 1→0 killed=True; A CombatEvent 97ms; B 감지 97ms
CHECK 5 PASS  99ms
CHECK 6 PASS  거리=4; 사라짐 197ms; EntityLeave +201ms
CHECK 7 PASS  enter 136,128 = 끊기 전 136,128; entity 135→136; A 재가시 확인
```

### 서버측 지표 (`/health`)
| 시점 | snapshotsSent | reconnects | packetErrors | aoiEntered | aoiLeft | connections |
|---|---|---|---|---|---|---|
| 1차 전 (08:01:17) | 73 | 2 | 0 | 49 | 10 | 0 |
| 1차 후 (08:01:21) | 122 | 3 | 0 | 70 | 17 | 0 |
| 2차 후 (08:01:28) | 160 | 4 | 0 | 86 | 20 | 0 |

- 전후 모두 `onlinePlayers=0`, `connections=0` — 검증 세션만 붙었고 종료 후 정리됨.
- `reconnects`가 회차마다 +1 — resume 1회가 서버 지표로도 잡힌다.

## 5. 발견 사항 (수정하지 않음)

### 5-1. [결함 후보, 간헐] close 직후 resume 하면 "로그인 성공" 뒤 모든 요청이 `SessionExpired`

- **증상**: 소켓이 끊긴 직후(수 ms 내) `resumeToken`으로 다시 붙으면 `LoginResult`는 `success=true`
  ("세션을 이어갑니다…")로 오는데, 그 연결에서 보내는 모든 요청이
  `ERROR SessionExpired "먼저 로그인해 주세요"`로 거부된다. 클라이언트는 성공 응답만 보고는 복구할 수 없다.
- **재현**: 로컬 서버(`2ccff70`, `http://127.0.0.1:5656/ws`)에서 `--scenario two` 실행 중
  B 소켓 close 직후 곧바로 resume 하는 경로(6번 항목 재시도)에서 2회 관측(07:55경, 08:00:09경).
  발췌는 `docs/evidence/e2e-two-client-20261209-local-race.log` 에 남겼다:
  ```
  [B] CLOSE (소켓 종료)
  [TWO] 검증 무효 → B를 다시 붙여 재시도
  [B] CONNECT ws://127.0.0.1:5656/ws
  [TWO] B 재접속 OK entity=114 pos=128,140
  [B] ERROR SessionExpired 먼저 로그인해 주세요 (related=Move)   ← 이후 반복
  ```
  같은 증상이 `related=EnterWorld`(07:47 로컬 실행)로도 1회 나왔다.
- **기대값**: resume 로그인이 성공하면 그 세션으로 요청이 처리되어야 하고, 실패면 실패로 명시해야 한다.
- **실측값**: 로그인 성공 응답 + 전 요청 `SessionExpired`(ErrorCode.SessionExpired), 세션 사용 불가.
- **추정 원인(미확정)**: `GameCore.TryResume`(GameCore.cs:255 부근)이 `warm` 하지 않은 세션(직전 close 처리와
  경합하는 시점)을 그대로 재부착하고 성공을 돌려주는 사이, 이전 연결의 close 처리(`OnTransportClosed`)가
  `session.Close()`를 호출해 `IsClosed=true`가 되면 `ClientLink.RequireSession`이 전부 거부한다.
  정확한 경합 지점은 코드 수정 없이는 확정하지 않았다.
- **조치**: 서버 코드는 고치지 않았다. 시뮬레이터만 resume 직후 `Ping`으로 세션 응답을 확인하고,
  무응답이면 새 로그인으로 우회하도록 했다(운영 1·2차는 250ms 간격 resume 으로 정상 경로만 사용).
- **참고**: 정상 경로(운영 서버, close 후 250ms)에서는 4회 중 4회 모두 정상 복귀했다.

### 5-2. [설계 관찰, 결함 아님] 1레벨 캐릭터가 시작 지점 몬스터에게 계속 사망

- 시작 마을(몬스터 링 안)에서 2클라이언트를 세워 두면 수 초 내 HP가 0이 되고, 부활 지점(맵 중앙)으로
  이동한다. 부활 지점에는 몬스터가 없어 그 뒤로는 안정적이다.
- 이 때문에 6·7번 항목은 "끊기 직전 A가 살아 있고 같은 자리에 있음"을 확인한 뒤 측정하도록 만들었고,
  무효가 되면 재시도한다(운영 2회는 모두 1회 시도에 유효).
- 검증 결과에는 영향 없음. 다만 부활 좌표(맵 중앙)와 시작 좌표(마을)가 달라 두 지점의 몬스터 분포가
  다르다는 점은 테스트 설계 시 고려해야 한다.

## 6. 미확인 / 한계

- **배포 커밋 미확인**: 운영 서버가 커밋 해시를 제공하지 않아, 배포본이 로컬 `2ccff70`과 같은지 확정하지 못했다(버전 0.2.0만 확인).
- **실기기 2대가 아니라 프로토콜 클라이언트 2개**: `RedmoonM.ClientSim`의 두 세션을 같은 WSS 경로(`/ws`)로 붙였다. 안드로이드 앱의 네트워크 계층과 같은 프레임/오피코드를 쓰지만, 실제 단말 2대·모바일 네트워크 절체·앱 생명주기는 이 시험 범위가 아니다.
- **채널 0만, 짧은 세션(각 4초 내외)**: 다른 채널·장시간 세션·다수 동시 접속 부하는 다루지 않았다(2클라이언트 규모).
- **동일 IP**: 두 클라이언트가 같은 Railway 진입점을 통해 접속했다(서버는 IP 단위 제한을 두지 않음).
- **PvP·파티·길드 등 사회 기능 상호작용**: 이번 7개 항목에는 포함되지 않았다(`--scenario full`이 별도 커버).

## 7. 재현

```sh
# 운영 서버 (7개 항목, 로그 파일에 /health 전후 스냅샷 포함)
scripts/verify_two_client.sh wss://game-production-fce22038.up.railway.app/ws e2etwo \
  docs/evidence/e2e-two-client-$(date +%Y%m%d).log 240

# 로컬 서버 (같은 워크트리에서 호스트를 띄운 뒤)
scripts/verify_two_client.sh ws://127.0.0.1:5556/ws twolocal /tmp/two-local.log 120
```

- 시뮬레이터 직접 실행: `dotnet tools/RedmoonM.ClientSim/bin/Release/net8.0/RedmoonM.ClientSim.dll --url wss://…/ws --scenario two --prefix e2etwo --seconds 240`
- 옵션: `--url`(ws/wss 전체 주소), `--resume-delay-ms`(기본 250, 0이면 close 직후 즉시 재접속 — 5-1 재현용)
- 종료 코드 0 = 7/7 PASS.

## 8. 변경 파일

- `tools/RedmoonM.ClientSim/TwoClient.cs` (신규) — `--scenario two` 구현과 두 피어 상태 수집
- `tools/RedmoonM.ClientSim/Program.cs` — `--url`, `--resume-delay-ms`, `two` 시나리오 진입
- `tools/RedmoonM.ClientSim/Reconnect.cs` — WebSocket 연결에 `--url` 전달
- `scripts/verify_two_client.sh` (신규) — 실행 + `/health` 전후 기록
- `docs/evidence/e2e-two-client-20261209.log`, `docs/evidence/e2e-two-client-20261209-rerun.log`
- `docs/evidence/e2e-two-client-20261209-local-race.log` — 5-1 결함 관측 발췌
