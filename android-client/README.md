# RedmoonM Android 클라이언트 (`android-client`)

폰에 설치해 실행하면 우리 서버(`wss://…/ws`)에 붙어 캐릭터로 월드에 들어가는 **네이티브 Kotlin 앱**입니다.
WebView 웹 게임이 아닙니다. 월드는 `SurfaceView` + 전용 렌더 스레드가 `Canvas` 2D로 그리고,
로그인·캐릭터·채팅 입력만 네이티브 뷰를 씁니다(글자 입력에는 IME가 필요합니다).

- 패키지 `m.redmoonm.client` · 앱 이름 `RedmoonM` · minSdk **26** · targetSdk/compileSdk **34**
- 프로토콜 v1 (`docs/03-프로토콜.md`, `src/RedmoonM.Protocol` 과 바이트 단위 일치)
- 기본 서버: `wss://game-production-fce22038.up.railway.app/ws` (`app/build.gradle.kts` 의 `BuildConfig.SERVER_URL`)

## 화면과 조작

| 요소 | 구현 |
| --- | --- |
| 월드 | `render/GameSurfaceView.kt` (렌더 스레드 60fps) + `render/GameRenderer.kt` (타일·엔티티·HUD) |
| 이동 | 좌하 고정 조이스틱, 데드존 0.20R, 8방향 스냅, 걷기 1타일/200ms · 달리기 4타일/250ms, 1회 8타일 상한 |
| 공격 | 우하 버튼, 120ms 디바운스, 홀드 시 200ms 연사, 사거리 3타일 밖이면 전송하지 않음 |
| 대상 | 몬스터 탭 → 대상 카드(이름·Lv·HP·거리), 같은 대상 재탭 = 공격, 빈 땅 탭 = 대상 해제 + 탭 지점으로 이동(≤8타일) |
| HUD | Lv/이름, HP·MP·EXP 바(라벨+숫자), 골드, RTT, 좌표·채널·접속자, FPS |
| 채팅 | 하단 접힘 바 → 45% 시트, 근거리/채널 스코프, 200자 제한, 초당 3회 제한 |
| 소지품 | 서버가 `InventoryList(11)` 에 응답하면 목록 표시, 없으면 "v1 서버에는 소지품 목록 응답이 없습니다" 안내 |
| 스킬 | v1에 오퍼코드가 없어 비활성(`v2` 배지) |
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

`-PdmVersionCode/-PdmVersionName` 을 생략하면 `1` / `1.0.0` 으로 빌드됩니다(로컬 확인용).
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
- 벡터 리소스: `app/src/test/resources/golden_vectors.json` (생성: `work/redmoonm/test/dump_vectors.py`)

## 설계서와 다른 점

| 항목 | 설계서(07) | 구현 | 이유 |
| --- | --- | --- | --- |
| 스플래시(S0) | 0.8~1.2초 스플래시 | 없음 | 앱 시작이 즉시 로그인 화면이라 중간 화면이 이득이 없음 |
| UI 툴킷 | Compose 또는 View | XML View + SurfaceView Canvas | 게임 화면은 Canvas, 입력 폼만 View가 가장 단순 |
| 인벤토리 | v1에 패킷 없음(빈 슬롯) | `InventoryList(11)/111` 응답이 오면 표시 | 저장소 소스에 이미 11/111이 추가됨(소스 우선). 서버 미구현이면 안내 문구 |
| 직업 표시 | 카드에 직업명 | 카드에 직업명, HUD에는 이름·레벨만 | HUD 폭 절약(좁은 화면에서 겹침 방지) |
| 채팅 확장 | 가로 320dp 시트 / 세로 45% | 하단 300dp 시트 | 두 방향에서 같은 레이아웃 하나로 충분 |
| 좌표 칩 위치 | 대상 카드 아래 | 상단 2행 좌측 | 대상 카드와 겹치지 않게 |
| 스킬 버튼 | 공격 위 2개 | 공격 위 2개(비활성, 탭 시 토스트) | 같음 |
| 방향 | 가로 우선 | 방향 고정 없음(configChanges 로 회전 유지) | 태블릿·세로 사용자도 같은 화면 사용 |
