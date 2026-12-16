plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":transport"))
    api(libs.kotlinx.coroutines.test)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testRuntimeOnly(libs.junit.platform.launcher)
}
