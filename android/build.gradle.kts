// Root build (CEO-owned): shared settings for every module, so module build files stay short.
import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.LibraryExtension
import com.android.build.api.variant.HasUnitTestBuilder
import com.android.build.api.variant.LibraryAndroidComponentsExtension
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.protobuf) apply false
    alias(libs.plugins.roborazzi) apply false
}

val compileSdkLevel = libs.versions.compileSdk.get().toInt()
val compileSdkMinorLevel = libs.versions.compileSdkMinor.get().toInt()
val minSdkLevel = libs.versions.minSdk.get().toInt()
val targetSdkLevel = libs.versions.targetSdk.get().toInt()

// Sessions share one checkout. TELEMOTE_BUILD_TAG=<session> (set by ./gw) gives every module a
// build-<session>/ output folder, so two sessions never wait on each other's locks (README.md).
val buildTag: String? = providers.environmentVariable("TELEMOTE_BUILD_TAG").orNull
    ?.takeIf { it.matches(Regex("[a-z0-9-]{1,32}")) }

allprojects {
    if (buildTag != null) {
        layout.buildDirectory.set(layout.projectDirectory.dir("build-$buildTag"))
    }
}

subprojects {
    tasks.withType<Test>().configureEach {
        maxHeapSize = "1g"
        // Mock TV integration tests run only when asked (CI sets it; README.md). Gradle does not count the
        // environment as a task input, so the property makes a run with the mock TVs rerun the tests.
        environment("TELEMOTE_INTEGRATION", providers.environmentVariable("TELEMOTE_INTEGRATION").orElse("0").get())
        inputs.property("telemoteIntegration", providers.environmentVariable("TELEMOTE_INTEGRATION").orElse("0"))
    }

    plugins.withId("org.jetbrains.kotlin.jvm") {
        extensions.configure<JavaPluginExtension> {
            sourceCompatibility = JavaVersion.VERSION_17
            targetCompatibility = JavaVersion.VERSION_17
        }
        extensions.configure<KotlinJvmProjectExtension> {
            compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
        }
        tasks.withType<Test>().configureEach { useJUnitPlatform() }
    }

    plugins.withId("com.android.library") {
        extensions.configure<LibraryExtension> {
            compileSdk = compileSdkLevel
            compileSdkMinor = compileSdkMinorLevel
            defaultConfig {
                minSdk = minSdkLevel
                testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
            }
            compileOptions {
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17
            }
            testOptions {
                unitTests.isIncludeAndroidResources = true
                targetSdk = targetSdkLevel
            }
            lint {
                targetSdk = targetSdkLevel
                abortOnError = true
                checkDependencies = false
            }
        }
    }

    plugins.withId("com.android.library") {
        // Unit tests run for the debug variant only: `./gradlew test` stays one pass per module.
        extensions.configure<LibraryAndroidComponentsExtension> {
            beforeVariants(selector().withBuildType("release")) { variant ->
                (variant as? HasUnitTestBuilder)?.enableUnitTest = false
            }
        }
    }

    plugins.withId("com.android.application") {
        extensions.configure<ApplicationExtension> {
            compileSdk = compileSdkLevel
            compileSdkMinor = compileSdkMinorLevel
            defaultConfig {
                minSdk = minSdkLevel
                targetSdk = targetSdkLevel
                testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
            }
            compileOptions {
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17
            }
            testOptions { unitTests.isIncludeAndroidResources = true }
            lint { abortOnError = true }
        }
    }
}
