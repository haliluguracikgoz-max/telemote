plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.telemote.core.android"
}

dependencies {
    api(project(":core"))
    // ProcessLifecycleHook is a lifecycle observer: its types are part of this module's API.
    api(libs.androidx.lifecycle.process)
    implementation(libs.androidx.datastore)
    implementation(libs.tink.android)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit4)
    testImplementation(testFixtures(project(":core")))
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
}
