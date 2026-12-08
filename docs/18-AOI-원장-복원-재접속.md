# 18. AOI · 재화 원장 멱등성 · 재시작 복원 · 재접속 (표준 SV-05 / SV-09 / SV-30)

작성 2026-12-08. 기준 문서: `docs/standards/00-개발표준-v1.1.md` §7(게임 서버), §14(게이트), §18(인수 기준).
이 문서는 이번 라운드(A1~A4)에서 **코드 + 테스트 + 증거 로그**로 닫은 항목만 적는다. 증거는 `docs/evidence/` 에 있다.

---

## 1. A1 — AOI(관심 영역), SV-05

### 1.1 동작
- 스냅샷은 **관심 반경 안의 엔티티만** 싣는다. 관심 반경 기본값 **12타일**(384px, 32px 타일 기준), 설정 키 **`World:AoiRadius`**
  (`Game:AoiRadius` 로도 넣을 수 있고 `World:` 값이 이긴다).
- 자기 자신은 항상 첫 번째로 포함한다.
- 파티원은 반경 밖이어도 **좌표만 축약**해 포함한다(`World:AoiPartyAlways`, 기본 true).
  축약 엔티티는 `EntitySnapshot.Kind = 3`(`GameCore.PartyShadowKind`), HP·MaxHP·Level 은 0 으로 보낸다.
- 세션마다 마지막 스냅샷의 엔티티 id 집합(`GameSession.AoiKnown`)을 들고 있다가, 새로 들어온 엔티티는
  **`EntityEnter`(S→C 153)**, 빠진 엔티티는 **`EntityLeave`(S→C 154)** 로 한 번만 알린다.
- 진입 시 `AoiKnown` 을 비워 첫 스냅샷에 전체 목록이 `EntityEnter` 로 나가게 한다(재접속·재입장 포함).
- 계측: `/metrics` 의 `redmoon_aoi_entities`, `redmoon_aoi_snapshot_bytes`, `redmoon_aoi_entered_total`,
  `redmoon_aoi_left_total`. `/health` 에도 `aoiRadius`, `aoiEntities`, `aoiSnapshotBytes` 가 실린다.

### 1.2 메시지
| 방향 | 오퍼코드 | 본문 |
| --- | --- | --- |
| S→C | `EntityEnter` = 153 | `count`, `EntitySnapshot[]`(기존 스냅샷 엔티티와 같은 형식) |
| S→C | `EntityLeave` = 154 | `count`, `entityId[]` |

`WorldSnapshot`(104) 은 그대로이며, 담기는 범위만 관심 영역으로 줄었다.

### 1.3 방송량 비교 (실측)

**(a) 같은 부하 A/B — 100 클라이언트 × 8초, map-plaza(16×9)**
증거: `docs/evidence/aoi-ab-20261208-215313.log`

| 지표 | A: AoiRadius=12 | B: AoiRadius=200(전 영역) | 차이 |
| --- | ---: | ---: | ---: |
| 마지막 스냅샷 엔티티 수 | 14 | 16 | −12.5% |
| 스냅샷 1건 인코딩 바이트 | 603 B | 670 B | **−10.0%** |
| 누적 진입 델타 엔티티 | 16,403 | 16,247 | +1.0% |
| 누적 이탈 델타 엔티티 | 13,105 | 12,870 | +1.8% |

이 맵은 폭이 16타일이라 반경 12가 거의 전 영역이다. 그래서 절감률이 10% 수준이고, 진입/이탈 델타가
오히려 조금 늘어난다(작은 맵에서 자주 경계를 넘는다). **큰 맵에서의 효과**는 아래 합성 측정이 보여 준다.

**(b) 합성 대형 월드 단위 테스트** — `Aoi_SnapshotBytes_Shrink_ComparedToFullWorld`
증거: `docs/evidence/aoi-bytes-unit-20261208-215629.log`

| 지표 | AOI 반경 12 | 전 영역 | 비율 |
| --- | ---: | ---: | ---: |
| 엔티티 수 | 4 | 24 | 17% |
| 스냅샷 바이트 | 223 B | 943 B | **24%** (−76%) |

### 1.4 테스트(6)
- `Aoi_EntityThirtyTilesAway_IsExcludedFromSnapshot` — 반경 12에서 30타일 몬스터가 스냅샷에 없다.
- `Aoi_SnapshotRespectsConfiguredRadius` — `AoiRadius=5` 면 5타일 포함, 6타일 제외.
- `Aoi_EntityEnter_Once_WhenEnteringRadius_And_EntityLeave_Once_WhenLeaving` — 진입 1회·이탈 1회, 반경 밖에서는 델타 없음.
- `Aoi_PartyMemberOutsideRadius_IsIncludedAsShadow` — 파티원은 Kind=3 축약(좌표만, HP/Level 0).
- `Aoi_PartyShadow_CanBeDisabled` — `AoiPartyAlways=false` 면 축약도 없다.
- `Aoi_SnapshotBytes_Shrink_ComparedToFullWorld` — 위 (b) 수치.

---

## 2. A2 — 재화 원장 멱등성, SV-09

### 2.1 규칙
- 경제 명령(구매·판매)은 **`requestId` 가 필수**다. 없거나 64자를 넘으면 `BadRequest` 로 거절하고 잔액을 바꾸지 않는다.
- 같은 (캐릭터, requestId) 가 다시 오면 **아무 것도 다시 처리하지 않고 저장된 결과를 그대로** 돌려준다.
  응답(성공 여부·메시지·골드·아이템·수량)이 첫 응답과 동일하다. 소지품 스냅샷은 현재 상태로 다시 보낸다.
- 키와 결과는 `economy_idempotency` 테이블에 남는다: `CharacterId, RequestKey, Kind, ResultJson, ResultHash(32자 SHA-256 앞부분), CreatedAtUtc`.
  유니크 인덱스 `(CharacterId, RequestKey)`. **보관 24시간**, 기동 시 만료 행 정리(`EconomyLedger.PruneAsync`).
- 한 캐릭터의 경제 명령은 **세마포어로 직렬화**한다(`GameCore.EconomyGate`). 서로 다른 키가 동시에 와도
  골드 증감이 서로를 덮어쓰지 않는다.
- 처치 보상(경험치·골드·드롭)도 멱등하다. 키는 `kill:{characterId}:{entityId}:{초}` 이며, 같은 처치가 두 번 처리되면
  보상을 다시 주지 않고 첫 결과를 돌려준다(`kill_reward`).

### 2.2 메시지 변경(하위 호환)
`shopBuy{itemId,count,requestId}` / `shopSell{slot,count,requestId}` — 문자열 필드를 **뒤에** 붙였다.
`requestId` 가 없는 옛 본문은 파싱은 되지만 서버가 `BadRequest` 로 거절한다(멱등성 없는 경제 명령을 허용하지 않는다).

### 2.3 테스트(8)
- `ShopBuy_SameRequestIdTwice_DeductsGoldOnce` — 요청 2회 → 잔액 1회 반영, 응답 4개 필드 동일.
- `ShopBuy_DifferentRequestIds_BothApply`
- `ShopSell_SameRequestIdTwice_AddsGoldOnce`
- `ShopBuy_WithoutRequestId_IsRefused`
- `ConcurrentDifferentKeys_TotalIsExact` — 같은 캐릭터에 다른 키 5건 동시 → 합계 정확(−150).
- `ConcurrentSameKey_AppliesOnce` — 같은 키 4건 동시 → 1회만 반영.
- `Ledger_StoresKindHashAndExpiryWindow` — 테이블 행의 종류·해시(32자)·보관 기간(24h).
- `KillReward_IsNotPaidTwiceForTheSameKill`

---

## 3. A3 — 서버 재시작 복원 시험, SV-30/§13

스크립트: **`scripts/restore-test.sh`** (증거 `docs/evidence/restore-20261208-215059.log`)

절차: 빈 DB 기동 → MVP 스모크(캐릭터 생성·이동·상점 구매/판매·퀘스트 수락) → DB 덤프(before) →
**`kill -9`**(정상 종료 훅 없음, 로그에 종료 메시지 0건 확인) → 같은 DB 재기동 → 로그인·입장(verify 시나리오) → DB 덤프(after) → 필드 비교.

| 항목 | before | after | 결과 |
| --- | --- | --- | --- |
| 캐릭터 | rstch01 / Lv1 / Exp0 | 동일 | ok |
| 골드 | 981 | 981 | ok |
| 위치 | (12,5) | (12,5), 입장 응답 pos=12,5 | ok |
| 소지품 | iron_sword 1, round_shield 1, field_ration 5 | 동일 | ok |
| 퀘스트 | 9001 progress 0 state 1 | 동일 | ok |
| 멱등성 키 | shop_buy 1, shop_sell 1 | 동일 | ok |

`smoke=0 verify=0 compare=0` (모두 0 = 성공).

---

## 4. A4 — 재접속 `resumeToken` 결함, SV-01

### 4.1 고친 것
1. **재접속 시뮬레이터가 연결마다 디코더를 새로 만들던 결함** — 응답 대기 호출마다 `FrameDecoder` 를 새로 만들어,
   같은 TCP/WS 세그먼트에 로그인 응답과 다음 패킷이 함께 오면 뒤 패킷이 유실됐다.
   연결 단위 `FrameStream` 으로 바꿔 디코더 상태를 유지한다. (증상: "로그인은 되는데 첫 스냅샷이 없다")
2. **죽은 캐릭터의 이동 실패** — 몬스터가 접속이 끊긴 캐릭터를 때려 죽이면 Move 가 `Dead` 로 거절된다.
   시뮬레이터가 `DeathNotice`/HP 0 을 보면 Respawn 을 보내고, 부활 좌표에서 목표까지 다시 이동한다.
3. 이동 요청은 서버가 8타일까지만 받으므로(`GameWorld.TryMove`) 먼 목표는 **8타일 단위로 나눠** 보낸다.

서버 측 재개 경로(`TryResume`)는 이미 `_byAccount`·`_byCharacter` 재등록과 즉시 스냅샷을 하고 있었고,
그 동작을 `ReconnectTests.TenConsecutiveReconnects_AllSucceedWithASnapshot` 이 고정하고 있다.

### 4.2 결과 (10/10)
증거: `docs/evidence/reconnect-10x-20261208-215538.log`

| 경로 | cycles | ok | failures | 첫 스냅샷 평균 |
| --- | ---: | ---: | ---: | ---: |
| TCP | 10 | 10 | 0 | 48.0 ms |
| WebSocket | 10 | 10 | 0 | 41.2 ms |

MVP 프로필(몬스터가 스폰 지대에 몰려 있음)에서도 10/10 이 나오지만, 캐릭터가 재접속 사이에 몬스터에게
죽는 경우가 있어 시험 기준선은 `SeedProfile=legacy` 로 잡았다(재접속 회귀는 월드 데이터와 무관).
이 상호작용은 결함 대장 `DEF-SV007` 로 접수했다.

### 4.3 2026-12-09 — close 직후 resume 경합 (결함 5-1)

소켓이 끊긴 직후 `resumeToken` 으로 재접속하면 `LoginResult` 는 성공인데 그 연결의 모든 요청이
`SessionExpired` 로 거부되던 결함을 고쳤다. `OnTransportClosed` 가 "이 통지가 지금 링크의 것인가"
확인한 뒤 `PersistBeforeLeaving`(수 ms) 을 거치는 사이 `TryResume` 이 같은 세션을 재부착해 성공을
돌려주고, 이어서 진행된 close 처리가 그 세션을 다시 닫았다.

- `GameSession.LifecycleGate` 를 두고 **확인부터 `Close()` 까지**를 한 임계 구역으로 만들었다
  (`OnTransportClosed`, `TryResume`, `PruneExpiredSessions`, `KickAccount`, `Disconnect`).
  잠금 순서는 `LifecycleGate → worldGate` 한 방향뿐이다.
- `GameSession.BindLink` 는 새 전송을 먼저 설치하고 예전 링크 정리를 나중에 호출한다(close 통지가
  동기로 돌아와도 "내 전송" 으로 보이지 않는다).
- 두 순서 모두 "성공 = 바로 쓸 수 있음" 이 된다. resume 이 먼저면 close 통지가 무시되고,
  close 가 먼저면 월드 퇴장·좌표 저장 뒤 재부착해 `EnterWorld` 재진입을 요구한다.
- 회기: `ResumeRaceTests` 3건(경합 5회 반복 + 저장 중 경합 + 동기 close 통지), 전체 333건 통과.
  재현·수정·증거 전문은 `docs/evidence/resume-race-fix-20261209.md`.

---

## 5. 이번 라운드에서 함께 고친 결함

| ID | 내용 | 수정 |
| --- | --- | --- |
| DEF-SV004 | `//reload items` 가 정신 공격력(`spirit_attack`)을 누락하고 `weapon:ring` 을 `ring` 칸으로 매핑 → 재적재 후 시드 대조가 어긋남 | `CatalogReloader` 를 기동 시 `SeedRuntime` 규칙과 같게 수정 |
| DEF-SV005 | 테스트 하네스 `SeedTestData.Directory` 가 시드 로딩 없이 읽혀 실행 순서에 따라 실패 | `Directory` getter 가 `EnsureLoaded()` 를 보장 |
| DEF-SV006 | `ClassCreationTests.ArcanistStartingKit_HasThreeRingsFromTheSeed` 가 EF LINQ 번역 오류로 실패 | 조인 결과를 `AsEnumerable()` 로 메모리에서 필터 |

---

## 6. 중복 구현 점검 (권위 지정)

| 기능 | 위치 A(권위) | 위치 B | 판단 |
| --- | --- | --- | --- |
| 아이템 카탈로그 | `SeedRuntime`(기동) | `CatalogReloader`(//reload) | **권위: SeedRuntime**. B 는 같은 규칙을 복제하고 있어 이번에 규칙을 맞췄다. 장기적으로 B 가 A 를 호출하도록 합치는 제거 제안(이번 라운드에서는 최소 침습). |
| 스냅샷 생성 | `GameCore.Aoi.cs` `CollectAoi`/`BuildSnapshot` | 없음(이전 `World.Nearby` 경로 제거) | 권위 단일화 완료. |
| 경제 멱등성 | `EconomyLedger` + `GameCore.Mvp` 인라인 저장 | `GameCore.Eat`... 없음 | 단일 구현. |
| MVP 스탯 파생 | `MvpCatalog.Derive` | `StatFormulas.Compute`(레거시) | 프로필에 따라 하나만 쓴다(동시 사용 없음). |

---

## 6-1. 2026-12-09 보완 (정적 검수 지적 반영)

| 영역 | 고친 것 | 확인 |
| --- | --- | --- |
| AOI A1 | 중복 `EnterWorld` 가 `AoiKnown` 을 비워 전체 `EntityEnter` 를 다시 보내지 않는다 | `Aoi_DuplicateEnterWorld_KeepsKnownSetAndDoesNotResendEnterDelta` |
| AOI A2 | 세션 락(`GameSession.AoiGate`)으로 스냅샷 생성·관심영역 갱신·전송을 직렬화 | `Aoi_ConcurrentSnapshots_DoNotCorruptSessionState` |
| AOI A3 | 상한 32 / 재충전 하한 28 히스테리시스(`World:AoiRefillThreshold`) | `Aoi_SnapshotCap_UsesHysteresisAtTheBoundary` |
| AOI A4 | 델타 본문 > 전체 스냅샷 본문이면 델타 생략(폴백), `redmoon_aoi_delta_skipped_total` | `Aoi_LargeLeaveDelta_FallsBackToTheFullSnapshot` |
| 원장 B1~B5 | 잔액·소지품·원장 한 트랜잭션 커밋, 저장 실패 노출, 키 충돌 replay, `Direction`·`GoldDelta` 집계, 처치 보상 원자 증가 | `MvpEconomyLedgerTests` 12건 + `Concurrency_MeasurementTable` |
| 재접속 5-1 | close 처리와 resume 재부착을 세션 수명 게이트로 직렬화 — "성공인데 모든 요청 SessionExpired" 제거 | `ResumeRaceTests` 3건 |

실맵(256×192) AOI 절감 재측정: 대륙 전역 1,000마리에서 스냅샷 931 B vs 36,139 B(**−97.4%**),
시작 마을에 모여 있을 때는 0%(14 vs 14). 수치·표·한계는 `docs/25-서버-보완-증거-20261209.md` 에 있다.

## 7. 남은 한계 (정직 표기)
- AOI 반경 12는 16×9 맵에서 거의 전 영역이다. 맵이 커지면 절감이 커진다 — 256×192 대륙 재측정은 `docs/25` §1.2
  (대륙 전역 인구 97.4%, 마을 인구 0%).
- 재접속 시험은 legacy 프로필 기준선이다. MVP 프로필에서 몬스터 사망 간섭이 남아 있다(DEF-SV007).- `kill -9` 복원 시험은 마지막 영속화(5초 주기) 이후 상태를 검증한다. 그 사이 이동은 설계상 유실될 수 있다.
- 멱등성 키 보관은 24시간이며, 그 뒤 같은 키는 새 요청으로 처리된다.
