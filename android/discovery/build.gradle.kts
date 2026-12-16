plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.telemote.discovery"
}

dependencies {
    api(project(":core"))
    api(project(":transport"))
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(project(":transport-testing"))
    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.robolectric)
}
