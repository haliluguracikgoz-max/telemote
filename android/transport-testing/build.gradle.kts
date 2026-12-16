plugins {
    alias(libs.plugins.kotlin.jvm)
    // Only the tests declare @Serializable types (FixtureJson.decode).
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    api(project(":transport"))
    api(libs.kotlinx.coroutines.test)
    testImplementation(libs.junit.jupiter)
    testImplementation(kotlin("test-junit5"))
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    // The tests replay shared/protocol-fixtures: a changed fixture must rerun them.
    inputs.dir(rootDir.resolve("../shared/protocol-fixtures").normalize())
        .withPropertyName("protocolFixtures")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
