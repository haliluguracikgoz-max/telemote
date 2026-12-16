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
    // The tests replay shared/protocol-fixtures: a change there must rerun them.
    inputs.dir(rootDir.resolve("../shared/protocol-fixtures").normalize())
        .withPropertyName("protocolFixtures")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
