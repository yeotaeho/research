pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

// 버전은 이 PC 의 기존 앱(mobile/android)과 같게 맞췄다. 이미 받아 둔 것을 그대로 쓴다.
plugins {
    id("com.android.application") version "9.1.0" apply false
    id("org.jetbrains.kotlin.android") version "2.4.0" apply false
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "camera_probe"
include(":app")
