# 17. 서버 MVP 매칭 (seed-mvp 로더 · 새 메시지 · 게이트 · 테스트)

작성 2026-12-08. 대상: `seed-mvp/` 의 새 데이터(재해석 슬라이스)에 서버를 맞춘 결과.
수치 규격 원문은 `docs/13-서버-클라이언트-설계.md` §7, 표준은 `docs/standards/00-개발표준-v1.1.md`.

---

## 1. 프로필 — 기존 시드는 그대로, MVP 는 선택

| 프로필 | 데이터 | 선택 방법 |
| --- | --- | --- |
| `legacy` (기본) | `seed/*.json` (아이템 62·스킬 108·직업 9계보) | `Game:SeedProfile` 을 비우거나 `legacy` |
| `mvp` | `seed/mvp/*.json` (직업 4·아이템 10·몬스터 5·NPC 3·스킬 12·맵 1·월드격자 1) | `Game:SeedProfile=mvp` / 환경변수 `Game__SeedProfile=mvp` |

- 기존 `seed/*.json` 은 **삭제하지 않았다.** 둘 다 저장소에 있고 프로필로 고른다.
- MVP 파일은 `seed/mvp/` 에 복사해 두었다(원본 `work/redmoon/seed-mvp/` 는 읽기 전용으로 두고 손대지 않았다).
- **2026-12-08 시드 정본 단일화**: `seed/mvp/*.json` 7종을 정본(`work/redmoon/seed-mvp`)과 **바이트 동일**로 맞췄다.
  이전 서버 사본은 골드 5~70·드롭률 0.35~0.08·스킬 위력 208~232 로 정본(골드 2~7·드롭률 0.21~0.01·위력 405~2222)보다
  골드가 3배 많고 스킬이 3배 약했다. 재발 방지는 `seed/mvp/CANONICAL.sha256`(7파일 해시 잠금) +
  게이트 값 대조(69개) + `MvpCanonicalTests` 3개가 맡는다.
- `//reload items|skills` 는 MVP 프로필에서 **거절**한다. seed-mvp 는 숫자 id 스키마라 기존 재적재기가
  반쯤 깨진 카탈로그를 만든다. 데이터 갱신은 재기동으로 한다.

## 2. 로더 구조

```
seed/mvp/*.json
  └─ MvpSeedLoader.Load(dir)                 … 원본 모델(MvpClassDef·MvpItemDef·MvpMonsterDef·MvpNpcDef·MvpSkillDef·MvpMapDef)
       ├─ MvpSeedLoader.ToLegacyBundle(...)  … 기존 시드 런타임(SeedBundle)으로 변환 → SeedWorld.Apply
       │     → ItemCatalog / SkillCatalog / ClassCatalog / ExpCurve / EconomyRules 교체
       ├─ MvpSeedLoader.ToMonsterTemplates   … 월드 템플릿(드롭률·마방·이동속도 포함)
       └─ new MvpCatalog(bundle)             … 숫자 id 조회, 규칙(직업/아이템/스킬), 상점, 스폰 계획, 덤프
MvpProfile.Activate(dir | bundle)            … 전역 카탈로그 교체 + MvpCatalog 보관(Active)
```

- 숫자 id ↔ 기존 문자 코드 변환은 `MvpCatalog` 안에서만 한다(`class 0 ↔ "knight"`, 아이템 `1001 ↔ "iron_sword"`).
- 기존 경로를 그대로 재사용하므로 전투·인벤·상점·퀘스트 코드가 새 카탈로그를 자동으로 본다.

## 3. 규칙 적용

| 항목 | 규칙 | 위치 |
| --- | --- | --- |
| 캐릭터 생성 | 4직업(0 기사·1 궁수·2 마법사·3 사제)만. 그 외 값은 `BadRequest` | `ClassCatalog` 교체(4개) |
| 스킬 | 자기 직업 스킬 3개만 사용 가능. 남의 직업 스킬은 `E20` | `MvpCatalog.CanUseSkill` |
| 아이템 착용·구매 | 아이템 `classes` 배열 밖 직업은 불가. 상점 구매는 `E20`, 착용은 `RequirementNotMet` | `CanUseItem`, `ItemDefinition.UsableBy` |
| 소모품 | `effect.hp/effect.mp` 를 그대로 회복(1개 소모), 가득 차면 사용 거부 | `UseMvpConsumableAsync` |
| 스폰 | `map-plaza.json` 의 좌표·수량 그대로. 플레이어 시작 (7,5) | `GameWorld.SpawnInitialMonsters` |
| NPC | 3종: 상점(7001)·퀘스트(7002)·잡담(7003). 상점 `buy_ratio` 0.35 | `GameCore.Mvp` |
| 퀘스트 | 9001: 들늑대 5마리, 보상 180 골드·260 EXP. 목표 달성 즉시 보상(questComplete 메시지 없음) | `MvpAdvanceQuestsAsync` |

### 스탯 파생 (2026-12-09 정본 소비로 변경)
정본 `classes.json` 의 `base.atk·matk·def·mdef` 와 `growth.matk` 를 **그대로 소비**한다(이전에는 str/int/vit 기반 임시식).

```
maxHp = base.hp + growth.hp × (L-1)
maxMp = base.mp + growth.mp × (L-1)
atk   = round(base.atk + growth.atk × (L-1)) + 장비 atk
matk  = round(base.matk + growth.matk × (L-1)) + 장비 matk
def   = round(base.def + growth.def × (L-1)) + 장비 def
mdef  = round(base.mdef + growth.mdef × (L-1)) + 장비 mdef
정확도 = 50 + agi×2 + L,  회피 = 30 + agi×2   (정본에 값이 없어 서버 설계 유지)
```

기사 L1: HP 180·MP 60·**atk 22·matk 6·def 18·mdef 10**(무기 미착용), 무쇠 장검(+14) 착용 시 atk 36.
바뀐 값·증거는 `docs/25-서버-보완-증거-20261209.md` §3.3.

### 수치 규격 구현 (`MvpFormulas`)
| 공식 | 구현 | 비고 |
| --- | --- | --- |
| `expToNext(L)=round(60×L^1.55)` | `MvpFormulas.ExpToNext` | L1 60 · L10 2,129 · L30 11,687 · L60 34,220 |
| 물리 `max(1, atk×power/100×(1−def/(def+120))×rand(0.9,1.1))` | `PhysicalDamage` | 반올림은 마지막 1회, 최소 1 |
| 마법 `max(1, matk×power/100×(1−mdef/(mdef+140))×rand(0.9,1.1))` | `MagicDamage` | 몬스터 mdef 는 seed `mdef` |
| 공격 속도 `baseAtkSpeed×1.2` | `AttackSpeed` / `AttackIntervalMs` | 기사 833ms 간격으로 기본 공격 제한 |
| 치명타 `min(0.35, agi/400)` ×1.5 | `CriticalChance`, `CriticalMultiplier` | |
| 골드 `gold×rand(0.8,1.2)`, 정예 ×1.8, 보스 ×4.0 | `GoldReward` | 2026-12-09: 정본 `grade` 를 읽어 등급 배수를 실제로 적용 |
| 경험치 `expBase × 등급 배수`(일반 1.0·정예 1.8·보스 4.0) | `ExpReward` | 정본 `exp` 가 이미 이 값이다(17·56·316) |
| 드롭 `dropRate` | `RollDrop` | 후보 중 하나를 균등 선택 |

**문서와 다른 점(정직 표기)**: `docs/13` §7.1 의 예시(L10 2,120·L30 12,300·L60 37,800, 합계 약 1.05M)는
공식과 맞지 않는다. 공식 계산값은 L10 **2,129**, L30 **11,687**, L60 **34,220**, L1~60 합계 **822,365** 이며
구현·테스트는 **공식을 정본**으로 했다. 결함 대장 `DEF-DO001` 은 같은 불일치를 다루지만 합계를 **788,145**
(L60 을 뺀 값)로 적고 있어, 그 값도 공식과 어긋난다(`DEF-DO002` 로 접수).

## 4. 새 메시지 (기존 메시지는 유지)

### C→S
| 오퍼코드 | 이름 | 본문 | 비고 |
| --- | --- | --- | --- |
| 64 | `MvpInteract` | `npcId:int` | NPC 대화. 반경 2타일 |
| 65 | `MvpShopBuy` | `itemId:int, count:int, requestId:string` | `requestId` 필수(SV-09) |
| 66 | `MvpShopSell` | `slot:int, count:int, requestId:string` | `slot` = 1부터 시작하는 소지품 위치 |
| 67 | `MvpInventory` | (없음) | 소지품·골드 |
| 68 | `MvpUseSkill` | `skillId:int, targetId:int` | targetId 0 = 자기 자신(버프/회복) |
| 69 | `MvpQuestAccept` | `questId:int` | |

### S→C
| 오퍼코드 | 이름 | 본문 |
| --- | --- | --- |
| 146 | `MvpNpcDialog` | `npcId, kind(0상점·1퀘스트·2잡담), name, text, options[]` |
| 147 | `MvpShopList` | `code, npcId, codeText(E..), title, items[]` — items: `itemId, code, name, price, sellPrice, maxStack` |
| 148 | `MvpInventoryResult` | `code, codeText, gold, items[]` — items: `slot, itemId, code, name, quantity, equipped, equipSlot, sellPrice` |
| 149 | `MvpEffect` | `skillId, fx, x, y, mpLeft, cooldownMs, targets[]` — targets: `entityId, damage, hp, killed, critical` |
| 152 | `MvpQuestUpdate` | `questId, progress, goal, state(0대기·1진행·2완료·3보상), title` |
| 153 | `EntityEnter` | AOI 진입 델타(SV-05, `docs/18`) |
| 154 | `EntityLeave` | AOI 이탈 델타(SV-05, `docs/18`) |

### 오류 코드
기존 `ErrorCode` 규격을 유지하고, MVP 메시지는 메시지 앞에 짧은 코드를 붙여 보낸다(`MvpErrorCodes`).

| 짧은 코드 | ErrorCode | 의미 |
| --- | --- | --- |
| E1 | InvalidCredentials | 인증 실패 |
| E7 | InvalidCharacterName | 이름 규칙 |
| E11 | OnCooldown | 쿨다운/공격 속도 |
| E17 | TargetNotFound | 대상·NPC 없음, 사거리 밖 |
| E20 | ClassMismatch(64, 신규) | 직업 불일치 |
| E21 | NotEnoughGold | 골드 부족 |
| E22 | InventoryFull | 인벤토리 가득 |
| E23 | NotEnoughMp | 마나 부족 |

## 5. 매칭 게이트 (`scripts/gate.sh`)

```
[ok] seed          … scripts/verify_seed.py (기존 seed 교차검증)
[ok] seed-mvp      … seed/mvp/*.json 7개 파일 + 정본 값 69개·해시 잠금·정본 사본 대조
[ok] 비밀 스캔      … gitleaks
[ok] 매칭          … --dump-catalog JSON 의 ID 집합 == seed-mvp ID 집합, 그리고 아트 아틀라스 개수
[ok] 월드          … map-plaza 타일 16·행 길이·스폰 수·플레이어 시작 좌표
[ok] build         … dotnet build -warnaserror
[ok] test          … dotnet test
```

- `seed-mvp` 줄의 값 대조 규칙(2026-12-08 추가):
  1. `seed/mvp/CANONICAL.sha256` 의 7파일 SHA-256 과 실제 파일이 같아야 한다.
  2. 옆에 정본 사본 `../seed-mvp` 가 있으면 7파일이 바이트 동일이어야 한다(없으면 건너뛴다 — CI).
  3. 경제 핵심 값 69개(몬스터 골드·드롭률, 스킬 위력 10종, 물약·주머니 가격, 퀘스트 보상, 상인 재고,
     직업 base atk/matk/def/mdef·growth.matk, 플라자 시작 타일, 월드 256×192·포털/스폰 걷기)를 리터럴로 고정한다.
  시드를 다시 만들어 해시만 갱신해도 값이 달라지면 `[FAIL]` 이다. 정본을 고칠 때는 정본 → 서버 사본 → 잠금 해시 순서로 갱신한다.

- 덤프는 **스크립트가 생성**한다. 손으로 고치지 않는다:
  `Game__SeedProfile=mvp dotnet src/RedmoonM.Host/bin/Release/net8.0/RedmoonM.Host.dll --dump-catalog <path>`
  → `{profile, version, classes[], items[], monsters[], npcs[], skills[], maps[], spawns{monsters,npcs,playerX,playerY}, formulas{}}`
- 아트 대조: `../art/atlas.json` 의 `chars`(4) · `monsters`(5) · `npc`(3) · `items`(10) · `skills`(12) 셀 수와 서버 개수가 같아야 한다.
- 불일치하면 게이트가 실패하고 **어떤 ID 가 어긋났는지**(missing/extra) 출력한다.

## 6. 테스트

| 묶음 | 파일 | 개수 | 무엇을 고정하나 |
| --- | --- | --- | --- |
| 수치 공식 | `MvpFormulaTests.cs` | 18 | 경험치 곡선(경계), 물리/마법 피해·방어 곡선, 치명타 상한, 공격 속도, 골드·드롭 |
| 정본 고정 | `MvpCanonicalTests.cs` | 3 | 몬스터 골드·드롭률 5종, 공격 스킬 9종 power/cd ≥ 기본DPS×1.25(AoE 1.15), 월드 256×192·포털/스폰 걷기 |
| 카탈로그·게이트 | `MvpCatalogTests.cs` | 13 | 7파일 개수, ID 일치, 직업/아이템/스킬 제한, 상점가·판매가, 맵·스폰, 덤프 |
| 서버 동작 | `MvpServerTests.cs` | 25 | 생성 직업 제한, 스탯, 스폰 좌표, 착용 제한, 상점 왕복, E20/E21/E22, 쿨다운, 퀘스트 5처치 보상, NPC 3종, 소모품 |
| AOI | `AoiTests.cs` | 6 | 반경 제외/포함, 진입·이탈 1회, 파티 축약, 바이트 절감 |
| 멱등성 | `MvpEconomyLedgerTests.cs` | 8 | 같은 키 2회 1회 반영, 동시 키, 키 없음 거부, 원장 행, 처치 보상 중복 방지 |

전체: **312개**(기존 309 + 정본 고정 3), 실패 0. 실행 증거는 `docs/evidence/` 참조.

## 7. 남은 한계
- 스킬 습득 단계가 없다. MVP 는 직업 스킬 3개를 기본 습득 상태로 본다(seed 에 습득 레벨이 없다).
- 회복 스킬은 `power` 를 회복량으로 쓴다(문서에 별도 공식 없음).
- (2026-12-09 해소) `grade`·`expBase`·`classes.base`·`growth.matk` 소비, `world.json` 존 이동 연결 — `docs/25` 참조.
- 정본 몬스터 `grade=boss`(돌 골렘)는 경험치·골드 배수에만 쓰고 보스 AI(범위 공격)는 켜지 않았다(`IsBoss=false`).
- 이동 격자는 `world.json`(256×192)이고 `map-plaza`(16×9)는 마을 상세 배치다. 두 격자를 잇는 마을 배치 오프셋은
  서버가 정한 규칙(지역 사각형 가운데 정렬)이다 — 정본에 지역별 로컬 좌표 규격은 아직 없다.
- 기본 공격 속도 제한은 MVP 프로필에서만 적용된다(레거시 규칙 유지).
