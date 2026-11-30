// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.google.services) apply false
    alias(libs.plugins.firebase.crashlytics) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.baselineprofile) apply false
}

val coreKtxVersion = libs.versions.coreKtx.get()
val lifecycleRuntimeVersion = libs.versions.lifecycleRuntimeKtx.get()
val activityVersion = libs.versions.activityCompose.get()
val profileInstallerVersion = libs.versions.profileinstaller.get()
val kotlinVersion = libs.versions.kotlin.asProvider().get()

subprojects {
    plugins.withId("com.android.library") {
        dependencies {
            constraints {
                // 对齐宿主已缓存的传递依赖基线，防止瘦身子模块后离线构建回退到未缓存的旧版构件
                add("implementation", "androidx.core:core:$coreKtxVersion")
                add("implementation", "androidx.core:core-ktx:$coreKtxVersion")
                add("implementation", "androidx.collection:collection:1.6.0")
                add("implementation", "androidx.tracing:tracing:1.3.0")
                add("implementation", "androidx.annotation:annotation-experimental:1.5.1")
                add("implementation", "androidx.lifecycle:lifecycle-runtime:$lifecycleRuntimeVersion")
                add("implementation", "androidx.activity:activity:$activityVersion")
                add("implementation", "androidx.navigationevent:navigationevent:1.1.2")
                add("implementation", "androidx.savedstate:savedstate:1.4.0")
                add("implementation", "androidx.profileinstaller:profileinstaller:$profileInstallerVersion")
                add("implementation", "androidx.compose.runtime:runtime-annotation:1.12.0-beta01")
                add("implementation", "org.jetbrains.kotlin:kotlin-reflect:$kotlinVersion")
                add("implementation", "org.jetbrains.kotlinx:kotlinx-io-core:0.9.1")
                add("implementation", "org.jetbrains.kotlinx:kotlinx-io-bytestring:0.9.1")
            }
        }
    }
}
