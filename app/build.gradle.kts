plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.moa.note"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "app.moa.note"
        minSdk = 29
        targetSdk = 37
        versionCode = 5
        versionName = "0.4.1"
    }
    signingConfigs {
        // 시험용 키. 판매용 빌드는 반드시 별도의 비밀 키로 서명해야 한다.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        // 알림 읽기("자동으로 찾기")를 뺀 파일 설치용
        create("lite") {
            initWith(getByName("debug"))
            matchingFallbacks += "debug"
            versionNameSuffix = "-lite"
        }
    }
    buildFeatures { compose = true }
    testOptions { unitTests.isIncludeAndroidResources = true }
}

dependencies {
    val bom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(bom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.1")

    testImplementation(bom)
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
}
