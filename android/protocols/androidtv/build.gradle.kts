// Android TV Remote v2 adapter (androidtv session). Protocol notes: docs/protocols/androidtv.md.
// The protobuf messages are hand-coded, as on iOS, so the decoder reports the exact error codes of
// shared/protocol-fixtures/androidtv/fuzz/malformed.json; shared/proto/androidtv/ is the reference.
plugins {
    alias(libs.plugins.kotlin.jvm)
    // Fixture files are decoded into @Serializable test types.
    alias(libs.plugins.kotlin.serialization)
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
    testImplementation(kotlin("test-junit5"))
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    // The tests replay shared/protocol-fixtures/androidtv and run tools/mock-tvs/androidtv: a change
    // there must rerun them.
    inputs.dir(rootDir.resolve("../shared/protocol-fixtures/androidtv").normalize())
        .withPropertyName("androidTvFixtures")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(rootDir.resolve("../tools/mock-tvs/androidtv").normalize())
        .withPropertyName("androidTvMockTv")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
