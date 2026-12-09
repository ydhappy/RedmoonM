# 재접속(resume) 경합 결함 5-1 — 재현·원인·수정·검증 (2026-12-09)

소켓이 끊긴 **직후(수 ms)** `resumeToken` 으로 재접속하면 `LoginResult` 는 "세션을 이어갑니다"로
**성공**을 돌려주는데, 그 연결의 모든 요청이 `ERROR SessionExpired "먼저 로그인해 주세요"` 로
거부되던 결함이다. 두 클라이언트 E2E 중 발견됐고, 이번에 원인을 특정해 고치고 회귀 테스트로 막았다.

## 1. 원인 (코드 경로)

`GameCore.OnTransportClosed(session, transport)` 는

1. `ReferenceEquals(session.Transport, transport)` 로 "이 통지가 지금 붙어 있는 링크의 것인가" 를 확인하고,
2. `PersistBeforeLeaving` (SQLite 동기 쓰기, 수 ms) → `LeaveWorld` → `_byAccount.TryRemove` →
   `session.LastSeen = now` → `session.Close()` 로 **세션을 닫는다**.

확인(1)과 종료(2)가 한 임계 구역이 아니었다. 그 사이에 새 연결의 `TryResume` 이

- `_byToken` 에서 같은 세션을 찾아 (아직 만료 전) `Reattach(newTransport)` 로 전송을 갈아 끼우고
  `IsClosed = false` 로 되살린 뒤,
- `LoginResult(true, "세션을 이어갑니다")` 를 돌려준다.

그러면 뒤이어 진행된 (2)가 **방금 되살린 세션**을 월드에서 빼고 `_byAccount` 에서 지우고
`session.Close()` 로 다시 닫는다. `ClientLink.RequireSession` 은 `session.IsClosed` 이면
`SessionExpired` 를 응답하므로, 클라이언트는 "성공" 응답을 받고도 쓸 수 없는 세션을 들고 있게 된다.

부수 경로도 같은 뿌리다: `GameSession.BindLink` 가 **예전 링크 정리(소켓 닫기)를 새 전송 설치보다
먼저** 호출해서, 그 close 통지가 동기로 돌아오면 "아직 내 전송" 으로 보여 재부착 도중의 세션을
월드에서 걷어냈다(관측된 `related=EnterWorld` 실패).

증거(수정 전, 서버 로그):
`session resumed account=rbeforeb inWorld=True` **직후에** `transport closed account=rbeforeb`.

## 2. 수정

- `GameSession.LifecycleGate` 추가 — 연결 수명(전송 교체·종료 처리) 전용 잠금. 잠금 순서는
  `LifecycleGate → worldGate` 한 방향뿐이다(`worldGate` 를 잡은 채 이 게이트를 잡는 경로 없음).
- `GameCore.OnTransportClosed` — **확인부터 `Close()` 까지 전체**를 게이트 안에서 수행.
- `GameCore.TryResume` — 만료 확인·재부착·색인 재등록을 게이트 안에서 수행하고, 게이트를 기다리는
  사이 만료 정리가 토큰을 회수했는지 `_byToken` 을 다시 읽어 확인.
- `GameCore.PruneExpiredSessions` — 만료 판정과 회수를 게이트 안에서 원자로.
- `GameCore.KickAccount` / `Disconnect` — 운영자 종료도 같은 게이트로 직렬화.
- `GameSession.BindLink` — 새 전송을 **먼저** 설치하고 예전 링크 정리는 그 뒤에 호출.

결과적으로 두 순서 모두 "성공 = 바로 쓸 수 있음" 이 된다.

| 순서 | 결과 |
| --- | --- |
| resume 이 먼저 | 재부착 완료(월드 유지) → 뒤이은 close 통지는 전송이 바뀌어 있어 무시 |
| close 가 먼저 | 종료가 끝까지 진행(월드 퇴장·좌표 저장) → resume 은 **닫힌 세션을 되살려** "캐릭터를 다시 진입해 주세요" 를 돌려주고, `EnterWorld` 가 정상 동작 |

## 3. 재현 (수정 전)

### 3.1 단위 재현 — `tests/RedmoonM.Tests/ResumeRaceTests.cs` (수정 전 코드에서 실행)

```
Failed Resume_while_the_close_is_persisting_still_gives_a_usable_session [1 s]
   while persisting: resume succeeded but the session is closed (SessionExpired for every request)
Failed Resume_that_retires_a_link_which_reports_its_close_synchronously_keeps_the_world_entry [71 ms]
   재부착 중 예전 링크의 close 가 월드 진입을 걷어냈다
Passed Resume_right_after_close_leaves_a_session_the_next_request_is_accepted_on [161 ms]
```

- 결정론 재현: 테스트가 SQLite 쓰기 락(`BEGIN IMMEDIATE`)을 잡아 close 처리의 `PersistBeforeLeaving`
  을 세워 두고 그 사이 resume 한다(실서버에서 close 처리가 수 ms 걸리는 창과 같은 조건).
- 로그: `docs/evidence/resume-race-unit-before-20261209.log`

### 3.2 실서버 두 클라이언트 E2E 재현 (수정 전, `4fffc43`)

로컬에서는 close 처리가 1ms 미만이라 `--resume-delay-ms 0` 만으로는 재현되지 않았다
(`resume-race-e2e-before-20261209.log` = 7/7 PASS, 창을 못 맞힘). close 경로를 SQLite 쓰기 락
(300ms 잡고 100ms 풀기 반복)으로 늘린 실행에서 그대로 재현됐다.

```
[TWO] 검증 무효 → B를 다시 붙여 재시도
[B] CONNECT ws://127.0.0.1:5778/ws
[B] ERROR SessionExpired 먼저 로그인해 주세요 (related=Ping)
[TWO] B resume 한 세션이 응답하지 않음(SessionExpired 추정) → 새 로그인으로 복구
```

서버 로그(`session resumed` 직후 `transport closed`):

```
websocket connected 127.0.0.1 (connections=3)
session resumed account=rbeforeb inWorld=True
transport closed account=rbeforeb
websocket disconnected 127.0.0.1 (connections=2)
```

- 로그: `docs/evidence/resume-race-e2e-before-locked2-20261209.log`
- 같은 조건을 다시 만드는 스크립트: `scripts/resume-race-repro.sh <로그> <락유지ms> <락해제ms> <반복>`
  (기본 300/100/30). 수정 후 이 스크립트로 7/7 · `SessionExpired` 0건.
- (참고) 4초 단일 락 실행은 시뮬레이터의 재시도로 락 구간을 비껴가 재현되지 않았다 —
  `resume-race-e2e-before-locked-20261209.log`

## 4. 검증 (수정 후)

| 시험 | 결과 | 로그 |
| --- | --- | --- |
| 단위 3건 (경합 5회 반복 포함) | 3/3 PASS, 3회 연속 반복 모두 PASS | `resume-race-unit-after-20261209.log` |
| 전체 테스트 | **333/333 PASS** (330 + 신규 3) | `test-full-333-20261209.log` |
| 출고 게이트 `scripts/gate.sh` | PASS (시드 22항목·빌드 warnings-as-errors·테스트 333) | `gate-20261209-resume-fix.log` |
| E2E 두 클라이언트 — 같은 락 조건(300ms/100ms) | 7/7 PASS, `SessionExpired` 0건, `세션 응답(ping)=True` | `resume-race-e2e-after-locked2-20261209.log` |
| E2E 두 클라이언트 — 2초 락 4회(close 4.5초 지연) | 7/7 PASS, ping 정상 | `resume-race-e2e-after-locked3-20261209.log` |
| E2E 두 클라이언트 — `--resume-delay-ms 0` | 7/7 PASS | `resume-race-e2e-after0-20261209.log` |
| E2E 두 클라이언트 — 정상 경로 `--resume-delay-ms 250` | 7/7 PASS | `resume-race-e2e-after250-250-20261209.log` |
| E2E 두 클라이언트 — 재현 스크립트 `scripts/resume-race-repro.sh` | 7/7 PASS | `resume-race-e2e-after-script-20261209.log` |

수정 후 같은 조건의 서버 로그는 `transport closed → (새 연결) → session resumed → enter world`
순서로 남고, 재부착된 세션이 뒤이어 닫히는 줄이 없다.

## 5. 남은 한계

- 회귀 테스트는 `ClientLink` 대신 `GameSession.IsClosed`(RequireSession 이 보는 값)와 다음 요청
  수용으로 검증한다. 테스트 프로젝트가 `RedmoonM.Host` 를 참조하지 않기 때문이다.
- `CompleteLoginAsync` 의 중복 로그인 정리(이전 세션 종료)는 이번 게이트에 넣지 않았다. 같은 클래스의
  경합이 이론상 가능하나(새 로그인과 resume 동시), 관측된 결함도 아니고 재현도 없다.
- 빌드 환경: `/etc/passwd` 가 없어 그대로는 NuGet 사용자 조회에서 실패한다. `/workspace/env.sh`
  (LD_PRELOAD passwd shim + invariant globalization)를 source 하면 표준 `dotnet build -c Release` 가
  그대로 통과한다 — 이번에는 Roslyn `csc` 우회를 쓰지 않았다.
- E2E 시나리오 자체의 기존 불안정(DEF-SV007): 스폰 지대 몬스터에게 A 가 죽으면 체크4(전투 가시성)가
  실패한다. 이번 검증 중 1회 발생해 같은 조건으로 재실행했다(수정과 무관, `[A] ERROR Dead ... related=Move`).
