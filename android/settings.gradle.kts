// Telemote for Android (Track B, ADR 0005). Module owners: CLAUDE.md ownership map.
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "telemote"

include(
    ":app",
    ":core",
    ":core-android",
    ":transport",
    ":transport-android",
    ":transport-testing",
    ":discovery",
    ":protocols:support",
    ":protocols:samsung",
    ":protocols:lg",
    ":protocols:roku",
    ":protocols:androidtv",
    ":protocols:demotv",
    ":backend",
    ":entitlements",
    ":designsystem",
    ":l10n",
    ":features:auth",
    ":features:onboarding",
    ":features:pairing",
    ":features:remote",
    ":features:paywall",
)
