# RedmoonM

MMORPG 서버와 **게임 전용 서버 매니저**(운영 콘솔)를 한 저장소에서 독립 구현한다.

- 원작 클라이언트의 에셋·데이터·바이너리는 사용하지 않는다. 자체 IP와 플레이스홀더 리소스로 구성한다.
- 서버: 세션/월드/채널/전투/인벤토리/우편/공지, TCP + WebSocket 동시 지원, 20 Hz 틱, 레이트리밋, 메트릭
- 매니저: 계정·캐릭터 관리, 아이템·골드 지급(감사 로그 강제), 공지·우편, 감사 로그, DB 백업/복구, 상태 모니터링

## 빠른 시작

```bash
dotnet build -c Release
dotnet test -c Release                      # 70개 테스트

# 게임 서버 (TCP 5555 / HTTP·WebSocket 5556)
dotnet src/RedmoonM.Host/bin/Release/net8.0/RedmoonM.Host.dll --contentRoot src/RedmoonM.Host

# 매니저 콘솔 (8080) — 다른 터미널
dotnet src/RedmoonM.Manager/bin/Release/net8.0/RedmoonM.Manager.dll --contentRoot src/RedmoonM.Manager

# 접속 테스트 (기본값 127.0.0.1:5555)
dotnet tools/RedmoonM.ClientSim/bin/Release/net8.0/RedmoonM.ClientSim.dll --seconds 10
dotnet tools/RedmoonM.ClientSim/bin/Release/net8.0/RedmoonM.ClientSim.dll --ws --seconds 10   # ws://127.0.0.1:5556/ws
dotnet tools/RedmoonM.ClientSim/bin/Release/net8.0/RedmoonM.ClientSim.dll --clients 50 --seconds 20
```

- 게임 TCP 기본 포트 **5555**, 매니저 **8080**. 임시 접속 주소는 `127.0.0.1`.
- 외부 기기(휴대폰)에서 붙이려면 서버 PC의 LAN IP와 방화벽 5555/TCP 허용이 필요하다.
- 기본 운영자: `admin / redmoon-admin`, `gm01 / redmoon-gm` (첫 배포에서 반드시 교체).

## 구성

| 경로 | 내용 |
| --- | --- |
| `src/RedmoonM.Protocol` | 프레임 코덱·오퍼코드·메시지 직렬화 |
| `src/RedmoonM.Persistence` | EF Core + SQLite, 8개 테이블, PBKDF2 |
| `src/RedmoonM.Server` | 월드·전투·세션·레이트리밋·스냅샷·메트릭 |
| `src/RedmoonM.Host` | TCP 5555 + WebSocket `/ws` + `/health` + `/metrics` |
| `src/RedmoonM.Manager` | 운영 콘솔(미니멀 API + 자기완결 관리 페이지) |
| `tools/RedmoonM.ClientSim` | 접속 테스트·부하 도구 |
| `tests/RedmoonM.Tests` | xUnit 70개 |

## 문서

- [01 클라이언트 분석](docs/01-클라이언트-분석.md) — 원본 패키지 구조와 확인된 백엔드 의존성, 하지 않는 것
- [02 서버 설계](docs/02-서버-설계.md) — 아키텍처, 포트, 모듈, 데이터 모델, 한계
- [03 프로토콜](docs/03-프로토콜.md) — 프레임·오퍼코드·오류 코드·시퀀스
- [04 운영 런북](docs/04-운영-런북.md) — 기동·점검·백업·장애 대응·실측 기록
- [05 레드문 게임 정보](docs/05-레드문-게임정보.md) — 원작 공개 정보 조사(구조·용어·수치 감각)
- [06 서버 데이터 시드](docs/06-서버-데이터-시드.md) — `seed/*.json` 초기 데이터와 검증 스크립트

## 상태

2026-12-08 **수직 슬라이스 동작 확인**.

- 빌드 성공(경고 0), 테스트 70/70 통과
- TCP·WebSocket 접속 테스트에서 로그인 → 캐릭터 생성 → 월드 진입 → 이동/공격 → 몬스터 처치 → 스냅샷 수신 확인
- 50 클라이언트 × 20초 부하: 전원 성공, TPS 19.96~20.02, 오류 0
- 매니저: 로그인·대시보드·지급(감사 로그 기록)·차단 후 접속 거부·백업 확인
- 미구현/미검증: 파티·길드·상점·경매·랭킹, 우편 수령, 채널별 별도 월드 인스턴스, 100+ 클라이언트 부하, Docker 이미지 빌드
