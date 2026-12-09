# 1단계(S0~S2) 정적 검증 증거 (2026-12-09)

브랜치 `client-eldarn` · 도구 `android-client/tools/verify_stage1.py` · JDK/Gradle 없이 실행.

```
# 1단계(S0~S2) 정적 검증 로그 — 2026-12-09T00:57:28Z UTC
# 브랜치 client-eldarn · 커밋 4d20101 전
# 도구 python3 android-client/tools/verify_stage1.py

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

# assets/world/world.json == seed/mvp/world.json (grid sha256)
grid sha256 3cb7cc5d21e6c345c0ef59a5ceaab3ae98148ad1ce9cb6c34085218341740e18
size {'w': 256, 'h': 192} portals 8 spawns {'kind': 'village', 'region': 'dawn_plaza', 'x': 128, 'y': 140}

# server/seed/tools 변경 (HEAD 8dbbb1d 대비)
0
```

APK 컴파일과 실기기 실행은 이 환경에 JDK/Android SDK 가 없어 하지 못했다. 김유담 님 측 빌드로 확인한다.
