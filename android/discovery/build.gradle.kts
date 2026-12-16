plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.telemote.discovery"
}

dependencies {
    api(project(":core"))
    api(project(":transport"))
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(project(":transport-testing"))
    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.robolectric)
}

tasks.withType<Test>().configureEach {
    // The tests replay shared/protocol-fixtures and run tools/mock-tvs/samsung: a change there must
    // rerun them.
    inputs.dir(rootDir.resolve("../shared/protocol-fixtures").normalize())
        .withPropertyName("protocolFixtures")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(rootDir.resolve("../tools/mock-tvs/samsung").normalize())
        .withPropertyName("samsungMockTv")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // Gradle does not track the environment, so without this input, turning TELEMOTE_INTEGRATION on
    // would reuse a run that skipped the mock TV tests.
    inputs.property("telemoteIntegration", providers.environmentVariable("TELEMOTE_INTEGRATION").orElse("0"))
}
