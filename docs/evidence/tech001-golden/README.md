# ART-TECH-001 ④ 골든 씬 — 검증 산출물

`Eldarn-client` 안드로이드 클라이언트 통합본을 1920×1080 풀프레임 3장으로 렌더한 **검수 기준 화면**이다.
앱과 같은 순수 Kotlin 코어(`iso/`·`render/`)로 그리므로 그림이 곧 규칙의 결과다.

| 파일 | 장면 | 지형 톤(`--terrain`) |
|---|---|---|
| `scene-1-plaza.png` | 마을 광장 — 석조 바닥·건물 4채·우물 | `stone` |
| `scene-2-combat.png` | 숲 벌판 전투 — 잔디·데미지 수치 | `forest` |
| `scene-3-canopy.png` | 숲 수관 가림 — 수관 0.42 알파·던전 입구 | `forest` |
| `report.json` | 장면별 실측치(카메라·타일 수·캐릭터 높이·수관 알파·톤·그림자·데미지 박스) | — |

## 다시 그리기

```bash
# 1) 골든 씬 렌더러 컴파일(순수 Kotlin + AWT)
kotlinc -d golden.jar \
  android-client/app/src/main/java/m/eldarn/client/iso/*.kt \
  android-client/app/src/main/java/m/eldarn/client/render/{MotionState,WorldMap,EntityScale}.kt \
  android-client/app/src/main/java/m/eldarn/client/game/MoveSpeed.kt \
  android-client/tools/golden/GoldenScenes.kt

# 2) 렌더 → docs/evidence/tech001-golden/
java -Djava.awt.headless=true -cp golden.jar:kotlin-stdlib.jar \
  m.eldarn.golden.GoldenScenesKt android-client/app/src/main/assets docs/evidence/tech001-golden
```

## 2026-12-10 보완 ② — ㄱ자 2층 외벽 · 오른쪽 면 음영 · 광장 천막 제외

| 항목 | 결과 |
|---|---|
| 2층 외벽 | 앞(남서) 면 한 줄 → **ㄱ자**(앞면 + 오른쪽 남동면)로 확장. 6×4 건물 기준 6칸 → **9칸** |
| 결함 해소 | 오른쪽 면에 1층 벽 **꼭대기 면**이 지붕 아래 띠로 비치던 것 → 벽면으로 채워짐 |
| 오른쪽 면 음영 | `WorldDecor.EAST_SHADE` **0.94** — 광원(좌상단) 반대편 1·2층 벽에만 RGB 배율 |
| 광장 천막 | 광장 잡화 배치·골든 프롭에서 `awning`(붉은 줄무늬) 제외 — 자산에는 남긴다(타일 288 그대로) |
| G15 기준 | 벽 p50 **0.43~0.50**(참고치 0.451) · 지붕 p50 0.408±0.02 · 벽 p90 ≤0.53 · 지붕<벽 |
| G17 신규 | 지붕 아래 6~34px 띠의 노출 1층 꼭대기 면(갈색 S>0.30) 비율 ≤30% — 이전 604fa23 남동 **52.0% FAIL** → **11.6% PASS** |
| 실측 | 지붕 p50 **0.404** · 벽 p50 **0.455** · 벽 p90 **0.498** · 남서 갈색 18.3% / 남동 11.6% |

## 2026-12-10 보완 — 평면 지붕 판 4종 · 보완 3건

| 항목 | 결과 |
|---|---|
| 평면 지붕 판 4종(64×64 널판·기와·짚·석판) | 광장 건물 4채가 판 종류를 하나씩 쓴다(기와 24장·널판 20장·석판 15장·짚 6장) |
| 판 낮은 대비 | 한 판 상면 편차 ±1.9~2.9% (규격 ±6%) · 판 이음선 1px −0.02 · 처마(두께) 상면 −0.034~0.052 |
| 마루·처마 | 마루는 뒤쪽 두 변 **1px** 밝게(×1.12), 처마는 앞쪽 두 변 1px · 0.62 → **0.52**(명도 −0.04) |
| 벽 줄눈 | 회벽 명도 상한 **0.52** — 벽 p90 0.596 → **0.502** |
| 광장 판석 변형 | 2×2 → **4×4** 블록 · 512px 얼룩 밝은 점 0.075 → 0.095(판석) |
| 전투 잔디 | 512px 얼룩 밝은 점 0.075 → 0.084 · 채널 배율 +13% |
| 실측(G15, 604fa23) | 지붕 p50 **0.404** · 벽 p50 **0.439** · 벽 p90 **0.502** (지붕 < 벽) — ㄱ자 2층 반영 후 값은 위 절 |

## 게이트(숫자 검수)

```bash
python3 android-client/tools/art_gate_v2.py                  # 세 장 모두(auto)
python3 android-client/tools/art_gate_v2.py --terrain stone  # 석조 기준(광장)
python3 android-client/tools/art_gate_v2.py --terrain forest # 숲 기준(2·3)
python3 android-client/tools/art_gate_v2.py --json gate.json # 측정값 저장
```

톤 기준

| terrain | 채도 S | 명도 V | 색 계열 |
|---|---|---|---|
| `stone` | 0.28~0.40 | 0.38~0.58 | R ≥ G > B |
| `forest` | 0.40~0.60 | 0.40~0.58 | G ≥ R ≥ B |

검사 26종(auto 기준): 형식·피복·톤·외곽선·타일 반복(≤3%)·캐릭터 비율(12~15%)·수관 페이드(0.40~0.46)·
자산 정합(타일 288·몬스터 1,000·루프 40·아틀라스 12)·숲 바닥 V≥0.38·광장 S 0.30~0.33·
건물 그림자(−10~−18px, 주변보다 어두움)·우물 S≤0.30·수관 변형 ≥12종·데미지 가독(외곽선+글자)·
지붕·벽 명도(G15)·**지붕 아래 측면 채움(G17)**·평면 지붕 판(G16).

## 육안 검수 7건 ↔ 구현 위치

| # | 요청 | 구현 |
|---|---|---|
| 1 | 숲 전체 명도 — 수관 하이라이트·틈새 빛 | `TerrainLight.CANOPY_GAIN`(색 3단) + `dappleSpots()`(틈새 빛, 반지름 78px) |
| 2 | 잔디 — 올리브·황록 6단 + 512px 얼룩 | `TerrainLight.GRASS_GRADE`(6단, 채도 0.40~0.45 대역) + `blotch()`(u16칸·v32칸 = 512px) |
| 3 | 판석 — 대각선 띠 깨기, 채도 0.30~0.33 | `TilePalette.variantIndex`(블록 해시+패리티 순열+이웃 회피) · `mirrorAt()` · `tileJitter()` · `blotch()` |
| 4 | 건물 2.5D 높이·좌하단 그림자 | `WorldDecor.building`(**ㄱ자 2층** `STORY_LIFT` 30px · 오른쪽 면 `EAST_SHADE` 0.94, 지붕 `ROOF_LIFT` 80px) · `buildingShadowPolygon`(−14px, +8px) |
| 5 | 우물 청록 채도 낮추기 | `TerrainLight.WELL_SATURATION` 0.40 — 장식 채도 배율(채도 0.26 실측) |
| 6 | 수관 12종 이상 + 크기·색 3단 | `TerrainLight.canopyVariant`(나무 5 × 색 3 × 크기 3 = 45종) |
| 7 | 데미지 숫자 가독 | `GoldenScenes.drawDamage` — 1px 진한 외곽선 8방향 |
