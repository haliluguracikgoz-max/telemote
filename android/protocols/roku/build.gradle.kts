// Roku ECP adapter (roku session). Protocol notes: docs/protocols/roku.md.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    compilerOptions {
        allWarningsAsErrors.set(true)
    }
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
    // The tests replay shared/protocol-fixtures/roku and run tools/mock-tvs/roku: a change there
    // must rerun them.
    inputs.dir(rootDir.resolve("../shared/protocol-fixtures/roku").normalize())
        .withPropertyName("rokuFixtures")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(rootDir.resolve("../tools/mock-tvs/roku").normalize())
        .withPropertyName("rokuMockTv")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // Gradle does not track the environment, so without this input, turning TELEMOTE_INTEGRATION on
    // would reuse a run that skipped the mock TV tests.
    inputs.property("telemoteIntegration", providers.environmentVariable("TELEMOTE_INTEGRATION").orElse("0"))
}
