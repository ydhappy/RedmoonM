# 엘다른 클라이언트 — 빌드 피드백 반영 근거 (2026-12-09)

김유담(@kimyudam6) 님 측 `60808f1` 빌드 결과(단위 테스트 123건 통과 · APK 19,233,070 bytes)와 함께 온
**다음 커밋 필수 반영 4가지**를 이 커밋에서 반영했다. 이 문서는 그 수치와 계산 근거를 남긴다.

| # | 지시 | 반영 |
| --- | --- | --- |
| 1 | `versionCode` 1 → **2** (업데이트 미인식 수정) | `app/build.gradle.kts` 기본값 `2` (`versionName` `0.2.0-mvp`) |
| 2 | 이동 속도 **4.0타일/초** 확정 · 클라 보간·예측 통일 | `game/MoveSpeed.kt` 신설, 전 상수 단일화 |
| 3 | 캐릭터 **12.5%** · 몬스터 등급별 **4.5/6/9/12/18%** | `render/EntityScale.kt` 비율 표 |
| 4 | 공격 **12fps 유지 · `ATTACK_MS` 320 → 420ms** | `render/MotionState.kt` + 계약 시험 |

---

## 1. `versionCode` 2

- 이전: `dmVersionCode` 기본값 `1` / `dmVersionName` 기본값 `1.0.0`.
  CI 릴리스는 `-PdmVersionCode=1000+RUN` 을 넘기지만, **디버그 APK**(`eldarn-client-debug.apk`)는 기본값으로
  빌드되어 `versionCode=1` 이었고, 기기에서 새 빌드를 업데이트로 인식하지 못했다.
- 이후: 기본값 `2` / `0.2.0-mvp`. 서버 정본 버전(`0.2.0`)과 이름을 맞췄다.
  `-PdmVersionCode/-PdmVersionName` 주입 규칙은 그대로다(`android-client/README.md` 갱신).

## 2. 이동 속도 4.0타일/초

### 근거
- 판독 영상의 우리 클라이언트 실측: **걷기 5타일/초**(1타일/200ms) · **크게 밀기 16타일/초**(4타일/250ms).
  같은 캐릭터가 입력 세기에 따라 3.2배까지 빨라져, ①서버 판정과 어긋나고 ②화면 x 표준편차(±1.28타일)가 커졌다.
- 지시로 **4.0타일/초 하나**를 정본으로 확정(서버 이동 판정도 동일 적용 예정).

### 반영(전수 검색 후)
| 파일 | 이전 | 이후 |
| --- | --- | --- |
| `game/MoveSpeed.kt` (신설) | — | `TILES_PER_SECOND = 4.0f` · `STEP_INTERVAL_MS = 250L` |
| `render/GameSurfaceView.kt` | 걷기 `WALK_INTERVAL_MS=200`, 크게 밀기 `steps=4 / RUN_INTERVAL_MS=250` | 1회 **1타일 / 250ms** (= 4.0타일/초). 다음 전송 시각을 정확히 맞춰(고정 40ms 폴링 제거) 실제 간격이 250ms 로 유지된다 |
| `render/MotionState.kt` | `WALK_SPEED_TILES = 5f` | `= MoveSpeed.TILES_PER_SECOND` (위상 정규화 기준 4.0) |
| `render/GameRenderer.kt` | 이동 중 `max(speedTiles, 5f)` | `max(speedTiles, MoveSpeed.TILES_PER_SECOND)` |

- 계산: 1,000ms ÷ 4.0타일 = **250ms/타일**. 조이스틱을 크게 밀어도 속도는 같고, 1.2초 이상 계속 이동하면
  `Motion.RUN`(모션 위상 ×1.6)으로 **애니메이션만** 바뀐다. 클라이언트 예측이 서버 판정(4.0)을 넘지 않는다.
- `SNAPSHOT_INTERVAL_MS(100ms)` 보간과 `MAX_MOVE_TILES(8)` 상한은 속도 상수가 아니므로 유지했다.

## 3. 표시 배율 표

배율의 기준은 **1920×1080 설계 좌표계의 화면 높이(1080px)** 다. 아트방향 v2 지시서의
"1080p 화면 높이 11~13%, 대표 12% ≈ 130px" 와 같은 기준이며, 기기에서는 `HudGeometry.scale` 을 곱한다.

| 대상 | 배율 | 높이(px @1080) | 이전 |
| --- | --- | --- | --- |
| 캐릭터 4직업 | **12.5%** | **135** | 150 (13.9%) |
| 풀슬라임 `monsters-02` | **4.5%** | **49** (48.6) | 48 |
| 들늑대 `monsters-00` | **6.0%** | **65** (64.8) | 96 |
| 해골 병사 `monsters-01` | **9.0%** | **97** (97.2) | 110 |
| 오크 투사 `monsters-03` | **12.0%** | **130** (129.6) | 130 |
| 돌 골렘 `monsters-04` | **18.0%** | **194** (194.4) | 190 |
| NPC(범위 밖) | 유지 | 140 | 140 |

- **납품 캔버스는 그대로 둔다** — 캐릭터는 80×120(1단계)·96×144(아트방향 v2) 모두 가로:세로 2:3 이므로,
  렌더러가 캔버스 높이로 나눠 그리면(`targetH / bmp.height`) 어느 캔버스든 표시 높이는 135px 로 같다.
  발 기준선도 캔버스 높이 비율(`CHAR_FEET_RATIO = 117/120`)로 따라간다.
- 몬스터는 **보이는 알파 높이**(`spriteBounds`)를 표 값에 맞춘다 — 120×120 캔버스 안에서 실제 그림 크기가
  종마다 달라서, 캔버스가 아니라 그림 높이가 배율 표의 대상이다.

## 4. 공격 모션 12fps 유지 · `ATTACK_MS` 420ms

- 공격 프레임은 5장 · 12fps → 재생 시간 **5 ÷ 12 = 416.7ms**.
- 이전 `ATTACK_MS = 320ms` 에서는 320ms 시점 프레임 인덱스가 3(4번째)이라 **5번째 프레임이 잘렸다**.
- `420ms` 로 올려 416.7ms 를 끝까지 재생한다(돌진 12px·90ms → 복귀 330ms 로 비율 유지).
- 계약 시험(`ClientAssetContractTest`)에 `5프레임/12fps ≤ ATTACK_MS(420)` 과 마지막 프레임 인덱스 4 를 잠갔다.

---

## 검증

```
$ python3 android-client/tools/verify_stage1.py
== 1단계 정적 검증 ==
  · XML 21개 형식 확인
  · XML 리소스 참조 471건 확인
  · Kotlin 49개 · R 참조 146건 확인
  · 프레임 상수 VERSION=1 LENGTH_PREFIX_SIZE=4 HEADER_SIZE=3 MAX_PAYLOAD_SIZE=4096 MAX_STRING_LENGTH=512
  · 오퍼코드 26종 값 일치
  · 메시지 필드 순서 13종 대조 (정본 개정 85bf8d1 포함)
  · 4직업 id 0~3 매핑 확인
  · EnterWorld 선도착 스냅샷 처리 확인
  · 화면 리소스·코드에 RedmoonM 0건
PASS — 문제 0건

$ python3 android-client/tools/verify_golden_vectors.py
  · 벡터 82건 — 프레임 46 · decode_ok 43 · decode_err 14 · frame_err 18 · frame_ok_raw 3 · two_frames 2 · encode_err 2
  · 정본 문서 표 16종 ↔ REF 와이어 순서 일치
  · Messages.kt 인코더 7종 write 순서 일치
PASS — 문제 0건
```

- 갱신한 단위 시험: `EntityScaleTest`(배율 표 135 · 65/97/49/130/194), `MotionStateTest`(4.0 정본 · 420ms 전이),
  `ClientAssetContractTest`(5프레임@12fps ≤ 420ms).
- 이 작업 환경에는 JDK/Gradle/Android SDK 가 없어 `:app:testDebugUnitTest` 는 실행하지 못했다.
  컴파일·시험 실행은 김유담 님 측 빌드에서 확인한다.
- `server/` · `seed/` · `tools/` 는 **0줄 변경**(서버 이동 판정 4.0 적용은 서버 측 작업).
