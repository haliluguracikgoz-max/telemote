plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    implementation(project(":protocols:support"))
    testImplementation(project(":transport-testing"))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    // The tests replay shared/protocol-fixtures/lg and run tools/mock-tvs/lg: a change there must
    // rerun them.
    inputs.dir(rootDir.resolve("../shared/protocol-fixtures/lg").normalize())
        .withPropertyName("lgFixtures")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(rootDir.resolve("../tools/mock-tvs/lg").normalize())
        .withPropertyName("lgMockTv")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // Gradle does not track the environment, so without this input, turning TELEMOTE_INTEGRATION on
    // would reuse a run that skipped the mock TV tests.
    inputs.property("telemoteIntegration", providers.environmentVariable("TELEMOTE_INTEGRATION").orElse("0"))
}
