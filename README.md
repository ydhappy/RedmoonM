# Eldarn

MMORPG 서버와 **게임 전용 서버 매니저**(운영 콘솔)를 한 저장소에서 독립 구현한다.

- 원작 클라이언트의 에셋·데이터·바이너리는 사용하지 않는다. 아이템·스킬·몬스터 수치는 `seed/`(레드문 취합 데이터)와
  자체 설계값만 쓴다.
- 게임 콘텐츠는 `seed/classes.json`, `stats.json`, `items.json`, `skills.json`, `monsters.json`, `drops.json`,
  `maps.json`, `progression.json` 을 근거로 만든다(`tools/gen_catalogs.py` 가 카탈로그 생성).
- 구조 개념 참고: L2J 계열 오픈소스(코드·데이터·명칭 미사용). 자세한 경계는 `docs/07-참고-오픈소스.md`,
  `THIRD_PARTY_NOTICES.md`.

## 릴리스 0.2.0 요약

| 영역 | 내용 |
| --- | --- |
| 로그인 | **로그인 서버 분리(TCP 5554)** → 계정 인증 → 1회용 게임 티켓, 중복 로그인 정책, 재접속 유예 30초 |
| 캐릭터 | 생성(이름·금칙어·슬롯)·삭제 유예·복구·능력치 분배 |
| 인벤토리 | 장비/해제(부위·레벨·직업), 스택, **강화 +1~+20(seed 확률표)**, 분해, 창고 |
| 스킬 | seed 108종, 습득(레벨·정신·명성), 쿨다운·MP, 단일/광역, 버프·디버프 |
| 전투 | 물리/마법, 치명타, PvP 명중/회피, 사망 페널티(-3%), 부활 |
| 몬스터 AI | 어그로·추적·공격 주기·리스폰·스폰 그룹, 보스 패턴 1종 |
| 파티 | 생성·초대·수락·추방, 거리 기준 경험치 분배, 순차/자유 루팅 |
| 길드 | 창설·가입·직위·길드 채팅·금고(골드/아이템) |
| 채팅 | 근거리/채널/파티/길드/귓속말/공지, 차단, 도배 제한 |
| 경제 | 우편(첨부·만료·수령), 1:1 거래(양쪽 확인), NPC 상점/대화 |
| 진행 | 퀘스트 3종, 일일 출석, 랭킹 4종 |
| 운영 | **GM 명령 22종(4등급, `//`)**, 해시 체인 감사 로그, 매니저 7개 화면(접속자·캐릭터 상세·카탈로그·스폰·점검·운영자·지표) |

## 빠른 시작

```bash
dotnet build -c Release
dotnet test -c Release                      # 200개 테스트

# 게임 서버 (로그인 TCP 5554 / 게임 TCP 5555 / HTTP·WebSocket 5556)
dotnet src/Eldarn.Host/bin/Release/net8.0/Eldarn.Host.dll --contentRoot src/Eldarn.Host

# 매니저 콘솔 (8080) — 다른 터미널
dotnet src/Eldarn.Manager/bin/Release/net8.0/Eldarn.Manager.dll --contentRoot src/Eldarn.Manager

# 전체 시나리오 (로그인→캐릭터→파티→길드→거래→전투→우편), TCP / WSS
dotnet tools/Eldarn.ClientSim/bin/Release/net8.0/Eldarn.ClientSim.dll --login-port 5554 --scenario full --seconds 40
dotnet tools/Eldarn.ClientSim/bin/Release/net8.0/Eldarn.ClientSim.dll --ws --ws-port 5556 --login-port 5554 --scenario full --seconds 40

# 재접속 회귀 (10회 끊기/재접속)
dotnet tools/Eldarn.ClientSim/bin/Release/net8.0/Eldarn.ClientSim.dll --ws --ws-port 5556 --login-port 5554 --scenario reconnect --reconnects 10

# GM 명령 실행 (개발용 GM 계정 필요: Game__GmAccountNames__0=<계정>)
dotnet tools/Eldarn.ClientSim/bin/Release/net8.0/Eldarn.ClientSim.dll --login-server --gm "//who" --gm "//stat"
```

- **외부(인터넷) 접속은 WSS(443) 단일 경로**로 확정. TCP 5555는 로컬/LAN/내부 도구용이다.
- 기본 운영자: `admin / eldarn-admin`, `gm01 / eldarn-gm` (첫 배포에서 반드시 교체).
- 공개 운영 전 `Game:AllowAutoRegistration=false`, `Game:GmAccountNames` 비우기 — `docs/04-운영-런북.md` §3.

## 구성

| 경로 | 내용 |
| --- | --- |
| `src/Eldarn.Protocol` | 프레임 코덱·오퍼코드 80여 종·메시지 직렬화 |
| `src/Eldarn.Persistence` | EF Core + SQLite, 16개 테이블, PBKDF2, 추가 전용 스키마 업그레이드, 감사 해시 체인 |
| `src/Eldarn.Server` | 월드·전투·인벤토리·스킬·소셜·경제·진행·GM 명령·로그인 티켓·메트릭 |
| `src/Eldarn.Host` | 로그인 TCP 5554, 게임 TCP 5555, WebSocket `/ws`, `/health`, `/metrics`, 내부 제어 API |
| `src/Eldarn.Manager` | 운영 콘솔(API + 자기완결 관리 페이지) |
| `tools/Eldarn.ClientSim` | 접속·시나리오·재접속·GM·부하 도구 |
| `tests/Eldarn.Tests` | xUnit 200개 |
| `seed/` | 레드문 취합 데이터(읽기 전용) |
| `docs/` | 01 분석, 02 설계, 03 프로토콜, 04 런북, 05 게임정보, 06 시드, 07 참고, 08 격차, 10 GM 명령 |

## 문서

- `docs/02-서버-설계.md` — 구조·데이터 모델·동작 규칙
- `docs/03-프로토콜-정본.md` — **프로토콜 정본(코드에서 추출)**: 프레임·오퍼코드 전수 표·필드 순서/바이트 크기·오류 코드·호출 순서·AOI/재접속 규약
- `docs/03-프로토콜.md` — 접속 경로, 프레임, 오퍼코드 요약, 오류 코드, 재접속 시퀀스 (정본의 요약본)
- `docs/04-운영-런북.md` — 실행, 공개 전 체크리스트, 매니저 화면 절차, 장애 대응, 실측치
- `docs/07-참고-오픈소스.md` — 구조 개념 참고 범위와 라이선스 경계
- `docs/08-기능-격차.md` — 영역별 구현/부분/제외 표
- `docs/10-GM-명령.md` — 명령 표, 권한 등급, 감사 로그 필드

## 검증

- 빌드 성공(경고 0), **테스트 200/200 통과**
- 실제 실행: 로그인(5554)+게임(5555)+매니저(8080) 기동, TCP/WSS 전체 시나리오 성공
- 재접속 10회 연속(TCP/WSS) 성공, 첫 스냅샷 평균 55ms/40ms, 좌표 유지
- 100 클라이언트 × 30초: 100/100, TPS 20.27, 서버 오류 0
- 기존 0.1.0 DB → 0.2.0 추가 전용 마이그레이션 테스트 통과
