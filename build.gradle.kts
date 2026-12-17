// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
  alias(libs.plugins.android.application) apply false
  alias(libs.plugins.android.library) apply false
  alias(libs.plugins.kotlin.android) apply false
  alias(libs.plugins.compose.compiler) apply false
  alias(libs.plugins.kotlin.serialization) apply false
  alias(libs.plugins.ksp) apply false
}

tasks.register<buildlogic.FetchKrkrsdl3Runtime>("fetchKrkrsdl3Runtime") {
    group = "build setup"
    lockFile.set(layout.projectDirectory.file("gradle/krkrsdl3.properties"))
    jniDirectory.set(layout.buildDirectory.dir("krkrsdl3-runtime"))
    offline.set(gradle.startParameter.isOffline)
    outputs.upToDateWhen { false }
}
