import java.util.Properties
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.rex.iptv"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.rex.iptv"
        minSdk = 26
        targetSdk = 35
        // CI build number + 100 (always above the old fixed codes); local builds 29
        versionCode = System.getenv("RX_VC")?.toIntOrNull()?.plus(100) ?: 200
        versionName = "2.1.1"
    }
    signingConfigs {
        // The release key is never stored in the repo. CI rebuilds signing/release.jks
        // from the REXIPTV_KEY_B64 and REXIPTV_KEY_PASSWORD secrets (see .github/workflows/build.yml).
        val ks = rootProject.file("signing/release.jks")
        val pass = System.getenv("RX_KEY_PASS")
        if (ks.exists() && !pass.isNullOrEmpty()) {
            create("release") {
                storeFile = ks
                storePassword = pass
                keyAlias = "rex"
                keyPassword = pass
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }
    // yt-dlp ships native Python / FFmpeg: one APK per phone type keeps each APK smaller
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a")
            isUniversalApk = false
        }
    }
    packaging { jniLibs { useLegacyPackaging = true } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.4")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("androidx.viewpager2:viewpager2:1.1.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    // App DNS (DNS over HTTPS) for the player and all connections
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:4.12.0")
    implementation("androidx.media3:media3-datasource-okhttp:1.5.1")
    // Link downloads (yt-dlp + Python + FFmpeg inside the app)
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
    implementation("com.google.android.gms:play-services-cast-framework:21.5.0")
    // Websites section
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jsoup:jsoup:1.18.3")
    implementation("io.coil-kt:coil:2.7.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
// The mockable android.jar ships org.json stubs that shadow the real
// org.json test dependency and fail unit tests with "Stub!". Put the
// real json jar first on the unit-test classpath.
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStackTraces = true
    }
    doFirst {
        val jsonJars = classpath.files.filter { it.name.startsWith("json-") }
        if (jsonJars.isNotEmpty()) classpath = files(jsonJars) + classpath
    }
    addTestListener(object : org.gradle.api.tasks.testing.TestListener {
        override fun beforeSuite(suite: org.gradle.api.tasks.testing.TestDescriptor) {}
        override fun afterSuite(
            suite: org.gradle.api.tasks.testing.TestDescriptor,
            result: org.gradle.api.tasks.testing.TestResult
        ) {}
        override fun beforeTest(desc: org.gradle.api.tasks.testing.TestDescriptor) {}
        override fun afterTest(
            desc: org.gradle.api.tasks.testing.TestDescriptor,
            result: org.gradle.api.tasks.testing.TestResult
        ) {
            if (result.resultType == org.gradle.api.tasks.testing.TestResult.ResultType.FAILURE) {
                val msg = (result.exception?.toString() ?: "failure")
                    .replace("\n", " | ").take(900)
                println("::error title=UnitTestFailure::${desc.className}.${desc.name}: $msg")
            }
        }
    })
}
