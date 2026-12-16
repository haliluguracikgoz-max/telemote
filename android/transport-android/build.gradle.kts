plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.telemote.transport.android"
}

dependencies {
    api(project(":transport"))
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
}
