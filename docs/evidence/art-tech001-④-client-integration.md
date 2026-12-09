# ART-TECH-001 ④ 클라이언트(`origin/client-eldarn`) 통합 구현 — 증거 문서

- 작업일: 2026-12-10 (KST)
- 브랜치: `client-eldarn` (기준 `751b8c7`)
- 적용 자산: ① 캐릭터 4직업×8방향×10모션 · ② 몬스터 5종×8방향×5모션 · ③ 아이소 타일 288종 + 루프 40 + 수관
  - ③은 **2026-12-10 보완본**(`work/eldarn-art-tech001-tiles/`, `eldarn-art-tech001-tiles-v1.zip` 4.5MB) 기준으로 재편입했다.
- 편입 경로: `android-client/tools/build_tech001_assets.py` (assets 복사 + `Tech001Tables.kt` 생성)
- 검수: `android-client/tools/art_gate_v2.py` **25검사 전부 PASS**

---

## 1. 적용 결과 요약

| 요구 | 구현 | 실측·검증 |
|---|---|---|
| 캐릭터 10모션 상태머신 + 8방향 + draw-order | `render/MotionState.kt`(10모션 enum·재생 창), `iso/DrawOrder.kt`(320행 표), `render/GameRenderer.drawTechCharacter` | 37건 Kotlin 시험 통과 · 공격 8프레임이 420ms 창 안에서 전부 재생 |
| 이동 4.0타일/초 유지 + 이동 잔효과 | `game/MoveSpeed.kt` **무변경**, `iso/FootprintFx.kt`(발자국·먼지·잔상) | 시험: 1초 걷기 8~10스텝, 발자국 링버퍼·수명, 달리기 먼지·잔상 |
| 몬스터 5종×8방향×5모션 + 접지 그림자 분리 + 배율표 | `render/Tech001Bank`, `GameRenderer.drawTechMonster`, `render/Tech001Monsters.kt` | 표시 신체높이 49·65·97·130·194px(4.5~18%) 시험 잠금 |
| 아이소 타일 288 + 8프레임 루프 + 수관 분리·페이드 | `iso/TilePalette.kt`, `iso/WorldDecor.kt`, `render/IsoWorldRenderer.kt`, `iso/FootprintFx.CanopyFade` | 게이트 G5(반복 0~0.75%) · G7(페이드 알파 0.42) |
| 1920×1080 골든 씬 3종 | `android-client/tools/golden/GoldenScenes.kt` | `docs/evidence/tech001-golden/scene-{1,2,3}-*.png` + `report.json` |

---

## 2. 좌표계·화면 (64×32 다이아몬드)

```
타일 다이아몬드 좌상단 = (u-v)*32 - 32, (u+v)*16     (배율 1 = 1080p 설계)
접지 앵커(타일 중심)  = (u-v)*32,      (u+v)*16 + 16
이웃 = NE(1)·SE(2)·SW(4)·NW(8) · 깊이 = u+v
```

- `iso/IsoGrid.kt` — 위 식·역투영·해시·이웃 마스크. 안드로이드 의존 0.
- `iso/IsoCamera.kt` — 화면 중심·앵커·배율·카메라 좌표. `visibleRange()` 는 화면 네 모서리를 역투영해 타일 범위를 잡는다.
- 앱: `GameRenderer.updateIsoCamera()` 가 매 프레임 `HudGeometry` 의 `tilePx`(64×scale)·`cameraAnchorY` 로 카메라를 맞춘다.
  배율 1 = 타일 64×32(1080p), 기기 배율은 `HudGeometry.scale` 하나로 따라간다.
- 이동·서버 좌표는 **타일 단위 그대로**이고 투영만 바뀐다. `screenToWorld` 는 아이소 역투영으로 교체(탭 이동·대상 선택 동일 동작).

## 3. 캐릭터 — 10모션 × 8방향

- 모션 표(납품 `motionTable` 그대로): idle 4f/6fps · walk 8f/12 · run 8f/16 · attack 8f/12 · cast 8f/12 · hit 4f/12 · death 8f/10 · block 4f/10 · dodge 6f/15 · interact 6f/10.
- 상태 우선순위: **DEATH > HIT > ATTACK > CAST > BLOCK > DODGE > INTERACT > RUN > WALK > IDLE**.
- 비루프 모션은 클라이언트 재생 창(`MotionPlay.fitMs`)에 맞춰 **모든 프레임이 보이게** 재생한다.
  - attack **420ms**(서버·클라 판정 계약 유지, 8f → 실효 19.05fps) · cast 720ms · hit 260ms · death 800ms(마지막 프레임 유지) · block 560ms · dodge 380ms · interact 640ms.
  - 원본 fps(12·12·10…)는 표에 그대로 보존되고, `MotionPlay.specFrameIndex()` 로 규격 재생도 가능하다.
- 아틀라스: 직업별 2048×2048 2장(16×16 셀), 프레임 순서 = 모션 × 방향 × 프레임(직업당 512). 생성기가 **2048프레임 전수 검산**(페이지·x·y) 후 표를 만든다.
- 접지 그림자: `shadow_{class}.png`(128×52, 접점 64,6)을 **별도 레이어**로 먼저 그린다.
- draw-order: `draw-order.json` 은 포즈 idle·attack·cast 3종만 주므로, 걷기·달리기·방어·회피·상호작용 → idle, 피격·사망 → attack, 시전 → cast 로 전개해 **직업×모션×방향 320행** 표를 만든다.
  - 실제 사용: 무기가 몸 앞인 방향(위·오른쪽 계열)에서는 공격 궤적을 스프라이트 **뒤**, 뒤인 방향(아래 계열)에서는 **앞**에 그린다(칼이 몸을 뚫지 않는다). 방패 없는 직업(궁수·술사·사제)의 `shield` 레이어 부재도 표 그대로다.

## 4. 이동 잔효과 (4.0타일/초 유지)

- `MoveSpeed.TILES_PER_SECOND = 4.0` / `STEP_INTERVAL_MS = 250` — **변경 없음**(정본 유지).
- `iso/FootprintFx.kt`
  - 발자국: 발 접지마다 1개(좌우 ±0.06타일), 수명 2.4s(달리기 1.6s), 알파 0.5→0.
  - 먼지: 달리기 접지·착지·회피에서 발생, 620ms 동안 위로 16px 떠오르며 커진다.
  - 잔상: 달리기 8~9장/초, 회피는 즉시 1장. 같은 10모션 아틀라스 프레임을 0.34 알파로 그린다.
  - 링버퍼(발자국 40 · 먼지 28 · 잔상 10)로 프레임당 할당 0.
- 접지 트리거: `MotionState.contactSeq`(최대 12회/초). 걷기 위상 기반 발소리는 기존대로 초당 4.5회.

## 5. 몬스터 — 5종 × 8방향 × 5모션

- `art/tech001/monsters/{종}/{방향}/{모션}_{프레임}.png` 1,000장 + `shadow/...` 1,000장.
- 모션: idle 4f/6 · move 6f/10 · attack 6f/12 · hit 3f/12 · death 6f/8. 상태 매핑은 idle·block·interact→idle, walk·run·dodge→move, attack·cast→attack, hit→hit, death→death.
- 표시 배율(1080 기준) — 표시 높이는 **가시 신체** 기준이다(납품 신체높이 56·74·96·122·186px):

| 몬스터 | 비율 | 표시 높이 | 배율(캔버스) | 캔버스 |
|---|---:|---:|---:|---|
| 풀슬라임 | 4.5% | 49px | 0.875 | 128×128 |
| 들늑대 | 6.0% | 65px | 0.878 | 152×128 |
| 해골 병사 | 9.0% | 97px | 1.010 | 152×160 |
| 오크 투사 | 12.0% | 130px | 1.066 | 224×208 |
| 돌 골렘 | 18.0% | 194px | 1.043 | 256×256 |

- 기존 서버 인덱스(0 늑대·1 해골·2 슬라임·3 오크·4 골렘) ↔ ② 순서 대응은 `render/Tech001Monsters.kt`(시험 잠금).

## 6. 아이소 타일 288종(평면 지붕 판 4종 포함) · 루프 · 수관

- `iso/TilePalette.kt` — 지형 코드(0~14) → 재질 → 타일.
  - 물: 육지 이웃이 하나라도 있으면 `shore_mXX`(비트 = 육지 이웃), 없으면 물 기본 + **8프레임 루프** 덧그림.
  - 전이: `grass|dirt` · `grass|gravel` · `gravel|flagstone` · `flagstone|sand` 4쌍, 마스크 ON = 같은 재질 이웃(③ `scene.py` 규칙).
  - 지도 밖은 잔디로 이어 깔아 **검은 여백 0**.
  - 기본 변형 선택은 `(3u+5v)` 사다리 + 3타일 저주파 지터 → 이웃과 같은 변형이 붙지 않는다(인접 동일 타일 0~0.75%).
- `render/IsoWorldRenderer.kt`
  - 지면은 **8×8 타일 청크 비트맵**(512×256)으로 구워 LRU 16장 캐시. 화면당 청크 draw 16~24회(타일 개별 draw 2,000회 회피).
  - 물 타일만 루프 프레임을 덧그린다.
  - 오브젝트는 액터와 `u+v` 깊이로 정렬해 앞뒤가 맞는다.
- `iso/WorldDecor.kt` — 지형별 결정적 배치: 숲(나무 줄기+수관 46%·덤불·바위·풀), 풀(풀·꽃·덤불), 길(통·상자·가로등), 광장(우물·노점·수레), 산·절벽(바위·절벽면), 성벽(성벽+횃불 루프+글로우), 유적(기둥·아치), 다리, 던전(벽·기둥·문·잔해·화로 루프). 건물은 벽 + 지붕(수관 레이어) + 굴뚝을 조립한다.
- 수관·지붕: 액터 뒤에 그리고, 플레이어 사각형과 겹치며 플레이어가 뒤에 있으면 **알파 1.0 → 0.42**(5.2/s), 벗어나면 3.0/s 로 복구. 충돌·시야 판정은 그대로.

## 7. 자산 편입·런타임 비용

| 구분 | 파일 수 | 크기 | 런타임 |
|---|---:|---:|---|
| 캐릭터 아틀라스 | 12 | 12.2MB | 직업 페이지 2장(2048² ARGB ≈ 16MB/장) 지연 디코드, 내 직업만 유지 |
| 몬스터 | 2,000 | 12.5MB | 필요한 프레임만 디코드 |
| 타일·수관 | 288 | 1.3MB | 지연 캐시 |
| 루프 | 40 | 0.2MB | 지연 캐시 |
| **합계** | **2,337** | **25.9MB** | 몬스터 프레임 LRU 96장(≈7.5MB) · 청크 LRU 16장(≈8MB) |

- 편입은 `python3 android-client/tools/build_tech001_assets.py` 한 번. `--check` 는 쓰기 없이 수량만 확인.
- 몬스터 프레임은 `LinkedHashMap` LRU, 장식 배치는 `WorldDecor.SpotPool(2048)` 로 **프레임당 객체 할당 0**.

## 8. 골든 씬 3종 (1920×1080 풀프레임)

| 파일 | 내용 | 주요 수치 |
|---|---|---|
| `docs/evidence/tech001-golden/scene-1-plaza.png` | 마을 광장 — 판석 광장·집 3채·우물·노점·가로등·담장·나무·캐릭터 3·몬스터 2 | S 0.292 · V 0.393 · **R≥G≥B** · 검은 여백 0 |
| `scene-2-combat.png` | 전투 — 공격(3프레임)·피격·늑대·오크·골렘·데미지 수치·공격 궤적 | S 0.359 · V 0.346 · 캐릭터 135px |
| `scene-3-canopy.png` | 수관 가림 — 던전 안뜰 + 숲 수관, 플레이어 위 수관이 0.42로 페이드 | 페이드 24장 · 최소 알파 0.42 |

- 김유담 님 요청(2026-12-10): 광장 평균 톤을 **따뜻한 석조**(R≥G>B, S 0.28~0.40, V 0.38~0.58)로 → 위 수치로 통과.
- 렌더러는 앱과 **같은 순수 코어**(IsoCamera·TilePalette·WorldDecor·MotionPlay·FootprintFx·DrawOrder·EntityScale)를 쓰고, 앱의 `drawAmbience`(갈색 틴트 + 따뜻한 안개)를 같은 값으로 얹는다. 비네트는 화면 장치라 게이트에서 제외.

## 9. 검증 결과

| 검사 | 결과 |
|---|---|
| `python3 android-client/tools/verify_stage1.py` | **PASS — 문제 0건** (XML 21 · 리소스 참조 471 · Kotlin 58 · 오퍼코드 26종 · 메시지 13종) |
| `python3 android-client/tools/verify_golden_vectors.py` | **PASS — 문제 0건** (벡터 82건) |
| `python3 android-client/tools/art_gate_v2.py` | **PASS — 16검사** (G1~G8, 장면 3 × 피복·톤·반복·캐릭터) |
| 순수 Kotlin 시험(kotlinc + JUnit) | **OK (37 tests)** — `MotionStateTest` 17 · `Tech001CoreTest` 19 · `EntityScaleTest` 1 (기존) |
| 앱 모듈 컴파일(kotlinc + android.jar 34) | **EXIT 0** — `render/`·`game/`·`iso/`·`net/`·`res/`·`audio/`·`protocol/`·`lifecycle/` + R·BuildConfig 스텁 |
| `server/`·`seed/`·`tools/` 변경 | **0줄** |

게이트 실측(요약)

```
G2 피복    1-plaza 검정 0.00% · 변 검정 0px        (3장 모두)
G3 톤      1-plaza S 0.292 V 0.393 R≥G≥B=True
G4 외곽선   검은 외곽선(V<0.03) 최대 0.444% · 총 4px · 표본 18
G5 반복     0.75% / 0.00% / 0.27% (≤3%)
G6 캐릭터   135.0px = 12.50%
G7 수관     3-canopy 페이드 24장 · 최소알파 0.42
G8 자산     타일 288 · 루프 40 · 몬스터 2,000 · 캐릭터 아틀라스 12
```

## 10. 알려진 한계 (숨기지 않고 기록)

1. **Android 실기기 검증 없음** — 이 환경에는 Android SDK/에뮬레이터가 없다. 앱 모듈은 `android.jar`(API 34) + androidx/okhttp 로 **컴파일만** 확인했고, 실행 프레임·메모리·발열은 김유담 님 측 빌드에서 확인해야 한다.
   - `ui/`·`update/` 는 androidx.fragment 의존이 걸려 정적 컴파일 범위에서 제외했다(이번 변경과 무관, 시그니처 무변경).
2. **건물 지붕** — ③ 타일의 지붕은 위에서 본 다이아몬드 한 장이라 처마 곡면·박공 조합이 없다(③ README 의 "건물 완성 세트 아님" 한계 그대로). 벽+지붕+굴뚝 조립까지만 했다.
3. **물 타일** — ③ 물은 8프레임 루프를 정적 물 위에 덧그리는 방식이라 1x 에서 물결 문양이 타일 단위로 보인다(원본 ③ `preview-scene.png` 와 같은 질감).
4. **공격 재생** — 원본 12fps 그대로면 667ms 인데 클라 판정 창이 420ms 라, 8프레임을 420ms 에 균등 배분해 재생한다(마지막 프레임까지 보임). 12fps 규격 재생이 필요하면 `MotionPlay.fitMs(ATTACK)` 을 667 로 올리고 서버 공격 간격을 함께 늘려야 한다.
5. **APK 증가** — assets 25.9MB 추가. 캐릭터 아틀라스 페이지 1장이 ARGB 16MB 이므로 저사양 기기에서는 내 직업 2페이지만 유지하는 현재 정책이 최소선이다.
6. 달리기 배수는 여전히 **모션만**(4.0 단일 속도). 서버 허용치와 함께 정해야 한다(2026-12-09 보고 유지).

## 11. 다음 단계

1. 김유담 님 측 CI: `:app:assembleDebug` + 실기기에서 새 아트 확인(캐릭터 10모션·몬스터·수관 페이드).
2. 스킬 12종 → `cast` 모션·VFX 연결(현재 시전 입력 경로는 있으나 서버 오퍼코드가 v2 대기).
3. 건물 조립 세트(지붕 박공·창·문 변형)와 물가 흙·자갈 호안(③ 한계 3·4) 보완 시 `WorldDecor`·`TilePalette` 표만 갱신하면 된다.
