plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// CEO-owned block (versioning and signing); the app session owns the rest of this file.
// Release signing uses the upload key from the environment only (android-release.yml or the
// owner's machine). Nothing secret is ever in the repository.
val uploadStoreFile: String? = providers.environmentVariable("TELEMOTE_UPLOAD_STORE_FILE").orNull
// android-release.yml sets the version code (it must grow with every upload to Google Play).
val releaseVersionCode: Int? = providers.environmentVariable("TELEMOTE_VERSION_CODE").orNull?.toIntOrNull()

android {
    namespace = "app.telemote"
    defaultConfig {
        applicationId = "app.telemote"
        versionCode = releaseVersionCode ?: 1
        versionName = "0.1.0"
    }
    signingConfigs {
        if (uploadStoreFile != null) {
            create("upload") {
                storeFile = file(uploadStoreFile)
                storePassword = providers.environmentVariable("TELEMOTE_UPLOAD_STORE_PASSWORD").orNull
                keyAlias = providers.environmentVariable("TELEMOTE_UPLOAD_KEY_ALIAS").orNull
                keyPassword = providers.environmentVariable("TELEMOTE_UPLOAD_KEY_PASSWORD").orNull
            }
        }
    }
    buildFeatures { buildConfig = true }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("upload")
        }
    }
}

// App session block: the build values the app reads (AppConfiguration). None is secret: the
// RevenueCat key is the public SDK key every copy of the app carries, set by the release workflow
// or the owner's machine (empty when unset: the paywall then says purchases are unavailable).
val revenueCatAndroidKey: String = providers.environmentVariable("TELEMOTE_REVENUECAT_ANDROID_KEY").orNull
    ?.trim()
    ?.takeIf { it.matches(Regex("[A-Za-z0-9_]{1,128}")) }
    .orEmpty()

android {
    defaultConfig {
        buildConfigField("String", "API_BASE_URL", "\"https://api.telemote.help\"")
        buildConfigField("String", "SUPPORT_EMAIL", "\"support@telemote.help\"")
        buildConfigField("String", "PRIVACY_URL", "\"https://www.telemote.help/privacy/\"")
        buildConfigField("String", "TERMS_URL", "\"https://www.telemote.help/terms/\"")
        buildConfigField("String", "REVENUECAT_API_KEY", "\"$revenueCatAndroidKey\"")
    }
    sourceSets {
        // The open-source notices (android/legal, CEO) ship as an asset: the licenses screen in
        // Settings reads THIRD_PARTY_NOTICES.md (README.md, "Licenses, permissions and privacy").
        getByName("main") { assets.directories.add(rootProject.file("legal").path) }
    }
    bundle {
        // The app's language can differ from the phone's (Settings > Language, per-app languages), so
        // every language ships with the app: Google Play would otherwise install only the phone's
        // languages from the bundle, and a language picked later would show English text.
        language { enableSplit = false }
    }
}

// The Google Play screenshots (store/play/screenshots, app.telemote.store) are taken on demand only:
// `& android/gw.ps1 -Tag app :app:testDebugUnitTest '-Ptelemote.storeScreenshots' --tests 'app.telemote.store.*'`
// (quoted: PowerShell would split the property at its dot).
val takesStoreScreenshots: Boolean = providers.gradleProperty("telemote.storeScreenshots").isPresent
tasks.withType<Test>().configureEach {
    if (takesStoreScreenshots) {
        systemProperty("roborazzi.test.record", "true")
    } else {
        exclude("app/telemote/store/**")
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":core-android"))
    implementation(project(":transport"))
    implementation(project(":transport-android"))
    implementation(project(":discovery"))
    implementation(project(":protocols:support"))
    implementation(project(":protocols:samsung"))
    implementation(project(":protocols:lg"))
    implementation(project(":protocols:roku"))
    implementation(project(":protocols:androidtv"))
    implementation(project(":protocols:demotv"))
    implementation(project(":backend"))
    implementation(project(":entitlements"))
    implementation(project(":designsystem"))
    implementation(project(":l10n"))
    implementation(project(":features:auth"))
    implementation(project(":features:onboarding"))
    implementation(project(":features:pairing"))
    implementation(project(":features:remote"))
    implementation(project(":features:paywall"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.profileinstaller)
    implementation(libs.kotlinx.coroutines.android)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(testFixtures(project(":core")))
    testImplementation(project(":transport-testing"))
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    debugImplementation(libs.compose.ui.test.manifest)
}
