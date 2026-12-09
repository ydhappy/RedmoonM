# ART-TECH-001 ④ 골든 씬 — 검증 산출물

`Eldarn-client` 안드로이드 클라이언트 통합본을 1920×1080 풀프레임 3장으로 렌더한 **검수 기준 화면**이다.
앱과 같은 순수 Kotlin 코어(`iso/`·`render/`)로 그리므로 그림이 곧 규칙의 결과다.

| 파일 | 장면 | 지형 톤(`--terrain`) |
|---|---|---|
| `scene-1-plaza.png` | 마을 광장 — 석조 바닥·건물 3채·우물 | `stone` |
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

검사 14종: 형식·피복·톤·외곽선·타일 반복(≤3%)·캐릭터 비율(12~15%)·수관 페이드(0.40~0.46)·
자산 정합(타일 284·몬스터 1,000·루프 40·아틀라스 12)·숲 바닥 V≥0.38·광장 S 0.30~0.33·
건물 그림자(−10~−18px, 주변보다 어두움)·우물 S≤0.30·수관 변형 ≥12종·데미지 가독(외곽선+글자).

## 육안 검수 7건 ↔ 구현 위치

| # | 요청 | 구현 |
|---|---|---|
| 1 | 숲 전체 명도 — 수관 하이라이트·틈새 빛 | `TerrainLight.CANOPY_GAIN`(색 3단) + `dappleSpots()`(틈새 빛, 반지름 78px) |
| 2 | 잔디 — 올리브·황록 6단 + 512px 얼룩 | `TerrainLight.GRASS_GRADE`(6단, 채도 0.40~0.45 대역) + `blotch()`(u16칸·v32칸 = 512px) |
| 3 | 판석 — 대각선 띠 깨기, 채도 0.30~0.33 | `TilePalette.variantIndex`(블록 해시+패리티 순열+이웃 회피) · `mirrorAt()` · `tileJitter()` · `blotch()` |
| 4 | 건물 2.5D 높이·좌하단 그림자 | `WorldDecor.building`(2층 벽 `STORY_LIFT` 30px, 지붕 `ROOF_LIFT` 80px) · `buildingShadowPolygon`(−14px, +8px) |
| 5 | 우물 청록 채도 낮추기 | `TerrainLight.WELL_SATURATION` 0.40 — 장식 채도 배율(채도 0.26 실측) |
| 6 | 수관 12종 이상 + 크기·색 3단 | `TerrainLight.canopyVariant`(나무 5 × 색 3 × 크기 3 = 45종) |
| 7 | 데미지 숫자 가독 | `GoldenScenes.drawDamage` — 1px 진한 외곽선 8방향 |
