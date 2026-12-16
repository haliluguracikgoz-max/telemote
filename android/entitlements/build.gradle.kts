plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.telemote.entitlements"
}

dependencies {
    api(project(":backend"))
    implementation(libs.revenuecat.purchases)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
}
