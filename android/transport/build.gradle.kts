plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":core"))
    implementation(libs.okhttp)
    testImplementation(project(":transport-testing"))
    testImplementation(libs.okhttp.tls)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.junit.jupiter)
    testImplementation(kotlin("test-junit5"))
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    // MockTvTest runs the Roku and Samsung mock TVs: a change there must rerun it.
    for (brand in listOf("roku", "samsung")) {
        inputs.dir(rootDir.resolve("../tools/mock-tvs/$brand").normalize())
            .withPropertyName("${brand}MockTv")
            .withPathSensitivity(PathSensitivity.RELATIVE)
    }
    // The certificate tests read the Android TV vectors and the mock TV's certificates.
    inputs.dir(rootDir.resolve("../shared/protocol-fixtures/androidtv").normalize())
        .withPropertyName("androidTvFixtures")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(rootDir.resolve("../tools/mock-tvs/androidtv/certs").normalize())
        .withPropertyName("androidTvMockCertificates")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    // Gradle does not track the environment: without this input, turning TELEMOTE_INTEGRATION on
    // would reuse a run that skipped the loopback and mock TV tests.
    inputs.property("telemoteIntegration", providers.environmentVariable("TELEMOTE_INTEGRATION").orElse("0"))
}
