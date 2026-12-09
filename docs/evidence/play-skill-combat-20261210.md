# 플레이·스킬·전투 연동 + 리소스 경량화 (2026-12-10)

`origin/client-eldarn` (부모 `9d9be56`) 위에 **실제 서버에 붙어서 노는 흐름**을 완성한 1차 커밋의 근거 문서.

## 1. 점검 — 끊겨 있던 곳

| 영역 | 이전 상태 | 근거 |
| --- | --- | --- |
| 스킬 | 버튼을 누르면 `onSkillLocked()` 토스트만. 패킷 없음, 클라이언트에 스킬 오퍼코드 자체가 없음 | `GameSurfaceView` SKILL 분기, `Protocol.kt` |
| 전투 피드백 | 140 `CombatEvent`·141 `DeathNotice`·142 `StatUpdate`·149 `MvpEffect` 파서 없음. 데미지는 **스냅샷 HP 감소를 추정**해 그림(치명타·회복·MISS 구분 불가) | `Messages.kt`, `GameRenderer.drawWorldEntities` |
| 사망/부활 | 사망 상태·팝업·부활 요청 전무 | `GameState`, `GameRenderer` |
| EXP 바 | `exp % 1000` 으로 나눠 서버 곡선과 불일치(1레벨 필요 60, 10레벨 필요 2,129) | `GameRenderer.drawExpBar` |
| 전투 거리 | 클라이언트는 **체비셰프**, 서버 `Entity.DistanceTo` 는 **맨해튼** → 대각선에서 화면은 사거리 안, 서버는 거절 | `Entity.cs:72`, `CombatSystem.InRange` |
| 리소스 | `art/bg.png`(3.4MB, 1672×941 RGB)가 `SpriteBank.preloadAll()` 에서 **디코드만 되고 어디에도 그려지지 않음** | `SpriteBank`, 화면 어디에도 사용처 없음 |

## 2. 서버가 실제로 받는 스킬 경로

`src/Eldarn.Host/Program.cs:35` 가 `Game__SeedProfile` 기본값을 **"mvp"** 로 둔다. MVP 카탈로그는
`SkillCatalog.Replace(catalog.ToSkillDefinitions())` 로 교체되고, 스킬 사용은 다음 두 길이 있다.

| 경로 | 오퍼코드 | 요구 조건 | 응답 | 이번 선택 |
| --- | --- | --- | --- | --- |
| `MvpUseSkill` | **68** `{int32 skillId, int32 targetId(0=자기)}` | `MvpCatalog.CanUseSkill` (직업 일치). 스킬 습득 불필요 | **149** `{skillId, code, x, y, mpLeft, cooldownMs, count, count×(entityId, damage, hpLeft, killed, critical)}` | **주 경로** |
| `SkillCast` | 22 `{string skillId, targetId, x, y, sequence}` | `session.LearnedSkills.Contains(skillId)` — MVP 캐릭터는 습득 기록이 없다 | 119 `{success, code, message, skillId, damage, critical, targetsHit, mpLeft, cooldownMs}` | 인코더·파서만 두고 사용하지 않음(응답은 처리) |

정본 §5 의 와이어 순서를 그대로 옮겼고, `verify_stage1.py` 의 메시지 필드 순서 대조에 5종을 추가해 잠갔다.

## 3. 구현

### 프로토콜 (`protocol/`)
- `Op`: 22·60·68·119·140·141·142·149 추가, `DISPATCHABLE` 등록(미지 오퍼코드 폐기 규칙 유지).
- `Messages.kt`: `CombatEventMsg`·`DeathNoticeMsg`·`StatUpdateMsg`·`SkillCastResultMsg`·`MvpEffectMsg`(+대상) 파서,
  `ClientMessages.mvpUseSkill/skillCast/respawn` 인코더.

### 상태 (`game/`)
- `CombatPing`(피해·치명타·처치·회복·MISS·남은 HP), `GainPing`(EXP·골드) 큐 — 렌더 스레드가 프레임에서 소비.
- 사망 상태(`dead`·`deathKiller`·`deathPenaltyExp`·`respawnSeconds`·`respawnInSeconds()`), `applyStats`/`applyMp`/`applyHp`.
- 쿨다운 맵(`setCooldown`·`cooldownLeftMs`·`cooldownRatio`), 레벨업(`levelUpAtMs`).
- **첫 스냅샷은 기준선**(`snapshotBaseline`) — 입장 직후 저장된 EXP 를 "획득"으로 띄우거나 레벨업으로 오인하지 않는다.
- `manhattan()` 추가 — 전투 거리는 서버와 같은 맨해튼, 이동 상한은 체비셰프(서버 `World.Move` 와 동일).

### 화면
- `GameSurfaceView`: 스킬 칸 → `SkillRules` 판정 → `MvpUseSkill` → 시전 모션·VFX(대상 발밑/내 발밑)·SFX·햅틱.
  실패 시 낙관적 쿨다운을 푼다(`GameClient.handleErrorCode`). 사망 중에는 이동·공격·대상 탭을 막고 부활 버튼만 받는다.
- `GameRenderer`: 서버 이벤트 기반 수치(치명타 금색·회복 초록·MISS 회색·내 피격 적색), 피격 명멸/스파크/사망음,
  EXP·골드 획득 표시, 레벨업 빛기둥+배너, 스킬 쿨다운 부채꼴·남은 초·MP 비용·MP 부족 표시, 사망 팝업(카운트다운·부활 버튼),
  EXP 바를 서버 곡선으로 교체.
- `HudGeometry`: 사망 팝업·부활 버튼 사각형(안전 영역 안, 48dp 이상) — 시험으로 잠금.
- `GameActivity`: 사망·부활 안내/소리, 스킬 창(3종 MP·쿨다운·사거리·남은 쿨다운).

### 중복 방지
서버 이벤트가 정본이므로 HP 차이 추정 수치는 **최근 450ms 안에 이벤트를 받았으면 쉰다**.
스킬 AoE 는 서버가 대상마다 149 로 결과를 주므로 대상 수만큼 수치가 뜬다.

## 4. 리소스 경량화

| 구분 | 전 | 후 | 근거 |
| --- | --- | --- | --- |
| `assets/` 전체(바이트) | 39.63MiB (41,553,893B) | **36.37MiB (38,140,784B)** | −3.26MiB (−8.2%) |
| `assets/art/` | 31.00MiB (du 38M) | 27.75MiB (du 35M) | `art/bg.png` 3,413,109B 제거 |
| `assets/audio/` | 8.33MB | 8.33MB | 무변경(BGM 5곡·SFX 27종, 재인코딩은 손실) |

- 삭제: `art/bg.png` — 코드가 디코드만 하고 그리지 않는 고아 자산. 타이틀 배경은 `res/drawable-nodpi/eldarn_title.webp`.
  시작 시 1672×941 RGBA 디코드(약 6.3MB)도 함께 사라져 첫 진입 메모리가 줄어든다.
  `SpriteBank.BG`/`background()`/`preloadAll()` 항목을 같은 커밋에서 제거했다.
- **하지 않은 것**: tech001 PNG 2,340장의 WebP 전환. 무손실 WebP 로 아틀라스 1장이 1.20MB→0.82MB(−32%)로
  약 8MB 를 더 줄일 수 있지만, (1) `art_gate_v2` G8 이 tech001 디렉터리의 `.png` 수량(288·40·2000·12)을 세고,
  (2) 골든 씬 생성기(`tools/golden/GoldenScenes.kt`)가 AWT `ImageIO` 로 자산을 읽는데 **ImageIO 는 WebP 를 읽지 못하며**,
  (3) 실기기 검증 없이 2,340파일 포맷을 바꾸는 것은 "골든 씬·게이트 수치 유지" 조건과 충돌한다. 다음 단계 후보로 남긴다.
- tech001 PNG 는 이미 zopfli 수준이라 PIL 재압축 이득이 0%였다(측정).

## 5. 검증

| 검사 | 결과 |
| --- | --- |
| `python3 android-client/tools/verify_stage1.py` | **PASS — 문제 0건** (Kotlin 62 · R 참조 147 · 오퍼코드 26종 · 메시지 18종) |
| `python3 android-client/tools/verify_golden_vectors.py` | **PASS — 문제 0건** (벡터 82건) |
| `python3 android-client/tools/art_gate_v2.py` (auto) | **PASS — 26검사** |
| `... --terrain stone` / `--terrain forest` | **PASS — 14검사 / 16검사** |
| 순수 Kotlin 시험(kotlinc 2.0.21 + JUnit 4.13.2 + JDK 17) | **OK — 170건**(18 클래스, 신규 `SkillCombatTest` 22건 포함) |
| 앱 모듈 정적 컴파일(kotlinc + `android.jar` API 34 + androidx core/fragment/activity/lifecycle + okhttp) | **EXIT 0** (`ui/`·`update/` 포함 전 파일) |

신규 `SkillCombatTest` 가 잠그는 것: 12종 MP·쿨다운·사거리(seed/mvp 1:1), 판정(사망·MP·쿨다운·대상·맨해튼 사거리·대각선),
패킷(68·22·60 와이어 순서, 140·149·119·141·142 파싱), 상태(획득·레벨업·사망/부활·쿨다운·맵), EXP 곡선, 사망 팝업 배치.

## 6. 한계 / 다음 단계

1. **실기기 검증 없음** — 이 환경에는 Android SDK·에뮬레이터가 없다. 컴파일까지만 확인했고, 손맛(쿨다운 표시·사망 팝업·
   수치 크기)은 김유담 님 측 빌드에서 봐야 한다.
2. **스킬 3칸** — 정본 스킬이 직업당 3종이라 "1~6번 퀵슬롯"은 만들 수 없다. 6칸을 원하면 시드에 스킬을 추가해야 한다(서버 계약 변경).
3. **자동 사냥(AUTO)** — 여전히 안내만. 서버에 자동 전투 규칙이 없다.
4. **아이템 퀵슬롯** — `UseItem(14)` 미연결(v2).
5. **WebP 전환** — 위 3가지 이유로 보류. 골든 씬 생성기를 WebP 지원으로 바꾸는 작업이 선행돼야 한다.
