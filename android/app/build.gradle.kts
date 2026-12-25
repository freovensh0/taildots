import java.security.MessageDigest
import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

val javaToolchainVersion = libs.versions.javaToolchain.get()
val debugKeystorePath = System.getenv("TAILDOTS_DEBUG_KEYSTORE")
val debugKeystorePassword = System.getenv("TAILDOTS_DEBUG_KEYSTORE_PASSWORD")
val debugKeyAlias = System.getenv("TAILDOTS_DEBUG_KEY_ALIAS")
val debugKeyPassword = System.getenv("TAILDOTS_DEBUG_KEY_PASSWORD")

android {
    namespace = "app.taildots"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "app.taildots"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 1
        versionName = libs.versions.appVersion.get()
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        if (debugKeystorePath != null) {
            create("stableDebug") {
                storeFile = file(debugKeystorePath)
                storePassword = debugKeystorePassword
                keyAlias = debugKeyAlias
                keyPassword = debugKeyPassword
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = false
                enableV4Signing = false
            }
        } else {
            getByName("debug") {
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = false
                enableV4Signing = false
            }
        }
    }

    buildTypes {
        getByName("debug") {
            if (debugKeystorePath != null) {
                signingConfig = signingConfigs.getByName("stableDebug")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.toVersion(javaToolchainVersion)
        targetCompatibility = JavaVersion.toVersion(javaToolchainVersion)
    }

    buildFeatures {
        buildConfig = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(javaToolchainVersion.toInt()))
    }
}

ksp {
    arg("room.generateKotlin", "true")
    arg("room.schemaLocation", "${projectDir}/schemas")
}

tasks.withType<KotlinCompilationTask<*>>().configureEach {
    compilerOptions {
        freeCompilerArgs.addAll(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.foundation.layout.ExperimentalLayoutApi",
            "-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi",
            "-opt-in=kotlinx.coroutines.FlowPreview"
        )
    }
}

val verifyLibbox by tasks.registering {
    val aar = layout.projectDirectory.file("libs/libbox.aar").asFile
    val sum = layout.projectDirectory.file("libs/libbox.aar.sha256").asFile
    val notices = layout.projectDirectory.file("src/main/assets/notices.txt").asFile
    inputs.files(aar, sum, notices)
    doLast {
        check(aar.isFile) { "app/libs/libbox.aar is missing; run scripts/build-libbox.sh" }
        check(sum.isFile) { "app/libs/libbox.aar.sha256 is missing" }
        val want = sum.readText().trim().substringBefore(' ')
        val got = MessageDigest.getInstance("SHA-256").digest(aar.readBytes()).joinToString("") { "%02x".format(it) }
        check(got == want) {
            "app/libs/libbox.aar doesn't match libbox.aar.sha256; rebuild it with scripts/build-libbox.sh"
        }
        check(notices.isFile && notices.length() > 0L) {
            "src/main/assets/notices.txt is missing; run scripts/libbox-notices.sh"
        }
    }
}
tasks.named("preBuild") { dependsOn(verifyLibbox) }

dependencies {
    implementation(files("libs/taildots-core.aar"))
    implementation(files("libs/libbox.aar"))

    implementation(libs.compose.runtime)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.compose.animation)
    implementation(libs.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.koin.core)
    implementation(libs.koin.android)
    implementation(libs.koin.compose)
    implementation(libs.koin.compose.viewmodel)

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.collections.immutable)

    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.androidx.room.testing)
    debugImplementation(libs.compose.ui.test.manifest)
}
