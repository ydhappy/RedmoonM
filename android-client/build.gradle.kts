// RedmoonM 안드로이드 클라이언트 — 루트 빌드 스크립트
// AGP 8.7.x는 Gradle 8.9 이상, JDK 17을 요구한다. CI는 gradle/actions/setup-gradle + 8.14.8을 쓴다.
plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
}
