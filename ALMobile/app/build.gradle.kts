import java.net.URI

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
    alias(libs.plugins.google.services)
    alias(libs.plugins.firebase.crashlytics)
}

val developmentApiUrl = providers.gradleProperty("apiBaseUrl")
    .orElse("https://agentic-lender-525895646792.europe-west2.run.app/")
    .get()
val developmentApiUri = URI(developmentApiUrl)
require(
    developmentApiUri.scheme == "https" &&
        !developmentApiUri.host.isNullOrBlank() &&
        developmentApiUri.rawUserInfo == null &&
        developmentApiUri.rawQuery == null &&
        developmentApiUri.rawFragment == null &&
        developmentApiUrl.endsWith("/") &&
        !developmentApiUrl.contains('"') &&
        !developmentApiUrl.contains('\\')
) { "apiBaseUrl must be an HTTPS base URL ending in /, without credentials/query/fragment" }

// Public test key only, supplied through untracked Gradle properties. Release is disabled.
val appraisalSandboxPublishableKey = providers.gradleProperty("appraisalSandboxPublishableKey")
    .orElse("")
    .get()
    .takeIf { it.matches(Regex("pk_test_[A-Za-z0-9_]{1,512}")) }
    .orEmpty()

val developmentKeystore = System.getenv("CI_ANDROID_KEYSTORE")

android {
    namespace = "com.mortgee.al_mobile"
    compileSdk {
        version = release(37)
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    signingConfigs {
        if (!developmentKeystore.isNullOrBlank()) {
            create("ciDevelopment") {
                storeFile = file(developmentKeystore)
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
            }
        }
    }

    defaultConfig {
        applicationId = "com.mortgee.al_mobile"
        minSdk = 24
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Preserve your existing local versionCode when this property is absent.
        providers.gradleProperty("ciVersionCode").orNull?.let {
            versionCode = it.toInt()
        }
    }

    buildTypes {
        getByName("debug") {
            applicationIdSuffix = ".dev"
            versionNameSuffix = "-dev"
            buildConfigField("String", "API_BASE_URL", "\"$developmentApiUrl\"")
            buildConfigField("String", "APPRAISAL_SANDBOX_PUBLISHABLE_KEY", "\"$appraisalSandboxPublishableKey\"")
            if (!developmentKeystore.isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("ciDevelopment")
            }
        }
        release {
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
            buildConfigField("String", "API_BASE_URL", "\"https://api.example.com/\"")
            buildConfigField("String", "APPRAISAL_SANDBOX_PUBLISHABLE_KEY", "\"\"")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    // Image Loading
    implementation(libs.coil.compose)

    // Appraisal payment (sandbox only)
    implementation(libs.stripe.android)

    // Networking
    implementation(libs.retrofit)
    implementation(libs.retrofit.converter.moshi)
    implementation(libs.okhttp)
    implementation(libs.moshi.kotlin)

    // Hilt Dependency Injection
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)

    // Firebase
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    implementation(libs.firebase.analytics)
    implementation(libs.firebase.storage)
    implementation(libs.firebase.crashlytics)
    implementation(libs.firebase.config)
    implementation(libs.firebase.messaging)

    // Kotlin Coroutines Play Services (Task.await support)
    implementation(libs.kotlinx.coroutines.play.services)

    // On-Device OCR (bundled)
    implementation(libs.mlkit.text.recognition)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
