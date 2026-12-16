plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    // The public API speaks the core contracts (TVController, TVDevice, StateFlow): consumers get them too.
    api(project(":protocols:support"))
    testImplementation(project(":transport-testing"))
    testImplementation(libs.junit.jupiter)
    testImplementation(kotlin("test-junit5"))
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testRuntimeOnly(libs.junit.platform.launcher)
}
