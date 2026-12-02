plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.yeotaeho.cameraprobe"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.yeotaeho.cameraprobe"
        // 저장 위치 지정(RELATIVE_PATH)과 지금 쓰는 렌즈 읽기가 안드로이드 10 부터다.
        minSdk = 29
        // 35 부터는 화면이 시스템 바 밑까지 깔려 버튼이 가려진다. 시험용이라 34 에 둔다.
        targetSdk = 34
        versionCode = 1
        versionName = "0.1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

dependencies {
    val camerax = "1.7.0"
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    implementation("androidx.camera:camera-extensions:$camerax")
    implementation("androidx.activity:activity:1.13.0")
    implementation("androidx.annotation:annotation-experimental:1.6.0")
}
