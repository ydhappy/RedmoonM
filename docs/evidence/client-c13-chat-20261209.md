# C-13 Chat 골든 벡터 정본 3필드 재생성 증거 (2026-12-09)

브랜치 `client-eldarn` · 지적 사항 `GoldenVectorTest.encoderOutputStreamMatchesGoldenFrames`(C-13 Chat).
도구 `android-client/tools/verify_golden_vectors.py` · JDK/Gradle 없이 실행.

## 원인

`Messages.kt` 의 `ClientMessages.chat(text, scope, target = "")` 는 서버 정본 3필드
(`string text, uint8 scope, string target`)를 쓰는데, 골든 벡터 C-13 이 구 2필드(text·scope)로
남아 있어 구현이 2바이트(빈 target 의 `00 00`)를 더 쓴 것이 불일치로 잡혔다.
테스트 도우미 `VectorSupport.reencode` 도 Chat 을 2필드로 읽고 있어 함께 어긋나 있었다.

정본 근거

- `docs/03-프로토콜-정본.md` §4 오퍼코드 6: `ChatRequestEx` · 필드 3 · `string text, uint8 scope, string target(생략 시 "", 귓속말만 사용)`
- `src/Eldarn.Protocol/Messages/SocialMessages.cs` `ChatRequestEx(string Text, byte Scope, string Target)` — `Encode()` 가 WriteString·WriteByte·WriteString
- `src/Eldarn.Protocol/PacketWriter.WriteString` — uint16 **UTF-8 바이트 길이** + 본문, 문자수 상한 512

## 수정

코드(`Messages.kt`)는 3필드 그대로 두고, 벡터·테스트 도우미를 정본에 맞췄다.

| 벡터 | 수정 전 body (B) | 수정 후 body (B) | 수정 전 hex | 수정 후 hex |
| --- | --- | --- | --- | --- |
| C-13 Chat(안녕하세요, 0, "") | 18 | 20 | `150000000106000f00ec9588eb8595ed9598ec84b8ec9a9400` | `170000000106000f00ec9588eb8595ed9598ec84b8ec9a94000000` |
| C-14 Chat("", 1, "") | 3 | 5 | `06000000010600000001` | `080000000106000000010000` |
| B-01 Chat(가×512, 0, "") | 1539 | 1541 | `06060000 010600 …00` | `08060000 010600 …000000` |
| B-02 Chat(🌙×256, 0, "") | 1027 | 1029 | `06040000 010600 …00` | `08040000 010600 …000000` |
| B-03 Chat(a×512, 0, "") frame_ok_raw | body 515 · payload 518 | body 517 · payload 520 | `06020000 …` | `08020000 …` |

- 길이 프리픽스는 `3 + body` 이므로 20B 본문은 `0x17`(23), 5B 본문은 `0x08`(8), 1541B 는 `0x0608`, 1029B 는 `0x0408`.
- `fields` 에 `target: ""` 를 넣고, `packet` 설명도 3필드로 적었다. 벡터 수(82)·그룹별 수는 그대로다.
- `VectorSupport.kt`: `Op.CHAT` 재인코딩을 `chat(readString, readByte, readString)` 로, 디코드에 `target` 추가.
  이제 22건의 C→S 벡터가 본문 접두가 아니라 **헤더 포함 전체 바이트 일치**까지 확인된다.

## 검증 (2026-12-09 · 이 환경에 JDK/Android SDK 없음)

```
$ python3 android-client/tools/verify_golden_vectors.py
== 골든 벡터 정적 교차 검증 ==
  · B-07: bool 비정규 바이트 허용(값 동일) — 01000002006f6b0100740100610000000002
  · 벡터 82건 — 프레임 46 · decode_ok 43 · decode_err 14 · frame_err 18 · frame_ok_raw 3 · two_frames 2 · encode_err 2
  · 정본 문서 표 16종 ↔ REF 와이어 순서 일치
  · Messages.kt 인코더 7종 write 순서 일치
  · C# ChatRequestEx 3필드·WriteString 규칙 ↔ 골든 벡터 일치
  · VectorSupport.kt Chat 재인코딩 3필드(text·scope·target) 확인

PASS — 문제 0건
```

```
$ python3 android-client/tools/verify_stage1.py
== 1단계 정적 검증 ==
  · XML 21개 형식 확인
  · XML 리소스 참조 471건 확인
  · Kotlin 47개 · R 참조 146건 확인
  · 프레임 상수 VERSION=1 LENGTH_PREFIX_SIZE=4 HEADER_SIZE=3 MAX_PAYLOAD_SIZE=4096 MAX_STRING_LENGTH=512
  · 오퍼코드 26종 값 일치
  · 메시지 필드 순서 13종 대조 (정본 개정 85bf8d1 포함)
  · 4직업 id 0~3 매핑 확인
  · EnterWorld 선도착 스냅샷 처리 확인
  · 화면 리소스·코드에 RedmoonM 0건

PASS — 문제 0건
```

Kotlin 테스트 로직(`GoldenVectorTest`)을 같은 규칙으로 옮겨 돌린 결과: 인코딩 검증 22건(테스트 요구 ≥22),
그룹별 수 18/2/3/43/14/2 모두 일치, 전체 바이트 비교 불일치 0건.

APK 컴파일과 `./gradlew test` 는 이 환경에 JDK/Android SDK 가 없어 하지 못했다. 김유담 님 측 빌드로 확인한다.
