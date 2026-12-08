# THIRD_PARTY_NOTICES

`RedmoonM` 은(는) 아래 제3자 소프트웨어를 사용한다. 각 라이선스는 원 저작자에게 귀속된다.

| 구성 요소 | 용도 | 라이선스 |
| --- | --- | --- |
| .NET 8 / ASP.NET Core | 런타임·웹 호스트 | MIT |
| Microsoft.EntityFrameworkCore.Sqlite 8.0.10 | 데이터 접근 | MIT |
| Microsoft.Data.Sqlite | SQLite 드라이버 | MIT |
| xUnit 2.9.2 / xunit.runner.visualstudio 2.8.2 | 테스트 | Apache-2.0 |
| Microsoft.NET.Test.Sdk 17.11.1 | 테스트 호스트 | MIT |
| SQLite | 내장 데이터베이스 | Public Domain |

## 참고한 구조 개념

- **구조 개념 참고: L2J 계열 오픈소스(코드·데이터 미사용).**
  로그인/게임 서버 분리, 패킷 핸들러 구조, 권한 등급 개념, 관리 도구 화면 구성, 감사 로그 필요성
  같은 **설계 패턴만** 참고했다. 해당 프로젝트의 코드·데이터·명칭·시스템 수치를 복사하거나
  이 저장소에 포함하지 않았다.

## 게임 콘텐츠

- 아이템·스킬·몬스터·지역 이름과 수치는 `seed/` 의 레드문 취합 데이터와 자체 설계값만 사용한다.
- 원작 게임(레드문)의 클라이언트·에셋·텍스트·고유명사는 사용하지 않는다.
