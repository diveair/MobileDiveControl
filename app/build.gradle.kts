plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.mobiledivecontrol"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.mobiledivecontrol"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
        testInstrumentationRunner = providers.gradleProperty("deviceTestRunner")
            .getOrElse("com.mobiledivecontrol.ui.camera.PanoramaPipelineInstrumentation")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        // ENGINEERING gates the lab-only hooks (capture trace, stress runner, launch extras) that
        // used to key off the debuggable flag, so a lab build can drop debuggability without
        // losing them. Release keeps it a compile-time false.
        debug {
            buildConfigField("boolean", "ENGINEERING", "true")
        }
        if (file("src/depthLab").isDirectory && providers.gradleProperty("includeDepthLab").orNull != "false") {
            create("depthLab") {
                initWith(getByName("debug"))
                applicationIdSuffix = ".depthlab"
                versionNameSuffix = "-depth-lab"
                matchingFallbacks += "debug"
                // The lab build is the performance reference. ART refuses optimised code to a
                // debuggable process (+32 points of one core measured on identical code during
                // UHD60 recording), so it is non-debuggable but still profileable from the shell.
                isDebuggable = false
                isProfileable = true
                buildConfigField("boolean", "ENGINEERING", "true")
            }
        }
        release {
            isMinifyEnabled = false
            buildConfigField("boolean", "ENGINEERING", "false")
        }
    }
}

kotlin {
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
}

composeCompiler {
    stabilityConfigurationFiles.add(rootProject.layout.projectDirectory.file("compose_stability.conf"))
}

dependencies {
    implementation(project(":core"))

    // Compose
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.compose.animation)
    debugImplementation(libs.compose.ui.tooling)

    // AndroidX
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)

    // CameraX
    implementation("androidx.heifwriter:heifwriter:1.1.0")
    implementation(libs.camerax.core)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.view)
    implementation(libs.camerax.video)
    implementation(libs.camerax.extensions)

    // On-device hand landmarks/gesture classification. The pinned model bundle lives in assets;
    // no frame or recognition result leaves the phone.
    implementation(libs.mediapipe.tasks.vision)

    // Hardware decode/encode cadence conversion for constrained high-speed recordings.
    implementation(libs.media3.common)
    implementation(libs.media3.effect)
    implementation(libs.media3.transformer)

    // Coroutines
    implementation(libs.coroutines.core)
    implementation(libs.coroutines.android)

    // Unit tests (JVM only — no Android framework classes)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.coroutines.test)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}
