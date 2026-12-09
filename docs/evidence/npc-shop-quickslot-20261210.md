# NPC 대화 · 상점 · 아이템 퀵슬롯 연동 (2026-12-10)

`origin/client-eldarn` (부모 `88a3d1e`) 위에 **마을 NPC 와 이야기해 상점을 열고, 물약을 사고팔고, 하단 퀵슬롯으로
바로 마시는** 흐름을 붙인 커밋의 근거 문서. 서버(`src/Eldarn.Host`·`src/Eldarn.Server`, 읽기 전용)와
`docs/03-프로토콜-정본.md`, `seed/mvp/` 를 먼저 대조하고 그 계약만 썼다.

## 1. 서버 정본 대조 (추측 금지)

| 흐름 | 오퍼코드 | 와이어 본문 | 서버 근거 |
| --- | --- | --- | --- |
| NPC 상호작용 | **64** `MvpInteract` | `int32 npcId` | `GameCore.Mvp.MvpInteractAsync`, `ClientLink.cs:521` |
| NPC 대화 | **146** `MvpNpcDialog` | `int32 npcId, uint8 kind, string name, string text, int32 count, count×string` | `MvpNpcDialogResponse` |
| 상점 목록 | **147** `MvpShopList` | `uint16 code, int32 npcId, string codeText(와이어 전용), string title, int32 count, count×MvpShopItem(6)` | `MvpShopListResponse.Encode` |
| 상점 구매 | **65** `MvpShopBuy` | `int32 itemId, int32 count, string requestId` | `GameCore.Mvp.MvpShopBuyAsync` |
| 상점 판매 | **66** `MvpShopSell` | `int32 slot(1부터), int32 count, string requestId` | `GameCore.Mvp.MvpShopSellAsync` |
| MVP 소지품 | **67** `MvpInventory` → **148** | `uint16 code, string codeText(와이어 전용), int64 gold, int32 count, count×MvpInventoryItem(8)` | `MvpInventoryAsync` |
| 아이템 사용 | **14** `UseItem` | `int64 entryId, int32 count(≤0이면 1)` | `GameCore.Inventory.UseItemAsync` |
| 소지품 갱신 | **112** `InventoryUpdate` | `uint16 code, string notice, int64 gold, int32 count, count×InventoryItem(12)` | `SendInventoryUpdate` |
| 퀘스트 수락 | **69** `MvpQuestAccept` → **152** | `int32 questId` / `int32 questId, int32 progress, int32 goal, uint8 state, string title` | `MvpQuestAcceptAsync` |

확인한 계약(그대로 구현에 반영):

- **상호작용 거리 = 맨해튼 2타일** (`GameCore.Mvp.cs` `MvpInteractRange = 2`). 밖에서 보내면 `TargetNotFound`
  (`E17`, "NPC 가 너무 멉니다")가 온다.
- **상점 NPC 는 대화(146)에 이어 목록(147)을 자동으로 보낸다** — 클라이언트가 "상점 열기"를 눌러 따로 요청하는
  패킷은 없다. 목록이 아직 없으면 `MvpInteract` 를 한 번 더 보내는 것이 유일한 재요청 경로다.
- **MVP 상점 성공에는 전용 결과 프레임이 없다.** `148` 의 `gold`·`items` 가 결과이고, 실패는 `ErrorResult(106)`
  (`relatedOpcode` 65·66)뿐이다.
- **`requestId` 는 필수 멱등 키**(1~64자, 비면 `BadRequest`). 같은 키는 저장된 결과를 그대로 돌려주고 골드를 다시
  바꾸지 않는다(`EconomyLedger`). 그래서 요청마다 새 값을 만든다(`buy-<36진 시각>-<순번>`).
- **판매의 `slot` 은 1부터**이며 `LoadInventoryAsync` 순서(장착 먼저 → id 순)의 1-based 위치다. `148` 의 `slot` 과
  같은 순서이므로 그대로 보낸다.
- **`UseItem(14)` 는 `entryId` 를 요구하는데 `148` 에는 entryId 가 없다**(슬롯 번호만). 그래서 아이템 사용·퀵슬롯은
  `InventoryList(111)`·`InventoryUpdate(112)` 의 행 id 로 묶고, `148` 을 받을 때마다 `111` 을 다시 받아 동기화한다.
- **소모품 회복량은 `112` 의 `notice` 문구에 실려 온다**(`"회복 물약(소) x1 사용 · HP +120"`,
  `UseMvpConsumableAsync`). 화면은 그 숫자를 읽어 띄우고, HP/MP 확정은 10Hz 스냅샷·142 가 맡는다.
- **`147`·`148` 은 와이어에만 있는 `codeText`(문자열)** 를 `code` 뒤에 하나 더 쓴다(`MvpErrorCodes.Of(code)`).
  파서는 그 자리에서 읽고 버린다.
- 시드: NPC 3종 `7001 상점 상인(shop)`·`7002 촌장(quest, 의뢰 9001)`·`7003 주민(talk)`, 광장 좌표 (2,4)·(13,5)·(5,6)
  (`seed/mvp/npcs.json`, `map-plaza.json`). 상점 진열은 `npc.sell` 7종(물약 2001·2002 포함), 판매가는
  `MvpCatalog.SellPrice = round(price × 0.35)` (물약 10 G → 4 G).

## 2. 구현

### 프로토콜 (`protocol/`)
- `Op`: 14·64·65·66·67·69·112·146·147·148·152 추가, 받는 것(112·146·147·148·152)은 `DISPATCHABLE` 등록.
- `Messages.kt`: `MvpNpcDialogMsg`(146)·`MvpShopListMsg`/`MvpShopItemMsg`(147)·`MvpInventoryResultMsg`/
  `MvpInventoryItemMsg`(148)·`InventoryUpdateMsg`(112)·`MvpQuestUpdateMsg`(152) 파서,
  `ClientMessages.useItem/mvpInteract/mvpShopBuy/mvpShopSell/mvpInventory/mvpQuestAccept` 인코더.
- `android-client/tools/verify_stage1.py`: 오퍼코드 11종 별칭과 **메시지 필드 순서 5종**을 대조 목록에 추가해 잠갔다.

### 순수 코어 (`game/`, 안드로이드 의존 없음)
| 파일 | 역할 |
| --- | --- |
| `NpcCatalog.kt` | 시드 NPC 3종·종류·의뢰 id, `INTERACT_RANGE=2`, **스냅샷 이름 → npcId** 복원(스냅샷에 npcId 가 없다) |
| `NpcDialogState.kt` | 146 을 팝업 모델로, 선택지 문구 → `SHOP_OPEN`·`QUEST_ACCEPT`·`CLOSE`·`NONE` |
| `ShopState.kt` | 구매/판매 탭, 4줄 스크롤, 수량 클램프, `canConfirm`(골드·보유), `buyOrder`/`sellOrder`, 148 반영 |
| `QuickSlots.kt` | 8칸을 소모품으로 묶기(kind 3·`potion`), 사용 요청(entryId, 1개), `ItemUseGuard`(0.5초), 아이콘 규칙 |
| `NpcApproach.kt` | 2타일 밖이면 2타일 앞까지 8타일 이내 걸음, 스냅샷에서 도착 판정, 6초 마감 |
| `RequestId.kt` | 멱등 키 생성(접두어 + 36진 시각 + 순번, ≤64자) |
| `ItemNotice.kt` | 112 `notice` → `HP +N`·`MP +N`·아이템 이름 |

### 상태 (`game/GameState.kt`)
`npcDialog`·`shop`·`mvpInventory`·`quickSlots` 추가. `setInventory` 는 퀵슬롯을 다시 묶고, `applyMvpInventory` 는
골드·판매 목록을 갱신하며, `mutateShop` 으로 탭·선택·스크롤·수량을 바꾼다. 사망·월드 이탈 시 모두 지운다.

### 네트워크 (`net/GameClient.kt`)
- `tapNpc`(2타일 안 → 64, 밖 → 걸어가기), `driveApproach`(스냅샷마다), `interactNpc`, `buyItem`, `sellItem`,
  `useQuickSlot`/`useInventoryItem`, `acceptQuest`, `closeDialog`.
- 112 수신: 실패(`code≠0`)는 **목록을 비우지 않고** 안내만, 성공은 목록·골드 반영 + 회복 수치 이벤트.
- 147 수신: 상점 열기 + `MvpInventory(67)` 로 판매 목록·골드 확보. 148 수신: 골드·소지품 확정 + `111` 재요청.
- 148 은 문구가 없으므로 **보낼 때 기억한 주문**으로 "회복 물약(소) x3 구매 · -30 G" 한 줄을 만든다.
- 응답이 없을 때를 대비해 5초 뒤 버튼 잠금을 푸는 워치독을 넣었다(중복 구매 방지 잠금이 남지 않게).

### 화면
- `render/HudGeometry.kt`: 대화 팝업(1080×400, 화면 가운데 아래)·상점 모달(1340×944)과 닫기·탭(구매/판매)·
  스크롤·4줄 목록·수량 −/+·실행 단추 사각형과 `dialogHitTest`/`shopHitTest`. 모든 단추 높이 ≥ 120 base(48dp).
- `render/GameRenderer.kt`: 모달 배경 어둡게 → 대화 팝업(이름·종류 태그·구분선·3줄 줄바꿈 본문·선택지 단추)
  / 상점(제목·보유 골드·탭·목록[아이콘·이름·가격·보유]·수량·합계·실행·골드 부족 표시). 퀵슬롯은 실제 소지품
  수량·아이콘으로 그리고, 팝업/사망 중에는 흐리게. NPC 그림은 이름→시드 순서로 고정(재접속해도 같은 NPC는 같은 그림).
- `render/GameSurfaceView.kt`: 팝업이 떠 있으면 **모달**(월드 탭·HUD 입력 차단), 탭을 팝업 조작으로 보낸다.
  퀵슬롯 탭 → `UseItem(14)` + 물약 소리.
- `ui/GameActivity.kt`: NPC 탭을 `tapNpc` 로, 소지품 행의 「사용」 단추, 대화/상점/아이템 결과의 소리·배너
  (거래 성사는 골드 변화로 판정, 회복은 `HP +120` 표시).

## 3. 검증

| 검사 | 결과 |
| --- | --- |
| `python3 android-client/tools/verify_stage1.py` | **PASS — 문제 0건** (Kotlin 69 · R 참조 148 · 오퍼코드 37종 · 메시지 23종) |
| `python3 android-client/tools/verify_golden_vectors.py` | **PASS — 문제 0건** (벡터 82건) |
| `python3 android-client/tools/art_gate_v2.py` (auto) | **PASS — 26검사** |
| `... --terrain stone` / `--terrain forest` | **PASS — 14검사 / 16검사** |
| 순수 Kotlin 시험(kotlinc 2.0.21 + JUnit 4.13.2 + JDK 17) | **OK — 194건**(20 클래스, 신규 `NpcShopTest` 14 · `ItemQuickSlotTest` 9) |
| 앱 모듈 정적 컴파일(kotlinc + `android.jar` API 34 + androidx core/fragment/activity/lifecycle + okhttp) | **EXIT 0** (전 파일) |

신규 시험이 잠그는 것:

- 시드 NPC 3종 id·이름·종류·의뢰 id, 이름→id 역참조, 상호작용 2타일 경계.
- 146 파싱과 선택지 문구→동작(상점 열기·퀘스트 수락·닫기·완료됨).
- 147 파싱(**codeText 자리 포함**)·상점 줄·수량 클램프·골드 부족·스크롤·선택 따라가기.
- 65·66 와이어 순서와 오퍼코드 값, 멱등 키 형식·유일성.
- 148 파싱과 판매 목록(장착·가격 0 제외, **서버 슬롯 번호 유지**), 판매 수량 상한.
- 14 와이어, 112 파싱(**실패는 빈 목록**), `notice` 회복량 파싱(HP·MP).
- 퀵슬롯 묶기(소모품만·8칸 상한·수량), 사용 가드(0.5초·거절 시 해제), 상태 반영(차감·재묶기·초기화).
- 대화→상점→148→잠금/해제→닫기 흐름과 팝업 배치(안전 영역·48dp·겹침 0).

## 4. 한계 / 다음

1. **실기기 확인 없음** — 이 환경에는 Android SDK·에뮬레이터가 없다. 컴파일·순수 시험까지만 확인했고,
   글자 크기·줄바꿈·단추 위치의 손맛은 김유담 님 측 빌드에서 봐야 한다(렌더 좌표는 1920×1080·2400×1080 에서 수치 검증).
2. **NPC 이름 → npcId 복원** — 스냅샷에 npcId 가 없어 시드 이름표를 쓴다. 서버가 NPC 를 추가/개명하면
   `NpcCatalog` 도 같이 고쳐야 한다(모르는 이름은 안내만 하고 패킷을 보내지 않는다).
3. **걸어가기** — 지형을 모르므로 8타일 이내 직선 이동을 몇 번 보낸다. 물·건물을 사이에 두면 서버가 거절하고
   6초 뒤 "가까이서 다시 탭해 주세요"로 끝난다(경로 탐색은 서버 계약에 없다).
4. **판매 목록은 148 기준** — `MvpInventory(67)` 을 열 때 한 번 부르고, 148 이 올 때마다 갱신한다. 서버가
   다른 경로로 소지품을 바꾸면(거래·우편) 다음 148/111 까지 목록이 잠깐 낡을 수 있다.
5. **퀵슬롯은 소모품 전용** — 장비·재료는 담지 않는다. 슬롯 배치는 소지품 순서(entryId) 고정이며, 사용자가
   임의로 옮기는 기능은 서버에 슬롯 저장 계약이 없어 넣지 않았다.
6. **임무 화면 없음** — `MvpQuestAccept(69)` 와 `MvpQuestUpdate(152)` 를 주고받아 대화의 "퀘스트 수락"이
   실제로 동작하지만, 임무 목록·진행 패널은 아직 없다(받은/진행/완료를 시스템 줄로만 알린다).
