plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.telemote.core.android"
}

dependencies {
    api(project(":core"))
    implementation(libs.androidx.datastore)
    implementation(libs.tink.android)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
}
