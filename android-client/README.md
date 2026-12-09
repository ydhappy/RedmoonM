# Eldarn Android 클라이언트 (`android-client`)

폰에 설치해 실행하면 우리 서버(`wss://…/ws`)에 붙어 캐릭터로 월드에 들어가는 **네이티브 Kotlin 앱**입니다.
WebView 웹 게임이 아닙니다. 월드는 `SurfaceView` + 전용 렌더 스레드가 `Canvas` 2D로 그리고,
로그인·캐릭터·채팅 입력만 네이티브 뷰를 씁니다(글자 입력에는 IME가 필요합니다).

- 패키지 `m.eldarn.client` · 앱 이름 `엘다른` · minSdk **26** · targetSdk/compileSdk **34** · 가로 고정
- 프로토콜 v1 (`src/Eldarn.Protocol` 바이트 단위 일치 · 정본은 `docs/03-프로토콜-정본.md`, 개정 `85bf8d1`)
- 기본 서버: `wss://game-production-fce22038.up.railway.app/ws` (`app/build.gradle.kts` 의 `BuildConfig.SERVER_URL`)

## 1단계 (S0~S2) — 이번 판의 시작 흐름

| 단계 | 화면 | 내용 |
| --- | --- | --- |
| **S0** | 스플래시 → 타이틀 | 브랜드 원화(`res/drawable-nodpi/eldarn_title.webp`)와 «화면을 눌러 여정을 시작한다». 누르면 S1. 타이틀 전에는 접속하지 않는다 |
| **S1** | 로그인 · 계정 자동 생성 | 아이디 3자·비밀번호 4자, 첫 로그인은 서버가 계정을 만든다(`LoginResult.accountCreated`). 연결 상태 점(서버와 닿음/두드리는 중/끊김)과 서버 오류 문구 |
| **S2** | 캐릭터 선택 · 생성 | 네 갈래 직업(0 무쇠성 기사 · 1 숲 궁수 · 2 유적 술사 · 3 호수 사제), 이름 2~12자, 목록에서 `EnterWorld` |

- 직업 id는 `seed/mvp/classes.json`(knight·archer·mage·priest)과 1:1 이다. 서버는 이 네 값만 생성받는다.
- `EnterWorld` 직후 **첫 스냅샷이 `EnterWorldResult`보다 먼저** 온다(정본 §7.3). 클라이언트는 스냅샷을 그 자리에서 반영하고(`GameClient.snapshotBeforeEnterResult`), 결과가 거절이면 상태를 되돌린다.
- 엔티티 델타(153/154)·맵 전환(145)·효과(120)도 받아 반영한다(스냅샷이 정본).
- 정본 개정 `85bf8d1` 반영: 우편 본문 `MailContent(155)` 파서·`MailResult(128)`, 상점 목록 `ShopList(47)`(shopId 4바이트),
  파티 설정 `PartySettings(80)`(순차·자유, 반경 1~40) 전송 함수를 프로토콜 계층에 두었다. 화면은 2단계다.
- MVP 슬라이스(2026-12-10): NPC 대화 `MvpNpcDialog(146)`·상점 `MvpShopList(147)`·소지품 `MvpInventoryResult(148)`·
  소지품 갱신 `InventoryUpdate(112)`·퀘스트 진행 `MvpQuestUpdate(152)` 파서와 `MvpInteract(64)`·`MvpShopBuy(65)`·
  `MvpShopSell(66)`·`MvpInventory(67)`·`MvpQuestAccept(69)`·`UseItem(14)` 인코더를 더했다(`docs/evidence/npc-shop-quickslot-20261210.md`).
- 버튼·패널은 UI 킷 v2의 9-slice(`res/drawable-nodpi/*.9.png`, 원본 사본은 `assets/art/ui/`)로 그린다.
  리소스 재생성: `python3 tools/build_stage1_assets.py` (브랜드·UI 킷이 `work/` 에 있을 때).

### ART-TECH-001 ① ② ③ 자산 통합 (2026-12-10)

캐릭터 **10모션 × 8방향**, 몬스터 **5종 × 8방향 × 5모션**, 아이소메트릭 타일 **288종(평면 지붕 판 4종 포함) + 8프레임 루프 40 + 수관 15** 를
앱 assets 로 편입하고 렌더러를 **64×32 다이아몬드 아이소**(배율 1 = 1080p)로 바꿨다.

- 자산: `assets/art/tech001/{chars,monsters,tiles,loops}` + `manifest.json` (2,337파일 · 25.9MB)
- 재편입: `python3 android-client/tools/build_tech001_assets.py`
  (납품 팩 경로에서 복사 + 아틀라스 좌표 전수 검산 + `iso/Tech001Tables.kt` 생성. `--check` 는 수량만 검사)
- 렌더: `render/IsoWorldRenderer.kt`(지면 청크 캐시·물 루프·오브젝트 깊이 정렬·수관 페이드),
  `render/GameRenderer.drawTechCharacter/drawTechMonster`, `iso/{IsoGrid,IsoCamera,TilePalette,WorldDecor,DrawOrder,FootprintFx,CanopyFade}.kt`
- 이동은 정본 **4.0타일/초 그대로**이고, 발자국·먼지·잔상이 붙는다.
- 골든 씬 3종: `docs/evidence/tech001-golden/` · 게이트 `python3 android-client/tools/art_gate_v2.py` (25검사 PASS · G15 지붕 p50 0.404 / 벽 p50 0.439 / 벽 p90 0.502)
- 상세: `docs/evidence/art-tech001-④-client-integration.md`

### 정적 검증 (JDK 없이)

```bash
python3 android-client/tools/verify_stage1.py
```

XML 형식 · 리소스 참조 · Kotlin `R.*` · 패키지/클래스 이름 · 프레임 상수 · 오퍼코드 값 · 쓰는 메시지의
와이어 필드 순서 · 4직업 id · 스냅샷 선도착 처리 · 금지 항목(WebView, 이전 이름)을 대조한다. 이 환경에는
JDK/Gradle/Android SDK 가 없어 APK 컴파일과 실기기 실행은 하지 못했다(김유담 님 측 빌드로 확인).

## 화면과 조작

| 요소 | 구현 |
| --- | --- |
| 월드 | `render/GameSurfaceView.kt` (렌더 스레드 60fps) + `render/GameRenderer.kt` (타일·엔티티·HUD) |
| 이동 | 좌하 고정 조이스틱, 데드존 0.20R, 8방향 스냅, **4.0타일/초(1타일/250ms) 고정** — 크게 밀어도 속도는 같고 1.2초 지속 시 달리기 모션, 1회 8타일 상한 |
| 공격 | 우하 버튼, 120ms 디바운스, 홀드 시 200ms 연사, **서버 거리(맨해튼) 3타일** 밖이면 전송하지 않음 |
| 대상 | 몬스터 탭 → 대상 카드(이름·Lv·HP·거리), 같은 대상 재탭 = 공격, 빈 땅 탭 = 대상 해제 + 탭 지점으로 이동(≤8타일) |
| HUD | Lv/이름, HP·MP·EXP 바(EXP 는 서버 곡선 `round(60×L^1.55)` 기준 `현재/필요`), 골드, RTT, 좌표·채널·접속자, FPS |
| 채팅 | 하단 접힘 바 → 45% 시트, 근거리/채널 스코프, 200자 제한, 초당 3회 제한 |
| 소지품 | 서버 `InventoryList(11)` 응답을 목록으로 표시(골드·이름·수량·강화·장착). 소모품은 행의 「사용」으로 `UseItem(14)` |
| NPC·상점 | NPC(kind 2) 탭 → 2타일 안이면 `MvpInteract(64)`, 밖이면 걸어가서 상호작용. `MvpNpcDialog(146)` 팝업(이름·대사·선택지·닫기), 상점이면 `MvpShopList(147)` 진열 → 구매 `MvpShopBuy(65)`·판매 `MvpShopSell(66)`(requestId 멱등 키) → `MvpInventoryResult(148)` 로 골드·소지품 확정 |
| 아이템 퀵슬롯 | 하단 8칸이 소지품(111·112)의 소모품으로 채워지고 수량이 서버 값으로 보인다. 탭 → `UseItem(14)` → `InventoryUpdate(112)` 로 수량 차감 + 회복 수치(`HP +120`) 표시. 연타는 화면에서 0.5초만 막는다(서버에 사용 쿨다운 없음) |
| 스킬 | 직업별 3칸 — 탭하면 `MvpUseSkill(68)` 전송, 쿨다운 부채꼴·MP 비용·시전 모션·VFX·SFX. 응답 `MvpEffect(149)` 의 `mpLeft`·`cooldownMs` 로 확정. 쿨다운/MP/사거리/대상은 `render/SkillRules.kt` 가 먼저 거른다(서버가 최종 판정) |
| 전투 피드백 | `CombatEvent(140)`·`MvpEffect(149)` 로 데미지·치명타·회복·MISS 수치, 피격 명멸·스파크·타격음. EXP·골드 획득은 스냅샷 차이로 `+N EXP · +M G`, 레벨업은 빛기둥+배너 |
| 사망/부활 | `DeathNotice(141)` → 화면 어둡게 + 사망 팝업(이유·패널티·남은 초·부활 버튼). 버튼은 `Respawn(60)`, 자동 부활은 `StatUpdate(142)` 로 HP/MP 확정 |
| 스킬 창 | 드롭다운 「스킬」 — 3종의 MP·쿨다운·사거리와 지금 남은 쿨다운 |
| 서버 설정 | `ui/SettingsActivity.kt` — 운영 WSS/로컬 프리셋 + 직접 입력(`Prefs.normalizeUrl`), 연결 테스트(Ping/Pong) |
| 재접속 | resumeToken 재개 → EnterWorld → **1초 내 첫 WorldSnapshot까지 확인해야 성공**, 5회 후 수동 대기 (아래 참고) |
| 앱 업데이트 | `update/UpdateChecker.kt` — update.json → versionCode 비교 → 다운로드 → sha256·서명 대조 → 설치 화면 |

## 빌드

### 로컬

JDK 17, Android SDK platform 34 / build-tools 34.0.0, Gradle 8.14.x 가 필요합니다.

```bash
cd android-client
gradle :app:testDebugUnitTest          # 골든 벡터·재접속·업데이트 단위 테스트
gradle :app:assembleRelease \
  -PdmVersionCode=101 -PdmVersionName=1.0.101
```

`-PdmVersionCode/-PdmVersionName` 을 생략하면 `2` / `0.2.0-mvp` 으로 빌드됩니다(로컬 확인용).
Gradle wrapper는 저장소에 두지 않았습니다. CI는 `gradle/actions/setup-gradle` 로 같은 버전을 받아 씁니다.

### GitHub Actions

워크플로 정의는 저장소 밖 `work/redmoon/android-workflow.yml` 에 있습니다.
저장소 토큰에 `workflows` 권한이 없어 API로 `.github/workflows/android.yml` 을 푸시할 수 없으므로,
GitHub 웹에서 그 파일을 `.github/workflows/android.yml` 로 업로드해야 등록됩니다.

워크플로가 하는 일:

1. `:app:testDebugUnitTest` (골든 벡터 82건 + 재접속 상태 전이 + 업데이트 로직)
2. `:app:assembleRelease -PdmVersionCode=$((1000 + GITHUB_RUN_NUMBER)) -PdmVersionName=1.0.$GITHUB_RUN_NUMBER`
3. keystore 복원 — `RedmoonM-data` 저장소의 `signing/redmoonm.jks.b64`·`signing/password.txt`
4. `zipalign -p 4` → `apksigner sign` (alias `redmoonm`)
5. `update.json` 생성 (versionCode·versionName·sha256·서명 지문·APK URL)
6. 릴리스 **`android-v1`** 에 `RedmoonM-client.apk` 와 `update.json` 업로드

필요한 시크릿(둘 중 하나):

| 이름 | 값 |
| --- | --- |
| `REDMOON_DATA_TOKEN` | `ydhappy/RedmoonM-data` Contents 읽기 권한 PAT (권장) |
| `REDMOON_KEYSTORE_BASE64` + `REDMOON_KEYSTORE_PASSWORD` | 키스토어 base64 와 비밀번호 (대체) |

## 서명 키

- 키스토어: `RedmoonM-data` 저장소 `signing/redmoonm.jks.b64` (base64), alias `redmoonm`
- 인증서 SHA-256: `078d913c981439f3f855e799c88a4f72e8deebf7a265b947dac0d5aeac680c1c`
- **키 파일과 비밀번호는 이 저장소에 두지 않습니다.** 로컬 빌드도 키스토어 경로를 직접 지정해 서명합니다.
- 서명이 바뀐 첫 설치본은 기존 앱을 지우고 설치해야 하고, 그다음부터 덮어쓰기 업데이트가 됩니다.

## 설치

1. 릴리스 고정 링크에서 APK 내려받기:
   `https://github.com/ydhappy/RedmoonM/releases/download/android-v1/RedmoonM-client.apk`
2. 폰에서 파일을 열어 설치(출처를 알 수 없는 앱 설치 허용 필요), 또는
   `adb install -r RedmoonM-client.apk`
3. 앱 실행 → 서버 주소 확인(기본 WSS) → 아이디/비밀번호(없으면 서버가 계정 자동 생성) → 캐릭터 선택/생성 → 입장

## 재접속 정책 (설계서 07 §6.3)

- 끊김 감지(소켓 종료·4초 스냅샷 무응답) → 45초 유예 안에서 `Login(account, "", resumeToken)` 로 재개, 백오프 1·2·4·8·12초, 최대 5회
- 재개 응답 success → `EnterWorld` 재전송 → **1초 안에 첫 `WorldSnapshot(104)` 을 받아야 성공**(success 만으로 완료 처리하지 않음)
- 실패·만료 → 저장하지 않은 비밀번호 대신, 그 세션에서 쓰던 자격증명이 메모리에 있으면 전체 로그인 폴백, 없으면 로그인 화면
- 5회를 다 쓰면 수동 대기: 배너의 `재연결` / `✕`
- 재접속 첫 스냅샷은 이전 위치에서 보간하지 않고 좌표를 그대로 맞춥니다(`GameState.snapNextSnapshot`)

## 테스트

```bash
gradle :app:testDebugUnitTest
```

- `GoldenVectorTest` — 예링 님 쪽 `03b-golden-test-vectors.md` 82건: 프레임 경계·거부, C→S 재인코딩 바이트 일치, S→C 필드 디코드, 손상 본문 거부, 512자 규칙
- `ReconnectPolicyTest` — 정상 resume, 스냅샷 미수신 실패 판정, 5회 후 수동 대기, 폴백, 만료
- `UpdateLogicTest` — versionCode 비교, sha256, update.json 파싱·검증, 서버 주소 정규화
- 벡터 리소스: `app/src/test/resources/golden_vectors.json` (생성: `work/redmoon/test/dump_vectors.py`)

## 설계서와 다른 점

| 항목 | 설계서(07) | 구현 | 이유 |
| --- | --- | --- | --- |
| 스플래시(S0) | 0.8~1.2초 스플래시 | 없음 | 앱 시작이 즉시 로그인 화면이라 중간 화면이 이득이 없음 |
| UI 툴킷 | Compose 또는 View | XML View + SurfaceView Canvas | 게임 화면은 Canvas, 입력 폼만 View가 가장 단순 |
| 인벤토리 | v1에 패킷 없음(빈 슬롯) | `InventoryList(11)/111` 응답이 오면 표시 | 저장소 소스에 이미 11/111이 추가됨(소스 우선). 서버 미구현이면 안내 문구 |
| 직업 표시 | 카드에 직업명 | 카드에 직업명, HUD에는 이름·레벨만 | HUD 폭 절약(좁은 화면에서 겹침 방지) |
| 채팅 확장 | 가로 320dp 시트 / 세로 45% | 하단 300dp 시트 | 두 방향에서 같은 레이아웃 하나로 충분 |
| 좌표 칩 위치 | 대상 카드 아래 | 상단 2행 좌측 | 대상 카드와 겹치지 않게 |
| 스킬 버튼 | 공격 위 2개 | 공격 위 **3개**(정본 스킬이 직업당 3종) — 쿨다운 부채꼴·MP 비용 표시, 탭 즉시 시전 | 정본 12종 = 직업당 3종이라 4~6번 칸은 없다 |
| 방향 | 가로 우선 | 방향 고정 없음(configChanges 로 회전 유지) | 태블릿·세로 사용자도 같은 화면 사용 |
