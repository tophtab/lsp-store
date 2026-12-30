plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.spotless)
}

spotless {
    kotlin {
        target("app/src/**/*.kt")
        targetExclude("**/build/**/*.kt")
        ktlint().setEditorConfigPath(layout.projectDirectory.file(".editorconfig"))
    }
    kotlinGradle {
        target("*.gradle.kts", "app/*.gradle.kts")
        targetExclude("**/build/**/*.kts")
        ktlint().setEditorConfigPath(layout.projectDirectory.file(".editorconfig"))
    }
}
