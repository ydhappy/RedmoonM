plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// CI가 -PdmVersionCode=... -PdmVersionName=... 로 넘긴다. 로컬 기본값은 2 / 0.2.0-mvp.
// 2026-12-09: versionCode 1 이라 앱 업데이트가 인식되지 않던 문제 → 기본값을 2 로 올린다.
val dmVersionCode: Int = (findProperty("dmVersionCode") as String?)?.toIntOrNull() ?: 2
val dmVersionName: String = (findProperty("dmVersionName") as String?) ?: "0.2.0-mvp"

android {
    namespace = "m.eldarn.client"
    compileSdk = 34

    defaultConfig {
        applicationId = "m.eldarn.client"
        minSdk = 26
        targetSdk = 34
        versionCode = dmVersionCode
        versionName = dmVersionName

        // 기본 접속 주소. 앱의 설정 화면에서 바꾸면 SharedPreferences 값이 우선한다.
        buildConfigField(
            "String",
            "SERVER_URL",
            "\"wss://game-production-fce22038.up.railway.app/ws\""
        )
        // 앱 업데이트: 릴리스 태그 android-v1 의 update.json
        buildConfigField(
            "String",
            "UPDATE_MANIFEST_URL",
            "\"https://github.com/ydhappy/RedmoonM/releases/download/android-v1/update.json\""
        )
        buildConfigField(
            "String",
            "UPDATE_API_URL",
            "\"https://api.github.com/repos/ydhappy/RedmoonM/releases/tags/android-v1\""
        )
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    // 로컬(비ASCII user.home) 환경에서 AGP가 디버그 키스토어 경로를 '?/.android/...'로 깨뜨리는 문제 회피.
    // ANDROID_DEBUG_KEYSTORE 가 있을 때만 덮어쓴다 — CI에는 영향이 없다.
    System.getenv("ANDROID_DEBUG_KEYSTORE")?.let { path ->
        signingConfigs.getByName("debug").storeFile = file(path)
    }

    buildTypes {
        release {
            // 난독화는 쓰지 않는다(디버그 편의 + 프로토콜 필드 이름 보존). 필요해지면 켠다.
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    packaging {
        resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1", "META-INF/*.kotlin_module")
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // Robolectric 이 리소스·매니페스트를 읽는다(생명주기 시나리오 시험).
        unitTests.isIncludeAndroidResources = true
    }
}

// 이 컨테이너의 기본 user.home 이 비ASCII 라 Robolectric 캐시 경로가 '?'로 깨진다.
// 테스트 JVM 에서만 /workspace 로 고정한다.
tasks.withType<Test>().configureEach {
    systemProperty("user.home", "/workspace")
    environment("HOME", "/workspace")
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    // WebSocket 전송만 OkHttp에 맡긴다. 프레임 코덱·패킷 해석·게임 상태는 전부 이 저장소의 Kotlin 코드다.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    testImplementation("junit:junit:4.13.2")
    // 안드로이드 런타임 시뮬레이션(에뮬레이터 없이 액티비티 생명주기·자원 접근을 시험한다).
    testImplementation("org.robolectric:robolectric:4.13")
    testImplementation("androidx.test:core:1.6.1")
    // 안드로이드의 org.json 은 단위 테스트에서 스텁이라 실제 구현을 따로 넣는다.
    testImplementation("org.json:json:20240303")
}
