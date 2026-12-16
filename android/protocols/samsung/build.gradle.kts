plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    implementation(project(":protocols:support"))
    testImplementation(project(":transport-testing"))
    testImplementation(libs.junit.jupiter)
    testImplementation(kotlin("test-junit5"))
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    // The tests replay shared/protocol-fixtures/samsung and run tools/mock-tvs/samsung: a change there
    // must rerun them.
    inputs.dir(rootDir.resolve("../shared/protocol-fixtures/samsung").normalize())
        .withPropertyName("samsungFixtures")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(rootDir.resolve("../tools/mock-tvs/samsung").normalize())
        .withPropertyName("samsungMockTv")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // Gradle does not track the environment, so without this input, turning TELEMOTE_INTEGRATION on
    // would reuse a run that skipped the mock TV tests.
    inputs.property("telemoteIntegration", providers.environmentVariable("TELEMOTE_INTEGRATION").orElse("0"))
}
