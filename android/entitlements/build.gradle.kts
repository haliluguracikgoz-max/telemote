// Subscription access (ADR 0002, ADR 0005 §7): the 24-hour free window, the server clock, the offline cache,
// the paywall's state machine and the RevenueCat store. Owner: paywall session.
// The backend's values (user id, trialEndsAt, serverTime) come in through AccessService, mapped by the app as
// on iOS, so this module does not depend on :backend.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "app.telemote.entitlements"
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    implementation(libs.revenuecat.purchases)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
}
